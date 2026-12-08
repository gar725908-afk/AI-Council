package ai.hybrid.commandcenter.androidbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentToolCallProtocolTest {

    @Test
    fun flashlightProposalAcceptsOnlyJsonBoolean() {
        val valid = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"hardware.flashlight.set","arguments":{"enabled":true}}</nexus_tool_call>"""
        )
        assertTrue(valid is AgentToolParseResult.Call)
        assertEquals("true", (valid as AgentToolParseResult.Call).proposal.arguments["enabled"])

        val invalid = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"hardware.flashlight.set","arguments":{"enabled":"yes"}}</nexus_tool_call>"""
        )
        assertTrue(invalid is AgentToolParseResult.Invalid)
    }

    private class TestTool(
        override val id: String,
        override val capability: BridgeCapability,
        override val risk: ActionRisk,
        override val supportedTransports: Set<BridgeTransport>
    ) : AndroidBridgeTool {
        override suspend fun execute(request: BridgeRequest, transport: BridgeTransport) =
            BridgeResult(false, transport, "not executed by this contract test")
    }

    private fun registry(): BridgeToolRegistry = BridgeToolRegistry().apply {
        register(TestTool("device.diagnostics", BridgeCapability.DEVICE_DIAGNOSTICS,
            ActionRisk.READ_ONLY, setOf(BridgeTransport.NATIVE)))
        register(TestTool("ui.read_screen", BridgeCapability.ACCESSIBLE_UI_TREE,
            ActionRisk.SENSITIVE, setOf(BridgeTransport.ACCESSIBILITY)))
        register(TestTool("system.read_setting", BridgeCapability.SYSTEM_SETTINGS,
            ActionRisk.READ_ONLY, setOf(BridgeTransport.NATIVE)))
        register(TestTool("ui.tap", BridgeCapability.UI_GESTURES,
            ActionRisk.SENSITIVE, setOf(BridgeTransport.ACCESSIBILITY)))
        register(TestTool("root.diagnostics", BridgeCapability.PROCESS_INSPECTION,
            ActionRisk.SENSITIVE, setOf(BridgeTransport.SHIZUKU_ADB, BridgeTransport.SHIZUKU_ROOT, BridgeTransport.ROOT)))
        register(TestTool("ui.capture_screen", BridgeCapability.SCREEN_CAPTURE,
            ActionRisk.SENSITIVE, setOf(BridgeTransport.NATIVE)))
        register(TestTool("system.open_screen", BridgeCapability.SYSTEM_SETTINGS,
            ActionRisk.SENSITIVE, setOf(BridgeTransport.NATIVE)))
        register(TestTool("github.read_file", BridgeCapability.REMOTE_CONNECTOR,
            ActionRisk.READ_ONLY, setOf(BridgeTransport.NATIVE)))
        register(TestTool("github.propose_fix", BridgeCapability.REMOTE_CONNECTOR,
            ActionRisk.SENSITIVE, setOf(BridgeTransport.NATIVE)))
    }

    @Test
    fun acceptsToolCallAfterMoreThanSixteenThousandCharacters() {
        val prefix = "контекст ".repeat(2_500)
        val parsed = AgentToolCallProtocol.parse(
            prefix + """<nexus_tool_call>{"toolId":"device.diagnostics","arguments":{}}</nexus_tool_call>"""
        )
        assertTrue(parsed is AgentToolParseResult.Call)
        assertTrue((parsed as AgentToolParseResult.Call).visibleText.startsWith("контекст"))
    }

    @Test
    fun parsesAllAdditionalRegisteredToolsAndLargeFixPayload() {
        val largeContent = "x".repeat(20_000)
        val calls = listOf(
            """<nexus_tool_call>{"toolId":"ui.capture_screen","arguments":{}}</nexus_tool_call>""",
            """<nexus_tool_call>{"toolId":"system.open_screen","arguments":{"screen":"wifi"}}</nexus_tool_call>""",
            """<nexus_tool_call>{"toolId":"github.read_file","arguments":{"path":"README.md"}}</nexus_tool_call>""",
            """<nexus_tool_call>{"toolId":"github.propose_fix","arguments":{"path":"README.md","content":"$largeContent","sha":"abc123","title":"Update","body":"Tests"}}</nexus_tool_call>"""
        )
        calls.forEach { assertTrue(AgentToolCallProtocol.parse(it) is AgentToolParseResult.Call) }
        val proposal = (AgentToolCallProtocol.parse(calls.last()) as AgentToolParseResult.Call).proposal
        assertEquals(20_000, proposal.arguments["content"]?.length)
    }

    @Test
    fun persistentAutonomyAndLiveDeviceContextAreIncludedInSystemInstructions() {
        val prompt = AgentToolCallProtocol.systemInstruction(
            registry(),
            persistentAutonomyEnabled = true,
            deviceAwarenessContext = "EXECUTION HOST: Android test device"
        )
        assertTrue(prompt.contains("PERSISTENT TRUST IS ENABLED"))
        assertTrue(prompt.contains("do not ask for per-action NEXUS approval"))
        assertTrue(prompt.contains("EXECUTION HOST: Android test device"))
        assertTrue(!prompt.contains("requires one-shot owner approval"))
    }

    @Test
    fun ordinaryAssistantTextHasNoToolCall() {
        assertTrue(AgentToolCallProtocol.parse("Обычный ответ NEX.") is AgentToolParseResult.None)
    }

    @Test
    fun parsesOnlyFixedRootDiagnosticCommandIds() {
        val valid = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"root.diagnostics","arguments":{"command":"process_list"}}</nexus_tool_call>"""
        )
        val unknown = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"root.diagnostics","arguments":{"command":"rm -rf /"}}</nexus_tool_call>"""
        )
        val extra = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"root.diagnostics","arguments":{"command":"process_list","shell":"id"}}</nexus_tool_call>"""
        )
        val nonString = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"root.diagnostics","arguments":{"command":42}}</nexus_tool_call>"""
        )

        assertTrue(valid is AgentToolParseResult.Call)
        assertEquals(
            mapOf("command" to "process_list"),
            (valid as AgentToolParseResult.Call).proposal.arguments
        )
        assertTrue(unknown is AgentToolParseResult.Invalid)
        assertTrue(extra is AgentToolParseResult.Invalid)
        assertTrue(nonString is AgentToolParseResult.Invalid)
    }

    @Test
    fun parsesReadOnlyDiagnosticsCall() {
        val parsed = AgentToolCallProtocol.parse(
            """Проверю фактическое состояние устройства.
                |<nexus_tool_call>{"toolId":"device.diagnostics","arguments":{}}</nexus_tool_call>
                |Секунду.""".trimMargin()
        )
        assertTrue(parsed is AgentToolParseResult.Call)
        val call = parsed as AgentToolParseResult.Call
        assertEquals("device.diagnostics", call.proposal.toolId)
        assertTrue(call.proposal.arguments.isEmpty())
        assertTrue(call.visibleText.contains("Проверю фактическое состояние"))
        assertTrue(call.visibleText.contains("Секунду."))
    }

    @Test
    fun parsesReadScreenCallWithoutArguments() {
        val parsed = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"ui.read_screen","arguments":{}}</nexus_tool_call>"""
        )
        assertTrue(parsed is AgentToolParseResult.Call)
        val call = parsed as AgentToolParseResult.Call
        assertEquals("ui.read_screen", call.proposal.toolId)
        assertTrue(call.proposal.arguments.isEmpty())
    }

    @Test
    fun parsesTapWithOneBoundedAccessibleTarget() {
        val parsed = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"ui.tap","arguments":{"target":"Открыть настройки"}}</nexus_tool_call>"""
        )
        assertTrue(parsed is AgentToolParseResult.Call)
        val call = parsed as AgentToolParseResult.Call
        assertEquals("ui.tap", call.proposal.toolId)
        assertEquals(mapOf("target" to "Открыть настройки"), call.proposal.arguments)
    }

    @Test
    fun parsesOnlyCataloguedPublicSystemSettings() {
        val valid = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"system.read_setting","arguments":{"setting":"screen_brightness"}}</nexus_tool_call>"""
        )
        val unknown = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"system.read_setting","arguments":{"setting":"account_token"}}</nexus_tool_call>"""
        )
        val extra = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"system.read_setting","arguments":{"setting":"screen_brightness","user":"me"}}</nexus_tool_call>"""
        )
        assertTrue(valid is AgentToolParseResult.Call)
        assertEquals(
            mapOf("setting" to "screen_brightness"),
            (valid as AgentToolParseResult.Call).proposal.arguments
        )
        assertTrue(unknown is AgentToolParseResult.Invalid)
        assertTrue(extra is AgentToolParseResult.Invalid)
    }

    @Test
    fun rejectsInvalidTapArguments() {
        val empty = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"ui.tap","arguments":{"target":"  "}}</nexus_tool_call>"""
        )
        val nonString = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"ui.tap","arguments":{"target":42}}</nexus_tool_call>"""
        )
        val extra = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"ui.tap","arguments":{"target":"Открыть","package":"com.example"}}</nexus_tool_call>"""
        )
        val tooLong = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"ui.tap","arguments":{"target":"xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"}}</nexus_tool_call>"""
        )
        val control = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"ui.tap","arguments":{"target":"Открыть\nнастройки"}}</nexus_tool_call>"""
        )
        listOf(empty, nonString, extra, tooLong, control).forEach {
            assertTrue(it is AgentToolParseResult.Invalid)
        }
    }

    @Test
    fun rejectsArgumentsForArgumentFreeTools() {
        val diagnostics = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"device.diagnostics","arguments":{"scope":"battery"}}</nexus_tool_call>"""
        )
        val readScreen = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"ui.read_screen","arguments":{"maxNodes":10}}</nexus_tool_call>"""
        )
        assertTrue(diagnostics is AgentToolParseResult.Invalid)
        assertTrue(readScreen is AgentToolParseResult.Invalid)
    }

    @Test
    fun rejectsUnknownToolsExtraFieldsAndMultipleCalls() {
        val unknown = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"root.shell","arguments":{}}</nexus_tool_call>"""
        )
        val extra = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"device.diagnostics","arguments":{},"approved":true}</nexus_tool_call>"""
        )
        val multiple = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"device.diagnostics","arguments":{}}</nexus_tool_call><nexus_tool_call>{"toolId":"ui.read_screen","arguments":{}}</nexus_tool_call>"""
        )
        assertTrue(unknown is AgentToolParseResult.Invalid)
        assertTrue(extra is AgentToolParseResult.Invalid)
        assertTrue(multiple is AgentToolParseResult.Invalid)
    }

    @Test
    fun systemInstructionExposesOnlyToolsWithExpectedRiskCapabilityAndTransport() {
        val prompt = AgentToolCallProtocol.systemInstruction(registry())
        assertTrue(prompt.contains("device.diagnostics"))
        assertTrue(prompt.contains("ui.read_screen"))
        assertTrue(prompt.contains("SENSITIVE"))
        assertTrue(prompt.contains("private"))
        assertTrue(prompt.contains("system.read_setting"))
        assertTrue(prompt.contains("ui.tap"))
        assertTrue(prompt.contains("root.diagnostics"))
        assertTrue(prompt.contains("process_list"))
        assertTrue(prompt.contains("ui.capture_screen"))
        assertTrue(prompt.contains("system.open_screen"))
        assertTrue(prompt.contains("github.read_file"))
        assertTrue(prompt.contains("github.propose_fix"))
        assertTrue(prompt.contains("one-shot owner approval"))
        assertTrue(prompt.contains("as many sequential tool calls as the owner's task requires"))
        assertTrue(!prompt.contains("MAX_TOOL_CALLS"))
        assertTrue(!prompt.contains("Never exceed 3"))
        assertTrue(prompt.contains("one call per model response"))
        assertTrue(prompt.contains("do not continue the mission"))

        val unsafe = BridgeToolRegistry().apply {
            register(TestTool("ui.tap", BridgeCapability.UI_GESTURES,
                ActionRisk.READ_ONLY, setOf(BridgeTransport.ACCESSIBILITY)))
        }
        val unavailable = AgentToolCallProtocol.systemInstruction(unsafe)
        assertTrue(unavailable.contains("недоступны"))
        assertTrue(!unavailable.contains("ui.tap"))

        val unsafeRoot = BridgeToolRegistry().apply {
            register(TestTool("root.diagnostics", BridgeCapability.PROCESS_INSPECTION,
                ActionRisk.READ_ONLY, setOf(BridgeTransport.NATIVE)))
        }
        val unsafeRootPrompt = AgentToolCallProtocol.systemInstruction(unsafeRoot)
        assertTrue(unsafeRootPrompt.contains("недоступны"))
        assertTrue(!unsafeRootPrompt.contains("root.diagnostics"))
    }

    @Test
    fun rejectsMalformedEnvelopeWithoutExecutingAnything() {
        val parsed = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"device.diagnostics","arguments":{}</nexus_tool_call>"""
        )
        assertTrue(parsed is AgentToolParseResult.Invalid)
    }
}
