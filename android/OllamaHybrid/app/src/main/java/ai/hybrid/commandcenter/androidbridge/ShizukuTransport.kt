package ai.hybrid.commandcenter.androidbridge

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import java.nio.channels.Channels
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import rikka.shizuku.Shizuku

/**
 * Shizuku transport. Its privilege is measured, never inferred from installation:
 * UID 2000 is ADB shell; UID 0 is root. Commands report the service's actual UID.
 */
object ShizukuTransport {

    enum class State {
        NOT_INSTALLED, SERVICE_NOT_RUNNING, PERMISSION_REQUIRED, READY,
        VERSION_TOO_OLD, UNKNOWN_IDENTITY
    }

    enum class AccessLevel { ADB_SHELL, ROOT, UNKNOWN }

    data class Status(val state: State, val detail: String, val serverUid: Int? = null) {
        val usable: Boolean get() = state == State.READY
        val accessLevel: AccessLevel get() = when (serverUid) {
            0 -> AccessLevel.ROOT
            null -> AccessLevel.UNKNOWN
            else -> AccessLevel.ADB_SHELL
        }
        val transport: BridgeTransport? get() = when (accessLevel) {
            AccessLevel.ROOT -> BridgeTransport.SHIZUKU_ROOT
            AccessLevel.ADB_SHELL -> BridgeTransport.SHIZUKU_ADB
            AccessLevel.UNKNOWN -> BridgeTransport.SHIZUKU_ADB
        }
        val privilege: BridgePrivilege? get() = when (accessLevel) {
            AccessLevel.ROOT -> BridgePrivilege.SHIZUKU_ROOT
            AccessLevel.ADB_SHELL -> BridgePrivilege.SHIZUKU_ADB
            AccessLevel.UNKNOWN -> BridgePrivilege.SHIZUKU_ADB
        }
    }

    const val PERMISSION_REQUEST_CODE = 7301
    const val MANAGER_PACKAGE = "moe.shizuku.privileged.api"
    const val DOWNLOAD_URL = "https://shizuku.rikka.app/download/"
    private const val MIN_SUPPORTED_API = 11
    private const val SERVICE_VERSION = 4

    fun openManager(context: Context): Boolean = runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(MANAGER_PACKAGE)
            ?: Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_URL))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    /** Pure mapping of observed facts to a state, so every branch is testable. */
    fun classify(
        appInstalled: Boolean,
        binderAlive: Boolean,
        preV11: Boolean,
        permissionGranted: Boolean,
        serverUid: Int? = null
    ): Status = when {
        !appInstalled -> Status(State.NOT_INSTALLED,
            "Приложение Shizuku не установлено. Без него ADB/Root-транспорт недоступен.")
        !binderAlive -> Status(State.SERVICE_NOT_RUNNING,
            "Shizuku установлен, но служба не запущена. Запустите её в приложении Shizuku.")
        preV11 -> Status(State.VERSION_TOO_OLD,
            "Версия Shizuku слишком старая: нужен Binder API $MIN_SUPPORTED_API или новее.")
        !permissionGranted -> Status(State.PERMISSION_REQUIRED,
            "Служба работает, но NEXUS ещё не получил разрешение Shizuku.")
        serverUid == 0 -> Status(State.READY,
            "Shizuku запущен с Root: UID 0.", serverUid)
        else -> Status(State.READY,
            "Shizuku доступен с непривилегированным UID ${serverUid}. Это не Root; полномочия определяет Android.", serverUid)
    }

    /** Reads the real server identity from Shizuku after binder and permission checks. */
    fun status(appInstalled: Boolean): Status {
        if (!appInstalled) return classify(false, false, false, false)
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) return classify(true, false, false, false)
        val preV11 = runCatching { Shizuku.isPreV11() }.getOrDefault(false)
        if (preV11) return classify(true, true, true, false)
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) return classify(true, true, false, false)
        val uid = runCatching { Shizuku.getUid() }.getOrNull()
        return classify(true, true, false, true, uid)
    }

    /** Returns null when the system permission dialog was successfully requested. */
    fun requestPermission(): String? = try {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            "Binder Shizuku сейчас не подключён. Сначала запустите службу в Shizuku."
        } else if (runCatching { Shizuku.isPreV11() }.getOrDefault(true)) {
            "Эта версия Shizuku API не поддерживается приложением."
        } else {
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            null
        }
    } catch (error: Throwable) {
        "Не удалось запросить разрешение Shizuku: " +
            (error.message ?: error.javaClass.simpleName)
    }

    /**
     * Executes arbitrary shell text using the UID granted by Shizuku.
     * The UserService reports its actual UID; it must match Shizuku.getUid().
     */
    fun run(
        context: Context,
        commandLine: String,
        timeoutSeconds: Long = 0,
        requiredUid: Int = -1
    ): RootShellExecutor.ShellOutcome {
        val normalized = commandLine.trim()
        if (normalized.isEmpty() || normalized.any { it.code == 0 }
        ) {
            return RootShellExecutor.ShellOutcome(false, null, "", "Недопустимая Shell-команда.")
        }
        val current = status(appInstalled = true)
        if (!current.usable) {
            return RootShellExecutor.ShellOutcome(false, null, "", current.detail)
        }
        val expectedUid = current.serverUid
        val bounded = timeoutSeconds.coerceAtLeast(0L).coerceAtMost(RootShellExecutor.MAX_TIMEOUT_SECONDS)
        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, NexusPrivilegedService::class.java.name)
        )
            .daemon(false)
            .tag("nexus-shell-${UUID.randomUUID()}")
            .processNameSuffix("nexus-privileged")
            .debuggable(false)
            .version(SERVICE_VERSION)

        val latch = CountDownLatch(1)
        var service: INexusPrivilegedService? = null
        var bindError: String? = "Привилегированная служба не поднялась."
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder != null && binder.pingBinder()) {
                    service = INexusPrivilegedService.Stub.asInterface(binder)
                    bindError = null
                } else {
                    bindError = "Привилегированная служба вернула мёртвый Binder."
                }
                latch.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
                bindError = "Соединение с Shizuku прервано."
                latch.countDown()
            }
            override fun onNullBinding(name: ComponentName?) { latch.countDown() }
            override fun onBindingDied(name: ComponentName?) { onServiceDisconnected(name) }
        }

        return try {
            Shizuku.bindUserService(args, connection)
            // This bounds connection establishment only; commands have no default deadline.
            if (!latch.await(30, TimeUnit.SECONDS)) return RootShellExecutor.ShellOutcome(
                false, null, "", "Shizuku не подключил UserService за 30 с. Проверьте запущенную службу.")
            val remote = service
                ?: return RootShellExecutor.ShellOutcome(false, null, "", bindError.orEmpty())
            val reply = ParcelFileDescriptor.AutoCloseInputStream(remote.runCommandStream(normalized, bounded, requiredUid)).use { input ->
                // Interruptible channel read lets cancellation close the pipe and unbind the service.
                Channels.newReader(input.channel, Charsets.UTF_8.newDecoder(), -1).use { it.readText() }
            }
            val outcome = NexusPrivilegedService.parseReply(reply)
            if (expectedUid != null && outcome.uid != null && outcome.uid != expectedUid) {
                outcome.copy(success = false,
                    detail = "UID UserService (${outcome.uid}) не совпадает с UID Shizuku (${expectedUid}).")
            } else outcome
        } catch (cancelled: InterruptedException) {
            throw cancelled
        } catch (error: Throwable) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Shizuku command cancelled")
            RootShellExecutor.ShellOutcome(false, null, "",
                "Shizuku не выполнил команду: " + (error.message ?: error.javaClass.simpleName))
        } finally {
            runCatching { service?.cancelCommand() }
            runCatching { Shizuku.unbindUserService(args, connection, true) }
        }
    }
}
