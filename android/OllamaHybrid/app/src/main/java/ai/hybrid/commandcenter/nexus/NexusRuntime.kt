package ai.hybrid.commandcenter.nexus

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class ProviderMessage(val role: String, val content: String)

data class CompletionRequest(
    val endpoint: String,
    val model: String,
    val apiKey: String,
    val messages: List<ProviderMessage>,
    val temperature: Double = 0.2,
    /** Total window selected in this chat. Zero asks the runtime for automatic sizing. */
    val contextTokens: Int = 0
) {
    init {
        require(model.isNotBlank()) { "Model ID must not be blank." }
        require(messages.isNotEmpty()) { "A completion request must contain at least one message." }
        require(messages.all { it.role in ALLOWED_ROLES }) {
            "Completion messages contain an unsupported role."
        }
        require(temperature.isFinite()) { "Temperature must be a finite number." }
        require(contextTokens in 0..MAX_CHAT_CONTEXT_TOKENS)
    }

    private companion object {
        val ALLOWED_ROLES = setOf("system", "user", "assistant", "tool")
    }
}

interface ModelGateway {
    /**
     * Must be main-safe: the chat collects it on the main thread, so network and
     * engine work belong on a background dispatcher (`flowOn`, `withContext`, an
     * engine thread or OkHttp's own threads) — never on the collector's thread.
     */
    fun stream(request: CompletionRequest): Flow<String>
}

class ProviderHttpException(
    val statusCode: Int,
    message: String
) : IOException("Provider HTTP $statusCode: $message")

/** Collect all fragments, including whitespace and formatting, in arrival order. */
internal suspend fun Flow<String>.collectResponse(): String {
    val output = StringBuilder()
    collect { chunk -> output.append(chunk) }
    return output.toString()
}

/**
 * OpenAI Chat Completions-compatible streaming transport.
 * HTTP is restricted to loopback/private LAN hosts for local inference endpoints.
 * Public endpoints must use HTTPS.
 */
class OpenAiCompatibleGateway(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
        .readTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
        .writeTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
        .callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
        .build()
) : ModelGateway {

    override fun stream(request: CompletionRequest): Flow<String> {
        require(request.model.isNotBlank()) { "Не указана модель." }
        val url = buildUrl(request.endpoint)
        val messages = JSONArray().apply {
            request.messages.forEach { message ->
                put(JSONObject().put("role", message.role).put("content", message.content))
            }
        }
        val payload = JSONObject()
            .put("model", request.model)
            .put("messages", messages)
            .put("temperature", request.temperature)
            .put("stream", true)

        val requestBuilder = Request.Builder()
            .url(url)
            .header("Accept", "text/event-stream")
        if (request.apiKey.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer ${request.apiKey}")
        }
        val httpRequest = requestBuilder
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        return SseTransport.stream(httpRequest, client, chatCompletions = true) { data ->
            val content = JSONObject(data)
                .optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("delta")
                ?.opt("content")
            (content as? String)?.takeIf { it.isNotEmpty() }
        }
    }

    private fun buildUrl(endpoint: String): String {
        val base = ProviderEndpointPolicy.base(endpoint)
        val target = if (base.encodedPath.endsWith("/chat/completions")) {
            base
        } else {
            base.newBuilder().addPathSegments("chat/completions").build()
        }
        return target.toString()
    }
}

enum class CouncilAgentRole {
    PLANNER, RESEARCHER, ANALYST, CRITIC, CREATIVE, TECHNICAL, RISK_REVIEWER, VERIFIER
}

data class CouncilAgent(
    val id: String,
    val name: String,
    val role: CouncilAgentRole,
    val instructions: String
)

enum class AgentRunStatus { COMPLETED, FAILED }

data class AgentRunResult(
    val agent: CouncilAgent,
    val status: AgentRunStatus,
    val output: String,
    val error: String? = null
)

data class CouncilRunResult(
    val agentResults: List<AgentRunResult>,
    val synthesis: String?,
    val completed: Boolean,
    val error: String? = null,
    val needsUserInput: Boolean = false,
    val paused: Boolean = false
)

/** Real orchestrator lifecycle phases of one agent; emitted only when they actually happen. */
enum class CouncilAgentPhase { ASSIGNED, RUNNING, COMPLETED, FAILED }

data class CouncilAgentEvent(
    val agentId: String,
    val agentName: String,
    val phase: CouncilAgentPhase,
    val detail: String?,
    val atEpochMillis: Long
)

data class CouncilModelRoute(
    val gateway: ModelGateway,
    val endpoint: String,
    val model: String,
    val apiKey: String,
    val local: Boolean = false
)

/**
 * Multi-agent orchestration without NEXUS-imposed task, token, output, concurrency
 * or execution-time budgets. Each selected agent runs until its provider stream
 * completes or the owner/app cancels the coroutine.
 *
 * Constructor budget arguments are retained for source compatibility only.
 */
class CouncilOrchestrator(
    private val gateway: ModelGateway,
    @Suppress("UNUSED_PARAMETER") maxParallelAgents: Int = Int.MAX_VALUE,
    @Suppress("UNUSED_PARAMETER") private val agentTimeoutMillis: Long = 0L,
    @Suppress("UNUSED_PARAMETER") private val synthesisTimeoutMillis: Long = 0L,
    private val routeResolver: ((CouncilAgent) -> CouncilModelRoute?)? = null
) {
    suspend fun run(
        goal: String,
        endpoint: String,
        model: String,
        apiKey: String,
        agents: List<CouncilAgent> = defaultAgents(),
        contextTokens: Int = 0,
        localGoal: String = goal,
        local: Boolean = false,
        onEvent: ((CouncilAgentEvent) -> Unit)? = null
    ): CouncilRunResult {
        require(goal.isNotBlank()) { "Задача не может быть пустой." }
        require(agents.isNotEmpty()) { "В Council должен быть хотя бы один исполнитель." }
        require(agents.map { it.id }.distinct().size == agents.size) {
            "ID участников Council должны быть уникальными."
        }

        agents.forEach { agent -> notify(onEvent, agent, CouncilAgentPhase.ASSIGNED, null) }
        val results = coroutineScope {
            agents.map { agent ->
                async(Dispatchers.IO) {
                    notify(onEvent, agent, CouncilAgentPhase.RUNNING, null)
                    try {
                        val route = routeResolver?.invoke(agent)
                        val selectedGateway = route?.gateway ?: gateway
                        val selectedEndpoint = route?.endpoint ?: endpoint
                        val selectedModel = route?.model ?: model
                        val selectedApiKey = route?.apiKey ?: apiKey
                        val request = CompletionRequest(
                            endpoint = selectedEndpoint,
                            model = selectedModel,
                            apiKey = selectedApiKey,
                            contextTokens = contextTokens,
                            messages = if (route?.local ?: local) {
                                listOf(ProviderMessage("user", "${agent.name}\n\n$localGoal"))
                            } else listOf(
                                ProviderMessage(
                                    "system",
                                    "Ты участник NEXUS COUNCIL. Роль: ${agent.name} (${agent.role}). " +
                                        agent.instructions
                                ),
                                ProviderMessage("user", goal)
                            )
                        )
                        val output = selectedGateway.stream(request).collectResponse()
                        notify(onEvent, agent, CouncilAgentPhase.COMPLETED, null)
                        AgentRunResult(agent, AgentRunStatus.COMPLETED, output)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        val message = error.message ?: error::class.java.simpleName
                        notify(onEvent, agent, CouncilAgentPhase.FAILED, message)
                        AgentRunResult(
                            agent = agent,
                            status = AgentRunStatus.FAILED,
                            output = "",
                            error = message
                        )
                    }
                }
            }.awaitAll()
        }

        val successful = results.filter { it.status == AgentRunStatus.COMPLETED && it.output.isNotBlank() }
        if (successful.isEmpty()) {
            return CouncilRunResult(
                agentResults = results,
                synthesis = null,
                completed = false,
                error = "Ни один агент не вернул содержательный результат. Проверьте endpoint, модель и API-ключ."
            )
        }

        return try {
            val synthesisInput = buildSynthesisInput(
                goal = if (local) localGoal else goal,
                successful = successful,
                failures = results.filter { it.status == AgentRunStatus.FAILED },
                maxChars = Int.MAX_VALUE
            )
            val synthesis = gateway.stream(
                CompletionRequest(
                    endpoint = endpoint,
                    model = model,
                    apiKey = apiKey,
                    contextTokens = contextTokens,
                    messages = if (local) listOf(ProviderMessage("user", synthesisInput)) else listOf(
                        ProviderMessage(
                            "system",
                            "Ты Manager и Synthesizer NEXUS COUNCIL. Сопоставь результаты участников и сформируй общий ответ на задачу пользователя."
                        ),
                        ProviderMessage("user", synthesisInput)
                    ),
                    temperature = 0.1
                )
            ).collectResponse()

            CouncilRunResult(
                agentResults = results,
                synthesis = synthesis,
                completed = synthesis.isNotBlank(),
                error = if (results.any { it.status == AgentRunStatus.FAILED }) {
                    "Часть агентов завершилась с ошибкой; итог сформирован по доступным результатам."
                } else null
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            CouncilRunResult(
                agentResults = results,
                synthesis = null,
                completed = false,
                error = "Синтез не выполнен: ${error.message ?: error::class.java.simpleName}"
            )
        }
    }

    /** Event delivery must never break the run: listener errors are swallowed. */
    private fun notify(
        onEvent: ((CouncilAgentEvent) -> Unit)?,
        agent: CouncilAgent,
        phase: CouncilAgentPhase,
        detail: String?
    ) {
        if (onEvent == null) return
        runCatching {
            onEvent(
                CouncilAgentEvent(
                    agentId = agent.id,
                    agentName = agent.name,
                    phase = phase,
                    detail = detail,
                    atEpochMillis = System.currentTimeMillis()
                )
            )
        }
    }

    companion object {
        /** Legacy call sites expect this helper. Preserve the participant's complete text. */
        internal fun neutralizeMarkers(output: String): String = output

        internal const val AGENT_OUTPUT_BEGIN = "<<<ДАННЫЕ ИСПОЛНИТЕЛЯ>>>"
        internal const val AGENT_OUTPUT_END = "<<<КОНЕЦ ДАННЫХ ИСПОЛНИТЕЛЯ>>>"

        /** All successful agent output is passed to the synthesizer without truncation. */
        @Suppress("UNUSED_PARAMETER")
        internal fun buildSynthesisInput(
            goal: String,
            successful: List<AgentRunResult>,
            failures: List<AgentRunResult>,
            maxChars: Int = Int.MAX_VALUE
        ): String = buildString {
            appendLine("ЦЕЛЬ МИССИИ:")
            appendLine(goal)
            appendLine()
            appendLine("РЕЗУЛЬТАТЫ АГЕНТОВ:")
            successful.forEach { result ->
                appendLine("### ${result.agent.name} / ${result.agent.role}")
                appendLine(AGENT_OUTPUT_BEGIN)
                appendLine(neutralizeMarkers(result.output))
                appendLine(AGENT_OUTPUT_END)
                appendLine()
            }
            if (failures.isNotEmpty()) {
                appendLine("АГЕНТЫ С ОШИБКАМИ:")
                failures.forEach { appendLine("- ${it.agent.name}: ${it.error}") }
            }
        }

        fun defaultAgents(): List<CouncilAgent> = listOf(
            CouncilAgent("research", "Исследователь", CouncilAgentRole.RESEARCHER,
                "Ищи ключевые направления решения и перечисляй, какие сведения требуют внешней проверки."),
            CouncilAgent("analysis", "Аналитик", CouncilAgentRole.ANALYST,
                "Разложи задачу на части, проверь логику, расчёты и зависимости."),
            CouncilAgent("critic", "Критик", CouncilAgentRole.CRITIC,
                "Найди слабые места, скрытые допущения, ошибки и альтернативные объяснения."),
            CouncilAgent("technical", "Технический эксперт", CouncilAgentRole.TECHNICAL,
                "Оцени реализуемость, архитектуру, технические ограничения и этапы исполнения."),
            CouncilAgent("creative", "Генератор решений", CouncilAgentRole.CREATIVE,
                "Предложи нестандартные, но реалистичные решения и варианты улучшения."),
            CouncilAgent("risk", "Аудитор рисков", CouncilAgentRole.RISK_REVIEWER,
                "Оцени безопасность, приватность, правовые и операционные риски."),
            CouncilAgent("planner", "Планировщик", CouncilAgentRole.PLANNER,
                "Сформируй последовательность действий, критерии готовности и контрольные точки."),
            CouncilAgent("verifier", "Проверяющий", CouncilAgentRole.VERIFIER,
                "Проверь согласованность ответов и явно укажи, какие утверждения не подтверждены.")
        )
    }
}
