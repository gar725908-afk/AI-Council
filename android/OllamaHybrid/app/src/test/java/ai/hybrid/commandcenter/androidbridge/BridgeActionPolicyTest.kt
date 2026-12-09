package ai.hybrid.commandcenter.androidbridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeActionPolicyTest {
    private class TestTool(
        override val risk: ActionRisk
    ) : AndroidBridgeTool {
        override val id = "device.settings.write"
        override val capability = BridgeCapability.SYSTEM_SETTINGS
        override val supportedTransports = setOf(BridgeTransport.NATIVE)

        override suspend fun execute(
            request: BridgeRequest,
            transport: BridgeTransport
        ) = BridgeResult(true, transport, "ok")
    }

    @Test
    fun riskDoesNotInsertAnAdditionalNexusApprovalGate() {
        assertFalse(BridgeActionPolicy.requiresApproval(ActionRisk.READ_ONLY))
        assertFalse(BridgeActionPolicy.requiresApproval(ActionRisk.REVERSIBLE))
        assertFalse(BridgeActionPolicy.requiresApproval(ActionRisk.SENSITIVE))
        assertFalse(BridgeActionPolicy.requiresApproval(ActionRisk.DESTRUCTIVE))

        val request = BridgeRequest("request-1", "device.settings.write")
        for (risk in ActionRisk.values()) {
            assertTrue(
                BridgeActionPolicy.isAllowed(
                    TestTool(risk),
                    request,
                    CapabilitySnapshot(emptySet(), emptySet(), 0L)
                )
            )
        }
    }

    @Test
    fun onlyRegisteredToolAndRequestIdentityAreValidatedByNexusPolicy() {
        val tool = TestTool(ActionRisk.DESTRUCTIVE)
        val emptyId = BridgeRequest("", tool.id)
        val mismatchedId = BridgeRequest("request-3", "other.tool")
        assertFalse(BridgeActionPolicy.isAllowed(tool, emptyId, CapabilitySnapshot(emptySet(), emptySet(), 0L)))
        assertFalse(BridgeActionPolicy.isAllowed(tool, mismatchedId, CapabilitySnapshot(emptySet(), emptySet(), 0L)))
    }
}
