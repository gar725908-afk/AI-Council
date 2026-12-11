package ai.hybrid.commandcenter.androidbridge

import android.system.Os
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import org.json.JSONObject
import kotlin.system.exitProcess

/**
 * Runs in Shizuku's UserService process. The service reports its actual UID on
 * every response; the caller compares it with Shizuku.getUid() before trusting it.
 */
@Keep
class NexusPrivilegedService : INexusPrivilegedService.Stub() {
    @Volatile private var commandWorker: Thread? = null

    override fun runCommandStream(commandLine: String?, timeoutSeconds: Long, requiredUid: Int): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        commandWorker = Thread({
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).bufferedWriter(Charsets.UTF_8).use {
                    val uid = Os.getuid()
                    it.write(if (requiredUid >= 0 && uid != requiredUid)
                        ERROR_PREFIX + "Запрошен UID $requiredUid, но UserService работает с UID $uid. Команда не запускалась."
                        else runCommand(commandLine, timeoutSeconds))
                }
            }
        }, "nexus-shizuku-command").apply { isDaemon = true; start() }
        return pipe[0]
    }

    override fun runCommand(commandLine: String?, timeoutSeconds: Long): String {
        val uid = runCatching { Os.getuid() }.getOrNull()
            ?: return ERROR_PREFIX + "Не удалось определить UID UserService."
        val command = commandLine?.trim().orEmpty()
        commandValidationError(command)?.let { return ERROR_PREFIX + it }
        val bounded = timeoutSeconds.coerceAtLeast(0L).coerceAtMost(RootShellExecutor.MAX_TIMEOUT_SECONDS)
        return try {
            val result = PrivilegedProcessRunner.run(
                command = listOf("/system/bin/sh", "-c", command),
                timeoutMillis = if (bounded == 0L) 0L else bounded * 1_000L,
                outputLimitChars = Int.MAX_VALUE,
                closeInput = true,
                separateErrorStream = true
            )
            JSONObject().put("version", 2).put("uid", uid)
                .put("exitCode", result.exitCode ?: JSONObject.NULL)
                .put("stdout", result.stdout).put("stderr", result.stderr)
                .put("success", !result.timedOut && result.readerError == null && result.exitCode == 0)
                .put("detail", when {
                    result.timedOut -> "Команда остановлена по timeoutSeconds=$bounded."
                    result.readerError != null -> "Ошибка чтения вывода: ${result.readerError}"
                    else -> "Shizuku UID $uid, exit=${result.exitCode}"
                }).toString()
        } catch (error: Throwable) {
            ERROR_PREFIX + (error.message ?: error.javaClass.simpleName)
        }
    }

    override fun cancelCommand() {
        commandWorker?.let { worker ->
            worker.interrupt()
            worker.join(5_000)
        }
    }

    override fun destroy() {
        cancelCommand()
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
                command.any { it.code == 0 } ->
                    "Shell-команда содержит недопустимый NUL."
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
            if (reply.startsWith("{")) return runCatching {
                val json = JSONObject(reply)
                val stdout = json.getString("stdout")
                val stderr = json.getString("stderr")
                RootShellExecutor.ShellOutcome(json.getBoolean("success"),
                    if (json.isNull("exitCode")) null else json.getInt("exitCode"),
                    stdout + stderr, json.getString("detail"), json.getInt("uid"), stdout, stderr)
            }.getOrElse { RootShellExecutor.ShellOutcome(false, null, "", "Некорректный ответ Shizuku: ${it.message}") }
            val first = reply.indexOf(SEPARATOR)
            val second = if (first >= 0) reply.indexOf(SEPARATOR, first + 1) else -1
            if (first <= 0 || second <= first + 1) {
                return RootShellExecutor.ShellOutcome(false, null, "", "Неразборчивый ответ привилегированной службы.")
            }
            val uid = reply.substring(0, first).toIntOrNull()
                ?: return RootShellExecutor.ShellOutcome(false, null, "", "Не удалось разобрать UID UserService.")
            val exit = reply.substring(first + 1, second).toIntOrNull()
                ?: return RootShellExecutor.ShellOutcome(false, null, "", "Неразборчивый код возврата.", uid)
            val output = reply.substring(second + 1)
            val level = if (uid == UID_ROOT) "Root (uid=0)" else "Shizuku UID $uid (не Root)"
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
