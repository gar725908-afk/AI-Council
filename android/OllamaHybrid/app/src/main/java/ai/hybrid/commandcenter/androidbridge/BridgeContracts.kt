package ai.hybrid.commandcenter.androidbridge

import org.json.JSONObject

enum class BridgePrivilege { STANDARD, SHIZUKU_ADB, SHIZUKU_ROOT, DIRECT_ROOT }

enum class BridgeTransport(val priority: Int) {
    NATIVE(100), APP_ADAPTER(95), SHIZUKU_ROOT(90), ROOT(85),
    SHIZUKU_ADB(80), ACCESSIBILITY(50), VISION_GESTURE(20)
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
    /** Force a fresh owner approval even when persistent autonomy is enabled. */
    val requiresExplicitOwnerApproval: Boolean get() = false
    /** Untrusted descriptive metadata shown to the model; it never grants execution rights. */
    val agentDescription: String get() = id
    val agentInputSchema: String get() = """{"type":"object","additionalProperties":true}"""

    /** Convert a model JSON object into host-owned arguments. Complex values remain JSON strings. */
    fun parseAgentArguments(arguments: JSONObject): Map<String, String> = buildMap {
        require(arguments.length() <= 64) { "Слишком много аргументов инструмента." }
        val iterator = arguments.keys()
        while (iterator.hasNext()) {
            val key = iterator.next()
            require(key.isNotBlank() && key.length <= 64 &&
                key.none { it.code < 0x20 || it.code == 0x7f }) { "Недопустимое имя аргумента." }
            val value = arguments.get(key)
            require(value !== JSONObject.NULL) { "Аргумент $key не может быть null." }
            put(key, value.toString())
        }
    }

    /** Tool-specific validation runs before the shared policy gateway. */
    fun validateAgentArguments(arguments: Map<String, String>): String? {
        if (arguments.size > 64 || arguments.any { (key, value) ->
                key.isBlank() || key.length > 64 ||
                    key.any { it.code < 0x20 || it.code == 0x7f } || value.length > 512_000
            }) return "Аргументы инструмента превышают допустимые границы."
        return null
    }

    suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult
}

object BridgeActionPolicy {
    private const val MAX_REQUEST_ID_CHARS = 128
    private const val MAX_TOOL_ID_CHARS = 128
    private const val MAX_ARGUMENT_KEY_CHARS = 64
    private const val MAX_SNAPSHOT_AGE_MS = 30_000L
    private const val MAX_APPROVAL_AGE_MS = 120_000L
    private const val MAX_FUTURE_SKEW_MS = 5_000L

    fun requiresApproval(risk: ActionRisk): Boolean = risk != ActionRisk.READ_ONLY

    fun isAllowed(tool: AndroidBridgeTool, request: BridgeRequest, snapshot: CapabilitySnapshot): Boolean {
        val now = System.currentTimeMillis()
        if (tool.id.isBlank() || tool.id.length > MAX_TOOL_ID_CHARS) return false
        if (request.requestId.isBlank() || request.requestId.length > MAX_REQUEST_ID_CHARS) return false
        if (request.toolId != tool.id || tool.capability !in snapshot.capabilities) return false
        if (request.arguments.any { (key, _) ->
                key.isBlank() || key.length > MAX_ARGUMENT_KEY_CHARS ||
                    key.any { it.code < 0x20 || it.code == 0x7f }
            }
        ) return false

        val snapshotAge = now - snapshot.checkedAtEpochMillis
        if (snapshotAge < -MAX_FUTURE_SKEW_MS || snapshotAge > MAX_SNAPSHOT_AGE_MS) return false

        if (requiresApproval(tool.risk)) {
            val autonomy = request.autonomyGrant
            if (tool.requiresExplicitOwnerApproval && autonomy != null) return false
            if (autonomy != null) {
                if (request.approval != null || autonomy.requestId != request.requestId || autonomy.toolId != tool.id) return false
                val age = now - autonomy.issuedAtEpochMillis
                if (age < -MAX_FUTURE_SKEW_MS || age > 30_000L) return false
            } else {
                val grant = request.approval ?: return false
                if (grant.requestId != request.requestId || grant.toolId != tool.id) return false
                val approvalAge = now - grant.approvedAtEpochMillis
                if (approvalAge < -MAX_FUTURE_SKEW_MS || approvalAge > MAX_APPROVAL_AGE_MS) return false
            }
        }
        return true
    }
}

class BridgeToolRegistry {
    private val tools = linkedMapOf<String, AndroidBridgeTool>()

    @Synchronized
    fun register(tool: AndroidBridgeTool) {
        require(tool.id.matches(Regex("[A-Za-z0-9._:-]{1,128}"))) {
            "Tool id must be 1 to 128 safe identifier characters."
        }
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
            require(tool.id.matches(Regex("[A-Za-z0-9._:-]{1,128}"))) {
                "Tool id must be 1 to 128 safe identifier characters."
            }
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
    fun selectTransport(tool: AndroidBridgeTool, available: Set<BridgeTransport>): BridgeTransport? =
        tool.supportedTransports.intersect(available).maxByOrNull { it.priority }
}
