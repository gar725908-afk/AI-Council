package ai.hybrid.commandcenter.androidbridge

import kotlinx.coroutines.delay

/**
 * Accessibility bridge tools. Reading visible screen content is SENSITIVE
 * because it may be disclosed to a model; tapping is SENSITIVE because it
 * changes the UI. Both require a one-shot owner approval and refuse when the
 * owner has not enabled the system Accessibility service.
 */
class ReadScreenTool : VerifiableBridgeTool {
    override val id: String = "ui.read_screen"
    override val capability: BridgeCapability = BridgeCapability.ACCESSIBLE_UI_TREE
    override val risk: ActionRisk = ActionRisk.SENSITIVE
    override val supportedTransports: Set<BridgeTransport> = setOf(BridgeTransport.ACCESSIBILITY)
    override val agentDescription: String = "Читает видимые подписи Accessibility-дерева активного окна."
    override val agentInputSchema: String = """{"type":"object","properties":{},"additionalProperties":false}"""
    override fun validateAgentArguments(arguments: Map<String, String>): String? =
        if (arguments.isEmpty()) null else "ui.read_screen не принимает аргументы."

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult {
        val service = NexusAccessibilityService.current()
            ?: return BridgeResult(
                false, transport,
                "Служба NEXUS Bridge не включена в системных настройках специальных возможностей.",
                errorCode = "E_SERVICE_OFF"
            )
        val nodes = service.readTree()
        if (nodes.isEmpty()) {
            return BridgeResult(false, transport, "Активное окно недоступно для чтения.", errorCode = "E_NO_WINDOW")
        }
        return BridgeResult(
            success = true,
            transport = transport,
            message = UiTreeMatcher.render(nodes),
            data = mapOf(
                "node_count" to nodes.size.toString(),
                "clickable_count" to nodes.count { it.clickable }.toString()
            )
        )
    }

    override suspend fun verify(request: BridgeRequest, result: BridgeResult): VerifiableBridgeTool.Verification =
        if ((result.data["node_count"]?.toIntOrNull() ?: 0) > 0) VerifiableBridgeTool.Verification.Passed
        else VerifiableBridgeTool.Verification.Failed("Дерево интерфейса пришло пустым.")
}

class TapElementTool : VerifiableBridgeTool {
    override val id: String = "ui.tap"
    override val capability: BridgeCapability = BridgeCapability.UI_GESTURES
    override val risk: ActionRisk = ActionRisk.SENSITIVE
    override val supportedTransports: Set<BridgeTransport> = setOf(BridgeTransport.ACCESSIBILITY)
    override val agentDescription: String = "Нажимает на один видимый элемент по его точной Accessibility-подписи."
    override val agentInputSchema: String = """{"type":"object","properties":{"target":{"type":"string","minLength":1,"maxLength":200}},"required":["target"],"additionalProperties":false}"""
    override fun validateAgentArguments(arguments: Map<String, String>): String? {
        val target = arguments["target"]
        return if (arguments.keys == setOf("target") && !target.isNullOrBlank() &&
            target == target.trim() && target.length <= 200 &&
            target.none { it.code < 0x20 || it.code == 0x7f }) null
        else "ui.tap ожидает одну подпись target длиной 1–200 символов."
    }

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult {
        val target = request.arguments["target"].orEmpty().trim()
        if (target.isEmpty() || target.length > 200 || target.any { it.code < 0x20 || it.code == 0x7f }) {
            return BridgeResult(false, transport, "Укажите допустимую подпись элемента (1–200 символов).", errorCode = "E_BAD_TARGET")
        }
        val service = NexusAccessibilityService.current()
            ?: return BridgeResult(
                false, transport,
                "Служба NEXUS Bridge не включена в системных настройках специальных возможностей.",
                errorCode = "E_SERVICE_OFF"
            )
        val beforeNodes = service.readTree()
        val node = UiTreeMatcher.findClickable(beforeNodes, target)
            ?: return BridgeResult(
                false, transport,
                "На экране не найден доступный для нажатия элемент «" + target.take(60) + "».",
                errorCode = "E_NOT_FOUND"
            )
        val failure = service.tap(node.bounds)
        if (failure != null) {
            return BridgeResult(false, transport, failure, errorCode = "E_GESTURE_FAILED")
        }

        // Let Android dispatch the resulting accessibility/UI event before taking
        // the evidence snapshot. A stable screen is reported honestly, not treated
        // as proof that the underlying app action completed.
        delay(300)
        val afterNodes = service.readTree()
        val beforeView = UiTreeMatcher.render(beforeNodes, maxLines = 80)
        val afterView = UiTreeMatcher.render(afterNodes, maxLines = 80)
        val screenChanged = beforeView != afterView
        return BridgeResult(
            success = true,
            transport = transport,
            message = buildString {
                append("Android подтвердил завершение жеста по элементу «")
                append(node.label.take(60))
                append("». ")
                append(if (screenChanged) "Экран изменился после нажатия." else "Видимое дерево экрана не изменилось.")
                append(" Это подтверждает доставку жеста, но не гарантирует завершение фоновой операции приложения.")
            },
            data = mapOf(
                "target" to target,
                "matched_label" to node.label,
                "gesture_completed" to "true",
                "screen_changed" to screenChanged.toString(),
                "before_node_count" to beforeNodes.size.toString(),
                "after_node_count" to afterNodes.size.toString(),
                "after_screen" to afterView.take(8_000),
                "x" to node.bounds.centerX().toString(),
                "y" to node.bounds.centerY().toString()
            )
        )
    }

    /**
     * Postcondition: Android completed the gesture and the dispatched target
     * matches the requested accessible label. A screen transition is additional
     * evidence, but is not mandatory for taps such as focusing a text field.
     */
    override suspend fun verify(request: BridgeRequest, result: BridgeResult): VerifiableBridgeTool.Verification {
        val requested = request.arguments["target"].orEmpty().trim().lowercase()
        val matched = result.data["matched_label"].orEmpty().lowercase()
        if (result.data["gesture_completed"] != "true") {
            return VerifiableBridgeTool.Verification.Failed("Android не подтвердил завершение жеста.")
        }
        if (matched.isBlank()) return VerifiableBridgeTool.Verification.Failed("Неизвестно, какой элемент был нажат.")
        if (!matched.contains(requested) && !requested.contains(matched)) {
            return VerifiableBridgeTool.Verification.Failed(
                "Нажат элемент «$matched», который не соответствует запросу «$requested»."
            )
        }
        return VerifiableBridgeTool.Verification.Passed
    }
}
