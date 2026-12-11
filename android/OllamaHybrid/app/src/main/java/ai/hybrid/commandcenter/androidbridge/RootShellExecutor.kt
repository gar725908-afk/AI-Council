package ai.hybrid.commandcenter.androidbridge

/**
 * General-purpose direct Root shell transport. There is no command allowlist:
 * the exact command approved by the owner is passed to the device shell.
 */
object RootShellExecutor {

    data class ShellOutcome(
        val success: Boolean,
        val exitCode: Int?,
        val output: String,
        val detail: String,
        val uid: Int? = null,
        val stdout: String = output,
        val stderr: String = ""
    )

    const val MAX_COMMAND_CHARS = Int.MAX_VALUE
    const val MAX_OUTPUT_CHARS = Int.MAX_VALUE
    const val MAX_TIMEOUT_SECONDS = Long.MAX_VALUE / 1_000L

    fun run(commandLine: String, timeoutSeconds: Long = 0): ShellOutcome {
        val normalized = commandLine.trim()
        if (normalized.isEmpty()) {
            return ShellOutcome(false, null, "", "Shell-команда не может быть пустой.")
        }
        if (normalized.any { it.code == 0 }) {
            return ShellOutcome(false, null, "", "Shell-команда содержит NUL.")
        }
        val bounded = timeoutSeconds.coerceAtLeast(0L).coerceAtMost(MAX_TIMEOUT_SECONDS)
        return try {
            // UID is emitted by the same su process before the requested command.
            val shellScript = "nexus_uid=$(id -u)\nprintf '%s\\n' \"\$nexus_uid\"\n[ \"\$nexus_uid\" = 0 ] || exit 126\n$normalized"
            val result = PrivilegedProcessRunner.run(
                command = listOf("su", "-c", shellScript),
                timeoutMillis = if (bounded == 0L) 0L else bounded * 1_000L,
                outputLimitChars = Int.MAX_VALUE,
                closeInput = true,
                separateErrorStream = true
            )
            val raw = result.stdout
            val uid = raw.substringBefore('\n').trim().toIntOrNull()
            val commandOutput = if (uid == null) raw else raw.substringAfter('\n', "")
            val outcome = when {
                result.timedOut -> ShellOutcome(
                    false, null, commandOutput,
                    "Shell-команда остановлена по тайм-ауту $bounded с.", uid
                )
                result.readerError != null -> ShellOutcome(
                    false, result.exitCode, commandOutput,
                    "Ошибка чтения вывода shell: ${result.readerError}", uid
                )
                uid != 0 -> ShellOutcome(
                    false, result.exitCode, commandOutput,
                    "su не предоставил UID 0 (получен UID ${uid ?: "неизвестен"}).", uid
                )
                result.exitCode != 0 -> ShellOutcome(
                    false, result.exitCode, commandOutput,
                    "Команда завершилась с кодом ${result.exitCode}.", uid
                )
                else -> ShellOutcome(
                    true, 0, commandOutput,
                    "Команда выполнена с Root (uid=0).", uid
                )
            }
            outcome.copy(output = commandOutput + result.stderr, stdout = commandOutput, stderr = result.stderr)
        } catch (cancelled: InterruptedException) {
            throw cancelled
        } catch (error: Exception) {
            ShellOutcome(false, null, "", "Root недоступен: " + (error.message ?: error.javaClass.simpleName))
        }
    }
}

/** Pure parsers over privileged output, so the UI shows structure and tests cover it. */
object RootOutputParser {

    data class ProcessRow(val pid: Int, val user: String, val rssKb: Long, val name: String)

    /** `ps -A -o PID,USER,RSS,NAME` rows, header skipped, malformed lines dropped. */
    fun parseProcesses(output: String, limit: Int = Int.MAX_VALUE): List<ProcessRow> = output
        .lineSequence()
        .drop(1)
        .mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 4) return@mapNotNull null
            val pid = parts[0].toIntOrNull() ?: return@mapNotNull null
            val rss = parts[2].toLongOrNull() ?: return@mapNotNull null
            ProcessRow(pid, parts[1], rss, parts.drop(3).joinToString(" "))
        }
        .toList()
        .toList()

    /** `pm list packages -f` lines: `package:/path/base.apk=com.example`. */
    fun parsePackages(output: String, limit: Int = Int.MAX_VALUE): List<Pair<String, String>> = output
        .lineSequence()
        .mapNotNull { line ->
            val body = line.trim().removePrefix("package:")
            val separator = body.lastIndexOf('=')
            if (separator <= 0 || separator == body.length - 1) return@mapNotNull null
            body.substring(separator + 1) to body.substring(0, separator)
        }
        .toList()
        .toList()

    /** `/proc/meminfo` key/value pairs in kB. */
    fun parseMemInfo(output: String): Map<String, Long> = output
        .lineSequence()
        .mapNotNull { line ->
            val parts = line.split(':', limit = 2)
            if (parts.size != 2) return@mapNotNull null
            val value = parts[1].trim().removeSuffix(" kB").trim().toLongOrNull() ?: return@mapNotNull null
            parts[0].trim() to value
        }
        .toMap()
}
