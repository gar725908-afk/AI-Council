package ai.hybrid.commandcenter.androidbridge

import org.json.JSONObject

/**
 * Provider-neutral, text-stream compatible tool proposal protocol.
 *
 * Model output is a proposal to the app-scoped runtime. Every registered tool
 * is callable without a second NEXUS approval; Android and provider grants remain authoritative.
 */
sealed interface AgentToolParseResult {
    data object None : AgentToolParseResult
    data class Call(val proposal: AgentToolProposal, val visibleText: String) : AgentToolParseResult
    data class Invalid(val visibleText: String, val reason: String) : AgentToolParseResult
}

object AgentToolCallProtocol {
    const val OPEN = "<nexus_tool_call>"
    const val CLOSE = "</nexus_tool_call>"
    const val ENVELOPE = "$OPEN{\"toolId\":\"id\",\"arguments\":{}}$CLOSE"
    private fun parseGenericArguments(arguments: JSONObject): Map<String, String> = buildMap {
        val iterator = arguments.keys()
        while (iterator.hasNext()) {
            val key = iterator.next()
            require(key.isNotBlank() && key.none { it.code < 0x20 || it.code == 0x7f }) { "Недопустимое имя аргумента." }
            val value = arguments.get(key)
            require(value !== JSONObject.NULL) { "Аргумент $key не может быть null." }
            put(key, value.toString())
        }
    }

    /** Parse one JSON envelope; response length is governed by the selected model/provider. */
    fun parse(text: String, registry: BridgeToolRegistry? = null): AgentToolParseResult {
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
            val arguments = json.opt("arguments") as? JSONObject
                ?: error("arguments должен быть JSON-объектом.")

            require(toolId.isNotBlank() && toolId.none { it.code < 0x20 || it.code == 0x7f }) {
                "toolId не может быть пустым или содержать управляющие символы."
            }
            val tool = registry?.get(toolId)
            if (registry != null) {
                require(tool != null) { "Инструмент не зарегистрирован в текущем NEXUS Runtime: $toolId" }
            }
            val normalizedArguments = tool?.parseAgentArguments(arguments) ?: parseGenericArguments(arguments)
            tool?.validateAgentArguments(normalizedArguments)?.let { error(it) }
            val proposal = AgentToolProposal(toolId = toolId, arguments = normalizedArguments)
            AgentToolParseResult.Call(proposal = proposal, visibleText = visible)
        }.getOrElse { error ->
            AgentToolParseResult.Invalid(
                visible,
                error.message ?: "Предложение инструмента не прошло проверку."
            )
        }
    }

    /** Executable tool documentation shared by every local model backend. */
    fun localSchema(registry: BridgeToolRegistry, deviceAwarenessContext: String = ""): String {
        if (registry.all().isEmpty()) return ""
        return buildString {
            appendLine(systemInstruction(registry, deviceAwarenessContext = deviceAwarenessContext))
            appendLine("Выполнение действий пользователя происходит через инструменты NEXUS. " +
                "Для выполнения действия отправь вызов инструмента в указанном формате. " +
                "NEXUS выполнит его автоматически и вернёт NEXUS_TOOL_RESULT. " +
                "Используй результат для следующего действия или ответа пользователю.")
            appendLine("Один вызов на ответ, после результата можно вызвать следующий инструмент. " +
                "Команда в обычном блоке кода отображается как текст. " +
                "Для выполнения команды помести её в arguments.command внутри nexus_tool_call.")
            for (id in listOf("shell.exec", "termux.exec", "shizuku.shell", "root.shell")) {
                if (registry.get(id) != null) {
                    appendLine("Пример формата для $id:")
                    appendLine(OPEN + JSONObject().put("toolId", id)
                        .put("arguments", JSONObject().put("command", "id")).toString() + CLOSE)
                }
            }
        }.trim()
    }

    /** Build the live model-facing catalogue from the app-scoped registry. */
    fun systemInstruction(
        registry: BridgeToolRegistry,
        @Suppress("UNUSED_PARAMETER") persistentAutonomyEnabled: Boolean = true,
        deviceAwarenessContext: String = ""
    ): String {
        val tools = registry.all().sortedBy { it.id }
        return buildString {
            if (deviceAwarenessContext.isNotBlank()) {
                appendLine(deviceAwarenessContext)
            }
            if (tools.isNotEmpty()) {
                appendLine("Device tools:")
                tools.forEach { tool ->
                    appendLine("- ${tool.id} (description): ${tool.agentDescription}")
                    appendLine("  input JSON Schema: ${tool.agentInputSchema}")
                }
                appendLine("Tool call: $ENVELOPE")
            }
        }.trim()
    }
}
