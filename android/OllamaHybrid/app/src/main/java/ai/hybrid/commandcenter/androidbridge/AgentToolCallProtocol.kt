package ai.hybrid.commandcenter.androidbridge

import org.json.JSONObject

/**
 * Provider-neutral, text-stream compatible tool proposal protocol.
 *
 * The first rollout intentionally exposes only the argument-free, read-only
 * device.diagnostics tool. Other registered tools remain unavailable to model
 * selection until their argument schemas and risk-specific UX are documented.
 * A parsed proposal is still untrusted and must pass NexusAgentToolRuntime.
 */
sealed interface AgentToolParseResult {
    data object None : AgentToolParseResult
    data class Call(
        val proposal: AgentToolProposal,
        val visibleText: String
    ) : AgentToolParseResult
    data class Invalid(
        val visibleText: String,
        val reason: String
    ) : AgentToolParseResult
}

object AgentToolCallProtocol {
    const val OPEN = "<nexus_tool_call>"
    const val CLOSE = "</nexus_tool_call>"
    private const val MAX_RESPONSE_CHARS = 16_000
    private const val EXPOSED_TOOL_ID = "device.diagnostics"

    /**
     * Parse exactly one bounded JSON envelope. Unknown fields, multiple calls,
     * non-string arguments and any tool other than the documented read-only
     * diagnostics call are rejected before reaching the execution runtime.
     */
    fun parse(text: String): AgentToolParseResult {
        if (text.length > MAX_RESPONSE_CHARS) {
            return AgentToolParseResult.Invalid("", "Ответ с предложением инструмента превышает лимит.")
        }
        val start = text.indexOf(OPEN)
        if (start < 0) return AgentToolParseResult.None
        val secondStart = text.indexOf(OPEN, start + OPEN.length)
        val end = text.indexOf(CLOSE, start + OPEN.length)
        val visible = if (end >= 0) {
            (text.substring(0, start) + text.substring(end + CLOSE.length)).trim()
        } else {
            text.substring(0, start).trim()
        }
        if (secondStart >= 0 || end < 0 || text.indexOf(CLOSE, end + CLOSE.length) >= 0) {
            return AgentToolParseResult.Invalid(visible, "Некорректная структура предложения инструмента.")
        }

        return runCatching {
            val json = JSONObject(text.substring(start + OPEN.length, end).trim())
            val jsonKeys = mutableSetOf<String>()
            val keyIterator = json.keys()
            while (keyIterator.hasNext()) jsonKeys += keyIterator.next()
            require(jsonKeys == setOf("toolId", "arguments")) {
                "Предложение содержит неподдерживаемые поля."
            }
            val toolId = json.opt("toolId") as? String
                ?: error("toolId должен быть строкой.")
            require(toolId == EXPOSED_TOOL_ID) { "Этот инструмент пока не открыт для моделей." }

            val argumentsJson = json.opt("arguments") as? JSONObject
                ?: error("arguments должен быть JSON-объектом.")
            require(argumentsJson.length() == 0) {
                "device.diagnostics не принимает аргументы."
            }
            AgentToolParseResult.Call(
                proposal = AgentToolProposal(toolId = toolId, arguments = emptyMap()),
                visibleText = visible
            )
        }.getOrElse { error ->
            AgentToolParseResult.Invalid(
                visible,
                error.message?.take(240) ?: "Предложение инструмента не прошло проверку."
            )
        }
    }

    /** Injected into the system message for all providers using text streaming. */
    fun systemInstruction(registry: BridgeToolRegistry): String {
        val tool = registry.get(EXPOSED_TOOL_ID)
        if (tool == null || tool.risk != ActionRisk.READ_ONLY ||
            tool.capability != BridgeCapability.DEVICE_DIAGNOSTICS
        ) {
            return "Android-инструменты сейчас недоступны. Не заявляй, что выполнял действия с устройством."
        }
        return """
            ANDROID TOOL PROPOSALS
            You may propose one read-only Android diagnostic call when it materially helps answer the owner.
            Available tool:
            - device.diagnostics: reads measured battery, RAM, storage, thermal and network status; risk READ_ONLY; arguments {}.
            To propose it, return exactly this marker with one JSON object and no surrounding prose:
            $OPEN{"toolId":"device.diagnostics","arguments":{}}$CLOSE
            Do not invent other tool IDs or arguments. Do not claim that a tool ran. The host validates
            device capabilities, transport and policy before execution. A tool proposal is not permission.
            If the tool is unnecessary, answer normally without a marker.
        """.trimIndent()
    }
}
