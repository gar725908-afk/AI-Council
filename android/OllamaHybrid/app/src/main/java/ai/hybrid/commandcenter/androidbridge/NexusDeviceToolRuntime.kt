package ai.hybrid.commandcenter.androidbridge

import android.content.Context
import android.os.Build
import ai.hybrid.commandcenter.nexus.MissionJournal
import ai.hybrid.commandcenter.nexus.McpClient
import ai.hybrid.commandcenter.nexus.McpServer
import ai.hybrid.commandcenter.nexus.McpServerStore
import ai.hybrid.commandcenter.nexus.McpTool
import kotlinx.coroutines.sync.Mutex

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
 
    private val mcpServerStore = McpServerStore(appContext)
    private val mcpClient = McpClient()
    private val mcpRefreshMutex = Mutex()
    @Volatile private var lastMcpRefreshAtEpochMillis: Long = 0L

    /** Register MCP discoveries in the same catalogue used by NEX, Voice and Council. */
    fun replaceMcpTools(server: McpServer, tools: List<McpBridgeTool>) {
        registry.replacePrefix(McpBridgeTool.serverPrefix(server.name), tools)
    }

    private fun replaceDiscoveredMcpTools(server: McpServer, tools: List<McpTool>) {
        registry.replacePrefix(
            McpBridgeTool.serverPrefix(server.name),
            tools.map { McpBridgeTool(server, it, mcpClient) }
        )
    }

    fun removeMcpTools(serverName: String) {
        registry.replacePrefix(McpBridgeTool.serverPrefix(serverName), emptyList())
    }

    /** Refresh persisted MCP servers before prompt construction; failures retain the last known tools. */
    suspend fun refreshMcpToolsIfNeeded(force: Boolean = false) {
        if (!force && System.currentTimeMillis() - lastMcpRefreshAtEpochMillis < MCP_REFRESH_TTL_MILLIS) return
        mcpRefreshMutex.lock()
        try {
            if (!force && System.currentTimeMillis() - lastMcpRefreshAtEpochMillis < MCP_REFRESH_TTL_MILLIS) return
            val servers = mcpServerStore.list()
            val prefixes = servers.map { McpBridgeTool.serverPrefix(it.name) }.toSet()
            val removed = registry.all().filter { tool ->
                tool.id.startsWith("mcp.") && prefixes.none { prefix -> tool.id.startsWith(prefix) }
            }.map { it.id }.toSet()
            registry.removeTools(removed)
            servers.forEach { server ->
                val discovered = mcpClient.listTools(server).getOrNull() ?: return@forEach
                replaceDiscoveredMcpTools(server, discovered)
            }
            lastMcpRefreshAtEpochMillis = System.currentTimeMillis()
        } finally {
            mcpRefreshMutex.unlock()
        }
    }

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
            val ready = tool.capability in access.capabilities.capabilities &&
                registry.selectTransport(tool, access.transports) != null
            "- ${tool.id}: state=${if (ready) "READY" else "UNAVAILABLE"}; risk=${tool.risk.name}; capability=${tool.capability.name}; transports=${tool.supportedTransports.map { it.name }.sorted().joinToString(",")}; description=${tool.agentDescription.take(240)}"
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
        const val MCP_REFRESH_TTL_MILLIS = 60_000L
    }
}
