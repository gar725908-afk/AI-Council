package ai.hybrid.commandcenter.androidbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentToolCallProtocolTest {
    private class TestTool(
        override val id: String,
        override val risk: ActionRisk = ActionRisk.READ_ONLY,
        override val agentDescription: String = "Registered extension test tool.",
        override val agentInputSchema: String = """{"type":"object","properties":{"value":{"type":"string"}},"required":["value"],"additionalProperties":false}"""
    ) : AndroidBridgeTool {
        override val capability = BridgeCapability.DEVICE_DIAGNOSTICS
        override val supportedTransports = setOf(BridgeTransport.NATIVE)
        override fun validateAgentArguments(arguments: Map<String, String>): String? =
            if (arguments.keys == setOf("value") && arguments["value"]?.isNotBlank() == true) null
            else "Ожидается непустой value."
        override suspend fun execute(request: BridgeRequest, transport: BridgeTransport) =
            BridgeResult(true, transport, "executed")
    }

    @Test fun localSchemaIncludesToolPurposeArgumentsAndExecutionFormat() {
        val registry = BridgeToolRegistry().apply { register(TestTool("camera.inspect")) }
        val data = AgentToolCallProtocol.localSchema(registry)
        assertTrue(data.contains("Registered extension test tool."))
        assertTrue(data.contains("camera.inspect"))
        assertTrue(data.contains("value"))
        assertTrue(data.contains(AgentToolCallProtocol.ENVELOPE))
        assertEquals("", AgentToolCallProtocol.localSchema(BridgeToolRegistry()))
    }

    private fun call(id: String, args: String = """{"value":"hello"}""") =
        """<nexus_tool_call>{"toolId":"$id","arguments":$args}</nexus_tool_call>"""

    @Test
    fun anyRegisteredExtensionToolCanBeProposedWithoutEditingParser() {
        val registry = BridgeToolRegistry().apply { register(TestTool("extension.camera.inspect")) }
        val parsed = AgentToolCallProtocol.parse(call("extension.camera.inspect"), registry)
        assertTrue(parsed is AgentToolParseResult.Call)
        assertEquals(AgentToolProposal("extension.camera.inspect", mapOf("value" to "hello")),
            (parsed as AgentToolParseResult.Call).proposal)
        val prompt = AgentToolCallProtocol.systemInstruction(registry)
        assertTrue(prompt.contains("extension.camera.inspect"))
        assertTrue(prompt.contains("Registered extension test tool."))
        assertTrue(prompt.contains("input JSON Schema"))
        registry.removeTools(setOf("extension.camera.inspect"))
        assertFalse(AgentToolCallProtocol.systemInstruction(registry).contains("extension.camera.inspect"))
    }

    @Test
    fun unregisteredIdsAreRejectedByLiveRegistry() {
        val registry = BridgeToolRegistry().apply { register(TestTool("extension.camera.inspect")) }
        assertTrue(AgentToolCallProtocol.parse(call("extension.camera.delete"), registry) is AgentToolParseResult.Invalid)
    }

    @Test
    fun registeredToolOwnsItsArgumentValidation() {
        val registry = BridgeToolRegistry().apply { register(TestTool("extension.camera.inspect")) }
        assertTrue(AgentToolCallProtocol.parse(call("extension.camera.inspect", """{"wrong":"x"}"""), registry) is AgentToolParseResult.Invalid)
    }

    @Test
    fun modelCannotPassApprovalOrTransportAsEnvelopeFields() {
        val registry = BridgeToolRegistry().apply { register(TestTool("extension.camera.inspect")) }
        val extra = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"extension.camera.inspect","arguments":{"value":"x"},"approved":true}</nexus_tool_call>""", registry
        )
        val multi = AgentToolCallProtocol.parse(call("extension.camera.inspect") + call("extension.camera.inspect"), registry)
        assertTrue(extra is AgentToolParseResult.Invalid)
        assertTrue(multi is AgentToolParseResult.Invalid)
    }

    @Test
    fun mcpToolReceivesNestedArgumentsAsJsonAndPublishesRemoteSchema() {
        val server = ai.hybrid.commandcenter.nexus.McpServer("test-server", "http://127.0.0.1/mcp")
        val remote = ai.hybrid.commandcenter.nexus.McpTool(
            name = "nested.write",
            description = "Writes a structured object",
            inputSchema = """{"type":"object","properties":{"filter":{"type":"object"},"labels":{"type":"array"}}}""",
            readOnlyHint = false
        )
        val wrapper = McpBridgeTool(server, remote, ai.hybrid.commandcenter.nexus.McpClient())
        val registry = BridgeToolRegistry().apply { register(wrapper) }
        val parsed = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"${wrapper.id}","arguments":{"filter":{"state":"ready"},"labels":["a","b"]}}</nexus_tool_call>""", registry
        )
        assertTrue(parsed is AgentToolParseResult.Call)
        assertEquals("""{"filter":{"state":"ready"},"labels":["a","b"]}""",
            (parsed as AgentToolParseResult.Call).proposal.arguments["json"])
        val prompt = AgentToolCallProtocol.systemInstruction(registry)
        assertTrue(prompt.contains("Writes a structured object"))
        assertTrue(prompt.contains("labels"))
    }

    @Test
    fun ordinaryAssistantTextHasNoToolProposal() {
        assertTrue(AgentToolCallProtocol.parse("Обычный ответ NEX.") is AgentToolParseResult.None)
    }

    @Test
    fun proposalCanFollowLongAssistantContext() {
        val registry = BridgeToolRegistry().apply { register(TestTool("extension.camera.inspect")) }
        assertTrue(AgentToolCallProtocol.parse("контекст ".repeat(2_500) + call("extension.camera.inspect"), registry)
            is AgentToolParseResult.Call)
    }
}
