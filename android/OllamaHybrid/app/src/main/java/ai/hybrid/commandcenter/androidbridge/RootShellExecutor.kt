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
        val uid: Int? = null
    )

    const val MAX_COMMAND_CHARS = 8_192
    const val MAX_OUTPUT_CHARS = 32_768
    const val MAX_TIMEOUT_SECONDS = 25L

    fun run(commandLine: String, timeoutSeconds: Long = 15): ShellOutcome {
        val normalized = commandLine.trim()
        if (normalized.isEmpty()) {
            return ShellOutcome(false, null, "", "Shell-команда не может быть пустой.")
        }
        if (normalized.length > MAX_COMMAND_CHARS || normalized.any { it.code == 0 }) {
            return ShellOutcome(false, null, "", "Shell-команда превышает допустимую длину или содержит NUL.")
        }
        val bounded = timeoutSeconds.coerceIn(1L, MAX_TIMEOUT_SECONDS)
        return try {
            // UID is emitted by the same su process before the requested command.
            val shellScript = "printf '%s\\n' \"$(id -u)\"; $normalized"
            val result = PrivilegedProcessRunner.run(
                command = listOf("su", "-c", shellScript),
                timeoutMillis = bounded * 1_000L,
                outputLimitChars = MAX_OUTPUT_CHARS
            )
            val raw = result.output
            val uid = raw.substringBefore('\n').trim().toIntOrNull()
            val commandOutput = if (raw.contains('\n')) raw.substringAfter('\n') else ""
            when {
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
        } catch (error: Exception) {
            ShellOutcome(false, null, "", "Root недоступен: " + (error.message ?: error.javaClass.simpleName))
        }
    }
}

/** Pure parsers over privileged output, so the UI shows structure and tests cover it. */
object RootOutputParser {

    data class ProcessRow(val pid: Int, val user: String, val rssKb: Long, val name: String)

    /** `ps -A -o PID,USER,RSS,NAME` rows, header skipped, malformed lines dropped. */
    fun parseProcesses(output: String, limit: Int = 200): List<ProcessRow> = output
        .lineSequence()
        .drop(1)
        .mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 4) return@mapNotNull null
            val pid = parts[0].toIntOrNull() ?: return@mapNotNull null
            val rss = parts[2].toLongOrNull() ?: return@mapNotNull null
            ProcessRow(pid, parts[1].take(32), rss, parts.drop(3).joinToString(" ").take(128))
        }
        .take(limit.coerceIn(1, 2_000))
        .toList()

    /** `pm list packages -f` lines: `package:/path/base.apk=com.example`. */
    fun parsePackages(output: String, limit: Int = 500): List<Pair<String, String>> = output
        .lineSequence()
        .mapNotNull { line ->
            val body = line.trim().removePrefix("package:")
            val separator = body.lastIndexOf('=')
            if (separator <= 0 || separator == body.length - 1) return@mapNotNull null
            body.substring(separator + 1).take(128) to body.substring(0, separator).take(256)
        }
        .take(limit.coerceIn(1, 5_000))
        .toList()

    /** `/proc/meminfo` key/value pairs in kB. */
    fun parseMemInfo(output: String): Map<String, Long> = output
        .lineSequence()
        .mapNotNull { line ->
            val parts = line.split(':', limit = 2)
            if (parts.size != 2) return@mapNotNull null
            val value = parts[1].trim().removeSuffix(" kB").trim().toLongOrNull() ?: return@mapNotNull null
            parts[0].trim().take(64) to value
        }
        .toMap()
}
