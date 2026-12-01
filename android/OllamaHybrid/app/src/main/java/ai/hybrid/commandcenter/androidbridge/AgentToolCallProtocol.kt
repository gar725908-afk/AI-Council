package ai.hybrid.commandcenter.androidbridge

import org.json.JSONObject

/**
 * Provider-neutral, text-stream compatible tool proposal protocol.
 *
 * The model can propose one registered read or UI action. Proposals remain
 * untrusted: the app-owned runtime rechecks live capabilities, transport and
 * risk policy; sensitive actions wait for a one-shot approval.
 */
sealed interface AgentToolParseResult {
    data object None : AgentToolParseResult
    data class Call(val proposal: AgentToolProposal, val visibleText: String) : AgentToolParseResult
    data class Invalid(val visibleText: String, val reason: String) : AgentToolParseResult
}

object AgentToolCallProtocol {
    const val OPEN = "<nexus_tool_call>"
    const val CLOSE = "</nexus_tool_call>"
    private const val MAX_RESPONSE_CHARS = 16_000
    private const val MAX_TAP_TARGET_CHARS = 200

    /** Parse one bounded JSON envelope using a strict per-tool argument contract. */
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
            val arguments = json.opt("arguments") as? JSONObject
                ?: error("arguments должен быть JSON-объектом.")

            val proposal = when (toolId) {
                "device.diagnostics", "ui.read_screen" -> {
                    require(arguments.length() == 0) { "$toolId не принимает аргументы." }
                    AgentToolProposal(toolId = toolId, arguments = emptyMap())
                }
                "ui.tap" -> {
                    val keys = mutableSetOf<String>()
                    val iterator = arguments.keys()
                    while (iterator.hasNext()) keys += iterator.next()
                    require(keys == setOf("target")) { "ui.tap принимает ровно один аргумент: target." }
                    val target = arguments.opt("target") as? String
                        ?: error("target должен быть строкой.")
                    require(target == target.trim() && target.isNotBlank()) {
                        "target должен быть непустой строкой без внешних пробелов."
                    }
                    require(target.length <= MAX_TAP_TARGET_CHARS) {
                        "target превышает лимит $MAX_TAP_TARGET_CHARS символов."
                    }
                    require(target.none { it.code < 0x20 || it.code == 0x7f }) {
                        "target содержит управляющие символы."
                    }
                    AgentToolProposal(toolId = toolId, arguments = mapOf("target" to target))
                }
                else -> error("Этот инструмент пока не открыт для моделей.")
            }
            AgentToolParseResult.Call(proposal = proposal, visibleText = visible)
        }.getOrElse { error ->
            AgentToolParseResult.Invalid(
                visible,
                error.message?.take(240) ?: "Предложение инструмента не прошло проверку."
            )
        }
    }

    /** Injected into the system message for providers using text streaming. */
    fun systemInstruction(registry: BridgeToolRegistry): String {
        val lines = mutableListOf<String>()
        val diagnostics = registry.get("device.diagnostics")
        if (diagnostics?.risk == ActionRisk.READ_ONLY &&
            diagnostics.capability == BridgeCapability.DEVICE_DIAGNOSTICS &&
            BridgeTransport.NATIVE in diagnostics.supportedTransports
        ) {
            lines += "- device.diagnostics: measured battery, RAM, storage, thermal and network status; READ_ONLY; arguments {}."
        }

        val readScreen = registry.get("ui.read_screen")
        if (readScreen?.risk == ActionRisk.READ_ONLY &&
            readScreen.capability == BridgeCapability.ACCESSIBLE_UI_TREE &&
            BridgeTransport.ACCESSIBILITY in readScreen.supportedTransports
        ) {
            lines += "- ui.read_screen: reads the active screen's Accessibility tree and visible clickable labels; READ_ONLY; arguments {}. Requires NEXUS Bridge Accessibility to be enabled."
        }

        val tap = registry.get("ui.tap")
        if (tap?.risk == ActionRisk.SENSITIVE &&
            tap.capability == BridgeCapability.UI_GESTURES &&
            BridgeTransport.ACCESSIBILITY in tap.supportedTransports
        ) {
            lines += "- ui.tap: taps one visible Accessibility element by its accessible label; SENSITIVE; arguments {\"target\":\"visible label\"}. Requires Accessibility and a one-shot owner approval in Mission Console before the gesture."
        }

        if (lines.isEmpty()) {
            return "Android-инструменты сейчас недоступны. Не заявляй, что выполнял действия с устройством."
        }
        return buildString {
            appendLine("ANDROID TOOL PROPOSALS")
            appendLine("You may propose at most one Android tool call in this response.")
            appendLine("Available tools:")
            lines.forEach { appendLine(it) }
            appendLine("Return exactly one $OPEN JSON object $CLOSE when proposing a call.")
            appendLine("Examples:")
            appendLine("$OPEN{\"toolId\":\"device.diagnostics\",\"arguments\":{}}$CLOSE")
            appendLine("$OPEN{\"toolId\":\"ui.read_screen\",\"arguments\":{}}$CLOSE")
            appendLine("$OPEN{\"toolId\":\"ui.tap\",\"arguments\":{\"target\":\"exact visible label\"}}$CLOSE")
            appendLine("Only propose ui.tap when the owner explicitly requested this interaction and the target label is known.")
            appendLine("The host validates device capability, current transport and policy. ui.tap will not run until the owner approves it.")
            appendLine("A proposal is not permission or evidence of execution. Never claim a tool ran; wait for the host result.")
            appendLine("Do not invent tool IDs or arguments. If no tool is needed, answer normally without a marker.")
        }.trim()
    }
}
