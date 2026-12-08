package ai.hybrid.commandcenter.androidbridge

/**
 * First real bridge tool: read-only device diagnostics over the NATIVE
 * transport. Returns only measured values with their measurement time.
 */
class DeviceDiagnosticsTool(private val inspector: DeviceInspector) : VerifiableBridgeTool {
    override val id: String = "device.diagnostics"
    override val capability: BridgeCapability = BridgeCapability.DEVICE_DIAGNOSTICS
    override val risk: ActionRisk = ActionRisk.READ_ONLY
    override val supportedTransports: Set<BridgeTransport> = setOf(BridgeTransport.NATIVE)
    override val agentDescription: String = "Измеряет состояние батареи, памяти, накопителя, температуры и сети телефона."
    override val agentInputSchema: String = """{"type":"object","properties":{},"additionalProperties":false}"""
    override fun validateAgentArguments(arguments: Map<String, String>): String? =
        if (arguments.isEmpty()) null else "device.diagnostics не принимает аргументы."

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult {
        val diagnostics = inspector.diagnostics()
        return BridgeResult(
            success = true,
            transport = transport,
            message = "Диагностика устройства измерена.",
            data = buildMap {
                diagnostics.batteryPercent?.let { put("battery_percent", it.toString()) }
                diagnostics.charging?.let { put("charging", it.toString()) }
                diagnostics.ramFreeBytes?.let { put("ram_free_bytes", it.toString()) }
                diagnostics.ramTotalBytes?.let { put("ram_total_bytes", it.toString()) }
                // Some JVM/emulator test environments cannot report StatFs totals.
                // Omit unavailable measurements rather than serialising 0 as a real value.
                if (diagnostics.storageTotalBytes > 0L &&
                    diagnostics.storageFreeBytes in 0L..diagnostics.storageTotalBytes
                ) {
                    put("storage_free_bytes", diagnostics.storageFreeBytes.toString())
                    put("storage_total_bytes", diagnostics.storageTotalBytes.toString())
                } else {
                    put("storage_status", "Недоступно")
                }
                put("thermal", diagnostics.thermalLabel)
                put("network", diagnostics.networkLabel)
                put("measured_at_epoch_ms", diagnostics.measuredAtEpochMillis.toString())
            }
        )
    }

    /** Postconditions: a measurement timestamp exists and storage figures are sane. */
    override suspend fun verify(request: BridgeRequest, result: BridgeResult): VerifiableBridgeTool.Verification {
        val measuredAt = result.data["measured_at_epoch_ms"]?.toLongOrNull()
            ?: return VerifiableBridgeTool.Verification.Failed("Нет отметки времени измерения.")
        if (measuredAt <= 0L || measuredAt > System.currentTimeMillis() + 60_000) {
            return VerifiableBridgeTool.Verification.Failed("Отметка времени измерения недостоверна.")
        }
        val freeValue = result.data["storage_free_bytes"]
        val totalValue = result.data["storage_total_bytes"]
        // Storage is optional on hosts where the OS does not expose a usable StatFs sample.
        if (freeValue == null && totalValue == null) return VerifiableBridgeTool.Verification.Passed
        val free = freeValue?.toLongOrNull() ?: -1L
        val total = totalValue?.toLongOrNull() ?: -1L
        if (free < 0L || total <= 0L || free > total) {
            return VerifiableBridgeTool.Verification.Failed("Показатели накопителя противоречивы.")
        }
        return VerifiableBridgeTool.Verification.Passed
    }
}
