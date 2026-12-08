package ai.hybrid.commandcenter.androidbridge

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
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

            if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                return@withContext failure(transport, "Не выдано разрешение CAMERA. Включите его в Device Core.", "E_PERMISSION")
            }

            val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: return@withContext failure(transport, "CameraManager недоступен.", "E_CAMERA_SERVICE")

            val cameraId = try {
                manager.cameraIdList.firstOrNull { id ->
                    manager.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }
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
                val callbackReceived = latch.await(2_500, TimeUnit.MILLISECONDS)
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
