package ai.hybrid.commandcenter.androidbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentToolCallProtocolTest {

    @Test
    fun ordinaryAssistantTextHasNoToolCall() {
        assertTrue(AgentToolCallProtocol.parse("Обычный ответ NEX.") is AgentToolParseResult.None)
    }

    @Test
    fun parsesOnlyTheDocumentedReadOnlyDiagnosticsCall() {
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
    fun rejectsUnknownToolIds() {
        val parsed = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"root.shell","arguments":{}}</nexus_tool_call>"""
        )
        assertTrue(parsed is AgentToolParseResult.Invalid)
    }

    @Test
    fun rejectsArgumentsUntilTheirSchemaIsExplicitlySupported() {
        val parsed = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"device.diagnostics","arguments":{"scope":"battery"}}</nexus_tool_call>"""
        )
        assertTrue(parsed is AgentToolParseResult.Invalid)
    }

    @Test
    fun rejectsExtraFieldsAndMultipleCalls() {
        val extra = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"device.diagnostics","arguments":{},"approved":true}</nexus_tool_call>"""
        )
        val multiple = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"device.diagnostics","arguments":{}}</nexus_tool_call><nexus_tool_call>{"toolId":"device.diagnostics","arguments":{}}</nexus_tool_call>"""
        )
        assertTrue(extra is AgentToolParseResult.Invalid)
        assertTrue(multiple is AgentToolParseResult.Invalid)
    }

    @Test
    fun rejectsMalformedEnvelopeWithoutExecutingAnything() {
        val parsed = AgentToolCallProtocol.parse(
            """<nexus_tool_call>{"toolId":"device.diagnostics","arguments":{}</nexus_tool_call>"""
        )
        assertTrue(parsed is AgentToolParseResult.Invalid)
    }
}
