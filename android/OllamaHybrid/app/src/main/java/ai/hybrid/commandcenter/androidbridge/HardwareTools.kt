package ai.hybrid.commandcenter.androidbridge

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/**
 * Native flashlight controller. The model supplies only a boolean intent;
 * Android permission state, hardware selection and torch result are host-owned.
 */
class FlashlightTool(private val context: Context) : VerifiableBridgeTool {
    override val id: String = "hardware.flashlight.set"
    override val capability: BridgeCapability = BridgeCapability.HARDWARE_CONTROL
    override val risk: ActionRisk = ActionRisk.REVERSIBLE
    override val supportedTransports: Set<BridgeTransport> = setOf(BridgeTransport.NATIVE)
    override val agentDescription: String = "Включает или выключает фонарик телефона и проверяет фактическое состояние Android."
    override val agentInputSchema: String = """{"type":"object","properties":{"enabled":{"type":"boolean"}},"required":["enabled"],"additionalProperties":false}"""
    override fun validateAgentArguments(arguments: Map<String, String>): String? =
        if (arguments.keys == setOf("enabled") && arguments["enabled"] in setOf("true", "false")) null
        else "hardware.flashlight.set ожидает ровно enabled=true или enabled=false."

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult =
        withContext(Dispatchers.IO) {
            val enabled = request.arguments["enabled"]?.toBooleanStrictOrNull()
                ?: return@withContext failure(transport, "Аргумент enabled должен быть true или false.", "E_ARGUMENT")

            val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: return@withContext failure(transport, "CameraManager недоступен.", "E_CAMERA_SERVICE")

            val cameraId = try {
                manager.cameraIdList.firstOrNull { id ->
                    manager.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }
            } catch (error: SecurityException) {
                return@withContext failure(transport, "Android отклонил доступ к фонарику: " + error.localizedMessage.orEmpty(), "E_SECURITY")
            } catch (error: CameraAccessException) {
                return@withContext failure(
                    transport,
                    "Android не предоставил доступ к камере: " + (error.message ?: "CameraAccessException"),
                    "E_CAMERA_ACCESS"
                )
            } ?: return@withContext failure(transport, "На устройстве нет доступной вспышки.", "E_NO_FLASH")

            val latch = CountDownLatch(1)
            val observed = AtomicReference<Boolean?>(null)
            val callback = object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(id: String, torchEnabled: Boolean) {
                    if (id == cameraId && torchEnabled == enabled) {
                        observed.set(torchEnabled)
                        latch.countDown()
                    }
                }
            }

            try {
                manager.registerTorchCallback(callback, Handler(Looper.getMainLooper()))
                manager.setTorchMode(cameraId, enabled)
                val callbackReceived = runInterruptible { latch.await(4, TimeUnit.SECONDS) }
                val actual = observed.get()
                if (!callbackReceived || actual != enabled) {
                    failure(transport, "Android не подтвердил состояние вспышки.", "E_TORCH_UNVERIFIED")
                } else {
                    BridgeResult(
                        success = true,
                        transport = transport,
                        message = if (actual == true) "Фонарик включён; состояние подтверждено Android." else "Фонарик выключен; состояние подтверждено Android.",
                        data = mapOf("enabled" to actual.toString(), "camera_id" to cameraId)
                    )
                }
            } catch (error: SecurityException) {
                failure(transport, "Android отклонил доступ к фонарику: " + (error.message ?: "SecurityException"), "E_SECURITY")
            } catch (error: CameraAccessException) {
                failure(transport, "Не удалось изменить состояние фонарика: " + (error.message ?: "CameraAccessException"), "E_CAMERA_ACCESS")
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                failure(transport, "Ожидание подтверждения фонарика было прервано.", "E_INTERRUPTED")
            } finally {
                runCatching { manager.unregisterTorchCallback(callback) }
            }
        }

    override suspend fun verify(
        request: BridgeRequest,
        result: BridgeResult
    ): VerifiableBridgeTool.Verification {
        val expected = request.arguments["enabled"]
        val actual = result.data["enabled"]
        return if (expected == actual && actual in setOf("true", "false")) {
            VerifiableBridgeTool.Verification.Passed
        } else {
            VerifiableBridgeTool.Verification.Failed("Состояние фонарика не совпало с запрошенным.")
        }
    }

    private fun failure(transport: BridgeTransport, message: String, code: String) =
        BridgeResult(false, transport, message, errorCode = code)
}

/** Controls media volume using the local Android audio service. */
class MediaVolumeTool(private val context: Context) : AndroidBridgeTool {
    override val id = "hardware.media_volume"
    override val capability = BridgeCapability.HARDWARE_CONTROL
    override val risk = ActionRisk.REVERSIBLE
    override val supportedTransports = setOf(BridgeTransport.NATIVE)
    override val agentDescription = "Читает громкость мультимедиа или устанавливает её в процентах. Без процента только читает."
    override val agentInputSchema = """{"type":"object","properties":{"percent":{"type":"integer","minimum":0,"maximum":100}},"additionalProperties":false}"""

    override fun validateAgentArguments(arguments: Map<String, String>): String? {
        if (arguments.isEmpty()) return null
        val percent = arguments["percent"]?.toIntOrNull()
        return if (arguments.keys == setOf("percent") && percent != null && percent in 0..100) null
        else "Укажите целое число percent от 0 до 100."
    }

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult {
        validateAgentArguments(request.arguments)?.let { return BridgeResult(false, transport, it, errorCode = "E_ARGUMENT") }
        val manager = context.getSystemService(AudioManager::class.java)
            ?: return BridgeResult(false, transport, "AudioManager недоступен.", errorCode = "E_AUDIO_SERVICE")
        val stream = AudioManager.STREAM_MUSIC
        val max = manager.getStreamMaxVolume(stream)
        val min = if (android.os.Build.VERSION.SDK_INT >= 28) manager.getStreamMinVolume(stream) else 0
        val requested = request.arguments["percent"]?.toIntOrNull()?.let { min + ((max - min) * it + 50) / 100 }
        try {
            if (requested != null) manager.setStreamVolume(stream, requested, 0)
        } catch (error: SecurityException) {
            return BridgeResult(false, transport, "Android отклонил изменение громкости: " + error.localizedMessage.orEmpty(), errorCode = "E_SECURITY")
        }
        val actual = manager.getStreamVolume(stream)
        return BridgeResult(
            success = requested == null || requested == actual,
            transport = transport,
            message = if (requested != null && requested != actual) {
                "Android оставил громкость на $actual из $max. Запрошено: $requested."
            } else {
                "Громкость мультимедиа: $actual из $max."
            },
            data = mapOf("level" to actual.toString(), "min" to min.toString(), "max" to max.toString()),
            errorCode = if (requested == null || requested == actual) null else "E_VOLUME_UNVERIFIED"
        )
    }
}
