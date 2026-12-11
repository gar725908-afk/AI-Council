package ai.hybrid.commandcenter.androidbridge

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootOutputParserTest {

    @Test
    fun `process rows are parsed and malformed lines dropped`() {
        val output = """
            PID USER RSS NAME
            1 root 2048 init
            742 system 51200 system_server
            broken line
            900 u0_a12 abc com.example.app
            1203 u0_a44 8192 com.example.two words
        """.trimIndent()
        val rows = RootOutputParser.parseProcesses(output)
        assertEquals(listOf(1, 742, 1203), rows.map { it.pid })
        assertEquals("system_server", rows[1].name)
        assertEquals(51200L, rows[1].rssKb)
        assertEquals("com.example.two words", rows[2].name)
    }

    @Test
    fun `process list preserves all rows with legacy limit argument`() {
        val output = buildString {
            appendLine("PID USER RSS NAME")
            repeat(50) { appendLine("$it root 100 proc$it") }
        }
        assertEquals(50, RootOutputParser.parseProcesses(output, limit = 5).size)
    }

    @Test
    fun `packages map to name and path`() {
        val output = """
            package:/data/app/~~abc==/com.example.one-1/base.apk=com.example.one
            package:/system/app/Settings/Settings.apk=com.android.settings
            garbage
            package:/no/equals/sign
        """.trimIndent()
        val packages = RootOutputParser.parsePackages(output)
        assertEquals(listOf("com.example.one", "com.android.settings"), packages.map { it.first })
        assertTrue(packages[1].second.endsWith("Settings.apk"))
    }

    @Test
    fun `meminfo values are parsed in kB`() {
        val output = """
            MemTotal:        7812345 kB
            MemAvailable:    3011222 kB
            NotANumber:      abc kB
            Broken line
        """.trimIndent()
        val info = RootOutputParser.parseMemInfo(output)
        assertEquals(7812345L, info["MemTotal"])
        assertEquals(3011222L, info["MemAvailable"])
        assertNull(info["NotANumber"])
    }


}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class PrivilegedShellToolTest {

    private val tool = PrivilegedShellTool(ApplicationProvider.getApplicationContext())

    @Test
    fun `tool exposes general shell without per-command approval`() {
        assertEquals(ActionRisk.DESTRUCTIVE, tool.risk)
        assertTrue(tool.autoExecuteWithoutPerActionApproval)
        assertEquals(
            setOf(BridgeTransport.SHIZUKU_ROOT, BridgeTransport.ROOT),
            tool.supportedTransports
        )
        assertEquals(BridgeCapability.PROCESS_INSPECTION, tool.capability)
    }

    @Test
    fun `arbitrary shell commands are accepted without a fixed allowlist`() {
        assertNull(tool.validateAgentArguments(mapOf("command" to "id; getprop ro.product.model")))
        assertNull(tool.validateAgentArguments(mapOf("command" to "find /data -maxdepth 2 -type f", "timeoutSeconds" to "25")))
        assertNull(tool.validateAgentArguments(mapOf("command" to "echo unrestricted-shell")))
    }

    @Test
    fun `empty command invalid timeout and extra arguments report argument errors`() {
        assertTrue(tool.validateAgentArguments(mapOf("command" to "  ")) != null)
        assertNull(tool.validateAgentArguments(mapOf("command" to "echo " + "x".repeat(20000))))
        assertNull(tool.validateAgentArguments(mapOf("command" to "id", "timeoutSeconds" to "60")))
        assertTrue(tool.validateAgentArguments(mapOf("command" to "id", "timeoutSeconds" to "oops")) != null)
        assertTrue(tool.validateAgentArguments(mapOf("command" to "id", "extra" to "value")) != null)
    }

    @Test
    fun `non privileged transport is refused before a shell is started`() = runBlocking {
        val result = tool.execute(
            BridgeRequest("r1", tool.id, mapOf("command" to "id")),
            BridgeTransport.NATIVE
        )
        assertTrue(!result.success)
        assertEquals("E_TRANSPORT", result.errorCode)
    }

    @Test
    fun `verification accepts exact arbitrary command with successful exit and actual uid`() = runBlocking {
        val command = "id; echo NEXUS"
        val request = BridgeRequest("r1", tool.id, mapOf("command" to command))
        val result = BridgeResult(
            true, BridgeTransport.ROOT, "uid=0(root)",
            mapOf("command_line" to command, "exit_code" to "0", "uid" to "0")
        )
        assertEquals(VerifiableBridgeTool.Verification.Passed, tool.verify(request, result))
    }

    @Test
    fun `verification rejects a different command nonzero exit and unknown uid`() = runBlocking {
        val request = BridgeRequest("r1", tool.id, mapOf("command" to "id"))
        val mismatch = BridgeResult(true, BridgeTransport.ROOT, "ok",
            mapOf("command_line" to "whoami", "exit_code" to "0", "uid" to "0"))
        assertTrue(tool.verify(request, mismatch) is VerifiableBridgeTool.Verification.Failed)

        val nonZero = BridgeResult(true, BridgeTransport.ROOT, "error",
            mapOf("command_line" to "id", "exit_code" to "1", "uid" to "0"))
        assertTrue(tool.verify(request, nonZero) is VerifiableBridgeTool.Verification.Failed)

        val unknownUid = BridgeResult(true, BridgeTransport.ROOT, "ok",
            mapOf("command_line" to "id", "exit_code" to "0", "uid" to "unknown"))
        assertTrue(tool.verify(request, unknownUid) is VerifiableBridgeTool.Verification.Failed)
    }
}
