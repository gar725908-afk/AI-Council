package ai.hybrid.commandcenter.androidbridge

import java.util.UUID

/** Which NEXUS surface originated a typed tool proposal. Never supplied as free-form model text. */
enum class AgentToolOrigin(val auditLabel: String) {
    NEX("nex"),
    VOICE("voice"),
    COUNCIL("council"),
    USER_INTERFACE("user_interface")
}

/** Untrusted model/agent proposal. It intentionally contains no host-generated request ID. */
data class AgentToolProposal(
    val toolId: String,
    val arguments: Map<String, String> = emptyMap()
)

/** Result of a direct proposal to the app-scoped tool runtime. */
sealed interface AgentToolSubmission {
    data class Executed(val outcome: GatewayOutcome) : AgentToolSubmission
    data class Rejected(val reason: String) : AgentToolSubmission
}

/**
 * The one app-scoped entry point for agent-proposed Android tools.
 * Registered tools are submitted directly to BridgeGateway. This layer has
 * no risk-approval, pending queue, capability-snapshot, or autonomy gate.
 */
class NexusAgentToolRuntime(
    private val registry: BridgeToolRegistry,
    private val gateway: BridgeGateway
) {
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
        if (invalidKey != null) {
            return AgentToolSubmission.Rejected("Недопустимое имя аргумента инструмента.")
        }

        val request = BridgeRequest(
            requestId = UUID.randomUUID().toString(),
            toolId = tool.id,
            arguments = arguments
        )
        return AgentToolSubmission.Executed(
            gateway.execute(request, snapshot, availableTransports, origin.auditLabel)
        )
    }
}
