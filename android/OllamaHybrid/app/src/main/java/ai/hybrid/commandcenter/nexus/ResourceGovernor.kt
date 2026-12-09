package ai.hybrid.commandcenter.nexus

/**
 * Compatibility facade retained for diagnostics and older call sites.
 * Device measurements are not used by NEXUS to deny or postpone AI work.
 */
object ResourceGovernor {
    enum class Workload { REMOTE_REQUEST, LOCAL_INFERENCE, MODEL_DOWNLOAD }

    sealed class Verdict {
        object Allow : Verdict()
        data class Warn(val reason: String) : Verdict()
        data class Deny(val reason: String) : Verdict()
    }

    @Suppress("UNUSED_PARAMETER")
    fun evaluate(
        workload: Workload,
        batteryPercent: Int?,
        charging: Boolean?,
        thermalStatus: Int?,
        ramFreeBytes: Long?
    ): Verdict = Verdict.Allow
}
