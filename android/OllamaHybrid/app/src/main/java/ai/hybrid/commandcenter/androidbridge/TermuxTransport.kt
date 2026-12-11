package ai.hybrid.commandcenter.androidbridge

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Official Termux RUN_COMMAND API. Termux:Tasker and an external connector are not required. */
object TermuxTransport {
    const val PACKAGE = "com.termux"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    private val pending = ConcurrentHashMap<String, CompletableDeferred<RootShellExecutor.ShellOutcome>>()

    fun installed(context: Context): Boolean = runCatching {
        context.packageManager.getApplicationInfo(PACKAGE, 0)
        true
    }.getOrDefault(false)

    fun available(context: Context): Boolean = installed(context) &&
        context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    private fun supportsResults(context: Context): Boolean = runCatching {
        val info = context.packageManager.getPackageInfo(PACKAGE, 0)
        (if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()) >= 109L
    }.getOrDefault(false)

    private fun uidMarker(id: String) = "__NEXUS_UID_${id}__:"

    internal fun commandIntent(command: String, directory: String?, result: PendingIntent, id: String): Intent =
        Intent("com.termux.RUN_COMMAND")
            .setClassName(PACKAGE, "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c",
                "printf '%s%s\\n' '${uidMarker(id)}' \"$(id -u)\"\n$command"))
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", directory ?: "/data/data/com.termux/files/home")
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", result)

    suspend fun run(context: Context, command: String, directory: String?, timeoutSeconds: Long): RootShellExecutor.ShellOutcome {
        if (!supportsResults(context)) return RootShellExecutor.ShellOutcome(false, null, "",
            "Для получения результата нужен установленный Termux 0.109 или новее с API RUN_COMMAND.")
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<RootShellExecutor.ShellOutcome>()
        val callbackIntent = Intent(context, TermuxResultReceiver::class.java)
            .setData(Uri.parse("nexus-termux://result/$id"))
        val flags = PendingIntent.FLAG_ONE_SHOT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        val callback = PendingIntent.getBroadcast(context, 0, callbackIntent, flags)
        pending[id] = deferred
        return try {
            checkNotNull(context.startService(commandIntent(command, directory, callback, id))) { "Termux RunCommandService не найден." }
            if (timeoutSeconds == 0L) deferred.await()
            else withTimeoutOrNull(timeoutSeconds * 1_000L) { deferred.await() }
                ?: RootShellExecutor.ShellOutcome(false, null, "",
                    "Истекло ожидание результата Termux. RUN_COMMAND не предоставляет отмену; процесс может ещё работать.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            RootShellExecutor.ShellOutcome(false, null, "", "Termux: ${error.message ?: error.javaClass.simpleName}")
        } finally {
            pending.remove(id)
            callback.cancel()
        }
    }

    internal fun receive(intent: Intent) {
        val id = intent.data?.lastPathSegment ?: return
        pending.remove(id)?.complete(parseResult(intent.getBundleExtra("result"), uidMarker(id)))
    }

    internal fun parseResult(bundle: Bundle?, marker: String = ""): RootShellExecutor.ShellOutcome {
        if (bundle == null) return RootShellExecutor.ShellOutcome(false, null, "", "Termux вернул ответ без result.")
        val rawStdout = bundle.getString("stdout").orEmpty()
        val header = if (marker.isNotEmpty()) rawStdout.lineSequence().firstOrNull { it.startsWith(marker) } else null
        val uid = header?.removePrefix(marker)?.trim()?.toIntOrNull()
        val stdout = if (header != null) rawStdout.replaceFirst(header + "\n", "") else rawStdout
        val stderr = bundle.getString("stderr").orEmpty()
        val code = if (bundle.containsKey("exitCode")) bundle.getInt("exitCode") else null
        val err = bundle.getInt("err", 0)
        val detail = buildString {
            append("Termux exit=$code, err=$err. ")
            append(bundle.getString("errmsg").orEmpty())
            // Termux itself may limit the PendingIntent payload. Report that fact.
            for ((key, text) in listOf("stdout" to rawStdout, "stderr" to stderr)) {
                val original = bundle.get("${key}_original_length")?.toString()?.toLongOrNull()
                if (original != null && original > text.length) append(" $key: Termux передал ${text.length} из $original символов.")
            }
        }
        return RootShellExecutor.ShellOutcome(code == 0 && err <= 0, code, stdout + stderr, detail, uid, stdout, stderr)
    }
}

/** Explicit, non-exported PendingIntent target; each invocation has its own one-shot callback. */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = TermuxTransport.receive(intent)
}
