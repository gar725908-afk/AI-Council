package ai.hybrid.commandcenter.androidbridge

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * System settings as typed tools (handoff section 7, capability
 * SYSTEM_SETTINGS).
 *
 * NEXUS never writes a system setting silently: reads are limited to public,
 * non-identifying values, and "changing" a setting means opening the exact
 * system screen so the user makes the change themselves. That keeps the
 * capability useful without ever acting behind the user's back.
 */
object SystemSettingsCatalog {

    /** Public, non-identifying settings that may be read. */
    enum class Readable(val id: String, val title: String, val scope: Scope, val key: String) {
        SCREEN_BRIGHTNESS("screen_brightness", "Яркость экрана", Scope.SYSTEM, Settings.System.SCREEN_BRIGHTNESS),
        SCREEN_OFF_TIMEOUT("screen_off_timeout", "Тайм-аут экрана", Scope.SYSTEM, Settings.System.SCREEN_OFF_TIMEOUT),
        AUTO_ROTATE("auto_rotate", "Автоповорот", Scope.SYSTEM, Settings.System.ACCELEROMETER_ROTATION),
        AIRPLANE_MODE("airplane_mode", "Режим полёта", Scope.GLOBAL, Settings.Global.AIRPLANE_MODE_ON),
        ADB_ENABLED("adb_enabled", "Отладка по USB", Scope.GLOBAL, Settings.Global.ADB_ENABLED),
        AUTO_TIME("auto_time", "Автоматическое время", Scope.GLOBAL, Settings.Global.AUTO_TIME);

        companion object {
            fun byId(id: String): Readable? = entries.firstOrNull { it.id == id }
        }
    }

    enum class Scope { SYSTEM, GLOBAL }

    /** System screens NEXUS may open for the user. */
    enum class Screen(val id: String, val title: String, val action: String, val appScoped: Boolean = false) {
        WIFI("wifi", "Wi-Fi", Settings.ACTION_WIFI_SETTINGS),
        BLUETOOTH("bluetooth", "Bluetooth", Settings.ACTION_BLUETOOTH_SETTINGS),
        DISPLAY("display", "Экран", Settings.ACTION_DISPLAY_SETTINGS),
        SOUND("sound", "Звук", Settings.ACTION_SOUND_SETTINGS),
        BATTERY("battery", "Батарея", Intent.ACTION_POWER_USAGE_SUMMARY),
        DATE_TIME("date_time", "Дата и время", Settings.ACTION_DATE_SETTINGS),
        LOCALE("locale", "Язык и ввод", Settings.ACTION_LOCALE_SETTINGS),
        ACCESSIBILITY("accessibility", "Спец. возможности", Settings.ACTION_ACCESSIBILITY_SETTINGS),
        APP_DETAILS("app_details", "Настройки NEXUS", Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appScoped = true);

        companion object {
            fun byId(id: String): Screen? = entries.firstOrNull { it.id == id }
        }
    }

    fun readableIds(): String = Readable.entries.joinToString(", ") { it.id }

    fun screenIds(): String = Screen.entries.joinToString(", ") { it.id }

    /** Human-readable rendering of a raw setting value. */
    fun describe(setting: Readable, raw: String?): String = when {
        raw.isNullOrBlank() -> "значение не задано системой"
        setting == Readable.AUTO_ROTATE || setting == Readable.AIRPLANE_MODE ||
            setting == Readable.ADB_ENABLED || setting == Readable.AUTO_TIME ->
            if (raw == "1") "включено" else "выключено"
        setting == Readable.SCREEN_OFF_TIMEOUT ->
            raw.toLongOrNull()?.let { (it / 1000).toString() + " с" } ?: raw
        else -> raw
    }
}

class ReadSystemSettingTool(private val context: Context) : VerifiableBridgeTool {
    override val id: String = "system.read_setting"
    override val capability: BridgeCapability = BridgeCapability.SYSTEM_SETTINGS
    override val risk: ActionRisk = ActionRisk.READ_ONLY
    override val supportedTransports: Set<BridgeTransport> = setOf(BridgeTransport.NATIVE)
    override val agentDescription: String = "Читает произвольный ключ из Settings.System, Settings.Secure или Settings.Global."
    override val agentInputSchema: String = """{"type":"object","properties":{"namespace":{"type":"string"},"key":{"type":"string"}},"required":["namespace","key"],"additionalProperties":false}"""

    override fun validateAgentArguments(arguments: Map<String, String>): String? {
        val namespace = arguments["namespace"].orEmpty()
        val key = arguments["key"].orEmpty()
        return if (arguments.keys == setOf("namespace", "key") && namespace.isNotBlank() && key.isNotBlank()) null
        else "system.read_setting ожидает namespace и key."
    }

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult {
        val namespace = request.arguments["namespace"].orEmpty()
        val key = request.arguments["key"].orEmpty()
        return try {
            val value = when (namespace.lowercase()) {
                "system" -> Settings.System.getString(context.contentResolver, key)
                "secure" -> Settings.Secure.getString(context.contentResolver, key)
                "global" -> Settings.Global.getString(context.contentResolver, key)
                else -> return BridgeResult(false, transport, "Неизвестный namespace Settings: " + namespace, errorCode = "E_NAMESPACE")
            }
            BridgeResult(
                success = true,
                transport = transport,
                message = "Settings." + namespace + "." + key + " = " + (value ?: ""),
                data = mapOf("namespace" to namespace, "key" to key, "value" to (value ?: ""))
            )
        } catch (error: SecurityException) {
            BridgeResult(false, transport, "Android запретил чтение Settings: " + (error.message ?: "permission denied"), errorCode = "E_PERMISSION")
        }
    }

    override suspend fun verify(request: BridgeRequest, result: BridgeResult): VerifiableBridgeTool.Verification =
        if (result.data["namespace"] == request.arguments["namespace"] && result.data["key"] == request.arguments["key"]) {
            VerifiableBridgeTool.Verification.Passed
        } else {
            VerifiableBridgeTool.Verification.Failed("Прочитана не та настройка.")
        }
}

class OpenSettingsScreenTool(private val context: Context) : AndroidBridgeTool {
    override val id: String = "system.open_screen"
    override val capability: BridgeCapability = BridgeCapability.SYSTEM_SETTINGS
    override val risk: ActionRisk = ActionRisk.SENSITIVE
    override val supportedTransports: Set<BridgeTransport> = setOf(BridgeTransport.NATIVE)
    override val agentDescription: String = "Запускает Android activity по заданному action; может передать data URI."
    override val agentInputSchema: String = """{"type":"object","properties":{"action":{"type":"string"},"data":{"type":"string"}},"required":["action"],"additionalProperties":false}"""

    override fun validateAgentArguments(arguments: Map<String, String>): String? {
        val action = arguments["action"].orEmpty()
        return if (action.isNotBlank() && arguments.keys.all { it == "action" || it == "data" }) null
        else "system.open_screen ожидает action и необязательный data URI."
    }

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult {
        val action = request.arguments["action"].orEmpty()
        val data = request.arguments["data"].orEmpty()
        return runCatching {
            val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (data.isNotBlank()) intent.data = Uri.parse(data)
            context.startActivity(intent)
            BridgeResult(true, transport, "Android принял Intent action=" + action, data = mapOf("action" to action, "data" to data))
        }.getOrElse { error ->
            BridgeResult(false, transport, "Android не выполнил Intent: " + (error.message ?: error.javaClass.simpleName), errorCode = "E_INTENT")
        }
    }
}
}
