package ai.hybrid.commandcenter.androidbridge

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
    fun readOnlyProposalExecutesDirectly() = runBlocking {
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
    fun sensitiveProposalExecutesWithoutNexusApproval() = runBlocking {
        val tool = FakeTool("device.change", ActionRisk.SENSITIVE)
        val runtime = runtime(tool)
        val result = runtime.propose(
            AgentToolProposal(tool.id, mapOf("setting" to "brightness", "value" to "50")),
            snapshot(), setOf(BridgeTransport.NATIVE), AgentToolOrigin.COUNCIL
        )

        assertTrue(result is AgentToolSubmission.Executed)
        assertTrue((result as AgentToolSubmission.Executed).outcome is GatewayOutcome.Success)
        assertEquals(1, tool.executions)
        assertTrue(runtime.pendingApprovals().isEmpty())
        assertTrue(runtime.pendingApprovalState.value.isEmpty())
    }

    @Test
    fun destructiveProposalExecutesWithoutPersistentAutonomyGrant() = runBlocking {
        val tool = FakeTool("root.shell", ActionRisk.DESTRUCTIVE)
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
    fun emptyCapabilitySnapshotDoesNotPreDenyRegisteredTool() = runBlocking {
        val tool = FakeTool("device.change", ActionRisk.SENSITIVE)
        val noCapability = snapshot().copy(capabilities = emptySet(), privileges = emptySet())
        val result = runtime(tool).propose(
            AgentToolProposal(tool.id),
            noCapability, setOf(BridgeTransport.NATIVE), AgentToolOrigin.NEX
        )

        assertTrue(result is AgentToolSubmission.Executed)
        assertTrue((result as AgentToolSubmission.Executed).outcome is GatewayOutcome.Success)
        assertEquals(1, tool.executions)
    }

    @Test
    fun toolArgumentsAreCopiedBeforeExecution() = runBlocking {
        val tool = FakeTool("device.change", ActionRisk.REVERSIBLE)
        val mutable = mutableMapOf("value" to "original")
        val result = runtime(tool).propose(
            AgentToolProposal(tool.id, mutable),
            snapshot(), setOf(BridgeTransport.NATIVE), AgentToolOrigin.NEX
        )

        mutable["value"] = "tampered"
        assertTrue(result is AgentToolSubmission.Executed)
        assertEquals("original", tool.lastArguments["value"])
        assertEquals(1, tool.executions)
    }

    @Test
    fun rejectingWithoutPendingActionCannotUndoDirectExecution() = runBlocking {
        val tool = FakeTool("device.delete", ActionRisk.DESTRUCTIVE)
        val runtime = runtime(tool)
        val executed = runtime.propose(
            AgentToolProposal(tool.id, mapOf("target" to "temporary-item")),
            snapshot(), setOf(BridgeTransport.NATIVE), AgentToolOrigin.VOICE
        )
        val rejected = runtime.reject("no-pending-action")

        assertTrue(executed is AgentToolSubmission.Executed)
        assertTrue(rejected is AgentToolSubmission.Rejected)
        assertEquals(1, tool.executions)
        assertTrue(runtime.pendingApprovals().isEmpty())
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
