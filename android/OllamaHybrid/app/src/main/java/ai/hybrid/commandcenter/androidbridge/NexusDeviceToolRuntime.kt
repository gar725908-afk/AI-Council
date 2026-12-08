package ai.hybrid.commandcenter.androidbridge

import android.content.Context
import android.os.Build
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
 * Model-specific parsing stays at the caller boundary. Every proposal and
 * approval is normalized here into a fresh host-derived capability snapshot
 * and submitted through the same policy gateway and append-only audit sink.
 */
class NexusDeviceToolRuntime(
    context: Context,
    missionJournal: MissionJournal
) {
    private val appContext = context.applicationContext

    val inspector: DeviceInspector = DeviceInspector(appContext)
    val autonomyStore: NexusAutonomyStore = NexusAutonomyStore(appContext)

    val registry: BridgeToolRegistry = BridgeToolRegistry().apply {
        register(DeviceDiagnosticsTool(inspector))
        register(FlashlightTool(appContext))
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
    val agentRuntime: NexusAgentToolRuntime = NexusAgentToolRuntime(
        registry = registry, gateway = gateway,
        persistentAutonomyEnabled = { autonomyStore.isEnabled() }
    )

    // Root is never probed implicitly. Device Core writes this only after the owner
    // explicitly presses "Проверить Root"; the result is shared across all agent surfaces.
    @Volatile private var lastRootProbeResult: RootProbeResult? = null
    @Volatile private var lastRootProbeAtEpochMillis: Long = 0L
    val rootProbeResult: RootProbeResult? get() = lastRootProbeResult

    fun updateRootAccessProbe(result: RootProbeResult) {
        lastRootProbeResult = result
        lastRootProbeAtEpochMillis = System.currentTimeMillis()
    }

    /**
     * Re-read Android grants and live transports for every proposal or approval.
     * Call from Dispatchers.IO; this touches Android services and the Shizuku binder.
     */
    fun currentAccessState(): NexusAgentAccessState {
        var root = lastRootProbeResult
        // A previously confirmed direct-root grant can be revoked while NEXUS
        // remains open. Re-check a positive result before trusting it after the
        // short freshness window; never infer Root from the presence of 'su'.
        if (root?.available == true &&
            System.currentTimeMillis() - lastRootProbeAtEpochMillis > ROOT_PROBE_TTL_MILLIS
        ) {
            root = RootAccessProbe.check()
            updateRootAccessProbe(root)
        }
        val inputs = inspector.capabilityInputs(
            rootProbeAttempted = root != null,
            rootConfirmed = root?.available == true
        )
        val transports = buildSet {
            add(BridgeTransport.NATIVE)
            if (inputs.accessibilityServiceEnabled) add(BridgeTransport.ACCESSIBILITY)
            if (inputs.shizukuReady && inputs.shizukuUid == 0) add(BridgeTransport.SHIZUKU_ROOT)
            else if (inputs.shizukuReady && inputs.shizukuUid == 2000) add(BridgeTransport.SHIZUKU_ADB)
            if (root?.available == true) add(BridgeTransport.ROOT)
        }
        return NexusAgentAccessState(
            capabilities = CapabilityMatrix.snapshot(inputs, System.currentTimeMillis()),
            transports = transports
        )
    }

    /** Live non-secret Android identity, capabilities, transports and registry for the active model. */
    fun deviceAwarenessContext(): String {
        val access = currentAccessState()
        val device = listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() }
            .distinct().joinToString(" ").ifBlank { "Android device" }
        val tools = registry.all().sortedBy { it.id }.joinToString("\\n") { tool ->
            "- ${tool.id}: risk=${tool.risk.name}; capability=${tool.capability.name}; transports=${tool.supportedTransports.map { it.name }.sorted().joinToString(",")}"
        }
        return buildString {
            appendLine("EXECUTION HOST: Android ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT}; device=${device}.")
            appendLine("PRIVILEGES: ${access.capabilities.privileges.map { it.name }.sorted().joinToString(", ").ifBlank { "STANDARD" }}.")
            appendLine("CAPABILITIES: ${access.capabilities.capabilities.map { it.name }.sorted().joinToString(", ").ifBlank { "none" }}.")
            appendLine("TRANSPORTS: ${access.transports.map { it.name }.sorted().joinToString(", ").ifBlank { "none" }}.")
            appendLine("PERSISTENT OWNER TRUST: ${if (autonomyStore.isEnabled()) "ENABLED" else "DISABLED"}.")
            appendLine("REGISTERED TOOLS:")
            append(tools.ifBlank { "none" })
        }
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

    private companion object {
        const val ROOT_PROBE_TTL_MILLIS = 15_000L
    }
}


/** Persistent owner trust is stored only in this app's private preferences. */
class NexusAutonomyStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("nexus_autonomy", Context.MODE_PRIVATE)
    fun isEnabled(): Boolean = preferences.getBoolean("persistent_owner_trust_enabled", false)
    fun setEnabled(enabled: Boolean) {
        preferences.edit().putBoolean("persistent_owner_trust_enabled", enabled).apply()
    }
}
