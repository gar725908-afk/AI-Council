package ai.hybrid.commandcenter.androidbridge

import ai.hybrid.commandcenter.NexusApplication
import ai.hybrid.commandcenter.nexus.ProviderMessage
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NexusShellE2ETest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as NexusApplication

    @Test fun voicePathExecutesFileScriptAndReturnsNonzeroExitToModel() = runBlocking {
        val directory = File(app.cacheDir, "shell-test-${UUID.randomUUID()}").apply { check(mkdirs()) }
        try {
            val script = """
                printf 'Привет из shell' > first.txt
                mkdir 'Папка'
                mv first.txt 'Папка/second.txt'
                cat 'Папка/second.txt'
                rm 'Папка/second.txt'
                rmdir 'Папка'
                printf 'test-error' >&2
                exit 7
            """.trimIndent()
            val args = JSONObject().put("command", script).put("workingDirectory", directory.absolutePath)
            val response = call("shell.exec", args)
            val resolved = app.deviceToolRuntime.resolveChatTools(true, response,
                listOf(ProviderMessage("user", "Создай, переименуй, перенеси и удали тестовый файл через shell")),
                AgentToolOrigin.VOICE) { history ->
                val result = payload(history.last().content)
                assertEquals("failed", result.getString("status"))
                val data = result.getJSONObject("data")
                assertEquals("7", data.getString("exit_code"))
                assertEquals("Привет из shell", data.getString("stdout"))
                assertEquals("test-error", data.getString("stderr"))
                assertEquals(android.os.Process.myUid().toString(), data.getString("uid"))
                "Получен реальный результат shell"
            }
            assertEquals(1, resolved.toolCalls)
            assertTrue(directory.listFiles()!!.isEmpty())
        } finally { directory.deleteRecursively() }
    }

    @Test fun shizukuServicePipeCarriesOutputLargerThanBinderBuffer() {
        // Runs the production UserService implementation at the test app's real UID.
        // Privileged Binder delivery is covered separately when Shizuku is installed.
        val descriptor = NexusPrivilegedService().runCommandStream(
            "head -c 2097152 /dev/zero | tr '\\000' x; printf stderr >&2", 20, -1)
        val text = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        val result = NexusPrivilegedService.parseReply(text)
        assertTrue(result.detail, result.success)
        assertEquals(2097152, result.stdout.length)
        assertTrue(result.stdout.all { it == 'x' })
        assertEquals("stderr", result.stderr)
        assertEquals(android.os.Process.myUid(), result.uid)
    }

    @Test fun authorizedShizukuRunsFromLocalChat() = runBlocking {
        val status = ShizukuTransport.status(true)
        val required = InstrumentationRegistry.getArguments().getString("shizukuRequired") == "true"
        if (required) assertTrue(status.detail, status.usable) else assumeTrue("Shizuku must be running and authorized", status.usable)
        val response = call("shizuku.shell", JSONObject().put("command", "id -u; printf nexus-shizuku >&2"))
        val resolved = app.deviceToolRuntime.resolveChatTools(true, response,
            listOf(ProviderMessage("user", "Выполни команду через Shizuku")), AgentToolOrigin.NEX) { history ->
            val result = payload(history.last().content)
            assertEquals(result.toString(), "success", result.getString("status"))
            val data = result.getJSONObject("data")
            assertEquals(status.serverUid.toString(), data.getString("stdout").trim())
            assertEquals("nexus-shizuku", data.getString("stderr"))
            assertEquals("0", data.getString("exit_code"))
            "Shizuku выполнил команду"
        }
        assertEquals(1, resolved.toolCalls)
    }

    @Test fun serviceChecksRequiredUidBeforeAnySideEffect() {
        val marker = File(app.cacheDir, "wrong-uid-${UUID.randomUUID()}")
        val pipe = NexusPrivilegedService().runCommandStream("touch ${ShellCommandTool.quote(marker.path)}", 0, 0)
        val result = ParcelFileDescriptor.AutoCloseInputStream(pipe).bufferedReader().use { NexusPrivilegedService.parseReply(it.readText()) }
        assertFalse(result.success)
        assertFalse(marker.exists())
    }

    @Test fun cancellingServiceStopsDelayedChildSideEffect() {
        val marker = File(app.cacheDir, "cancelled-${UUID.randomUUID()}")
        val service = NexusPrivilegedService()
        val pipe = service.runCommandStream("(sleep 2; touch ${ShellCommandTool.quote(marker.path)}) & wait", 0, -1)
        Thread.sleep(250)
        service.cancelCommand()
        pipe.close()
        Thread.sleep(2_100)
        try { assertFalse("Cancelled shell child must not create a file later", marker.exists()) }
        finally { marker.delete() }
    }

    private fun call(id: String, args: JSONObject) = AgentToolCallProtocol.OPEN +
        JSONObject().put("toolId", id).put("arguments", args) + AgentToolCallProtocol.CLOSE

    private fun payload(text: String) = JSONObject(text.substringAfter("<<<NEXUS_TOOL_RESULT_BEGIN>>>")
        .substringBefore("<<<NEXUS_TOOL_RESULT_END>>>").trim())
}
