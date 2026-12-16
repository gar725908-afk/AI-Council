package ai.hybrid.commandcenter.androidbridge

import ai.hybrid.commandcenter.nexus.ProviderMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/**
 * Provider-neutral agent loop for text-streaming model gateways.
 *
 * One model response may contain one typed proposal. Results are returned to
 * the model for the next decision until it provides a final answer or the
 * owner cancels the mission. There is deliberately no arbitrary per-request
 * tool-count cap. Malformed proposals are returned to the model for correction
 * without executing them or repeating previously completed actions.
 * OS and provider permission errors are returned as actual tool results.
 */
data class AgentToolLoopResult(
    val handled: Boolean,
    val answer: String,
    val toolCalls: Int
)

internal class ToolStreamFailure(val partial: String, cause: Exception) :
    java.io.IOException(cause.message ?: cause.javaClass.simpleName, cause)

class NexusAgentToolLoop(
    private val registry: BridgeToolRegistry? = null,
    private val proposeTool: suspend (AgentToolProposal, AgentToolOrigin) -> AgentToolSubmission
) {
    private fun parse(text: String): AgentToolParseResult = AgentToolCallProtocol.parse(text, registry)

    suspend fun resolve(
        initialResponse: String,
        contextMessages: List<ProviderMessage>,
        origin: AgentToolOrigin,
        complete: suspend (List<ProviderMessage>) -> String
    ): AgentToolLoopResult {
        var response = initialResponse
        var messages = contextMessages
        var toolCalls = 0
        var handled = false
        var visibleText = ""

        while (true) {
            currentCoroutineContext().ensureActive()
            when (val parsed = parse(response)) {
                AgentToolParseResult.None -> return AgentToolLoopResult(
                    handled = handled,
                    answer = if (!handled) response else response.ifBlank {
                        appendNotice(visibleText, "Модель не вернула итоговый текст.")
                    },
                    toolCalls = toolCalls
                )
                is AgentToolParseResult.Invalid -> {
                    handled = true
                    visibleText = parsed.visibleText
                    messages = messages + ProviderMessage("assistant", response) +
                        ProviderMessage("user", encodeInvalidCall(parsed.reason))
                }
                is AgentToolParseResult.Call -> {
                    handled = true
                    visibleText = parsed.visibleText
                    toolCalls++
                    val submission = try {
                        proposeTool(parsed.proposal, origin)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        return AgentToolLoopResult(true, appendNotice(visibleText,
                            "Инструмент не выполнен: ${error.message ?: error::class.java.simpleName}"), toolCalls)
                    }
                    messages = messages + ProviderMessage("assistant", response) +
                        ProviderMessage("user", encodeToolResult(parsed.proposal.toolId, submission))
                }
            }

            response = try {
                complete(messages)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                return AgentToolLoopResult(
                    handled = true,
                    answer = if (error is ToolStreamFailure && error.partial.isNotEmpty()) {
                        error.partial + "\n\nОтвет модели прерван. " + error.message
                    } else appendNotice(
                        visibleText,
                        "Не удалось получить следующий ответ модели: ${error.message ?: error::class.java.simpleName}"
                    ),
                    toolCalls = toolCalls
                )
            }

        }
    }

    private fun encodeInvalidCall(reason: String): String = buildString {
        appendLine(TOOL_RESULT_BEGIN)
        appendLine(JSONObject().put("status", "invalid_call").put("executed", false)
            .put("message", reason).toString())
        appendLine(TOOL_RESULT_END)
        append("Tool call: ${AgentToolCallProtocol.ENVELOPE}")
    }

    private fun encodeToolResult(toolId: String, submission: AgentToolSubmission): String {
        val status: String
        val message: String
        val data = JSONObject()
        when (submission) {
            is AgentToolSubmission.Executed -> when (val outcome = submission.outcome) {
                is GatewayOutcome.Success -> {
                    status = "success"
                    message = outcome.result.message
                    outcome.result.data.entries.forEach { (key, value) ->
                        data.put(key, value)
                    }
                }
                is GatewayOutcome.Denied -> {
                    status = "denied"
                    message = outcome.reason
                }
                is GatewayOutcome.Failed -> {
                    status = "failed"
                    message = outcome.reason
                    outcome.result?.data?.forEach { (key, value) -> data.put(key, value) }
                    outcome.result?.errorCode?.let { data.put("error_code", it) }
                }
            }
            is AgentToolSubmission.Rejected -> {
                status = "rejected"
                message = submission.reason
            }
        }
        val payload = JSONObject()
            .put("toolId", toolId)
            .put("status", status)
            .put("message", message)
            .put("data", data)
            .toString()
        return buildString {
            appendLine(TOOL_RESULT_BEGIN)
            appendLine(payload)
            append(TOOL_RESULT_END)
        }
    }

    private fun appendNotice(prefix: String, notice: String): String = buildString {
        prefix.trim().takeIf(String::isNotBlank)?.let {
            appendLine(it)
            appendLine()
        }
        append(notice)
    }.trim()

    private companion object {
        const val TOOL_RESULT_BEGIN = "<<<NEXUS_TOOL_RESULT_BEGIN>>>"
        const val TOOL_RESULT_END = "<<<NEXUS_TOOL_RESULT_END>>>"
    }
}
