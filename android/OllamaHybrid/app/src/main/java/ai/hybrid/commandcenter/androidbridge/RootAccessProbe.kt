package ai.hybrid.commandcenter.androidbridge


data class RootProbeResult(
    val available: Boolean,
    val uid: Int?,
    val managerResponse: String,
    val detail: String
)

/**
 * Call only after the user explicitly requests Root detection.
 * Android has no install-time permission that silently grants superuser access.
 */
object RootAccessProbe {
    fun check(timeoutSeconds: Long = 8): RootProbeResult {
        val boundedTimeout = timeoutSeconds.coerceIn(1L, 15L)
        return try {
            val execution = PrivilegedProcessRunner.run(
                command = listOf("su", "-c", "id -u"),
                timeoutMillis = boundedTimeout * 1_000L,
                outputLimitChars = 4_096
            )
            if (execution.timedOut) {
                return RootProbeResult(false, null, "timeout", "Root manager did not answer within ${boundedTimeout}s")
            }
            val output = execution.output.trim()
            val uid = output.lineSequence().lastOrNull()?.trim()?.toIntOrNull()
            val granted = execution.readerError == null && execution.exitCode == 0 && uid == 0
            RootProbeResult(
                granted, uid, output,
                when {
                    execution.readerError != null -> "Root output could not be read: ${execution.readerError}"
                    granted -> "Superuser identity confirmed (uid=0)"
                    else -> "Root denied, unavailable, or non-root identity"
                }
            )
        } catch (error: Exception) {
            RootProbeResult(false, null, error.javaClass.simpleName, error.message ?: "su unavailable")
        }
    }
}

/** Fixed diagnostics only; never accept shell text from the model. */
enum class RootDiagnosticCommand(val shellCommand: String) {
    IDENTITY("id"),
    ANDROID_PROPERTIES("getprop"),
    BATTERY_STATUS("dumpsys battery"),
    STORAGE_STATUS("df -h /data")
}
