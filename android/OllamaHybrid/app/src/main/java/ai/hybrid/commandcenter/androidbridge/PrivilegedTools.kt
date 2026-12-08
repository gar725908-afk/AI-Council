package ai.hybrid.commandcenter.androidbridge

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * General-purpose privileged shell exposed to the shared Agent Runtime.
 * No fixed command catalogue or enum is used. Agent-originated invocations
 * always require a fresh owner approval, even with persistent autonomy enabled.
 */
class PrivilegedShellTool(private val context: Context) : VerifiableBridgeTool {
    override val id: String = "root.shell"
    override val capability: BridgeCapability = BridgeCapability.PROCESS_INSPECTION
    override val risk: ActionRisk = ActionRisk.DESTRUCTIVE
    override val requiresExplicitOwnerApproval: Boolean = true
    override val supportedTransports: Set<BridgeTransport> =
        setOf(BridgeTransport.SHIZUKU_ADB, BridgeTransport.SHIZUKU_ROOT, BridgeTransport.ROOT)
    override val agentDescription: String =
        "Универсальная Shell-команда на Android через фактически доступный Shizuku или Root. " +
            "Фиксированного списка команд нет; каждый вызов требует отдельного подтверждения владельца."
    override val agentInputSchema: String = """{"type":"object","properties":{"command":{"type":"string","description":"Shell command text to execute"},"timeoutSeconds":{"type":"integer","minimum":1,"maximum":25}},"required":["command"],"additionalProperties":false}"""

    override fun validateAgentArguments(arguments: Map<String, String>): String? {
        if (arguments.keys != setOf("command") && arguments.keys != setOf("command", "timeoutSeconds")) {
            return "root.shell принимает command и необязательный timeoutSeconds."
        }
        val command = arguments["command"]?.trim().orEmpty()
        if (command.isEmpty()) return "Shell-команда не может быть пустой."
        if (command.length > RootShellExecutor.MAX_COMMAND_CHARS || command.any { it.code == 0 }) {
            return "Shell-команда превышает ${RootShellExecutor.MAX_COMMAND_CHARS} символов или содержит NUL."
        }
        val timeout = arguments["timeoutSeconds"]?.toLongOrNull() ?: 15L
        if (timeout !in 1L..RootShellExecutor.MAX_TIMEOUT_SECONDS) {
            return "timeoutSeconds должен находиться в диапазоне 1–${RootShellExecutor.MAX_TIMEOUT_SECONDS}."
        }
        return null
    }

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult {
        if (transport !in supportedTransports) {
            return BridgeResult(
                false, transport,
                "Shell доступен только через фактически подключённый Shizuku или Root.",
                errorCode = "E_TRANSPORT"
            )
        }
        val commandLine = request.arguments["command"]?.trim().orEmpty()
        val timeout = request.arguments["timeoutSeconds"]?.toLongOrNull() ?: 15L
        val outcome = withContext(Dispatchers.IO) {
            if (transport == BridgeTransport.SHIZUKU_ADB || transport == BridgeTransport.SHIZUKU_ROOT) {
                ShizukuTransport.run(context, commandLine, timeout)
            } else {
                RootShellExecutor.run(commandLine, timeout)
            }
        }
        val resultMessage = when {
            outcome.output.isNotBlank() -> outcome.output
            outcome.success -> "[Команда завершена без вывода; exit code 0]"
            else -> outcome.detail
        }
        val data = mapOf(
            "command_line" to commandLine,
            "exit_code" to (outcome.exitCode?.toString() ?: "unknown"),
            "uid" to (outcome.uid?.toString() ?: "unknown"),
            "transport" to transport.name,
            "detail" to outcome.detail
        )
        return BridgeResult(
            success = outcome.success,
            transport = transport,
            message = resultMessage,
            data = data,
            errorCode = if (outcome.success) null else "E_PRIVILEGED_SHELL"
        )
    }

    override suspend fun verify(
        request: BridgeRequest,
        result: BridgeResult
    ): VerifiableBridgeTool.Verification {
        val requested = request.arguments["command"]?.trim().orEmpty()
        if (result.data["command_line"] != requested) {
            return VerifiableBridgeTool.Verification.Failed("Shell выполнил не ту команду, которая была одобрена.")
        }
        if (result.data["exit_code"] != "0") {
            return VerifiableBridgeTool.Verification.Failed("Shell завершился с ненулевым или неизвестным кодом возврата.")
        }
        val uid = result.data["uid"]?.toIntOrNull()
        if (uid != 0 && uid != 2000) {
            return VerifiableBridgeTool.Verification.Failed("Не подтверждён UID Shizuku/Root: ${result.data["uid"]}.")
        }
        return VerifiableBridgeTool.Verification.Passed
    }
}
