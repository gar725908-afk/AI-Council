package ai.hybrid.commandcenter.mesh

/** A deterministic ESS ranking over authenticated, recently advertised peer data. */
object MeshEss {
    /** Chooses an eligible executor; local policy is still rechecked by the executor before work starts. */
    fun select(
        sessions: Collection<SessionInfo>,
        op: MeshOp,
        promptChars: Int,
        nowMs: Long
    ): SessionInfo? = rank(sessions, op, promptChars, nowMs).firstOrNull()

    /** Ordered candidates let the caller fail over without bypassing the same policy checks. */
    fun rank(
        sessions: Collection<SessionInfo>,
        op: MeshOp,
        promptChars: Int,
        nowMs: Long
    ): List<SessionInfo> = sessions
        .asSequence()
        .filter { eligible(it, op, promptChars, nowMs) }
        .sortedWith(compareByDescending<SessionInfo> { score(it, op) }.thenBy { it.fingerprint })
        .toList()

    private fun eligible(session: SessionInfo, op: MeshOp, promptChars: Int, nowMs: Long): Boolean {
        val manifest = session.manifest ?: return false
        if (manifest.expiresAtMs <= nowMs || op !in manifest.operations || "node_api" !in manifest.services) return false
        if (op == MeshOp.NODE_STATUS) return true
        if (manifest.consentRevision != MeshPolicy.CONSENT_VERSION || "compute" !in manifest.services) return false
        if (manifest.maxConcurrent <= 0 || manifest.maxOutputChars <= 0) return false
        if (op == MeshOp.INFERENCE_RUN && promptChars > manifest.maxPromptChars) return false

        val status = session.capabilities ?: return false
        if (!status.optBoolean("acceptsTasks", false)) return false
        if (status.optInt("runningTasks", 0) >= manifest.maxConcurrent) return false
        val profile = runCatching { MeshProfile.valueOf(status.optString("profile")) }.getOrNull() ?: return false
        if (profile == MeshProfile.OFF) return false
        val policy = MeshPolicy.of(profile)
        val thermal = status.optInt("thermal", Int.MAX_VALUE)
        if (thermal > policy.maxThermalStatus) return false
        val battery = (status.opt("battery") as? Number)?.toInt()
        val charging = status.optBoolean("charging", false)
        val onWifi = status.optBoolean("onWifi", false)
        if (policy.onlyCharging && !charging) return false
        if (policy.onlyWifi && !onWifi) return false
        if (battery != null && !charging && battery < policy.minBattery) return false
        val ram = status.optLong("ramFreeMb", -1)
        val requiredRamMb = if (op == MeshOp.INFERENCE_RUN) MIN_INFERENCE_RAM_MB else MIN_RUNTIME_RAM_MB
        if (ram < requiredRamMb) return false
        if (op == MeshOp.INFERENCE_RUN) {
            val core = status.optString("core").trim()
            if (core.isEmpty() || core.contains("не подключено", ignoreCase = true) || core.contains("не выбрана", ignoreCase = true)) return false
        }
        return true
    }

    private fun score(session: SessionInfo, op: MeshOp): Long {
        val status = session.capabilities ?: return Long.MIN_VALUE
        val cores = status.optInt("cores", 0).coerceIn(0, 256)
        val ram = status.optLong("ramFreeMb", 0).coerceIn(0, 1_000_000)
        val battery = (status.opt("battery") as? Number)?.toInt()?.coerceIn(0, 100) ?: 0
        val chargingBonus = if (status.optBoolean("charging", false)) 100 else 0
        val thermal = status.optInt("thermal", 0).coerceIn(0, 10)
        val rttPenalty = (session.rttMs ?: 2_000).coerceIn(0, 2_000) / 5
        val runtimeBonus = if (op == MeshOp.INFERENCE_RUN) 100 else 0
        return cores * 100L + ram.coerceAtMost(8_192) / 8 + battery + chargingBonus + runtimeBonus - thermal * 200L - rttPenalty
    }

    private const val MIN_INFERENCE_RAM_MB = 512L
    private const val MIN_RUNTIME_RAM_MB = 256L
}
