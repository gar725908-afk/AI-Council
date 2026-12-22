package ai.hybrid.commandcenter.androidbridge

import ai.hybrid.commandcenter.NexusApplication
import ai.hybrid.commandcenter.nexus.ProviderMessage
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NexusShellToolsTest {
    @Test fun localModelCanCallAllShellBackends() {
        val runtime = ApplicationProvider.getApplicationContext<NexusApplication>().deviceToolRuntime
        val registry = runtime.registryForChat(true)
        for (id in listOf("root.shell", "shizuku.shell", "shell.exec", "termux.exec")) {
            assertNotNull("Local model must see $id", registry.get(id))
            val parsed = AgentToolCallProtocol.parse(call(id), registry)
            assertTrue("$id must be callable without manual console", parsed is AgentToolParseResult.Call)
            val tool = registry.get(id)!!
            val documentation = AgentToolCallProtocol.localSchema(registry, "EXECUTION HOST: Android")
            assertTrue(documentation.contains(tool.agentDescription))
            assertTrue(documentation.contains(tool.agentInputSchema))
            assertTrue(documentation.contains("EXECUTION HOST: Android"))
            assertTrue(documentation.contains("NEXUS_TOOL_RESULT"))
            val examples = Regex("<nexus_tool_call>.*?</nexus_tool_call>").findAll(documentation)
                .map { AgentToolCallProtocol.parse(it.value, registry) }
                .filterIsInstance<AgentToolParseResult.Call>().toList()
            assertTrue(examples.any { it.proposal.toolId == id && it.proposal.arguments["command"] == "id" })
        }
    }

    @Test fun commandFailureReturnsStreamsAndExitCodeToVoiceModelWithoutRetry() = runBlocking {
        var executions = 0
        val tool = object : AndroidBridgeTool {
            override val id = "root.shell"
            override val capability = BridgeCapability.PROCESS_INSPECTION
            override val risk = ActionRisk.DESTRUCTIVE
            override val supportedTransports = setOf(BridgeTransport.ROOT)
            override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult {
                executions++
                return BridgeResult(false, transport, "command failed", mapOf(
                    "stdout" to "partial output", "stderr" to "missing file", "exit_code" to "7", "uid" to "0"
                ), "E_SHELL_EXIT")
            }
        }
        val registry = BridgeToolRegistry().apply { register(tool) }
        val audit = mutableListOf<BridgeAuditEntry>()
        val runtime = NexusAgentToolRuntime(registry, BridgeGateway(registry, BridgeAuditSink { audit += it }))
        val loop = NexusAgentToolLoop(registry) { proposal, origin ->
            runtime.propose(proposal, CapabilitySnapshot(emptySet(), emptySet(), 0), setOf(BridgeTransport.ROOT), origin)
        }
        val result = loop.resolve(call(tool.id), listOf(ProviderMessage("user", "Выполни мою команду")), AgentToolOrigin.VOICE) { history ->
            val payload = history.last().content
            assertTrue(payload.contains("partial output"))
            assertTrue(payload.contains("missing file"))
            assertTrue(payload.contains("\"exit_code\":\"7\""))
            "Команда завершилась с кодом 7"
        }
        assertEquals(1, executions)
        assertEquals(1, result.toolCalls)
        assertTrue(audit.all { it.initiator == "voice" && !it.approvalPresent })
    }

    private fun call(id: String) =
        """<nexus_tool_call>{"toolId":"$id","arguments":{"command":"id; printf NEXUS"}}</nexus_tool_call>"""

    @Test fun explicitBackendOverridesPriorityAndRootToolNeverSelectsAdbUid() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val registry = BridgeToolRegistry()
        val shell = ShellCommandTool(context)
        val all = BridgeTransport.values().toSet()
        assertEquals(BridgeTransport.NATIVE, registry.selectTransport(shell, all))
        assertEquals(BridgeTransport.SHIZUKU_ROOT, registry.selectTransport(shell, all, mapOf("backend" to "shizuku")))
        assertEquals(BridgeTransport.ROOT, registry.selectTransport(shell, all, mapOf("backend" to "root")))
        assertEquals(BridgeTransport.TERMUX, registry.selectTransport(shell, all, mapOf("backend" to "termux")))
        assertNull(registry.selectTransport(PrivilegedShellTool(context), setOf(BridgeTransport.SHIZUKU_ADB)))
    }

    @Test fun timeoutAndCommandSyntaxAreValidatedWithoutCommandAllowlist() {
        val shell = ShellCommandTool(ApplicationProvider.getApplicationContext())
        assertNull(shell.validateAgentArguments(mapOf("command" to "printf x | cat; echo done", "timeoutSeconds" to "3600")))
        assertNull(shell.validateAgentArguments(mapOf("command" to "echo " + "x".repeat(20000))))
        for (timeout in listOf("-1", "abc", "1.5", Long.MAX_VALUE.toString())) {
            assertNotNull(shell.validateAgentArguments(mapOf("command" to "id", "timeoutSeconds" to timeout)))
        }
    }

    @Test fun shizukuStructuredReplyRetainsBothStreamsOnNonzeroExit() {
        val outcome = NexusPrivilegedService.parseReply("""{"version":2,"uid":2000,"exitCode":7,"stdout":"partial","stderr":"missing","success":false,"detail":"exit=7"}""")
        assertFalse(outcome.success)
        assertEquals("partial", outcome.stdout)
        assertEquals("missing", outcome.stderr)
        assertEquals(7, outcome.exitCode)
        assertEquals(2000, outcome.uid)
    }

    @Test fun termuxCallbacksReturnToTheirOwnConcurrentCall() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = "com.termux"; versionCode = 118
            applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "com.termux" }
        })
        val first = async(start = CoroutineStart.UNDISPATCHED) { TermuxTransport.run(context, "printf first", null, 0) }
        val firstIntent = shadowOf(context as android.app.Application).nextStartedService
        val second = async(start = CoroutineStart.UNDISPATCHED) { TermuxTransport.run(context, "printf second", "/tmp", 0) }
        val secondIntent = shadowOf(context).nextStartedService
        assertEquals("com.termux.app.RunCommandService", firstIntent.component?.className)
        val firstArguments = firstIntent.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS")!!
        assertEquals("-c", firstArguments[0])
        assertTrue(firstArguments[1].endsWith("\nprintf first"))
        assertTrue(firstIntent.getBooleanExtra("com.termux.RUN_COMMAND_BACKGROUND", false))
        fun reply(intent: Intent, output: String) {
            val marker = Regex("__NEXUS_UID_[a-f0-9-]+__:").find(intent.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS")!![1])!!.value
            val result = Bundle().apply { putString("stdout", marker + "10420\n" + output); putString("stderr", ""); putInt("exitCode", 0); putInt("err", -1) }
            val callback = intent.getParcelableExtra<PendingIntent>("com.termux.RUN_COMMAND_PENDING_INTENT")!!
            callback.send(context, 0, Intent().putExtra("result", result))
            shadowOf(Looper.getMainLooper()).idle()
            // Robolectric does not dispatch explicit manifest receivers without an
            // intent-filter. Use its delivered PendingIntent to call the real receiver.
            TermuxResultReceiver().onReceive(context, shadowOf(context).broadcastIntents.last())
        }
        reply(secondIntent, "second")
        reply(firstIntent, "first")
        withTimeout(2_000) {
            assertEquals("first", first.await().stdout)
            assertEquals(10420, first.await().uid)
            assertEquals("second", second.await().stdout)
        }
    }
}
