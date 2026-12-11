package ai.hybrid.commandcenter.androidbridge

import android.content.Context
import android.os.Process
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** Shell text is passed to the chosen executor without an application command allowlist. */
open class ShellCommandTool(
    private val context: Context,
    override val id: String = "shell.exec",
    override val supportedTransports: Set<BridgeTransport> = setOf(
        BridgeTransport.NATIVE, BridgeTransport.SHIZUKU_ADB, BridgeTransport.SHIZUKU_ROOT,
        BridgeTransport.TERMUX, BridgeTransport.ROOT
    ),
    override val agentDescription: String =
        "Выполнить произвольную Shell-команду. backend=auto/builtin использует Android sh от UID приложения; " +
        "shizuku использует Shizuku; termux — bash Termux; root — прямой su. " +
        "Для системных операций выбирай shizuku, для UID 0 — root.shell. Повторного подтверждения в NEXUS нет."
) : VerifiableBridgeTool {
    override val capability = BridgeCapability.PROCESS_INSPECTION
    override val risk = ActionRisk.DESTRUCTIVE
    override val agentInputSchema: String = """{"type":"object","properties":{"command":{"type":"string"},"backend":{"type":"string","enum":["auto","builtin","shizuku","termux","root"]},"workingDirectory":{"type":"string"},"timeoutSeconds":{"type":"integer","minimum":0,"description":"0 or omitted means no command timeout"}},"required":["command"],"additionalProperties":false}"""

    override fun transportsFor(arguments: Map<String, String>): Set<BridgeTransport> = supportedTransports.intersect(
        when (arguments["backend"] ?: "auto") {
            "auto" -> supportedTransports
            "builtin" -> setOf(BridgeTransport.NATIVE)
            "shizuku" -> setOf(BridgeTransport.SHIZUKU_ADB, BridgeTransport.SHIZUKU_ROOT)
            "termux" -> setOf(BridgeTransport.TERMUX)
            "root" -> setOf(BridgeTransport.ROOT)
            else -> emptySet()
        }
    )

    override fun validateAgentArguments(arguments: Map<String, String>): String? {
        if (arguments.keys.any { it !in setOf("command", "backend", "workingDirectory", "timeoutSeconds") })
            return "$id принимает command, backend, workingDirectory и timeoutSeconds."
        NexusPrivilegedService.commandValidationError(arguments["command"])?.let { return it }
        if (arguments["workingDirectory"]?.contains('\u0000') == true) return "Путь содержит NUL."
        arguments["timeoutSeconds"]?.let {
            val seconds = it.toLongOrNull() ?: return "timeoutSeconds должен быть целым числом."
            if (seconds !in 0..RootShellExecutor.MAX_TIMEOUT_SECONDS) return "timeoutSeconds вне диапазона Long миллисекунд."
        }
        if (transportsFor(arguments).isEmpty()) return "Этот backend не поддерживается инструментом $id."
        return null
    }

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult {
        if (transport !in transportsFor(request.arguments)) return BridgeResult(false, transport,
            "Транспорт не соответствует выбранному shell backend.", errorCode = "E_TRANSPORT")
        validateAgentArguments(request.arguments)?.let {
            return BridgeResult(false, transport, it, errorCode = "E_ARGUMENTS")
        }
        val command = request.arguments.getValue("command").trim()
        val directory = request.arguments["workingDirectory"]?.takeIf { it.isNotBlank() }
        val seconds = request.arguments["timeoutSeconds"]?.toLong() ?: 0L
        val script = scriptInDirectory(command, directory)
        val outcome = when (transport) {
            BridgeTransport.TERMUX -> TermuxTransport.run(context, command, directory, seconds)
            else -> runInterruptible(Dispatchers.IO) {
                when (transport) {
                    BridgeTransport.NATIVE -> {
                        val folder = directory?.let(::File) ?: File(context.filesDir, "console").apply { mkdirs() }
                        val result = PrivilegedProcessRunner.run(
                            listOf("/system/bin/sh", "-c", command), seconds * 1_000L, Int.MAX_VALUE,
                            closeInput = true, directory = folder, separateErrorStream = true
                        )
                        RootShellExecutor.ShellOutcome(
                            result.exitCode == 0 && !result.timedOut && result.readerError == null,
                            result.exitCode, result.output,
                            when { result.timedOut -> "Команда остановлена по timeoutSeconds=$seconds."
                                result.readerError != null -> result.readerError
                                else -> "Android sh, exit=${result.exitCode}" },
                            Process.myUid(), result.stdout, result.stderr
                        )
                    }
                    BridgeTransport.SHIZUKU_ADB, BridgeTransport.SHIZUKU_ROOT -> ShizukuTransport.run(context, script, seconds,
                        if (transport == BridgeTransport.SHIZUKU_ROOT) 0 else -1)
                    BridgeTransport.ROOT -> RootShellExecutor.run(script, seconds)
                    else -> error("Unsupported shell transport: $transport")
                }
            }
        }
        return BridgeResult(
            outcome.success, transport, outcome.output.ifBlank { outcome.detail },
            mapOf("command_line" to command, "stdout" to outcome.stdout, "stderr" to outcome.stderr,
                "exit_code" to (outcome.exitCode?.toString() ?: "unknown"),
                "uid" to (outcome.uid?.toString() ?: "unknown"), "transport" to transport.name, "detail" to outcome.detail),
            if (outcome.success) null else "E_SHELL"
        )
    }

    override suspend fun verify(request: BridgeRequest, result: BridgeResult): VerifiableBridgeTool.Verification {
        if (result.data["command_line"] != request.arguments["command"]?.trim())
            return VerifiableBridgeTool.Verification.Failed("Ответ относится к другой Shell-команде.")
        if (result.data["exit_code"] != "0")
            return VerifiableBridgeTool.Verification.Failed("Shell вернул ненулевой или неизвестный exit code.")
        if (result.transport in setOf(BridgeTransport.ROOT, BridgeTransport.SHIZUKU_ROOT) && result.data["uid"] != "0")
            return VerifiableBridgeTool.Verification.Failed("Root UID 0 не подтверждён исполнителем.")
        return VerifiableBridgeTool.Verification.Passed
    }

    companion object {
        fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
        fun scriptInDirectory(command: String, directory: String?): String =
            directory?.let { "cd ${quote(it)} || exit\n$command" } ?: command
    }
}
