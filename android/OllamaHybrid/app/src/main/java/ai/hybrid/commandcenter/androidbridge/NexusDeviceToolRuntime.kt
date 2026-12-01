package ai.hybrid.commandcenter.androidbridge

import android.content.Context
import ai.hybrid.commandcenter.nexus.MissionJournal

/** A fresh, host-derived capability and transport snapshot for one tool operation. */
data class NexusAgentAccessState(
    val capabilities: CapabilitySnapshot,
    val transports: Set<BridgeTransport>
)

/**
 * Application-scoped device tool runtime.
 *
 * The registry and gateway are shared by every NEXUS surface. Device Core is
 * only a configuration/inspection UI; it must not create a private registry
 * that the chat, voice or Council cannot see.
 *
 * This is the first integration seam for the unified agent runtime. Model
 * tool-call planning is deliberately kept outside this class: every eventual
 * caller must still submit typed BridgeRequest values through this gateway.
 */
class NexusDeviceToolRuntime(
    context: Context,
    missionJournal: MissionJournal
) {
    private val appContext = context.applicationContext

    val inspector: DeviceInspector = DeviceInspector(appContext)

    val registry: BridgeToolRegistry = BridgeToolRegistry().apply {
        register(DeviceDiagnosticsTool(inspector))
        register(PrivilegedDiagnosticsTool(appContext))
        register(ReadScreenTool())
        register(TapElementTool())
        register(ScreenCaptureTool(appContext))
        register(ReadSystemSettingTool(appContext))
        register(OpenSettingsScreenTool(appContext))
        register(GitHubReadFileTool(appContext))
        register(GitHubProposeFixTool(appContext))
    }

    val gateway: BridgeGateway = BridgeGateway(
        registry = registry,
        auditSink = BridgeAuditSink { entry -> missionJournal.recordToolAudit(entry) }
    )

    /** Host-owned, model-agnostic proposal/approval facade shared by NEX, Voice and Council. */
    val agentRuntime: NexusAgentToolRuntime = NexusAgentToolRuntime(registry, gateway)

    /**
     * Re-read Android grants and live transports for every proposal or approval.
     * Call from Dispatchers.IO; this touches Android services and the Shizuku binder.
     */
    fun currentAccessState(): NexusAgentAccessState {
        val inputs = inspector.capabilityInputs(
            rootProbeAttempted = false,
            rootConfirmed = false
        )
        val transports = buildSet {
            add(BridgeTransport.NATIVE)
            if (inputs.accessibilityServiceEnabled) add(BridgeTransport.ACCESSIBILITY)
            if (inputs.shizukuReady) add(BridgeTransport.SHIZUKU_ADB)
        }
        return NexusAgentAccessState(
            capabilities = CapabilityMatrix.snapshot(inputs, System.currentTimeMillis()),
            transports = transports
        )
    }

    suspend fun propose(
        proposal: AgentToolProposal,
        origin: AgentToolOrigin
    ): AgentToolSubmission {
        val access = currentAccessState()
        return agentRuntime.propose(proposal, access.capabilities, access.transports, origin)
    }

    /** Approval always uses a fresh capability snapshot, never the one from proposal time. */
    suspend fun approve(approvalId: String): AgentToolSubmission {
        val access = currentAccessState()
        return agentRuntime.approve(approvalId, access.capabilities, access.transports)
    }

    suspend fun reject(approvalId: String): AgentToolSubmission = agentRuntime.reject(approvalId)
}
