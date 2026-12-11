package ai.hybrid.commandcenter.androidbridge

import java.util.UUID
import kotlinx.coroutines.CancellationException

/**
 * The single execution pipeline for bridge tools (handoff section 6.5):
 * models and screens never call a transport directly. Every request passes
 * registered-tool lookup → transport selection → execution → optional postcondition → audit.
 * The gateway does not add NEXUS risk approvals, capability gates, output caps or time limits.
 *
 * Tools that implement VerifiableBridgeTool get their postconditions checked
 * after a successful execute; the audit entry says which checks actually ran.
 */
/** Optional postcondition check a tool can declare; the gateway runs it after a successful execute. */
interface VerifiableBridgeTool : AndroidBridgeTool {
    sealed class Verification {
        object Passed : Verification()
        data class Failed(val reason: String) : Verification()
    }

    suspend fun verify(request: BridgeRequest, result: BridgeResult): Verification
}

sealed class GatewayOutcome {
    enum class Stage { VALIDATION, CAPABILITY, APPROVAL, TRANSPORT, EXECUTION, VERIFICATION }

    data class Success(val result: BridgeResult, val auditId: String) : GatewayOutcome()
    data class Denied(val stage: Stage, val reason: String, val auditId: String) : GatewayOutcome()
    data class Failed(val stage: Stage, val reason: String, val auditId: String, val result: BridgeResult? = null) : GatewayOutcome()
}

data class BridgeAuditEntry(
    val id: String,
    val requestId: String,
    val toolId: String,
    val risk: String,
    val transport: String?,
    val initiator: String,
    val approvalPresent: Boolean,
    val outcome: String,
    val detail: String,
    val createdAtEpochMillis: Long
)

/** Append-only audit persistence; implementations must never throw into the pipeline. */
fun interface BridgeAuditSink {
    fun record(entry: BridgeAuditEntry)
}

class BridgeGateway(
    private val registry: BridgeToolRegistry,
    private val auditSink: BridgeAuditSink,
    @Suppress("UNUSED_PARAMETER") private val executionTimeoutMillis: Long = 0L,
    @Suppress("UNUSED_PARAMETER") private val outputLimitChars: Int = Int.MAX_VALUE
) {

    suspend fun execute(
        request: BridgeRequest,
        snapshot: CapabilitySnapshot,
        availableTransports: Set<BridgeTransport>,
        initiator: String
    ): GatewayOutcome {
        val tool = registry.get(request.toolId)
            ?: return denied(
                GatewayOutcome.Stage.VALIDATION,
                "Инструмент не зарегистрирован: " + request.toolId,
                request, null, null, initiator
            )

        if (!BridgeActionPolicy.isAllowed(tool, request, snapshot)) {
            return denied(
                GatewayOutcome.Stage.VALIDATION,
                "Запрос не соответствует зарегистрированному инструменту.",
                request, tool, null, initiator
            )
        }

        val transport = registry.selectTransport(tool, availableTransports, request.arguments)
            ?: tool.transportsFor(request.arguments).maxByOrNull { it.priority }
            ?: return denied(
                GatewayOutcome.Stage.VALIDATION,
                "У зарегистрированного инструмента не объявлен транспорт.",
                request, tool, null, initiator
            )

        // Persist the attempt before any side effect can happen.
        audit(request, tool, transport, initiator, "STARTED", "Запуск через ${transport.name}.")

        val result = try {
            tool.execute(request, transport)
        } catch (cancelled: CancellationException) {
            audit(request, tool, transport, initiator, "CANCELLED",
                if (transport == BridgeTransport.TERMUX) "Ожидание Termux отменено; RUN_COMMAND не останавливает удалённый процесс, он может продолжать работу."
                else "Выполнение отменено; отправлена остановка процесса команды.")
            throw cancelled
        } catch (error: Exception) {
            val reason = error.message ?: error::class.java.simpleName
            val auditId = audit(request, tool, transport, initiator, "FAILED", reason)
            return GatewayOutcome.Failed(GatewayOutcome.Stage.EXECUTION, reason, auditId)
        }

        val bounded = result.copy(
            message = result.message,
            data = result.data.entries.associate { (key, value) ->
                key to value
            }
        )

        if (!bounded.success) {
            val reason = bounded.errorCode?.let { "$it: ${bounded.message}" } ?: bounded.message
            val auditId = audit(request, tool, transport, initiator, "FAILED", reason)
            return GatewayOutcome.Failed(GatewayOutcome.Stage.EXECUTION, reason, auditId, bounded)
        }

        if (tool is VerifiableBridgeTool) {
            val verification = try {
                tool.verify(request, bounded)
            } catch (cancelled: CancellationException) {
                audit(request, tool, transport, initiator, "CANCELLED", "Проверка результата отменена.")
                throw cancelled
            } catch (error: Exception) {
                VerifiableBridgeTool.Verification.Failed(
                    error.message ?: error::class.java.simpleName
                )
            }
            if (verification is VerifiableBridgeTool.Verification.Failed) {
                val auditId = audit(
                    request, tool, transport, initiator, "VERIFY_FAILED", verification.reason
                )
                return GatewayOutcome.Failed(
                    GatewayOutcome.Stage.VERIFICATION,
                    verification.reason,
                    auditId,
                    bounded
                )
            }
        }

        val auditId = audit(
            request, tool, transport, initiator, "SUCCESS",
            if (tool is VerifiableBridgeTool) {
                "${bounded.message} Постусловия проверены."
            } else bounded.message
        )
        return GatewayOutcome.Success(bounded, auditId)
    }

    private fun denied(
        stage: GatewayOutcome.Stage,
        reason: String,
        request: BridgeRequest,
        tool: AndroidBridgeTool?,
        transport: BridgeTransport?,
        initiator: String
    ): GatewayOutcome.Denied {
        val auditId = auditRaw(
            requestId = request.requestId,
            toolId = request.toolId,
            risk = tool?.risk?.name ?: "UNKNOWN",
            transport = transport?.name,
            initiator = initiator,
            approvalPresent = request.approval != null || request.autonomyGrant != null,
            outcome = "DENIED_" + stage.name,
            detail = reason
        )
        return GatewayOutcome.Denied(stage, reason, auditId)
    }

    private fun audit(
        request: BridgeRequest,
        tool: AndroidBridgeTool,
        transport: BridgeTransport,
        initiator: String,
        outcome: String,
        detail: String
    ): String = auditRaw(
        requestId = request.requestId,
        toolId = tool.id,
        risk = tool.risk.name,
        transport = transport.name,
        initiator = initiator,
        approvalPresent = request.approval != null || request.autonomyGrant != null,
        outcome = outcome,
        detail = detail
    )

    private fun auditRaw(
        requestId: String,
        toolId: String,
        risk: String,
        transport: String?,
        initiator: String,
        approvalPresent: Boolean,
        outcome: String,
        detail: String
    ): String {
        val entry = BridgeAuditEntry(
            id = UUID.randomUUID().toString(),
            requestId = requestId,
            toolId = toolId,
            risk = risk,
            transport = transport,
            initiator = initiator,
            approvalPresent = approvalPresent,
            outcome = outcome,
            detail = detail,
            createdAtEpochMillis = System.currentTimeMillis()
        )
        runCatching { auditSink.record(entry) }
        return entry.id
    }
}
