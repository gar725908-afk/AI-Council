package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.nexus.ErrorJournal
import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import ai.hybrid.commandcenter.nexus.MissionJournal
import ai.hybrid.commandcenter.androidbridge.NexusDeviceToolRuntime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

class NexusApplication : Application() {
    lateinit var missionJournal: MissionJournal
        private set

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val startupRecovery = CompletableDeferred<Result<Unit>>()
    private val _shizukuStateRevision = MutableStateFlow(0L)
    val shizukuStateRevision = _shizukuStateRevision.asStateFlow()

    private val shizukuBinderReceived = Shizuku.OnBinderReceivedListener {
        _shizukuStateRevision.value = _shizukuStateRevision.value + 1L
    }
    private val shizukuBinderDead = Shizuku.OnBinderDeadListener {
        _shizukuStateRevision.value = _shizukuStateRevision.value + 1L
    }
    private val shizukuPermissionResult = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
        if (requestCode == ai.hybrid.commandcenter.androidbridge.ShizukuTransport.PERMISSION_REQUEST_CODE) {
            _shizukuStateRevision.value = _shizukuStateRevision.value + 1L
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Device Core reacts to real Shizuku Binder and permission events rather
        // than requiring the owner to leave the screen and press Refresh manually.
        Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceived)
        Shizuku.addBinderDeadListener(shizukuBinderDead)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionResult)
        installCrashHandler()
        // The owner's chosen world (Неон-город / Космос / Аниме) before the first frame.
        runCatching { ai.hybrid.commandcenter.ui.ThemeState.load(this) }
        // Fonts/resources for PDF text extraction (Archive); cheap, one-time.
        PDFBoxResourceLoader.init(applicationContext)
        missionJournal = MissionJournal(this)
        applicationScope.launch {
            val result = runCatching {
                missionJournal.markAbandonedMissionsInterrupted()
                Unit
            }
            startupRecovery.complete(result)
        }
    }

    override fun onTerminate() {
        Shizuku.removeBinderReceivedListener(shizukuBinderReceived)
        Shizuku.removeBinderDeadListener(shizukuBinderDead)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionResult)
        super.onTerminate()
    }

    suspend fun awaitStartupRecovery(): Result<Unit> = startupRecovery.await()

    /** Local error journal; nothing leaves the device without the user sending it. */
    val errorJournal: ErrorJournal by lazy { ErrorJournal(this) }

    /** One app-scoped Android tool registry and execution gateway shared by all surfaces. */
    val deviceToolRuntime: NexusDeviceToolRuntime by lazy { NexusDeviceToolRuntime(this, missionJournal) }

    /**
     * One engine registry for the whole app: the chat and the Mesh worker share
     * the same loaded on-device model instead of mapping it twice into memory.
     */
    val engines: ai.hybrid.commandcenter.nexus.NexusEngineRegistry by lazy { ai.hybrid.commandcenter.nexus.NexusEngineRegistry(this) }

    /**
     * Records an uncaught crash before handing control to the previous handler,
     * so the app still fails visibly instead of swallowing the error.
     */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                errorJournal.recordThrowable("crash", error, BuildConfig.VERSION_NAME)
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
