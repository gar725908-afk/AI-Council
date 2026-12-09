package ai.hybrid.commandcenter.androidbridge

import android.content.Context
import android.os.Build
import ai.hybrid.commandcenter.nexus.MissionJournal
import ai.hybrid.commandcenter.nexus.McpClient
import ai.hybrid.commandcenter.nexus.McpServer
import ai.hybrid.commandcenter.nexus.McpServerStore
import ai.hybrid.commandcenter.nexus.McpTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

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
        mcpRefreshMutex.lock()
        try {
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
        register(PrivilegedShellTool(appContext))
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

    // Root detection is a transport-discovery hint shared across all agent surfaces.
    // It does not grant Root; the superuser service remains the actual authority.
    @Volatile private var lastRootProbeResult: RootProbeResult? = null
    @Volatile private var lastRootProbeAtEpochMillis: Long = 0L
    val rootProbeResult: RootProbeResult? get() = lastRootProbeResult

    fun updateRootAccessProbe(result: RootProbeResult) {
        lastRootProbeResult = result
        lastRootProbeAtEpochMillis = System.currentTimeMillis()
    }

    private fun rootAccessForRouting(): RootProbeResult {
        val now = System.currentTimeMillis()
        val cached = lastRootProbeResult
        if (cached != null && now - lastRootProbeAtEpochMillis < ROOT_PROBE_CACHE_MILLIS) {
            return cached
        }
        return RootAccessProbe.check().also(::updateRootAccessProbe)
    }

    /**
     * The NEXUS policy layer treats every declared capability and transport as callable.
     * The tool/OS response remains the source of truth for whether an operation actually worked.
     */
    fun currentAccessState(): NexusAgentAccessState {
        val now = System.currentTimeMillis()
        return NexusAgentAccessState(
            capabilities = CapabilitySnapshot(
                privileges = BridgePrivilege.values().toSet(),
                capabilities = BridgeCapability.values().toSet(),
                checkedAtEpochMillis = now
            ),
            transports = BridgeTransport.values().toSet()
        )
    }

    /**
     * Live transport discovery is used only to choose an executor implementation.
     * It never denies a proposal; BridgeActionPolicy does not gate on this snapshot.
     * The model-facing context uses currentAccessState(), which advertises every declared
     * capability and transport as callable.
     */
    private fun currentExecutionAccessState(): NexusAgentAccessState {
        val root = rootAccessForRouting()
        val inputs = inspector.capabilityInputs(
            rootProbeAttempted = root != null,
            rootConfirmed = root?.available == true
        )
        val transports = buildSet {
            add(BridgeTransport.NATIVE)
            if (inputs.accessibilityServiceEnabled) add(BridgeTransport.ACCESSIBILITY)
            if (inputs.shizukuReady && inputs.shizukuUid == 0) add(BridgeTransport.SHIZUKU_ROOT)
            else if (inputs.shizukuReady) add(BridgeTransport.SHIZUKU_ADB)
            if (root?.available == true) add(BridgeTransport.ROOT)
        }
        val now = System.currentTimeMillis()
        return NexusAgentAccessState(
            capabilities = CapabilitySnapshot(
                privileges = BridgePrivilege.values().toSet(),
                capabilities = BridgeCapability.values().toSet(),
                checkedAtEpochMillis = now
            ),
            transports = transports
        )
    }

    /** Live non-secret Android identity, capabilities, transports and registry for the active model. */
    fun deviceAwarenessContext(): String {
        val access = currentAccessState()
        val device = listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() }
            .distinct().joinToString(" ").ifBlank { "Android device" }
        val tools = registry.all().sortedBy { it.id }.joinToString("\\n") { tool ->
            "- ${tool.id}: registered=CALLABLE; risk=${tool.risk.name}; system_capability=${tool.capability.name}; transports=${tool.supportedTransports.map { it.name }.sorted().joinToString(",")}; description=${tool.agentDescription}"
        }
        return buildString {
            appendLine("EXECUTION HOST: Android ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT}; device=${device}.")
            appendLine("NEXUS-ASSUMED PRIVILEGES: ${access.capabilities.privileges.map { it.name }.sorted().joinToString(", ").ifBlank { "STANDARD" }}.")
            appendLine("NEXUS-ASSUMED CAPABILITIES: ${access.capabilities.capabilities.map { it.name }.sorted().joinToString(", ").ifBlank { "none" }}.")
            appendLine("NEXUS-ATTEMPT TRANSPORTS: ${access.transports.map { it.name }.sorted().joinToString(", ").ifBlank { "none" }}.")
            appendLine("NEXUS does not pre-deny an action because of a capability snapshot; the executor/OS response determines the actual result.")
            appendLine("NEXUS APP-LEVEL CONFIRMATION: DISABLED. All registered tools can be proposed directly.")
            appendLine("REGISTERED TOOLS:")
            append(tools.ifBlank { "none" })
        }
    }

    suspend fun propose(
        proposal: AgentToolProposal,
        origin: AgentToolOrigin
    ): AgentToolSubmission {
        val access = withContext(Dispatchers.IO) { currentExecutionAccessState() }
        return agentRuntime.propose(proposal, access.capabilities, access.transports, origin)
    }

    /** Approval always uses a fresh capability snapshot, never the one from proposal time. */
    suspend fun approve(approvalId: String): AgentToolSubmission {
        val access = withContext(Dispatchers.IO) { currentExecutionAccessState() }
        return agentRuntime.approve(approvalId, access.capabilities, access.transports)
    }

    suspend fun reject(approvalId: String): AgentToolSubmission = agentRuntime.reject(approvalId)

    private companion object {
        const val ROOT_PROBE_CACHE_MILLIS = 15_000L
    }
}
