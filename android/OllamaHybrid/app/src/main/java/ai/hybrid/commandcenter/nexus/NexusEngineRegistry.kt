package ai.hybrid.commandcenter.nexus

import android.content.Context
import java.io.Closeable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Application-scoped gateway registry.
 *
 * A gateway is created once per provider kind. On-device gateways own native/runtime resources
 * and resolve the currently active model from NexusModelStorage on every request, so activating
 * another model in Model Center does not require rebuilding the UI.
 */
class NexusEngineRegistry(context: Context) : Closeable {
    private val appContext = context.applicationContext
    private val storage = NexusModelStorage(appContext)
    private val gateways = linkedMapOf<ProviderKind, ModelGateway>()
    @Volatile private var closed = false

    @Synchronized
    fun gateway(kind: ProviderKind): ModelGateway {
        check(!closed) { "NEXUS engine registry is closed." }
        return gateways.getOrPut(kind) { createModelGateway(kind, appContext) }
    }

    @Synchronized
    fun activeModel(): InstalledNexusModel =
        storage.activeModel()
            ?: throw IllegalStateException("Select an installed model in Model Center first.")

    fun activeManagerRuntimeInfo(): LocalManagerRuntimeInfo {
        val model = activeModel()
        val location = if (model.runtime == ModelRuntimeKind.OLLAMA_LAN) {
            LocalModelExecutionLocation.NETWORK_ENDPOINT
        } else {
            LocalModelExecutionLocation.ON_DEVICE
        }
        return LocalManagerRuntimeInfo(
            runtimeId = model.runtime.name,
            modelId = model.id,
            executionLocation = location
        )
    }

    fun activeLocalGateway(): ModelGateway {
        val model = activeModel()
        val provider = when (model.runtime) {
            ModelRuntimeKind.LITERT_LM -> ProviderKind.ON_DEVICE_LITERT
            ModelRuntimeKind.LLAMA_CPP -> ProviderKind.ON_DEVICE_LLAMA_CPP
            ModelRuntimeKind.OLLAMA_LAN -> throw IllegalStateException(
                "Ollama LAN is a network endpoint and cannot be used as the on-device Council Manager."
            )
        }
        return gateway(provider)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        gateways.values.distinct().forEach { gateway ->
            (gateway as? Closeable)?.let { runCatching { it.close() } }
        }
        gateways.clear()
    }
}

/**
 * Strictly local Manager adapter for LocalFirstCouncilOrchestrator.
 *
 * Accepts both ordinary answers and structured decisions for known participants.
 */
class NexusLocalCouncilManager(
    private val engines: NexusEngineRegistry,
    private val contextTokens: Int = 0
) : LocalCouncilManager {

    override val runtimeInfo: LocalManagerRuntimeInfo
        get() = engines.activeManagerRuntimeInfo()

    override suspend fun decide(context: LocalCouncilContext): LocalCouncilDecision =
        withContext(Dispatchers.IO) {
            val runtime = runtimeInfo
            require(runtime.executionLocation == LocalModelExecutionLocation.ON_DEVICE) {
                "The Council Manager must run on an installed on-device model."
            }

            val participantJson = JSONArray().apply {
                context.availableParticipants.forEach { participant ->
                    put(
                        JSONObject()
                            .put("id", participant.id)
                            .put("name", participant.displayName)
                            .put("transport", participant.transport.name)
                    )
                }
            }

            val previousResults = JSONArray().apply {
                context.previousResults.forEach { result ->
                    put(
                        JSONObject()
                            .put("participantId", result.participantId)
                            .put("succeeded", result.succeeded)
                            .put("output", result.output)
                            .put("error", result.error.orEmpty())
                    )
                }
            }

            val payload = JSONObject()
                .put("goal", context.goal)
                .put("managerTurn", context.managerTurn)
                .put("availableParticipants", participantJson)
                .put("previousResults", previousResults)

            // The manager can answer directly or return one of the structured Council actions.
            payload.put("actionFormats", JSONArray()
                .put(JSONObject().put("action", "delegate").put("assignments", JSONArray().put(
                    JSONObject().put("participantId", "id").put("task", "text")
                )))
                .put(JSONObject().put("action", "ask_user").put("question", "text"))
                .put(JSONObject().put("action", "finish").put("summary", "text"))
                .put(JSONObject().put("action", "yield_control").put("reason", "text")))

            val response = engines.activeLocalGateway().stream(
                CompletionRequest(
                    endpoint = "",
                    model = runtime.modelId,
                    apiKey = "",
                    contextTokens = contextTokens,
                    messages = listOf(ProviderMessage("user", payload.toString())),
                    temperature = 0.1
                )
            ).collectResponse()

            parseLocalCouncilDecision(response, context)
        }

}

/** Preserve plain prose, code, unrelated JSON and incomplete decisions as ordinary answers.
 * Only well-formed assignments to advertised participants can dispatch Council work. */
internal fun parseLocalCouncilDecision(raw: String, context: LocalCouncilContext): LocalCouncilDecision {
    val answer = LocalCouncilDecision.Finish(raw)
    val trimmed = raw.trim()
    val candidate = if (trimmed.startsWith("```") && trimmed.endsWith("```") &&
        trimmed.substringBefore('\n').trimEnd().lowercase() in setOf("```", "```json")
    ) trimmed.substringAfter('\n').removeSuffix("```").trim() else trimmed
    if (!candidate.startsWith('{') || !candidate.endsWith('}')) return answer
    val json = try {
        val tokenizer = org.json.JSONTokener(candidate)
        val parsed = tokenizer.nextValue() as? JSONObject ?: return answer
        if (tokenizer.nextClean() != '\u0000') return answer
        parsed
    } catch (_: org.json.JSONException) {
        return answer
    }
    fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf { it.isNotBlank() }
    return when (json.text("action")) {
        "delegate" -> {
            val items = json.optJSONArray("assignments") ?: return answer
            if (items.length() == 0) return answer
            val known = context.availableParticipants.mapTo(mutableSetOf()) { it.id }
            val assignments = mutableListOf<CouncilAssignment>()
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: return answer
                val id = item.text("participantId")?.takeIf { it in known } ?: return answer
                assignments += CouncilAssignment(id, item.text("task") ?: return answer)
            }
            LocalCouncilDecision.Delegate(assignments)
        }
        "ask_user" -> LocalCouncilDecision.AskUser(json.text("question") ?: return answer)
        "finish" -> LocalCouncilDecision.Finish(json.text("summary") ?: return answer)
        "yield_control" -> LocalCouncilDecision.YieldControl(json.text("reason") ?: return answer)
        else -> answer
    }
}

/** Executes one Council role on the currently active on-device model. */
class NexusLocalModelParticipantAdapter(
    private val engines: NexusEngineRegistry,
    private val agent: CouncilAgent,
    private val contextTokens: Int = 0
) : CouncilParticipantAdapter {
    override val descriptor = CouncilParticipantDescriptor(
        id = agent.id,
        displayName = agent.name,
        transport = CouncilParticipantTransport.ON_DEVICE_LOCAL_MODEL
    )

    override suspend fun execute(
        assignment: CouncilAssignment,
        previousResults: List<CouncilParticipantResult>
    ): String = withContext(Dispatchers.IO) {
        require(assignment.participantId == descriptor.id) {
            "Assignment participant does not match this adapter."
        }
        val context = buildString {
            appendLine("MISSION TASK:")
            appendLine(assignment.task)
            if (previousResults.isNotEmpty()) {
                appendLine()
                appendLine("PREVIOUS PARTICIPANT RESULTS:")
                previousResults.forEach { result ->
                    appendLine("[${result.displayName}]")
                    appendLine(result.output)
                }
            }
        }
        val runtime = engines.activeManagerRuntimeInfo()
        engines.activeLocalGateway().stream(
            CompletionRequest(
                endpoint = "",
                model = runtime.modelId,
                apiKey = "",
                messages = listOf(ProviderMessage("user", context)),
                contextTokens = contextTokens,
                temperature = 0.2
            )
        ).collectResponse()
    }
}

/**
 * Runs the local configuration with one on-device Manager and all configured executors.
 * The executor pool uses every registered agent; the selected inference backend retains only
 * the synchronization required by its native model context.
 */
suspend fun NexusEngineRegistry.runLocalCouncil(
    goal: String,
    maxManagerTurns: Int = Int.MAX_VALUE,
    contextTokens: Int = 0
): CouncilRunResult {
    val active = activeModel()
    require(active.runtime == ModelRuntimeKind.LITERT_LM || active.runtime == ModelRuntimeKind.LLAMA_CPP) {
        "The local Council requires an active LiteRT-LM or llama.cpp model."
    }
    val agents = CouncilOrchestrator.defaultAgents()
    val descriptors = agents.map { agent ->
        CouncilParticipantDescriptor(
            id = agent.id,
            displayName = agent.name,
            transport = CouncilParticipantTransport.ON_DEVICE_LOCAL_MODEL
        )
    }
    val adapters = agents.map { agent -> NexusLocalModelParticipantAdapter(this, agent, contextTokens) }
    val profile = LocalCouncilProfile(
        mode = CouncilControlMode.LOCAL_AUTONOMOUS,
        managerModelId = active.id,
        participants = descriptors,
        maxManagerTurns = maxManagerTurns,
        maxParallelParticipants = agents.size
    )
    val execution = LocalFirstCouncilOrchestrator(
        manager = NexusLocalCouncilManager(this, contextTokens),
        participantAdapters = adapters,
        approval = CouncilDispatchApproval { _, _, _ -> true },
        maxParallelism = agents.size
    ).runManaged(profile, goal)

    val byId = agents.associateBy { it.id }
    val results = execution.results.mapNotNull { result ->
        val agent = byId[result.participantId] ?: return@mapNotNull null
        AgentRunResult(
            agent = agent,
            status = if (result.succeeded) AgentRunStatus.COMPLETED else AgentRunStatus.FAILED,
            output = result.output,
            error = result.error
        )
    }
    return CouncilRunResult(
        agentResults = results,
        synthesis = execution.summary,
        completed = execution.status == LocalCouncilExecutionStatus.COMPLETED &&
            !execution.summary.isNullOrBlank(),
        needsUserInput = execution.status == LocalCouncilExecutionStatus.NEEDS_USER_INPUT,
        paused = execution.status in setOf(
            LocalCouncilExecutionStatus.PAUSED,
            LocalCouncilExecutionStatus.WAITING_FOR_APPROVAL,
            LocalCouncilExecutionStatus.MANAGER_TURN_LIMIT
        ),
        error = execution.message ?: when (execution.status) {
            LocalCouncilExecutionStatus.NEEDS_USER_INPUT ->
                "The local Manager needs additional user input: ${execution.question.orEmpty()}"
            LocalCouncilExecutionStatus.WAITING_FOR_APPROVAL ->
                "The local Council is waiting for user approval."
            LocalCouncilExecutionStatus.PAUSED ->
                "The local Council paused: ${execution.message.orEmpty()}"
            LocalCouncilExecutionStatus.MANAGER_TURN_LIMIT ->
                "The local Manager reached its turn limit."
            else -> null
        }
    )
}
