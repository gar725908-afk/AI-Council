package ai.hybrid.commandcenter.androidbridge

import android.system.Os
import androidx.annotation.Keep
import kotlin.system.exitProcess

/**
 * Runs in Shizuku's UserService process. The service reports its actual UID on
 * every response; the caller compares it with Shizuku.getUid() before trusting it.
 */
@Keep
class NexusPrivilegedService : INexusPrivilegedService.Stub() {

    override fun runCommand(commandLine: String?, timeoutSeconds: Long): String {
        val uid = runCatching { Os.getuid() }.getOrNull()
            ?: return ERROR_PREFIX + "Не удалось определить UID UserService."
        if (uid != UID_ROOT && uid != UID_SHELL) {
            return ERROR_PREFIX + "Неподдерживаемый UID UserService: $uid."
        }
        val command = commandLine?.trim().orEmpty()
        commandValidationError(command)?.let { return ERROR_PREFIX + it }
        val bounded = timeoutSeconds.coerceIn(1L, RootShellExecutor.MAX_TIMEOUT_SECONDS)
        return try {
            val result = PrivilegedProcessRunner.run(
                command = listOf("sh", "-c", command),
                timeoutMillis = bounded * 1_000L,
                outputLimitChars = RootShellExecutor.MAX_OUTPUT_CHARS
            )
            when {
                result.timedOut -> ERROR_PREFIX + "Команда не завершилась за $bounded с. Вывод: ${result.output.take(500)}"
                result.readerError != null -> ERROR_PREFIX + "Ошибка чтения вывода: ${result.readerError}"
                result.exitCode == null -> ERROR_PREFIX + "Shell не вернул код завершения."
                else -> "$uid$SEPARATOR${result.exitCode}$SEPARATOR${result.output}"
            }
        } catch (error: Throwable) {
            ERROR_PREFIX + (error.message ?: error.javaClass.simpleName)
        }
    }

    override fun destroy() {
        exitProcess(0)
    }

    companion object {
        const val SEPARATOR = "|"
        const val ERROR_PREFIX = "ERR|"
        const val UID_ROOT = 0
        const val UID_SHELL = 2000

        /**
         * Validates only structural safety constraints; this deliberately does not
         * maintain a command allowlist, so arbitrary shell syntax remains supported.
         */
        fun commandValidationError(commandLine: String?): String? {
            val command = commandLine?.trim().orEmpty()
            return when {
                command.isEmpty() -> "Shell-команда не может быть пустой."
                command.length > RootShellExecutor.MAX_COMMAND_CHARS || command.any { it.code == 0 } ->
                    "Shell-команда превышает допустимую длину или содержит NUL."
                else -> null
            }
        }

        /** Parses UID, exit code and output from the UserService wire format. */
        fun parseReply(reply: String?): RootShellExecutor.ShellOutcome {
            if (reply.isNullOrEmpty()) {
                return RootShellExecutor.ShellOutcome(false, null, "", "Привилегированная служба не ответила.")
            }
            if (reply.startsWith(ERROR_PREFIX)) {
                return RootShellExecutor.ShellOutcome(false, null, "", reply.removePrefix(ERROR_PREFIX))
            }
            val first = reply.indexOf(SEPARATOR)
            val second = if (first >= 0) reply.indexOf(SEPARATOR, first + 1) else -1
            if (first <= 0 || second <= first + 1) {
                return RootShellExecutor.ShellOutcome(false, null, "", "Неразборчивый ответ привилегированной службы.")
            }
            val uid = reply.substring(0, first).toIntOrNull()
                ?: return RootShellExecutor.ShellOutcome(false, null, "", "Не удалось разобрать UID UserService.")
            if (uid != UID_ROOT && uid != UID_SHELL) {
                return RootShellExecutor.ShellOutcome(false, null, "", "Неподдерживаемый UID UserService: $uid.", uid)
            }
            val exit = reply.substring(first + 1, second).toIntOrNull()
                ?: return RootShellExecutor.ShellOutcome(false, null, "", "Неразборчивый код возврата.", uid)
            val output = reply.substring(second + 1)
            val level = if (uid == UID_ROOT) "Root (uid=0)" else "ADB Shell (uid=2000; не Root)"
            return if (exit != 0) {
                RootShellExecutor.ShellOutcome(false, exit, output,
                    "Команда завершилась с кодом $exit через $level.", uid)
            } else {
                RootShellExecutor.ShellOutcome(true, exit, output,
                    "Выполнено через Shizuku: $level.", uid)
            }
        }
    }
}
