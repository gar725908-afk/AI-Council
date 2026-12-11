package ai.hybrid.commandcenter.androidbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuTransportTest {

    @Test
    fun `missing app grants nothing`() {
        val status = ShizukuTransport.classify(
            appInstalled = false, binderAlive = false, preV11 = false, permissionGranted = false
        )
        assertEquals(ShizukuTransport.State.NOT_INSTALLED, status.state)
        assertTrue(!status.usable)
    }

    @Test
    fun `installed app without a running service is not a privilege`() {
        val status = ShizukuTransport.classify(true, binderAlive = false, preV11 = false, permissionGranted = false)
        assertEquals(ShizukuTransport.State.SERVICE_NOT_RUNNING, status.state)
        assertTrue(!status.usable)
        assertTrue(status.detail.contains("служба не запущена"))
    }

    @Test
    fun `running service without permission is not a privilege`() {
        val status = ShizukuTransport.classify(true, binderAlive = true, preV11 = false, permissionGranted = false)
        assertEquals(ShizukuTransport.State.PERMISSION_REQUIRED, status.state)
        assertTrue(!status.usable)
    }

    @Test
    fun `outdated shizuku is refused even when permission looks granted`() {
        val status = ShizukuTransport.classify(true, binderAlive = true, preV11 = true, permissionGranted = true)
        assertEquals(ShizukuTransport.State.VERSION_TOO_OLD, status.state)
        assertTrue(!status.usable)
    }

    @Test
    fun `only a live binder plus granted permission is usable`() {
        val status = ShizukuTransport.classify(true, binderAlive = true, preV11 = false, permissionGranted = true, serverUid = 2000)
        assertEquals(ShizukuTransport.State.READY, status.state)
        assertTrue(status.usable)
    }

    @Test
    fun `UID 2000 is ADB shell and UID zero is root`() {
        val adb = ShizukuTransport.classify(true, true, false, true, 2000)
        val root = ShizukuTransport.classify(true, true, false, true, 0)
        assertEquals(ShizukuTransport.AccessLevel.ADB_SHELL, adb.accessLevel)
        assertEquals(BridgeTransport.SHIZUKU_ADB, adb.transport)
        assertEquals(ShizukuTransport.AccessLevel.ROOT, root.accessLevel)
        assertEquals(BridgeTransport.SHIZUKU_ROOT, root.transport)
        assertTrue(adb.detail.contains("не Root"))
        assertTrue(root.detail.contains("UID 0"))
    }

    @Test
    fun `non root UID remains executable without being labelled root`() {
        val unknown = ShizukuTransport.classify(true, true, false, true, 3000)
        assertEquals(ShizukuTransport.State.READY, unknown.state)
        assertTrue(unknown.usable)
        assertEquals(3000, unknown.serverUid)
        assertEquals(ShizukuTransport.AccessLevel.ADB_SHELL, unknown.accessLevel)
    }

    @Test
    fun `every state carries a human readable reason`() {
        val combinations = listOf(
            ShizukuTransport.classify(false, false, false, false),
            ShizukuTransport.classify(true, false, false, false),
            ShizukuTransport.classify(true, true, true, false),
            ShizukuTransport.classify(true, true, false, false),
            ShizukuTransport.classify(true, true, false, true)
        )
        assertTrue(combinations.all { it.detail.length > 20 })
    }

    @Test
    fun `privileged service reply is parsed into a typed outcome`() {
        val ok = NexusPrivilegedService.parseReply("2000|0|PID USER RSS NAME\n1 root 100 init")
        assertTrue(ok.success)
        assertEquals(0, ok.exitCode)
        assertTrue(ok.output.contains("init"))
        assertTrue(ok.detail.contains("Shizuku"))
        val root = NexusPrivilegedService.parseReply("0|0|PID USER RSS NAME\\n1 root 100 init")
        assertTrue(root.success)
        assertEquals(0, root.uid)
        assertTrue(root.detail.contains("Root (uid=0)"))
    }

    @Test
    fun `non zero exit fails while a silent zero exit is still success`() {
        val failed = NexusPrivilegedService.parseReply("2000|1|permission denied")
        assertTrue(!failed.success)
        assertEquals(1, failed.exitCode)

        // Commands such as mkdir, touch and setprop can succeed without stdout.
        // The structured shell exit code, not output length, determines success.
        val silent = NexusPrivilegedService.parseReply("2000|0|")
        assertTrue(silent.success)
        assertEquals(0, silent.exitCode)
        assertEquals(2000, silent.uid)
        assertEquals("", silent.output)
    }

    @Test
    fun `service errors and garbage replies fail honestly`() {
        val refused = NexusPrivilegedService.parseReply("ERR|Неизвестная команда.")
        assertTrue(!refused.success)
        assertTrue(refused.detail.contains("Неизвестная команда"))

        assertTrue(!NexusPrivilegedService.parseReply(null).success)
        assertTrue(!NexusPrivilegedService.parseReply("").success)
        assertTrue(!NexusPrivilegedService.parseReply("no separator").success)
        assertTrue(!NexusPrivilegedService.parseReply("abc|0|output").success)
        assertEquals(3000, NexusPrivilegedService.parseReply("3000|0|output").uid)
    }

    @Test
    fun `shizuku accepts arbitrary shell syntax without a fixed command allowlist`() {
        val commands = listOf(
            "id; getprop ro.product.model",
            "find /data -maxdepth 2 -type f | head -n 10",
            "echo first && echo second",
            "pm list packages"
        )
        commands.forEach { command ->
            assertEquals(null, NexusPrivilegedService.commandValidationError(command))
        }
    }

    @Test
    fun `shizuku validates empty and NUL text without a command length cap`() {
        assertTrue(NexusPrivilegedService.commandValidationError("  ") != null)
        assertEquals(null, NexusPrivilegedService.commandValidationError("echo " + "x".repeat(20000)))
        assertTrue(NexusPrivilegedService.commandValidationError("id" + 0.toChar() + "echo blocked") != null)
    }
}
