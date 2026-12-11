package ai.hybrid.commandcenter.androidbridge

import ai.hybrid.commandcenter.NexusApplication
import ai.hybrid.commandcenter.nexus.AudioTranscription
import ai.hybrid.commandcenter.nexus.ProviderMessage
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Recorded Russian speech and real SAF operations. Only the model's JSON responses are scripted. */
@RunWith(AndroidJUnit4::class)
class NexusVoiceDocumentE2ETest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as NexusApplication

    @Test
    fun localChatShellQueryRunsTheAndroidCommand() = runBlocking {
        val runtime = app.deviceToolRuntime
        val request = JSONObject().put("toolId", "shell.query").put("arguments", JSONObject().put("command", "pwd"))
        val response = "${AgentToolCallProtocol.OPEN}$request${AgentToolCallProtocol.CLOSE}"
        val history = listOf(ProviderMessage("user", "Покажи рабочую папку консоли."))
        val resolved = runtime.resolveChatTools(true, response, history, AgentToolOrigin.NEX) { messages ->
            val payload = messages.last().content.substringAfter("<<<NEXUS_TOOL_RESULT_BEGIN>>>")
                .substringBefore("<<<NEXUS_TOOL_RESULT_END>>>").trim()
            val result = JSONObject(payload)
            assertEquals("success", result.getString("status"))
            val directory = File(result.getString("message").lineSequence().last())
            assertEquals(consoleDirectory(app).canonicalFile, directory.canonicalFile)
            "Рабочий каталог получен."
        }
        assertEquals(1, resolved.toolCalls)
        assertEquals("Рабочий каталог получен.", resolved.answer)
    }

    @Test
    fun russianVoiceRequestMovesRenamesAndDeletesFilesAndFolders() = runBlocking {
        assumeTrue("Uses a disposable Android emulator workspace", InstrumentationRegistry.getArguments().getString("voiceDocuments") == "true")
        val tree = NexusDocumentTree(app)
        check(tree.selectedTree == null) { "Run this test in a clean Nexus install." }
        val name = "NexusVoiceTest-${UUID.randomUUID()}"
        val workspace = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), name)
        val source = File(workspace, "Исходники").apply { check(mkdirs()) }
        val archive = File(workspace, "Архив").apply { check(mkdir()) }
        File(source, "письмо.txt").writeText("Тестовое письмо")
        File(source, "Чертежи").apply { check(mkdir()) }.resolve("лист.txt").writeText("Лист один")
        val existing = File(archive, "отчёт.txt").apply { writeText("Не заменять") }
        val audio = File(app.cacheDir, "$name.wav")

        // The target app starts the real system picker and receives a persistable grant.
        val starting = DocumentsContract.buildDocumentUri(AUTHORITY, "primary:Documents/$name")
        try {
            instrumentation.context.assets.open("document-voice-commands.wav").use { input ->
                audio.outputStream().use { input.copyTo(it) }
            }
            val activity = instrumentation.startActivitySync(
                Intent(app, ComponentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as ComponentActivity
            try {
                val selection = LinkedBlockingQueue<ActivityResult>()
                instrumentation.runOnMainSync {
                    val picker = activity.activityResultRegistry.register(
                        name, ActivityResultContracts.StartActivityForResult()
                    ) { result -> selection.offer(result) }
                    picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                        .putExtra(DocumentsContract.EXTRA_INITIAL_URI, starting))
                }
                // System picker in the English CI emulator.
                assertTrue("System picker must select the test workspace", awaitClick { node ->
                    node.viewIdResourceName?.endsWith(":id/action_menu_select") == true ||
                        node.viewIdResourceName?.endsWith(":id/pick_button") == true ||
                        node.text?.toString()?.equals("Use this folder", ignoreCase = true) == true
                })
                assertTrue("System picker must grant access", awaitClick { node ->
                    node.text?.toString()?.equals("Allow", ignoreCase = true) == true
                })
                val grant = selection.poll(20, TimeUnit.SECONDS)
                    ?: error("The folder picker returned no result")
                assertEquals(Activity.RESULT_OK, grant.resultCode)
                val data = checkNotNull(grant.data)
                val uri = checkNotNull(data.data)
                assertEquals("primary:Documents/$name", DocumentsContract.getTreeDocumentId(uri))
                tree.selectTree(uri, data.flags)
            } finally {
                instrumentation.runOnMainSync { activity.finish() }
            }

            val transcript = AudioTranscription.transcribe(app, Uri.fromFile(audio))
            assertTrue(transcript, "имя" in transcript.lowercase() || "имена" in transcript.lowercase())
            assertTrue(transcript, "перенеси" in transcript.lowercase())
            assertTrue(transcript, "удали" in transcript.lowercase())

            val runtime = app.deviceToolRuntime
            val history = listOf(ProviderMessage("user", transcript))
            suspend fun run(id: String, vararg arguments: Pair<String, String>): String {
                val result = runtime.resolveChatTools(true, proposal(id, *arguments), history, AgentToolOrigin.VOICE) {
                    val toolResult = it.last().content
                    assertTrue(toolResult, "<<<NEXUS_TOOL_RESULT_BEGIN>>>" in toolResult)
                    "Получен результат голосовой команды."
                }
                assertEquals(1, result.toolCalls)
                val audit = app.missionJournal.getRecentToolAudit(4).first { it.outcome != "STARTED" }
                assertEquals("documents.$id", audit.toolId)
                assertEquals("voice", audit.initiator)
                return audit.outcome
            }

            assertEquals("SUCCESS", run("rename", "path" to "Исходники/письмо.txt", "name" to "отчёт.txt"))
            assertEquals("SUCCESS", run("rename", "path" to "Исходники/Чертежи", "name" to "Материалы"))
            assertEquals("FAILED", run("move", "path" to "Исходники/отчёт.txt", "folder" to "Архив"))
            assertEquals("Не заменять", existing.readText())
            assertEquals("Тестовое письмо", File(source, "отчёт.txt").readText())

            assertEquals("SUCCESS", run("delete", "path" to "Архив/отчёт.txt"))
            assertEquals("SUCCESS", run("move", "path" to "Исходники/отчёт.txt", "folder" to "Архив"))
            assertEquals("SUCCESS", run("move", "path" to "Исходники/Материалы", "folder" to "Архив"))
            assertFalse(File(source, "отчёт.txt").exists())
            assertEquals("Тестовое письмо", existing.readText())
            assertEquals("Лист один", File(archive, "Материалы/лист.txt").readText())

            assertEquals("SUCCESS", run("delete", "path" to "Архив/отчёт.txt"))
            assertEquals("SUCCESS", run("delete", "path" to "Архив/Материалы"))
            assertFalse(existing.exists())
            assertFalse(File(archive, "Материалы").exists())
        } finally {
            tree.selectedTree?.takeIf { DocumentsContract.getTreeDocumentId(it) == "primary:Documents/$name" }
                ?.let { uri ->
                    app.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    app.getSharedPreferences("nexus_document_tree", 0).edit().remove("tree").commit()
                }
            audio.delete()
            // This path is randomly allocated for this test on the CI emulator.
            workspace.deleteRecursively()
        }
    }

    private fun proposal(id: String, vararg arguments: Pair<String, String>): String {
        val json = JSONObject().put("toolId", "documents.$id").put("arguments", JSONObject(arguments.toMap()))
        return "${AgentToolCallProtocol.OPEN}$json${AgentToolCallProtocol.CLOSE}"
    }

    private fun awaitClick(matches: (AccessibilityNodeInfo) -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root != null && findAndClick(root, matches)) return true
            SystemClock.sleep(300)
        }
        return false
    }

    private fun findAndClick(node: AccessibilityNodeInfo, matches: (AccessibilityNodeInfo) -> Boolean): Boolean {
        if (matches(node) && (node.performAction(AccessibilityNodeInfo.ACTION_CLICK) ||
                    node.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)) return true
        return (0 until node.childCount).any { node.getChild(it)?.let { child -> findAndClick(child, matches) } == true }
    }

    private companion object {
        const val AUTHORITY = "com.android.externalstorage.documents"
    }
}
