package ai.hybrid.commandcenter.androidbridge

import ai.hybrid.commandcenter.nexus.ProviderMessage
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class NexusAgentToolRuntimeE2ETest {

    private class RecordingTool(
        override val id: String,
        override val capability: BridgeCapability,
        override val risk: ActionRisk,
        override val supportedTransports: Set<BridgeTransport>
    ) : VerifiableBridgeTool {
        val executions = AtomicInteger(0)

        override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult {
            executions.incrementAndGet()
            return BridgeResult(
                success = true,
                transport = transport,
                message = "$id completed",
                data = mapOf("tool_id" to id, "measured" to "true")
            )
        }

        override suspend fun verify(
            request: BridgeRequest,
            result: BridgeResult
        ): VerifiableBridgeTool.Verification =
            if (result.data["tool_id"] == id) VerifiableBridgeTool.Verification.Passed
            else VerifiableBridgeTool.Verification.Failed("Tool result did not match its registered identity.")
    }

    private class AuditRecorder : BridgeAuditSink {
        val entries = mutableListOf<BridgeAuditEntry>()
        override fun record(entry: BridgeAuditEntry) {
            entries += entry
        }
    }

    private fun snapshot() = CapabilitySnapshot(
        privileges = setOf(BridgePrivilege.STANDARD),
        capabilities = setOf(
            BridgeCapability.DEVICE_DIAGNOSTICS,
            BridgeCapability.SYSTEM_SETTINGS,
            BridgeCapability.UI_GESTURES
        ),
        checkedAtEpochMillis = System.currentTimeMillis()
    )

    @Test
    fun dynamicallyRegisteredToolIsDiscoveredProposedExecutedAndVerified() = runBlocking {
        val plugin = RecordingTool(
            "extension.device.telemetry",
            BridgeCapability.DEVICE_DIAGNOSTICS,
            ActionRisk.READ_ONLY,
            setOf(BridgeTransport.NATIVE)
        )
        val registry = BridgeToolRegistry().apply { register(plugin) }
        val audit = AuditRecorder()
        val runtime = NexusAgentToolRuntime(registry, BridgeGateway(registry, audit))
        assertTrue(AgentToolCallProtocol.systemInstruction(registry).contains("extension.device.telemetry"))
        val loop = NexusAgentToolLoop(registry = registry) { proposal, origin ->
            runtime.propose(proposal, snapshot(), setOf(BridgeTransport.NATIVE), origin)
        }
        val result = loop.resolve(
            call("extension.device.telemetry"),
            listOf(ProviderMessage("user", "Проверь подключённый модуль телеметрии.")),
            AgentToolOrigin.NEX
        ) { messages ->
            assertTrue(messages.last().content.contains("extension.device.telemetry"))
            "Модуль телеметрии доступен; результат инструмента проверен."
        }
        assertTrue(result.handled)
        assertEquals(1, result.toolCalls)
        assertEquals(1, plugin.executions.get())
        assertEquals("Модуль телеметрии доступен; результат инструмента проверен.", result.answer)
        assertEquals(1, audit.entries.count { it.outcome == "SUCCESS" })
    }

    private fun call(toolId: String, arguments: String = "{}") =
        """<nexus_tool_call>{"toolId":"$toolId","arguments":$arguments}</nexus_tool_call>"""

    @Test
    fun multiStepReadOnlySequenceExecutesThroughGatewayAndAuditsEachAction() = runBlocking {
        val diagnostics = RecordingTool(
            "device.diagnostics",
            BridgeCapability.DEVICE_DIAGNOSTICS,
            ActionRisk.READ_ONLY,
            setOf(BridgeTransport.NATIVE)
        )
        val setting = RecordingTool(
            "system.read_setting",
            BridgeCapability.SYSTEM_SETTINGS,
            ActionRisk.READ_ONLY,
            setOf(BridgeTransport.NATIVE)
        )
        val registry = BridgeToolRegistry().apply {
            register(diagnostics)
            register(setting)
        }
        val audit = AuditRecorder()
        val runtime = NexusAgentToolRuntime(registry, BridgeGateway(registry, audit))
        val nextReplies = mutableListOf(
            call("system.read_setting", """{"setting":"screen_brightness"}"""),
            "Диагностика и проверка яркости завершены."
        )
        val loop = NexusAgentToolLoop(registry = registry) { proposal, origin ->
            runtime.propose(
                proposal,
                snapshot(),
                setOf(BridgeTransport.NATIVE, BridgeTransport.ACCESSIBILITY),
                origin
            )
        }

        val result = loop.resolve(
            call("device.diagnostics"),
            listOf(ProviderMessage("user", "Проверь устройство и яркость.")),
            AgentToolOrigin.NEX
        ) { messages ->
            assertTrue(messages.last().content.contains("<<<NEXUS_TOOL_RESULT_BEGIN>>>"))
            nextReplies.removeAt(0)
        }

        assertTrue(result.handled)
        assertEquals("Диагностика и проверка яркости завершены.", result.answer)
        assertEquals(2, result.toolCalls)
        assertEquals(1, diagnostics.executions.get())
        assertEquals(1, setting.executions.get())
        assertEquals(2, audit.entries.count { it.outcome == "SUCCESS" })
        assertTrue(audit.entries.all { it.transport == BridgeTransport.NATIVE.name })
    }

    @Test
    fun sensitiveActionStopsUntilOwnerApprovalAndRunsOnlyOnce() = runBlocking {
        val tap = RecordingTool(
            "ui.tap",
            BridgeCapability.UI_GESTURES,
            ActionRisk.SENSITIVE,
            setOf(BridgeTransport.ACCESSIBILITY)
        )
        val registry = BridgeToolRegistry().apply { register(tap) }
        val audit = AuditRecorder()
        val runtime = NexusAgentToolRuntime(registry, BridgeGateway(registry, audit))
        var modelFollowUps = 0
        val loop = NexusAgentToolLoop(registry = registry) { proposal, origin ->
            runtime.propose(
                proposal,
                snapshot(),
                setOf(BridgeTransport.NATIVE, BridgeTransport.ACCESSIBILITY),
                origin
            )
        }

        val result = loop.resolve(
            call("ui.tap", """{"target":"Открыть настройки"}"""),
            listOf(ProviderMessage("user", "Открой настройки.")),
            AgentToolOrigin.NEX
        ) {
            modelFollowUps++
            "Модель не должна продолжать до подтверждения."
        }

        assertNotNull(result.awaitingApproval)
        assertTrue(result.answer.contains("не запускалось"))
        assertEquals(1, result.toolCalls)
        assertEquals(0, modelFollowUps)
        assertEquals(0, tap.executions.get())
        assertEquals(1, runtime.pendingApprovals().size)

        val approved = runtime.approve(
            result.awaitingApproval!!.approvalId,
            snapshot(),
            setOf(BridgeTransport.ACCESSIBILITY)
        )
        assertTrue(approved is AgentToolSubmission.Executed)
        assertTrue((approved as AgentToolSubmission.Executed).outcome is GatewayOutcome.Success)
        assertEquals(1, tap.executions.get())
        assertEquals(1, audit.entries.count { it.outcome == "SUCCESS" })
        assertTrue(runtime.pendingApprovals().isEmpty())
    }
}
