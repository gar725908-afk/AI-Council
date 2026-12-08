package ai.hybrid.commandcenter.androidbridge

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusAgentToolRuntimeTest {
    private class Sink : BridgeAuditSink {
        val entries = mutableListOf<BridgeAuditEntry>()
        override fun record(entry: BridgeAuditEntry) { entries += entry }
    }

    private class FakeTool(
        override val id: String,
        override val risk: ActionRisk,
        override val autoExecuteWithoutPerActionApproval: Boolean = false
    ) : AndroidBridgeTool {
        override val capability = BridgeCapability.DEVICE_DIAGNOSTICS
        override val supportedTransports = setOf(BridgeTransport.NATIVE)
        var executions = 0
        var lastArguments: Map<String, String> = emptyMap()

        override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult {
            executions += 1
            lastArguments = request.arguments
            return BridgeResult(true, transport, "executed")
        }
    }

    private fun snapshot() = CapabilitySnapshot(
        privileges = setOf(BridgePrivilege.STANDARD),
        capabilities = setOf(BridgeCapability.DEVICE_DIAGNOSTICS),
        checkedAtEpochMillis = System.currentTimeMillis()
    )

    private fun runtime(vararg tools: AndroidBridgeTool): NexusAgentToolRuntime {
        val registry = BridgeToolRegistry()
        tools.forEach(registry::register)
        return NexusAgentToolRuntime(registry, BridgeGateway(registry, Sink()))
    }

    @Test
    fun readOnlyProposalExecutesWithoutApproval() = runBlocking {
        val tool = FakeTool("device.read", ActionRisk.READ_ONLY)
        val result = runtime(tool).propose(
            AgentToolProposal(tool.id, mapOf("scope" to "battery")),
            snapshot(), setOf(BridgeTransport.NATIVE), AgentToolOrigin.NEX
        )
        assertTrue(result is AgentToolSubmission.Executed)
        assertTrue((result as AgentToolSubmission.Executed).outcome is GatewayOutcome.Success)
        assertEquals(1, tool.executions)
    }

    @Test
    fun sensitiveProposalWaitsForOwnerAndApprovalIsOneShot() = runBlocking {
        val tool = FakeTool("device.change", ActionRisk.SENSITIVE)
        val runtime = runtime(tool)
        val proposed = runtime.propose(
            AgentToolProposal(tool.id, mapOf("setting" to "brightness", "value" to "50")),
            snapshot(), setOf(BridgeTransport.NATIVE), AgentToolOrigin.COUNCIL
        )
        assertTrue(proposed is AgentToolSubmission.AwaitingApproval)
        assertEquals(0, tool.executions)
        assertEquals(1, runtime.pendingApprovalState.value.size)
        val approval = (proposed as AgentToolSubmission.AwaitingApproval).pending
        assertEquals("50", approval.arguments["value"])

        val executed = runtime.approve(
            approval.approvalId, snapshot(), setOf(BridgeTransport.NATIVE)
        )
        assertTrue(executed is AgentToolSubmission.Executed)
        assertTrue((executed as AgentToolSubmission.Executed).outcome is GatewayOutcome.Success)
        assertEquals(1, tool.executions)
        assertTrue(runtime.pendingApprovalState.value.isEmpty())

        val replay = runtime.approve(
            approval.approvalId, snapshot(), setOf(BridgeTransport.NATIVE)
        )
        assertTrue(replay is AgentToolSubmission.Rejected)
        assertEquals(1, tool.executions)
    }

    @Test
    fun toolConfiguredForAutonomousExecutionRunsWithoutGlobalAutonomyOrApprovalQueue() = runBlocking {
        val tool = FakeTool(
            "root.shell",
            ActionRisk.DESTRUCTIVE,
            autoExecuteWithoutPerActionApproval = true
        )
        val registry = BridgeToolRegistry().apply { register(tool) }
        val runtime = NexusAgentToolRuntime(
            registry = registry,
            gateway = BridgeGateway(registry, Sink()),
            persistentAutonomyEnabled = { false }
        )
        val result = runtime.propose(
            AgentToolProposal(tool.id, mapOf("command" to "id -a")),
            snapshot(), setOf(BridgeTransport.NATIVE), AgentToolOrigin.NEX
        )
        assertTrue(result is AgentToolSubmission.Executed)
        assertTrue((result as AgentToolSubmission.Executed).outcome is GatewayOutcome.Success)
        assertEquals(1, tool.executions)
        assertTrue(runtime.pendingApprovals().isEmpty())
    }

    @Test
    fun persistentAutonomyExecutesDestructiveToolsWithoutApprovalQueue() = runBlocking {
        val tool = FakeTool("device.delete", ActionRisk.DESTRUCTIVE)
        val registry = BridgeToolRegistry().apply { register(tool) }
        val runtime = NexusAgentToolRuntime(
            registry = registry,
            gateway = BridgeGateway(registry, Sink()),
            persistentAutonomyEnabled = { true }
        )
        val result = runtime.propose(
            AgentToolProposal(tool.id, mapOf("target" to "owner-requested-target")),
            snapshot(), setOf(BridgeTransport.NATIVE), AgentToolOrigin.NEX
        )
        assertTrue(result is AgentToolSubmission.Executed)
        assertTrue((result as AgentToolSubmission.Executed).outcome is GatewayOutcome.Success)
        assertEquals(1, tool.executions)
        assertTrue(runtime.pendingApprovals().isEmpty())
    }

    @Test
    fun rejectingProposalNeverExecutesIt() = runBlocking {
        val tool = FakeTool("device.delete", ActionRisk.DESTRUCTIVE)
        val runtime = runtime(tool)
        val proposed = runtime.propose(
            AgentToolProposal(tool.id, mapOf("target" to "temporary-item")),
            snapshot(), setOf(BridgeTransport.NATIVE), AgentToolOrigin.VOICE
        ) as AgentToolSubmission.AwaitingApproval

        val rejected = runtime.reject(proposed.pending.approvalId)
        assertTrue(rejected is AgentToolSubmission.Executed)
        assertTrue((rejected as AgentToolSubmission.Executed).outcome is GatewayOutcome.Denied)
        assertEquals(0, tool.executions)
        assertTrue(runtime.pendingApprovals().isEmpty())
    }

    @Test
    fun proposalCopiesArgumentsBeforeAwaitingApproval() = runBlocking {
        val tool = FakeTool("device.change", ActionRisk.REVERSIBLE)
        val runtime = runtime(tool)
        val mutable = mutableMapOf("value" to "original")
        val proposed = runtime.propose(
            AgentToolProposal(tool.id, mutable),
            snapshot(), setOf(BridgeTransport.NATIVE), AgentToolOrigin.NEX
        ) as AgentToolSubmission.AwaitingApproval
        mutable["value"] = "tampered"
        assertEquals("original", proposed.pending.arguments["value"])
    }

    @Test
    fun unavailableCapabilityRejectsBeforeQueueingApproval() = runBlocking {
        val tool = FakeTool("device.change", ActionRisk.SENSITIVE)
        val noCapability = snapshot().copy(capabilities = emptySet())
        val result = runtime(tool).propose(
            AgentToolProposal(tool.id),
            noCapability, setOf(BridgeTransport.NATIVE), AgentToolOrigin.NEX
        )
        assertTrue(result is AgentToolSubmission.Rejected)
        assertFalse(result is AgentToolSubmission.AwaitingApproval)
        assertEquals(0, tool.executions)
    }

    @Test
    fun unknownToolIsRejected() = runBlocking {
        val result = runtime().propose(
            AgentToolProposal("not.registered"),
            snapshot(), setOf(BridgeTransport.NATIVE), AgentToolOrigin.NEX
        )
        assertTrue(result is AgentToolSubmission.Rejected)
    }
}
