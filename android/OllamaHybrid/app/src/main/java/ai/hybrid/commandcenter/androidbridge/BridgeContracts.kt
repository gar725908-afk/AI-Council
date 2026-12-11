package ai.hybrid.commandcenter.androidbridge

import org.json.JSONObject

enum class BridgePrivilege { STANDARD, SHIZUKU_ADB, SHIZUKU_ROOT, DIRECT_ROOT }

enum class BridgeTransport(val priority: Int) {
    NATIVE(100), APP_ADAPTER(95), SHIZUKU_ROOT(90), SHIZUKU_ADB(85),
    TERMUX(80), ROOT(75), ACCESSIBILITY(50), VISION_GESTURE(20)
}

enum class BridgeCapability {
    APP_LAUNCH, PACKAGE_METADATA, USER_SELECTED_FILES, NOTIFICATIONS,
    DEVICE_DIAGNOSTICS, SYSTEM_SETTINGS, HARDWARE_CONTROL, PRIVILEGED_PACKAGE_OPERATIONS,
    PRIVILEGED_FILESYSTEM, PROCESS_INSPECTION, ACCESSIBLE_UI_TREE,
    UI_GESTURES, SCREEN_CAPTURE,
    /** Remote tools exposed by user-configured MCP connectors. */
    REMOTE_CONNECTOR
}

enum class ActionRisk { READ_ONLY, REVERSIBLE, SENSITIVE, DESTRUCTIVE }

class ApprovalGrant internal constructor(
    val requestId: String,
    val toolId: String,
    val approvedAtEpochMillis: Long
)

/** Host-minted proof that the owner enabled persistent NEXUS autonomy. */
class PersistentAutonomyGrant internal constructor(
    val requestId: String,
    val toolId: String,
    val issuedAtEpochMillis: Long
)

data class BridgeRequest(
    val requestId: String,
    val toolId: String,
    val arguments: Map<String, String> = emptyMap(),
    val approval: ApprovalGrant? = null,
    val autonomyGrant: PersistentAutonomyGrant? = null
)

data class BridgeResult(
    val success: Boolean,
    val transport: BridgeTransport,
    val message: String,
    val data: Map<String, String> = emptyMap(),
    val errorCode: String? = null
)

data class CapabilitySnapshot(
    val privileges: Set<BridgePrivilege>,
    val capabilities: Set<BridgeCapability>,
    val checkedAtEpochMillis: Long,
    val notes: List<String> = emptyList()
)

interface AndroidBridgeTool {
    val id: String
    val capability: BridgeCapability
    val risk: ActionRisk
    val supportedTransports: Set<BridgeTransport>
    /** A call may explicitly select a backend; this describes routing, not authorization. */
    fun transportsFor(arguments: Map<String, String>): Set<BridgeTransport> = supportedTransports
    /** Agent proposals execute directly; actual permissions are enforced by the transport and OS. */
    val autoExecuteWithoutPerActionApproval: Boolean get() = true
    /** Untrusted descriptive metadata shown to the model; it never grants execution rights. */
    val agentDescription: String get() = id
    val agentInputSchema: String get() = """{"type":"object","additionalProperties":true}"""

    /** Convert a model JSON object into host-owned arguments. Complex values remain JSON strings. */
    fun parseAgentArguments(arguments: JSONObject): Map<String, String> = buildMap {
        val iterator = arguments.keys()
        while (iterator.hasNext()) {
            val key = iterator.next()
            require(key.isNotBlank() &&
                key.none { it.code < 0x20 || it.code == 0x7f }) { "Недопустимое имя аргумента." }
            val value = arguments.get(key)
            require(value !== JSONObject.NULL) { "Аргумент $key не может быть null." }
            put(key, value.toString())
        }
    }

    /** Tool-specific validation runs before the shared policy gateway. */
    fun validateAgentArguments(arguments: Map<String, String>): String? {
        if (arguments.any { (key, _) -> key.isBlank() || key.any { it.code < 0x20 || it.code == 0x7f } })
            return "Недопустимое имя аргумента."
        return null
    }

    suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult
}

object BridgeActionPolicy {
    /** NEXUS does not insert a second approval or risk policy between the agent and a registered tool. */
    @Suppress("UNUSED_PARAMETER")
    fun requiresApproval(risk: ActionRisk): Boolean = false

    /** Validate request identity only. Capability and transport checks are delegated to the executor/OS. */
    @Suppress("UNUSED_PARAMETER")
    fun isAllowed(tool: AndroidBridgeTool, request: BridgeRequest, snapshot: CapabilitySnapshot): Boolean =
        tool.id.isNotBlank() && request.requestId.isNotBlank() && request.toolId == tool.id
}

class BridgeToolRegistry {
    private val tools = linkedMapOf<String, AndroidBridgeTool>()

    @Synchronized
    fun register(tool: AndroidBridgeTool) {
        require(tool.id.isNotBlank() && tool.id.none { it.code < 0x20 || it.code == 0x7f }) { "Tool ID must not be blank or contain control characters." }
        require(tool.supportedTransports.isNotEmpty()) {
            "A bridge tool must declare at least one supported transport."
        }
        require(tools.putIfAbsent(tool.id, tool) == null) { "Duplicate bridge tool: ${tool.id}" }
    }

    @Synchronized
    fun get(toolId: String): AndroidBridgeTool? = tools[toolId]

    @Synchronized
    fun all(): List<AndroidBridgeTool> = tools.values.toList()

    /** Atomically replace one dynamic tool namespace (for example one MCP server). */
    @Synchronized
    fun replacePrefix(prefix: String, replacements: List<AndroidBridgeTool>) {
        require(prefix.isNotBlank()) { "Tool namespace prefix is required." }
        val staged = linkedMapOf<String, AndroidBridgeTool>()
        tools.values.filterNot { it.id.startsWith(prefix) }.forEach { staged[it.id] = it }
        replacements.forEach { tool ->
            require(tool.id.isNotBlank() && tool.id.none { it.code < 0x20 || it.code == 0x7f }) { "Tool ID must not be blank or contain control characters." }
            require(tool.id.startsWith(prefix)) { "Replacement tool is outside the requested namespace." }
            require(tool.supportedTransports.isNotEmpty()) { "A bridge tool must declare at least one supported transport." }
            require(staged.putIfAbsent(tool.id, tool) == null) { "Duplicate bridge tool: ${tool.id}" }
        }
        tools.clear()
        tools.putAll(staged)
    }

    @Synchronized
    fun removeTools(ids: Set<String>) {
        ids.forEach { tools.remove(it) }
    }

    @Synchronized
    fun selectTransport(tool: AndroidBridgeTool, available: Set<BridgeTransport>, arguments: Map<String, String> = emptyMap()): BridgeTransport? =
        tool.transportsFor(arguments).intersect(available).maxByOrNull { it.priority }
}
