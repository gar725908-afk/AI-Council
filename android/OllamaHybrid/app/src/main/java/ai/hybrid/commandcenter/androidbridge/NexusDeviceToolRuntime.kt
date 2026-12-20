package ai.hybrid.commandcenter.androidbridge

import android.content.Context
import android.os.Build
import ai.hybrid.commandcenter.nexus.MissionJournal
import ai.hybrid.commandcenter.nexus.McpClient
import ai.hybrid.commandcenter.nexus.McpServer
import ai.hybrid.commandcenter.nexus.McpServerStore
import ai.hybrid.commandcenter.nexus.McpTool
import ai.hybrid.commandcenter.nexus.ProviderMessage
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
 * Model-specific parsing stays at the caller boundary. Every proposal is
 * normalized here into a fresh host-derived execution context and submitted
 * through the same runtime and append-only audit sink.
 */
class NexusDeviceToolRuntime(
    context: Context,
    missionJournal: MissionJournal
) {
    private val appContext = context.applicationContext

    val inspector: DeviceInspector = DeviceInspector(appContext)
 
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
        register(MediaVolumeTool(appContext))
        register(ListLaunchableAppsTool(appContext))
        register(OpenLaunchableAppTool(appContext))
        register(SharedStorageTool(readText = false))
        register(SharedStorageTool(readText = true))
        NexusDocumentTool.tools(appContext).forEach { register(it) }
        register(AndroidShellQueryTool(appContext))
        register(ShellCommandTool(appContext))
        register(PrivilegedShellTool(appContext))
        register(ShizukuShellTool(appContext))
        register(TermuxTool(appContext))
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

    /** Host-owned, model-agnostic direct-execution facade shared by NEX, Voice and Council. */
    val agentRuntime: NexusAgentToolRuntime = NexusAgentToolRuntime(
        registry = registry,
        gateway = gateway
    )

    internal val plugins = ai.hybrid.commandcenter.nexus.PluginStore(appContext, registry)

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

    /** Live transport discovery selects the executor for a registered tool. */
    private fun currentExecutionAccessState(proposal: AgentToolProposal): NexusAgentAccessState {
        val tool = registry.get(proposal.toolId)
        val supported = tool?.transportsFor(proposal.arguments).orEmpty()
        // Shell execution itself obtains the real UID from su. A second probe would
        // unnecessarily launch su twice and could prompt the root manager twice.
        val root = if (BridgeTransport.ROOT in supported && tool !is ShellCommandTool) rootAccessForRouting() else null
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
            if (tool is ShellCommandTool && BridgeTransport.ROOT in supported) add(BridgeTransport.ROOT)
            if (BridgeTransport.TERMUX in supported && TermuxTransport.available(appContext)) add(BridgeTransport.TERMUX)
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

    /** Android identity for the active model. The registry supplies the tool catalog. */
    fun deviceAwarenessContext(): String {
        val device = listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() }
            .distinct().joinToString(" ").ifBlank { "Android device" }
        return "EXECUTION HOST: Android ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT}; device=$device."
    }

    suspend fun propose(
        proposal: AgentToolProposal,
        origin: AgentToolOrigin
    ): AgentToolSubmission {
        val access = withContext(Dispatchers.IO) { currentExecutionAccessState(proposal) }
        return agentRuntime.propose(proposal, access.capabilities, access.transports, origin)
    }

    internal suspend fun resolveChatTools(
        onDevice: Boolean,
        response: String,
        history: List<ProviderMessage>,
        origin: AgentToolOrigin,
        complete: suspend (List<ProviderMessage>) -> String
    ): AgentToolLoopResult {
        val loop = NexusAgentToolLoop(registryForChat(onDevice)) { proposal, callOrigin ->
            withContext(Dispatchers.IO) { propose(proposal, callOrigin) }
        }
        return loop.resolve(response, history, origin, complete)
    }

    internal fun registryForChat(onDevice: Boolean): BridgeToolRegistry {
        val tools = registry.all().filter { tool ->
            onDevice || (!tool.id.startsWith("documents.") && tool.id != AndroidShellQueryTool.ID && tool !is ShellCommandTool)
        }
        return BridgeToolRegistry().apply { tools.forEach { register(it) } }
    }

    private companion object {
        const val ROOT_PROBE_CACHE_MILLIS = 15_000L
    }
}
