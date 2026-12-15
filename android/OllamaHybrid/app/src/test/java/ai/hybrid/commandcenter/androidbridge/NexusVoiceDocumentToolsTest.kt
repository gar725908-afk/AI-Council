package ai.hybrid.commandcenter.androidbridge

import ai.hybrid.commandcenter.NexusApplication
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NexusVoiceDocumentToolsTest {
    @Test
    fun onDeviceChatCanProposeScopedDocumentChanges() {
        val runtime = ApplicationProvider.getApplicationContext<NexusApplication>().deviceToolRuntime
        val local = runtime.registryForChat(onDevice = true)
        val remote = runtime.registryForChat(onDevice = false)
        val localInstruction = AgentToolCallProtocol.systemInstruction(local)
        assertTrue(local.all().map { it.id }.toSet() == runtime.registry.all().map { it.id }.toSet())
        local.all().forEach { assertTrue(it.id, localInstruction.contains(it.id)) }
        assertTrue(!localInstruction.contains("do not blindly", ignoreCase = true))
        assertTrue(localInstruction.contains(AgentToolCallProtocol.OPEN))
        assertTrue(localInstruction.contains(AgentToolCallProtocol.CLOSE))
        assertTrue(!localInstruction.contains("черновик.txt"))
        assertTrue(!localInstruction.contains("User:"))
        assertTrue(!localInstruction.contains("Assistant:"))
        assertTrue(!localInstruction.contains("For device commands"))
        assertTrue(!localInstruction.contains("Use native file tools"))
        assertTrue(!localInstruction.contains("Check the returned output"))
        assertTrue(!AgentToolCallProtocol.systemInstruction(remote).contains("черновик.txt"))
        val actions = mapOf(
            "documents.rename" to """{"path":"Черновики/один.txt","name":"два.txt"}""",
            "documents.move" to """{"path":"Черновики/два.txt","folder":""}""",
            "documents.delete" to """{"path":"Черновики"}"""
        )

        for ((id, args) in actions) {
            assertNotNull("$id must be advertised to the on-device model", local.get(id))
            assertNull(remote.get(id))
            val result = AgentToolCallProtocol.parse(call(id, args), local)
            assertTrue("$id must accept its declared arguments", result is AgentToolParseResult.Call)
            assertEquals(id, (result as AgentToolParseResult.Call).proposal.toolId)
        }

        val invalid = listOf(
            "documents.delete" to """{"path":""}""",
            "documents.delete" to """{"path":"../чужой.txt"}""",
            "documents.delete" to """{"path":"*.txt"}""",
            "documents.move" to """{"path":"Черновики","folder":"/storage"}""",
            "documents.rename" to """{"path":"Черновики","name":"другая/Новая"}"""
        )
        for ((id, args) in invalid) {
            assertTrue("$id must reject $args", AgentToolCallProtocol.parse(call(id, args), local) is AgentToolParseResult.Invalid)
        }
    }

    @Test
    fun localModelCanCallAndroidShellForBuiltInQueries() {
        val runtime = ApplicationProvider.getApplicationContext<NexusApplication>().deviceToolRuntime
        val local = runtime.registryForChat(onDevice = true)
        assertNull(runtime.registryForChat(onDevice = false).get("shell.query"))
        for (command in listOf("pwd", "ls", "id", "df")) {
            val parsed = AgentToolCallProtocol.parse(call("shell.query", """{"command":"$command"}"""), local)
            assertTrue("$command must be offered to the local model", parsed is AgentToolParseResult.Call)
        }
        val otherInput = listOf("""{"command":"pwd","args":"other"}""", """{"command":"unknown"}""")
        for (args in otherInput) {
            assertTrue(AgentToolCallProtocol.parse(call("shell.query", args), local) is AgentToolParseResult.Invalid)
        }
    }

    private fun call(id: String, args: String) =
        """<nexus_tool_call>{"toolId":"$id","arguments":$args}</nexus_tool_call>"""
}
