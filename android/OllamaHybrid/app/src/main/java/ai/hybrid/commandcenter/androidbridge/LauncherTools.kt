package ai.hybrid.commandcenter.androidbridge

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun launcherIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

class ListLaunchableAppsTool(private val context: Context) : AndroidBridgeTool {
    override val id = "apps.list"
    override val capability = BridgeCapability.PACKAGE_METADATA
    override val risk = ActionRisk.READ_ONLY
    override val supportedTransports = setOf(BridgeTransport.NATIVE)
    override val agentDescription = "Перечисляет приложения с иконками запуска, их названия и Android package ID."
    override val agentInputSchema = """{"type":"object","additionalProperties":false}"""

    override fun validateAgentArguments(arguments: Map<String, String>): String? =
        if (arguments.isEmpty()) null else "apps.list не принимает аргументы."

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult =
        withContext(Dispatchers.IO) {
            val packages = context.packageManager
            val apps = packages.queryIntentActivities(launcherIntent(), 0)
                .distinctBy { it.activityInfo.packageName }
                .map { it.loadLabel(packages).toString() to it.activityInfo.packageName }
                .sortedBy { it.first.lowercase() }
            val result = JSONArray()
            for ((name, packageId) in apps) result.put(JSONObject().put("name", name).put("package_id", packageId))
            BridgeResult(true, transport, "Приложений для запуска: ${apps.size}.", mapOf("apps" to result.toString()))
        }
}

class OpenLaunchableAppTool(private val context: Context) : AndroidBridgeTool {
    override val id = "apps.open"
    override val capability = BridgeCapability.APP_LAUNCH
    override val risk = ActionRisk.REVERSIBLE
    override val supportedTransports = setOf(BridgeTransport.NATIVE)
    override val agentDescription = "Открывает установленное приложение по Android package ID из apps.list."
    override val agentInputSchema = """{"type":"object","properties":{"package_id":{"type":"string"}},"required":["package_id"],"additionalProperties":false}"""

    override fun validateAgentArguments(arguments: Map<String, String>): String? =
        if (arguments.keys == setOf("package_id") && !arguments["package_id"].isNullOrBlank()) null
        else "Укажите package_id из apps.list."

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult =
        withContext(Dispatchers.Main) {
            val packageId = request.arguments["package_id"]
                ?: return@withContext BridgeResult(false, transport, "Укажите package_id.", errorCode = "E_ARGUMENT")
            val intent = launcherIntent().setPackage(packageId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                BridgeResult(true, transport, "Запрос на открытие приложения передан Android.", mapOf("package_id" to packageId))
            } catch (_: ActivityNotFoundException) {
                BridgeResult(false, transport, "У приложения нет доступного экрана запуска.", errorCode = "E_APP_NOT_FOUND")
            } catch (_: SecurityException) {
                BridgeResult(false, transport, "Android отклонил запуск приложения.", errorCode = "E_PERMISSION")
            }
        }
}
