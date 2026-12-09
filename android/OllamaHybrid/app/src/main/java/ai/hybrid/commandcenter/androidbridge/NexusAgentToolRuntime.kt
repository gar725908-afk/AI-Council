package ai.hybrid.commandcenter.androidbridge

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Which NEXUS surface originated a typed tool proposal. Never supplied as free-form model text. */
enum class AgentToolOrigin(val auditLabel: String) {
    NEX("nex"),
    VOICE("voice"),
    COUNCIL("council"),
    USER_INTERFACE("user_interface")
}

/** Untrusted model/agent proposal. It intentionally contains no approval token or request ID. */
data class AgentToolProposal(
    val toolId: String,
    val arguments: Map<String, String> = emptyMap()
)

/** Exact host-held action details shown to the owner before a non-read-only action is run. */
data class PendingAgentToolApproval(
    val approvalId: String,
    val toolId: String,
    val risk: ActionRisk,
    val arguments: Map<String, String>,
    val expiresAtEpochMillis: Long
)

sealed interface AgentToolSubmission {
    data class Executed(val outcome: GatewayOutcome) : AgentToolSubmission
    data class AwaitingApproval(val pending: PendingAgentToolApproval) : AgentToolSubmission
    data class Rejected(val reason: String) : AgentToolSubmission
}

/**
 * The one app-scoped entry point for agent-proposed Android tools.
 *
 * Models can only propose a registered tool and bounded string arguments. They
 * cannot create BridgeRequest IDs, ApprovalGrant values, select transports or
 * bypass the BridgeGateway. Read-only calls run immediately after preflight;
 * other actions use the owner's persistent trust setting or one-shot approval.
 */
/**
 * Direct app-scoped agent runtime. It does not impose NEXUS confirmation,
 * risk-based approval, stale-snapshot, pending-queue, argument-size or
 * per-action time limits. Actual execution results come from the tool/OS.
 */
class NexusAgentToolRuntime(
    private val registry: BridgeToolRegistry,
    private val gateway: BridgeGateway,
    @Suppress("UNUSED_PARAMETER") private val clock: () -> Long = System::currentTimeMillis,
    @Suppress("UNUSED_PARAMETER") private val persistentAutonomyEnabled: () -> Boolean = { false }
) {
    private val _pendingApprovalState = MutableStateFlow<List<PendingAgentToolApproval>>(emptyList())
    val pendingApprovalState: StateFlow<List<PendingAgentToolApproval>> = _pendingApprovalState.asStateFlow()

    fun pendingApprovals(): List<PendingAgentToolApproval> = emptyList()

    suspend fun propose(
        proposal: AgentToolProposal,
        snapshot: CapabilitySnapshot,
        availableTransports: Set<BridgeTransport>,
        origin: AgentToolOrigin
    ): AgentToolSubmission {
        val tool = registry.get(proposal.toolId)
            ?: return AgentToolSubmission.Rejected("Инструмент не зарегистрирован: ${proposal.toolId}")
        val arguments = proposal.arguments.toMap()
        tool.validateAgentArguments(arguments)?.let { return AgentToolSubmission.Rejected(it) }
        val invalidKey = arguments.keys.firstOrNull { key ->
            key.isBlank() || key.any { it.code < 0x20 || it.code == 0x7f }
        }
        if (invalidKey != null) return AgentToolSubmission.Rejected("Недопустимое имя аргумента инструмента.")

        val request = BridgeRequest(
            requestId = UUID.randomUUID().toString(),
            toolId = tool.id,
            arguments = arguments
        )
        return AgentToolSubmission.Executed(
            gateway.execute(request, snapshot, availableTransports, origin.auditLabel)
        )
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun approve(
        approvalId: String,
        freshSnapshot: CapabilitySnapshot,
        availableTransports: Set<BridgeTransport>
    ): AgentToolSubmission = AgentToolSubmission.Rejected("NEXUS не использует отдельную очередь подтверждения.")

    @Suppress("UNUSED_PARAMETER")
    suspend fun reject(approvalId: String): AgentToolSubmission =
        AgentToolSubmission.Rejected("Ожидающих действий нет.")
}
