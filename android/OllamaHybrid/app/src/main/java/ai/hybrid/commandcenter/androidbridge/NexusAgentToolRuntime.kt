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
 * every other risk class is held in an in-memory, one-shot approval queue.
 */
class NexusAgentToolRuntime(
    private val registry: BridgeToolRegistry,
    private val gateway: BridgeGateway,
    private val clock: () -> Long = System::currentTimeMillis,
    private val persistentAutonomyEnabled: () -> Boolean = { false }
) {
    private data class Pending(
        val public: PendingAgentToolApproval,
        val requestId: String,
        val origin: AgentToolOrigin,
        val snapshotAtProposal: CapabilitySnapshot,
        val transportsAtProposal: Set<BridgeTransport>
    )

    private val pending = ConcurrentHashMap<String, Pending>()
    private val _pendingApprovalState = MutableStateFlow<List<PendingAgentToolApproval>>(emptyList())

    /** Observable queue consumed by the Mission Console; arguments are the exact host-held values. */
    val pendingApprovalState: StateFlow<List<PendingAgentToolApproval>> = _pendingApprovalState.asStateFlow()

    fun pendingApprovals(): List<PendingAgentToolApproval> {
        publishPending()
        return _pendingApprovalState.value
    }

    suspend fun propose(
        proposal: AgentToolProposal,
        snapshot: CapabilitySnapshot,
        availableTransports: Set<BridgeTransport>,
        origin: AgentToolOrigin
    ): AgentToolSubmission {
        val tool = registry.get(proposal.toolId)
            ?: return AgentToolSubmission.Rejected("Инструмент не зарегистрирован: ${proposal.toolId.take(128)}")

        val arguments = proposal.arguments.toMap()
        val invalid = validate(tool, arguments, snapshot, availableTransports)
        if (invalid != null) return AgentToolSubmission.Rejected(invalid)

        val requestId = UUID.randomUUID().toString()
        val autonomyGrant = if (
            tool.risk != ActionRisk.READ_ONLY &&
            !tool.requiresExplicitOwnerApproval &&
            persistentAutonomyEnabled()
        ) {
            PersistentAutonomyGrant(requestId, tool.id, clock())
        } else null
        val request = BridgeRequest(
            requestId = requestId, toolId = tool.id, arguments = arguments,
            autonomyGrant = autonomyGrant
        )
        if (tool.risk == ActionRisk.READ_ONLY || autonomyGrant != null) {
            return AgentToolSubmission.Executed(
                gateway.execute(request, snapshot, availableTransports, origin.auditLabel)
            )
        }

        val now = clock()
        val approvalId = UUID.randomUUID().toString()
        val public = PendingAgentToolApproval(
            approvalId = approvalId,
            toolId = tool.id,
            risk = tool.risk,
            arguments = arguments,
            expiresAtEpochMillis = now + APPROVAL_TTL_MILLIS
        )
        val item = Pending(
            public = public,
            requestId = requestId,
            origin = origin,
            snapshotAtProposal = snapshot,
            transportsAtProposal = availableTransports.toSet()
        )
        synchronized(pending) {
            if (pending.size >= MAX_PENDING_APPROVALS) {
                return AgentToolSubmission.Rejected("Очередь подтверждений заполнена. Завершите или отмените ожидающие действия.")
            }
            pending[approvalId] = item
        }
        publishPending()
        return AgentToolSubmission.AwaitingApproval(public)
    }

    /** Approval ID is host-generated; the action arguments are never accepted again from the model. */
    suspend fun approve(
        approvalId: String,
        freshSnapshot: CapabilitySnapshot,
        availableTransports: Set<BridgeTransport>
    ): AgentToolSubmission {
        val item = pending.remove(approvalId)
            ?: return AgentToolSubmission.Rejected("Подтверждение уже использовано, отменено или не существует.")
        publishPending()
        if (clock() > item.public.expiresAtEpochMillis) {
            return AgentToolSubmission.Rejected("Срок подтверждения истёк. Запросите действие заново.")
        }
        val tool = registry.get(item.public.toolId)
            ?: return AgentToolSubmission.Rejected("Инструмент больше не зарегистрирован.")
        val invalid = validate(tool, item.public.arguments, freshSnapshot, availableTransports)
        if (invalid != null) return AgentToolSubmission.Rejected(invalid)

        val grant = ApprovalGrant(item.requestId, tool.id, clock())
        val request = BridgeRequest(item.requestId, tool.id, item.public.arguments, grant)
        return AgentToolSubmission.Executed(
            gateway.execute(request, freshSnapshot, availableTransports, item.origin.auditLabel)
        )
    }

    /** Cancel without side effects; gateway records a denied attempt for the same immutable request. */
    suspend fun reject(approvalId: String): AgentToolSubmission {
        val item = pending.remove(approvalId)
            ?: return AgentToolSubmission.Rejected("Подтверждение уже использовано, отменено или не существует.")
        publishPending()
        val request = BridgeRequest(item.requestId, item.public.toolId, item.public.arguments)
        return AgentToolSubmission.Executed(
            gateway.execute(
                request,
                item.snapshotAtProposal,
                item.transportsAtProposal,
                item.origin.auditLabel
            )
        )
    }

    private fun publishPending() {
        val now = clock()
        pending.entries.toList().forEach { (id, item) ->
            if (item.public.expiresAtEpochMillis <= now) pending.remove(id, item)
        }
        _pendingApprovalState.value = pending.values
            .map { it.public }
            .sortedBy { it.expiresAtEpochMillis }
    }

    private fun validate(
        tool: AndroidBridgeTool,
        arguments: Map<String, String>,
        snapshot: CapabilitySnapshot,
        availableTransports: Set<BridgeTransport>
    ): String? {
        val now = clock()
        val snapshotAge = now - snapshot.checkedAtEpochMillis
        if (snapshotAge < -MAX_FUTURE_SKEW_MILLIS || snapshotAge > MAX_SNAPSHOT_AGE_MILLIS) {
            return "Снимок разрешений устарел. Обновите состояние Device Core."
        }
        tool.validateAgentArguments(arguments)?.let { return it }
        if (arguments.values.any { it.length > 512_000 }) return "Содержимое аргументов превышает допустимый размер."
        if (tool.capability !in snapshot.capabilities) {
            return "Нет подтверждённого доступа к возможности ${tool.capability.name}."
        }
        if (registry.selectTransport(tool, availableTransports) == null) {
            return "Нет доступного транспорта для инструмента ${tool.id}."
        }
        if (arguments.any { (key, _) ->
                key.isBlank() || key.length > MAX_ARGUMENT_KEY_CHARS ||
                    key.any { it.code < 0x20 || it.code == 0x7f }
            }
        ) return "Аргументы инструмента не прошли проверку формата."
        return null
    }

    private companion object {
        const val MAX_PENDING_APPROVALS = 16
        const val APPROVAL_TTL_MILLIS = 120_000L
        const val MAX_SNAPSHOT_AGE_MILLIS = 30_000L
        const val MAX_FUTURE_SKEW_MILLIS = 5_000L
        const val MAX_ARGUMENT_KEY_CHARS = 64
    }
}
