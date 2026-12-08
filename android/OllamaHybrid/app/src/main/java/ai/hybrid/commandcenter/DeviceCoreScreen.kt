package ai.hybrid.commandcenter

import android.Manifest
import android.content.pm.PackageManager
import ai.hybrid.commandcenter.androidbridge.AgentToolOrigin
import ai.hybrid.commandcenter.androidbridge.AgentToolProposal
import ai.hybrid.commandcenter.androidbridge.AgentToolSubmission
import ai.hybrid.commandcenter.androidbridge.BridgeAuditEntry
import ai.hybrid.commandcenter.androidbridge.BridgeGateway
import ai.hybrid.commandcenter.androidbridge.BridgeRequest
import ai.hybrid.commandcenter.androidbridge.BridgeToolRegistry
import ai.hybrid.commandcenter.androidbridge.BridgeTransport
import ai.hybrid.commandcenter.androidbridge.CapabilityAvailability
import ai.hybrid.commandcenter.androidbridge.CapabilityMatrix
import ai.hybrid.commandcenter.androidbridge.CapabilityState
import ai.hybrid.commandcenter.androidbridge.DeviceDiagnostics
import ai.hybrid.commandcenter.androidbridge.DeviceDiagnosticsTool
import ai.hybrid.commandcenter.androidbridge.DeviceInspector
import ai.hybrid.commandcenter.androidbridge.GatewayOutcome
import ai.hybrid.commandcenter.androidbridge.GitHubProposeFixTool
import ai.hybrid.commandcenter.androidbridge.GitHubReadFileTool
import ai.hybrid.commandcenter.androidbridge.ApprovalGrant
import ai.hybrid.commandcenter.androidbridge.PermissionCatalog
import ai.hybrid.commandcenter.androidbridge.NexusAccessibilityService
import ai.hybrid.commandcenter.androidbridge.PrivilegedDiagnosticsTool
import ai.hybrid.commandcenter.androidbridge.ReadScreenTool
import ai.hybrid.commandcenter.androidbridge.ScreenCaptureGrant
import ai.hybrid.commandcenter.androidbridge.OpenSettingsScreenTool
import ai.hybrid.commandcenter.androidbridge.ReadSystemSettingTool
import ai.hybrid.commandcenter.androidbridge.ScreenCaptureTool
import ai.hybrid.commandcenter.androidbridge.SystemSettingsCatalog
import ai.hybrid.commandcenter.androidbridge.ShizukuTransport
import ai.hybrid.commandcenter.ui.Cyber
import ai.hybrid.commandcenter.ui.ThemeState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.app.Activity
import ai.hybrid.commandcenter.androidbridge.TapElementTool
import ai.hybrid.commandcenter.androidbridge.RootShellExecutor
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import ai.hybrid.commandcenter.androidbridge.RootAccessProbe
import android.os.Build
import android.os.Environment
import ai.hybrid.commandcenter.androidbridge.RootProbeResult
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.UUID
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Void: Color get() = ai.hybrid.commandcenter.ui.Cyber.Void
private val SurfaceDeep: Color get() = Cyber.Night
private val SurfaceRaised: Color get() = Cyber.Panel
// Device Core uses the quieter titanium / champagne / teal palette from the approved redesign.
private val Cyan: Color get() = if (ThemeState.theme.isLight) Color(0xFF876B3E) else Color(0xFFC8AE78)
private val Violet: Color get() = if (ThemeState.theme.isLight) Color(0xFF477B77) else Color(0xFF78AAA4)
private val SignalGreen: Color get() = if (ThemeState.theme.isLight) Color(0xFF246B45) else Color(0xFF6FAE91)
private val SignalAmber: Color get() = if (ThemeState.theme.isLight) Color(0xFF86540A) else Color(0xFFD4AD70)
private val SignalRed: Color get() = if (ThemeState.theme.isLight) Color(0xFFB3261E) else Color(0xFFD18484)
private val PrimaryText: Color get() = ai.hybrid.commandcenter.ui.Cyber.Text
private val SecondaryText: Color get() = ai.hybrid.commandcenter.ui.Cyber.TextDim

/**
 * Device Core / NEXUS Bridge: real measured device state and an honest
 * capability matrix. Every value shown here comes from an actual Android API
 * call with its measurement time; nothing is decorative.
 */
@Composable
fun DeviceCoreScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val nexusApp = remember(context) { context.applicationContext as NexusApplication }
    val deviceRuntime = remember(nexusApp) { nexusApp.deviceToolRuntime }
    val shizukuStateRevision by nexusApp.shizukuStateRevision.collectAsState()
    val inspector = deviceRuntime.inspector
    val scope = rememberCoroutineScope()

    var diagnostics by remember { mutableStateOf<DeviceDiagnostics?>(null) }
    var persistentAutonomyEnabled by remember(deviceRuntime) {
        mutableStateOf(deviceRuntime.autonomyStore.isEnabled())
    }
    var rootResult by remember { mutableStateOf(deviceRuntime.rootProbeResult) }
    var rootProbeAttempted by remember { mutableStateOf(deviceRuntime.rootProbeResult != null) }
    var rootProbing by remember { mutableStateOf(false) }
    var capabilityStates by remember { mutableStateOf<List<CapabilityState>>(emptyList()) }
    var shizukuInstalled by remember { mutableStateOf(false) }
    var shizukuActionMessage by remember { mutableStateOf<String?>(null) }
    var measuredAtLabel by remember { mutableStateOf("—") }
    var gatewayResult by remember { mutableStateOf<String?>(null) }
    var gatewayData by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var gatewayRunning by remember { mutableStateOf(false) }
    var auditTrail by remember { mutableStateOf<List<BridgeAuditEntry>>(emptyList()) }
    var settingsOutcome by remember { mutableStateOf<String?>(null) }
    var settingsRunning by remember { mutableStateOf(false) }
    var captureOutcome by remember { mutableStateOf<String?>(null) }
    var captureRunning by remember { mutableStateOf(false) }
    fun runCapture() {
        captureRunning = true
        val requestId = UUID.randomUUID().toString()
        scope.launch {
            val journal = (context.applicationContext as NexusApplication).missionJournal
            val outcome = withContext(Dispatchers.IO) {
                val inputs = inspector.capabilityInputs(
                    rootProbeAttempted = rootProbeAttempted,
                    rootConfirmed = rootResult?.available == true
                )
                deviceRuntime.gateway.execute(
                    request = BridgeRequest(
                        requestId = requestId,
                        toolId = "ui.capture_screen",
                        approval = ApprovalGrant(requestId, "ui.capture_screen", System.currentTimeMillis())
                    ),
                    snapshot = CapabilityMatrix.snapshot(inputs, System.currentTimeMillis()),
                    availableTransports = setOf(BridgeTransport.NATIVE),
                    initiator = "user"
                )
            }
            captureOutcome = when (outcome) {
                is GatewayOutcome.Success ->
                    "✓ " + outcome.result.message + " (" +
                        outcome.result.data["width"] + "×" + outcome.result.data["height"] + ")"
                is GatewayOutcome.Denied -> "Отклонено (" + outcome.stage + "): " + outcome.reason
                is GatewayOutcome.Failed -> "Ошибка (" + outcome.stage + "): " + outcome.reason
            }
            auditTrail = withContext(Dispatchers.IO) { journal.getRecentToolAudit(5) }
            captureRunning = false
        }
    }

    val captureConsent = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            ScreenCaptureGrant.store(result.resultCode, result.data)
            runCapture()
        } else {
            captureOutcome = "Система не выдала согласие на снимок экрана."
        }
    }

    var uiTapTarget by remember { mutableStateOf("") }
    var uiArmed by remember { mutableStateOf(false) }
    var uiRequestId by remember { mutableStateOf("") }
    var uiOutcome by remember { mutableStateOf<String?>(null) }
    var uiRunning by remember { mutableStateOf(false) }
    var privilegedCommand by remember { mutableStateOf(RootShellExecutor.PrivilegedCommand.PROCESS_LIST) }
    var privilegedArmed by remember { mutableStateOf(false) }
    var privilegedRequestId by remember { mutableStateOf("") }
    var privilegedOutcome by remember { mutableStateOf<String?>(null) }
    var privilegedRunning by remember { mutableStateOf(false) }

    fun refresh() {
        scope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val diag = inspector.diagnostics()
                val inputs = inspector.capabilityInputs(
                    rootProbeAttempted = rootProbeAttempted,
                    rootConfirmed = rootResult?.available == true
                )
                Triple(diag, CapabilityMatrix.derive(inputs), inputs.shizukuInstalled)
            }
            diagnostics = snapshot.first
            capabilityStates = snapshot.second
            shizukuInstalled = snapshot.third
            measuredAtLabel = timeLabel(snapshot.first.measuredAtEpochMillis)
        }
    }

    val cameraPermissionRequest = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refresh() }
    val runtimePermissionRequest = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refresh() }

    LaunchedEffect(shizukuStateRevision) { refresh() }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {

        item {
            SectionCard(title = "Управление устройством", accent = Cyan) {
                val available = capabilityStates.count {
                    it.availability == CapabilityAvailability.AVAILABLE
                }
                val capabilityCount = capabilityStates.size
                Text(
                    if (capabilityCount == 0) "Проверяю системные возможности…"
                    else "$available из $capabilityCount возможностей доступны",
                    color = PrimaryText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Accessibility: " + if (NexusAccessibilityService.isRunning()) "подключён" else "не включён",
                    color = if (NexusAccessibilityService.isRunning()) SignalGreen else SecondaryText,
                    fontSize = 12.sp
                )
                Text(
                    "Root: " + when {
                        rootProbing -> "проверка"
                        rootResult == null -> "не проверялся"
                        rootResult?.available == true -> "подтверждён"
                        else -> "недоступен"
                    },
                    color = if (rootResult?.available == true) SignalGreen else SecondaryText,
                    fontSize = 12.sp
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Последняя проверка · $measuredAtLabel", color = SecondaryText, fontSize = 10.sp)
                    OutlinedButton(
                        onClick = { refresh() },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)
                    ) { Text("Обновить", fontSize = 12.sp) }
                }
            }
        }

        item {
            SectionCard(title = "Автономная работа ИИ", accent = Violet) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Постоянное доверие владельца",
                            color = PrimaryText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Один раз разрешает NEXUS самостоятельно запускать все зарегистрированные инструменты, включая действия с повышенным риском, без повторных подтверждений внутри приложения.",
                            color = SecondaryText,
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = persistentAutonomyEnabled,
                        onCheckedChange = { enabled ->
                            deviceRuntime.autonomyStore.setEnabled(enabled)
                            persistentAutonomyEnabled = enabled
                        }
                    )
                }
                Text(
                    if (persistentAutonomyEnabled) {
                        "Режим включён. NEXUS больше не спрашивает подтверждение каждого действия. Системные разрешения Android, Root/Shizuku и отдельные системные диалоги по-прежнему контролируются Android."
                    } else {
                        "Режим выключен. Для действий с повышенным риском Mission Console будет запрашивать подтверждение."
                    },
                    color = if (persistentAutonomyEnabled) SignalGreen else SecondaryText,
                    fontSize = 11.sp
                )
            }
        }

        item {
            SectionCard(title = "Диагностика устройства", accent = Cyan) {
                val diag = diagnostics
                if (diag == null) {
                    Text("Измерение…", color = SecondaryText, fontSize = 13.sp)
                } else {
                    DiagnosticRow("Батарея", batteryLabel(diag))
                    DiagnosticRow("Оперативная память", ramLabel(diag))
                    DiagnosticRow("Накопитель (данные приложения)", storageLabel(diag))
                    DiagnosticRow("Температурный статус", diag.thermalLabel)
                    DiagnosticRow("Сеть", diag.networkLabel)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Измерено в $measuredAtLabel", color = SecondaryText, fontSize = 11.sp)
                        OutlinedButton(
                            onClick = { refresh() },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)
                        ) { Text("Обновить", fontSize = 12.sp) }
                    }
                }
            }
        }

        item {
            SectionCard(title = "Привилегии доступа", accent = Violet) {
                PrivilegeRow(
                    name = "Standard",
                    status = "Активен",
                    statusColor = SignalGreen,
                    detail = "Публичные Android API, SAF и Intent. Root не требуется."
                )
                val hasFlash = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)
                val cameraGranted = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                PrivilegeRow(
                    name = "Камера / фонарик",
                    status = when {
                        !hasFlash -> "Вспышка не обнаружена"
                        cameraGranted -> "Разрешение выдано"
                        else -> "Требуется разрешение"
                    },
                    statusColor = if (cameraGranted && hasFlash) SignalGreen else SignalAmber,
                    detail = "NEXUS использует CameraManager для включения и выключения вспышки."
                )
                if (hasFlash && !cameraGranted) {
                    OutlinedButton(
                        onClick = { cameraPermissionRequest.launch(Manifest.permission.CAMERA) },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)
                    ) { Text("Разрешить управление вспышкой", fontSize = 12.sp) }
                }
                val shizukuStatus = remember(shizukuInstalled, measuredAtLabel) {
                    ShizukuTransport.status(shizukuInstalled)
                }
                PrivilegeRow(
                    name = "Shizuku",
                    status = when (shizukuStatus.state) {
                        ShizukuTransport.State.READY -> when (shizukuStatus.accessLevel) {
                            ShizukuTransport.AccessLevel.ROOT -> "Подключён (Root, UID 0)"
                            ShizukuTransport.AccessLevel.ADB_SHELL -> "Подключён (ADB Shell, UID 2000)"
                            ShizukuTransport.AccessLevel.UNKNOWN -> "UID не определён"
                        }
                        ShizukuTransport.State.PERMISSION_REQUIRED -> "Нужно разрешение"
                        ShizukuTransport.State.SERVICE_NOT_RUNNING -> "Служба не запущена"
                        ShizukuTransport.State.VERSION_TOO_OLD -> "Устаревшая версия"
                        ShizukuTransport.State.NOT_INSTALLED -> "Не найден"
                        ShizukuTransport.State.UNKNOWN_IDENTITY -> "Неизвестный UID"
                    },
                    statusColor = if (shizukuStatus.usable) SignalGreen else SignalAmber,
                    detail = shizukuStatus.detail
                )
                if (shizukuStatus.state != ShizukuTransport.State.READY) {
                    val shizukuAction = when (shizukuStatus.state) {
                        ShizukuTransport.State.NOT_INSTALLED -> "Установить Shizuku"
                        ShizukuTransport.State.SERVICE_NOT_RUNNING -> "Открыть Shizuku и запустить службу"
                        ShizukuTransport.State.PERMISSION_REQUIRED -> "Выдать NEXUS разрешение Shizuku"
                        ShizukuTransport.State.VERSION_TOO_OLD -> "Открыть Shizuku для обновления"
                        ShizukuTransport.State.READY -> ""
                        ShizukuTransport.State.UNKNOWN_IDENTITY -> "Перезапустить Shizuku и проверить UID"
                    }
                    OutlinedButton(
                        onClick = {
                            shizukuActionMessage = if (shizukuStatus.state == ShizukuTransport.State.PERMISSION_REQUIRED) {
                                ShizukuTransport.requestPermission()
                            } else if (ShizukuTransport.openManager(context)) {
                                null
                            } else {
                                "Не удалось открыть приложение Shizuku. Проверьте, установлено ли оно."
                            }
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)
                    ) { Text(shizukuAction, fontSize = 12.sp) }
                }
                shizukuActionMessage?.let {
                    Text(it, color = SignalAmber, fontSize = 11.sp)
                }
                if (shizukuStatus.state == ShizukuTransport.State.SERVICE_NOT_RUNNING) {
                    Text(
                        "Запустите Shizuku на этом телефоне: если есть Root — выберите запуск через Root; " +
                            "если Root нет — запустите службу через ADB (Беспроводная отладка Android 11+ " +
                            "или USB-ADB с компьютера). Wi-Fi не нужен для работы NEXUS после запуска: " +
                            "связь идёт локально через Binder. После перезагрузки запуск может потребоваться повторить. " +
                            "Вернитесь в NEXUS и нажмите «Обновить».",
                        color = SecondaryText,
                        fontSize = 11.sp
                    )
                }
                val root = rootResult
                PrivilegeRow(
                    name = "Root",
                    status = when {
                        rootProbing -> "Проверка…"
                        root == null -> "Не проверялся"
                        root.available -> "ПОДТВЕРЖДЁН (uid=0)"
                        else -> "Недоступен"
                    },
                    statusColor = when {
                        rootProbing -> SignalAmber
                        root == null -> SecondaryText
                        root.available -> SignalGreen
                        else -> SignalRed
                    },
                    detail = root?.detail
                        ?: "Проверка запускается только вручную и спрашивает Root-менеджер напрямую."
                )
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = {
                        if (rootProbing) return@OutlinedButton
                        rootProbing = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { RootAccessProbe.check() }
                            rootResult = result
                            rootProbeAttempted = true
                            deviceRuntime.updateRootAccessProbe(result)
                            rootProbing = false
                            refresh()
                        }
                    },
                    enabled = !rootProbing,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Violet)
                ) { Text(if (rootProbing) "Проверка…" else "Проверить Root", fontSize = 12.sp) }
            }
        }

        item {
            SectionCard(title = "Карта возможностей", accent = Cyan) {
                if (capabilityStates.isEmpty()) {
                    Text("Сбор данных…", color = SecondaryText, fontSize = 13.sp)
                } else {
                    val available = capabilityStates.count { it.availability == CapabilityAvailability.AVAILABLE }
                    val permission = capabilityStates.count { it.availability == CapabilityAvailability.PERMISSION_REQUIRED }
                    val degraded = capabilityStates.count { it.availability == CapabilityAvailability.DEGRADED }
                    val unavailable = capabilityStates.count { it.availability == CapabilityAvailability.UNAVAILABLE }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CapabilityCount("Доступно", available, SignalGreen, Modifier.weight(1f))
                        CapabilityCount("Нужно разрешение", permission, SignalAmber, Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CapabilityCount("Частично", degraded, SignalAmber, Modifier.weight(1f))
                        CapabilityCount("Недоступно", unavailable, SignalRed, Modifier.weight(1f))
                    }

                    val groups = capabilityStates.groupBy { capabilityGroup(it.capability) }
                    listOf("Основные возможности", "Экран и управление", "Системные привилегии", "Подключённые сервисы")
                        .forEach { group ->
                            val rows = groups[group].orEmpty()
                            if (rows.isNotEmpty()) {
                                Text(group, color = PrimaryText, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                rows.forEach { state -> CapabilityRow(state) }
                            }
                        }
                }
            }
        }

        item {
            SectionCard(title = "Единый Agent Runtime", accent = Violet) {
                Text(
                    "Запрос проходит через общий реестр инструментов и Gateway. " +
                        "Runtime проверяет доступность, риск и транспорт; Gateway применяет политику, лимиты и аудит.",
                    color = SecondaryText, fontSize = 11.sp
                )
                PrivilegeRow(
                    name = "device.diagnostics",
                    status = "Только чтение",
                    statusColor = SignalGreen,
                    detail = "Проверка устройства через общий Agent Runtime и NATIVE-транспорт."
                )
                OutlinedButton(
                    onClick = {
                        if (gatewayRunning) return@OutlinedButton
                        gatewayRunning = true
                        scope.launch {
                            val journal =
                                (context.applicationContext as NexusApplication).missionJournal
                            val submission = withContext(Dispatchers.IO) {
                                deviceRuntime.propose(
                                    AgentToolProposal("device.diagnostics"),
                                    AgentToolOrigin.USER_INTERFACE
                                )
                            }
                            when (submission) {
                                is AgentToolSubmission.Executed -> when (val outcome = submission.outcome) {
                                    is GatewayOutcome.Success -> {
                                        gatewayResult = outcome.result.message
                                        gatewayData = outcome.result.data
                                    }
                                    is GatewayOutcome.Denied -> {
                                        gatewayResult = "Отклонено: " + outcome.reason
                                        gatewayData = emptyMap()
                                    }
                                    is GatewayOutcome.Failed -> {
                                        gatewayResult = "Ошибка: " + outcome.reason
                                        gatewayData = emptyMap()
                                    }
                                }
                                is AgentToolSubmission.AwaitingApproval -> {
                                    gatewayResult = "Неожиданно требуется подтверждение для операции чтения."
                                    gatewayData = emptyMap()
                                }
                                is AgentToolSubmission.Rejected -> {
                                    gatewayResult = "Отклонено: " + submission.reason
                                    gatewayData = emptyMap()
                                }
                            }
                            auditTrail = withContext(Dispatchers.IO) {
                                journal.getRecentToolAudit(5)
                            }
                            gatewayRunning = false
                        }
                    },
                    enabled = !gatewayRunning,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Violet)
                ) {
                    Text(
                        if (gatewayRunning) "Выполняется…" else "Проверить через Agent Runtime",
                        fontSize = 12.sp
                    )
                }
                val resultText = gatewayResult
                if (resultText != null) {
                    Text(resultText, color = PrimaryText, fontSize = 12.sp)
                    gatewayData.forEach { (key, value) ->
                        DiagnosticRow(key, value.take(40))
                    }
                }
                if (auditTrail.isNotEmpty()) {
                    Text(
                        "АУДИТ (последние записи)",
                        color = Violet, fontSize = 10.sp, fontWeight = FontWeight.Bold
                    )
                    auditTrail.forEach { entry ->
                        Text(
                            timeLabel(entry.createdAtEpochMillis) + " · " + entry.toolId +
                                " · " + entry.outcome,
                            color = SecondaryText, fontSize = 10.sp
                        )
                    }
                }
            }
        }

        item {
            SectionCard(title = "Экран и жесты (Accessibility)", accent = Cyan) {
                val serviceOn = NexusAccessibilityService.isRunning()
                Text(
                    "Служба NEXUS Bridge читает экран и выполняет нажатия только по запросу через " +
                        "Gateway. Она не реагирует на события сама и ничего не записывает.",
                    color = SecondaryText, fontSize = 11.sp
                )
                PrivilegeRow(
                    name = "Служба NEXUS Bridge",
                    status = if (serviceOn) "Включена" else "Выключена",
                    statusColor = if (serviceOn) SignalGreen else SignalAmber,
                    detail = if (serviceOn)
                        "Чтение дерева интерфейса и нажатия доступны."
                    else
                        "Включите NEXUS Bridge в системных настройках специальных возможностей."
                )
                if (!serviceOn) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)
                    ) { Text("Открыть настройки спец. возможностей", fontSize = 12.sp) }
                } else {
                    OutlinedButton(
                        onClick = {
                            if (uiRunning) return@OutlinedButton
                            uiRunning = true
                            val requestId = UUID.randomUUID().toString()
                            scope.launch {
                                val journal = (context.applicationContext as NexusApplication).missionJournal
                                val outcome = withContext(Dispatchers.IO) {
                                    val inputs = inspector.capabilityInputs(
                                        rootProbeAttempted = rootProbeAttempted,
                                        rootConfirmed = rootResult?.available == true
                                    )
                                    deviceRuntime.gateway.execute(
                                        request = BridgeRequest(requestId, "ui.read_screen"),
                                        snapshot = CapabilityMatrix.snapshot(inputs, System.currentTimeMillis()),
                                        availableTransports = setOf(BridgeTransport.ACCESSIBILITY),
                                        initiator = "user"
                                    )
                                }
                                uiOutcome = when (outcome) {
                                    is GatewayOutcome.Success -> outcome.result.message.take(2_000)
                                    is GatewayOutcome.Denied -> "Отклонено (" + outcome.stage + "): " + outcome.reason
                                    is GatewayOutcome.Failed -> "Ошибка (" + outcome.stage + "): " + outcome.reason
                                }
                                auditTrail = withContext(Dispatchers.IO) { journal.getRecentToolAudit(5) }
                                uiRunning = false
                            }
                        },
                        enabled = !uiRunning,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)
                    ) { Text(if (uiRunning) "Чтение…" else "Прочитать экран", fontSize = 12.sp) }

                    OutlinedTextField(
                        value = uiTapTarget,
                        onValueChange = {
                            uiTapTarget = it.take(200)
                            uiArmed = false
                        },
                        label = { Text("Текст элемента для нажатия") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            if (uiRunning || uiTapTarget.isBlank()) return@OutlinedButton
                            if (!uiArmed) {
                                uiArmed = true
                                uiRequestId = UUID.randomUUID().toString()
                                uiOutcome = "Подтвердите нажатие «" + uiTapTarget.take(40) +
                                    "». Одобрение одноразовое."
                                return@OutlinedButton
                            }
                            uiArmed = false
                            uiRunning = true
                            val requestId = uiRequestId
                            val target = uiTapTarget
                            scope.launch {
                                val journal = (context.applicationContext as NexusApplication).missionJournal
                                val outcome = withContext(Dispatchers.IO) {
                                    val inputs = inspector.capabilityInputs(
                                        rootProbeAttempted = rootProbeAttempted,
                                        rootConfirmed = rootResult?.available == true
                                    )
                                    deviceRuntime.gateway.execute(
                                        request = BridgeRequest(
                                            requestId = requestId,
                                            toolId = "ui.tap",
                                            arguments = mapOf("target" to target),
                                            approval = ApprovalGrant(requestId, "ui.tap", System.currentTimeMillis())
                                        ),
                                        snapshot = CapabilityMatrix.snapshot(inputs, System.currentTimeMillis()),
                                        availableTransports = setOf(BridgeTransport.ACCESSIBILITY),
                                        initiator = "user"
                                    )
                                }
                                uiOutcome = when (outcome) {
                                    is GatewayOutcome.Success -> "✓ " + outcome.result.message
                                    is GatewayOutcome.Denied -> "Отклонено (" + outcome.stage + "): " + outcome.reason
                                    is GatewayOutcome.Failed -> "Ошибка (" + outcome.stage + "): " + outcome.reason
                                }
                                auditTrail = withContext(Dispatchers.IO) { journal.getRecentToolAudit(5) }
                                uiRunning = false
                            }
                        },
                        enabled = !uiRunning && uiTapTarget.isNotBlank(),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = if (uiArmed) SignalRed else Violet
                        )
                    ) {
                        Text(if (uiArmed) "Подтвердить нажатие" else "Нажать элемент", fontSize = 12.sp)
                    }
                }
                val screenResult = uiOutcome
                if (screenResult != null) {
                    Text(screenResult, color = PrimaryText, fontSize = 10.sp)
                }
            }
        }

        item {
            SectionCard(title = "Системные настройки", accent = Cyan) {
                Text(
                    "NEXUS читает только публичные настройки и открывает системные экраны — " +
                        "изменения вносите вы сами. Ничего не меняется молча.",
                    color = SecondaryText, fontSize = 11.sp
                )
                OutlinedButton(
                    onClick = {
                        if (settingsRunning) return@OutlinedButton
                        settingsRunning = true
                        scope.launch {
                            val journal = (context.applicationContext as NexusApplication).missionJournal
                            val lines = withContext(Dispatchers.IO) {
                                val inputs = inspector.capabilityInputs(
                                    rootProbeAttempted = rootProbeAttempted,
                                    rootConfirmed = rootResult?.available == true
                                )
                                val snapshot = CapabilityMatrix.snapshot(inputs, System.currentTimeMillis())
                                val gateway = deviceRuntime.gateway
                                SystemSettingsCatalog.Readable.entries.map { setting ->
                                    val outcome = gateway.execute(
                                        request = BridgeRequest(
                                            requestId = UUID.randomUUID().toString(),
                                            toolId = "system.read_setting",
                                            arguments = mapOf("setting" to setting.id)
                                        ),
                                        snapshot = snapshot,
                                        availableTransports = setOf(BridgeTransport.NATIVE),
                                        initiator = "user"
                                    )
                                    when (outcome) {
                                        is GatewayOutcome.Success -> outcome.result.message
                                        is GatewayOutcome.Denied -> setting.title + ": отклонено"
                                        is GatewayOutcome.Failed -> setting.title + ": ошибка"
                                    }
                                }
                            }
                            settingsOutcome = lines.joinToString("\n")
                            auditTrail = withContext(Dispatchers.IO) { journal.getRecentToolAudit(5) }
                            settingsRunning = false
                        }
                    },
                    enabled = !settingsRunning,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)
                ) { Text(if (settingsRunning) "Чтение…" else "Прочитать настройки", fontSize = 12.sp) }
                val settingsResult = settingsOutcome
                if (settingsResult != null) {
                    Text(settingsResult, color = PrimaryText, fontSize = 11.sp)
                }
            }
        }

        item {
            SectionCard(title = "Снимок экрана", accent = Violet) {
                Text(
                    "Один кадр по вашему запросу. Android каждый раз показывает своё окно согласия, " +
                        "разрешение сгорает после одного снимка, файл остаётся во внутренней памяти приложения.",
                    color = SecondaryText, fontSize = 11.sp
                )
                OutlinedButton(
                    onClick = {
                        if (captureRunning) return@OutlinedButton
                        val intent = ScreenCaptureGrant.consentIntent(context)
                        if (intent == null) {
                            captureOutcome = "Сервис захвата экрана недоступен на этом устройстве."
                        } else {
                            captureOutcome = null
                            captureConsent.launch(intent)
                        }
                    },
                    enabled = !captureRunning,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Violet)
                ) { Text(if (captureRunning) "Снимок…" else "Разрешить снимок и сделать кадр", fontSize = 12.sp) }
                val result = captureOutcome
                if (result != null) {
                    Text(result, color = PrimaryText, fontSize = 11.sp)
                }
            }
        }

        item {
            SectionCard(title = "Привилегированные инструменты (Shizuku / Root)", accent = Violet) {
                val rootConfirmed = rootResult?.available == true
                val shizukuAccess = remember(shizukuInstalled, measuredAtLabel) {
                    ShizukuTransport.status(shizukuInstalled)
                }
                val privilegedTransport = when {
                    shizukuAccess.usable -> shizukuAccess.transport
                    rootConfirmed -> BridgeTransport.ROOT
                    else -> null
                }
                Text(
                    "Модель не может выполнить произвольную команду: доступен только фиксированный " +
                        "набор диагностических команд. Каждый запуск требует отдельного подтверждения " +
                        "и попадает в аудит.",
                    color = SecondaryText, fontSize = 11.sp
                )
                if (privilegedTransport == null) {
                    Text(
                        "Нет привилегированного доступа. Подключите Shizuku выше или нажмите «Проверить Root».",
                        color = SignalAmber, fontSize = 11.sp
                    )
                } else {
                    Text(
                        "Транспорт: " + when (privilegedTransport) {
                            BridgeTransport.SHIZUKU_ROOT -> "Shizuku Root (uid=0)"
                            BridgeTransport.SHIZUKU_ADB -> "Shizuku ADB Shell (uid=2000; не Root)"
                            BridgeTransport.ROOT -> "Прямой Root (uid=0)"
                            else -> privilegedTransport.name
                        },
                        color = SignalGreen, fontSize = 11.sp
                    )
                    Text("Команда:", color = SecondaryText, fontSize = 11.sp)
                    RootShellExecutor.PrivilegedCommand.entries.forEach { command ->
                        val selected = privilegedCommand == command
                        OutlinedButton(
                            onClick = {
                                privilegedCommand = command
                                privilegedArmed = false
                                privilegedOutcome = null
                            },
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = if (selected) Cyan else SecondaryText
                            )
                        ) { Text((if (selected) "● " else "") + command.title, fontSize = 11.sp) }
                    }
                    OutlinedButton(
                        onClick = {
                            if (privilegedRunning) return@OutlinedButton
                            if (!privilegedArmed) {
                                privilegedArmed = true
                                privilegedRequestId = UUID.randomUUID().toString()
                                privilegedOutcome =
                                    "Подтвердите выполнение «" + privilegedCommand.title +
                                        "». Одобрение одноразовое."
                                return@OutlinedButton
                            }
                            privilegedArmed = false
                            privilegedRunning = true
                            val requestId = privilegedRequestId
                            val command = privilegedCommand
                            scope.launch {
                                val journal = (context.applicationContext as NexusApplication).missionJournal
                                val outcome = withContext(Dispatchers.IO) {
                                    val inputs = inspector.capabilityInputs(
                                        rootProbeAttempted = rootProbeAttempted,
                                        rootConfirmed = rootConfirmed
                                    )
                                    deviceRuntime.gateway.execute(
                                        request = BridgeRequest(
                                            requestId = requestId,
                                            toolId = "root.diagnostics",
                                            arguments = mapOf("command" to command.id),
                                            approval = ApprovalGrant(
                                                requestId, "root.diagnostics", System.currentTimeMillis()
                                            )
                                        ),
                                        snapshot = CapabilityMatrix.snapshot(inputs, System.currentTimeMillis()),
                                        availableTransports = setOf(privilegedTransport),
                                        initiator = "user"
                                    )
                                }
                                privilegedOutcome = when (outcome) {
                                    is GatewayOutcome.Success -> {
                                        val structured = outcome.result.data
                                            .filterKeys { it !in setOf("command", "command_title", "exit_code") }
                                            .entries.joinToString("\n") { it.key + ": " + it.value }
                                        (if (structured.isBlank()) "" else structured + "\n\n") +
                                            outcome.result.message.take(2_000)
                                    }
                                    is GatewayOutcome.Denied -> "Отклонено (" + outcome.stage + "): " + outcome.reason
                                    is GatewayOutcome.Failed -> "Ошибка (" + outcome.stage + "): " + outcome.reason
                                }
                                auditTrail = withContext(Dispatchers.IO) { journal.getRecentToolAudit(5) }
                                privilegedRunning = false
                            }
                        },
                        enabled = !privilegedRunning,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = if (privilegedArmed) SignalRed else Violet
                        )
                    ) {
                        Text(
                            when {
                                privilegedRunning -> "Выполняется…"
                                privilegedArmed -> "Подтвердить привилегированный запуск"
                                else -> "Выполнить: " + privilegedCommand.title
                            },
                            fontSize = 12.sp
                        )
                    }
                }
                val result = privilegedOutcome
                if (result != null) {
                    Text(result, color = PrimaryText, fontSize = 10.sp)
                }
            }
        }

        item {
            SectionCard(title = "Центр разрешений", accent = Cyan) {
                Text(
                    "Что приложение объявляет в манифесте и зачем. Список в коде сверяется с манифестом тестом.",
                    color = SecondaryText, fontSize = 11.sp
                )
                OutlinedButton(
                    onClick = {
                        val requested = buildList {
                            add(Manifest.permission.CAMERA)
                            add(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
                            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) add(Manifest.permission.READ_EXTERNAL_STORAGE)
                        }.filter { permission ->
                            androidx.core.content.ContextCompat.checkSelfPermission(context, permission) !=
                                android.content.pm.PackageManager.PERMISSION_GRANTED
                        }
                        if (requested.isNotEmpty()) runtimePermissionRequest.launch(requested.toTypedArray()) else refresh()
                    },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)
                ) { Text("Запросить все обычные разрешения", fontSize = 12.sp) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                        Uri.parse("package:" + context.packageName)
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)
                    ) { Text("Разрешить доступ ко всем общим файлам", fontSize = 12.sp) }
                }
                PermissionCatalog.declared.forEach { entry ->
                    val granted = when (entry.grant) {
                        PermissionCatalog.Grant.INSTALL_TIME -> "Выдано при установке" to SignalGreen
                        PermissionCatalog.Grant.USER_SETTING -> when (entry.permission) {
                            "android.permission.REQUEST_INSTALL_PACKAGES" ->
                                if (context.packageManager.canRequestPackageInstalls()) "Разрешено" to SignalGreen
                                else "Выключено в системе" to SignalAmber
                            "android.permission.MANAGE_EXTERNAL_STORAGE" -> when {
                                Build.VERSION.SDK_INT < Build.VERSION_CODES.R -> "Не требуется на этой версии Android" to SignalGreen
                                Environment.isExternalStorageManager() -> "Разрешено" to SignalGreen
                                else -> "Не включено в системе" to SignalAmber
                            }
                            "moe.shizuku.manager.permission.API_V23" -> {
                                val state = ShizukuTransport.status(shizukuInstalled)
                                when (state.state) {
                                    ShizukuTransport.State.READY -> ("Разрешено · " + state.accessLevel) to SignalGreen
                                    ShizukuTransport.State.PERMISSION_REQUIRED -> "Ожидает подтверждения в Shizuku" to SignalAmber
                                    ShizukuTransport.State.NOT_INSTALLED -> "Установите Shizuku" to SignalAmber
                                    ShizukuTransport.State.SERVICE_NOT_RUNNING -> "Запустите службу Shizuku" to SignalAmber
                                    ShizukuTransport.State.VERSION_TOO_OLD -> "Обновите Shizuku" to SignalRed
                                    ShizukuTransport.State.UNKNOWN_IDENTITY -> "UID не распознан" to SignalRed
                                }
                            }
                            else -> "Статус требует отдельной проверки" to SignalAmber
                        }
                        PermissionCatalog.Grant.RUNTIME -> when {
                            entry.permission == "android.permission.POST_NOTIFICATIONS" &&
                                Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ->
                                "Не требуется на этой версии Android" to SignalGreen
                            entry.permission == "android.permission.READ_EXTERNAL_STORAGE" &&
                                Build.VERSION.SDK_INT > Build.VERSION_CODES.S_V2 ->
                                "Не требуется на этой версии Android" to SignalGreen
                            androidx.core.content.ContextCompat.checkSelfPermission(context, entry.permission) ==
                                android.content.pm.PackageManager.PERMISSION_GRANTED ->
                                "Выдано" to SignalGreen
                            else -> "Не выдано" to SignalAmber
                        }
                    }
                    PrivilegeRow(
                        name = entry.title,
                        status = granted.first,
                        statusColor = granted.second,
                        detail = entry.purpose
                    )
                }
                ai.hybrid.commandcenter.ui.Tag(ai.hybrid.commandcenter.ui.prettyTitle("Не запрашивается"), Violet)
                PermissionCatalog.notRequested.forEach { (name, why) ->
                    Text("• $name — $why", color = SecondaryText, fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null)
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)
                ) { Text("Открыть системные настройки приложения", fontSize = 12.sp) }
            }
        }

        item {
            SectionCard(title = "Сборка и среда", accent = Violet) {
                DiagnosticRow("Версия NEXUS", BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")")
                DiagnosticRow("Пакет", BuildConfig.APPLICATION_ID)
                DiagnosticRow("Тип сборки", if (BuildConfig.DEBUG) "debug" else "release")
                DiagnosticRow("Android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")")
                DiagnosticRow("Устройство", Build.MANUFACTURER + " " + Build.MODEL)
                DiagnosticRow("ABI", Build.SUPPORTED_ABIS.firstOrNull() ?: "неизвестно")
            }
        }

        item {
            Text(
                "Все статусы на этом экране — результат реальных проверок с отметкой времени. " +
                    "Недоступные функции показаны как недоступные, а не спрятаны.",
                color = SecondaryText,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(22.dp))
        }
    }
}

@Composable
private fun SectionCard(title: String, accent: Color, content: @Composable () -> Unit) {
    ai.hybrid.commandcenter.ui.SectionCard(
        title = title,
        icon = ai.hybrid.commandcenter.ui.iconForTitle(title),
        accent = accent
    ) { content() }
}

@Composable
private fun DiagnosticRow(name: String, value: String) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(name, color = SecondaryText, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, color = PrimaryText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PrivilegeRow(name: String, status: String, statusColor: Color, detail: String) {
    Surface(color = SurfaceRaised, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(name, color = PrimaryText, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                ai.hybrid.commandcenter.ui.Tag(ai.hybrid.commandcenter.ui.prettyTitle(status), statusColor)
            }
            Text(detail, color = SecondaryText, fontSize = 12.sp)
        }
    }
}

@Composable
private fun CapabilityCount(label: String, count: Int, accent: Color, modifier: Modifier = Modifier) {
    Surface(
        color = accent.copy(alpha = 0.08f),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(count.toString(), color = accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(label, color = SecondaryText, fontSize = 10.sp)
        }
    }
}

private fun capabilityGroup(capability: ai.hybrid.commandcenter.androidbridge.BridgeCapability): String = when (capability) {
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.APP_LAUNCH,
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.PACKAGE_METADATA,
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.USER_SELECTED_FILES,
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.NOTIFICATIONS,
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.DEVICE_DIAGNOSTICS,
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.SYSTEM_SETTINGS,
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.HARDWARE_CONTROL -> "Основные возможности"

    ai.hybrid.commandcenter.androidbridge.BridgeCapability.ACCESSIBLE_UI_TREE,
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.UI_GESTURES,
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.SCREEN_CAPTURE -> "Экран и управление"

    ai.hybrid.commandcenter.androidbridge.BridgeCapability.PRIVILEGED_PACKAGE_OPERATIONS,
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.PRIVILEGED_FILESYSTEM,
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.PROCESS_INSPECTION -> "Системные привилегии"

    ai.hybrid.commandcenter.androidbridge.BridgeCapability.REMOTE_CONNECTOR -> "Подключённые сервисы"
}

private fun transportLabel(transport: BridgeTransport?): String = when (transport) {
    BridgeTransport.NATIVE -> "Android API"
    BridgeTransport.APP_ADAPTER -> "Адаптер приложения"
    BridgeTransport.SHIZUKU_ROOT -> "Shizuku + Root"
    BridgeTransport.ROOT -> "Root"
    BridgeTransport.SHIZUKU_ADB -> "Shizuku / ADB"
    BridgeTransport.ACCESSIBILITY -> "Accessibility"
    BridgeTransport.VISION_GESTURE -> "Vision / gestures"
    null -> "Не подключён"
}

@Composable
private fun CapabilityRow(state: CapabilityState) {
    val (label, color) = when (state.availability) {
        CapabilityAvailability.AVAILABLE -> "Доступно" to SignalGreen
        CapabilityAvailability.PERMISSION_REQUIRED -> "Нужно разрешение" to SignalAmber
        CapabilityAvailability.DEGRADED -> "Частично" to SignalAmber
        CapabilityAvailability.UNAVAILABLE -> "Недоступно" to SignalRed
    }
    Surface(color = SurfaceRaised, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    capabilityTitle(state),
                    color = PrimaryText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                ai.hybrid.commandcenter.ui.Tag(ai.hybrid.commandcenter.ui.prettyTitle(label), color)
            }
            Text(state.reason, color = SecondaryText, fontSize = 11.sp)
            Text("Транспорт: " + transportLabel(state.transport), color = SecondaryText, fontSize = 10.sp)
        }
    }
}

private fun capabilityTitle(state: CapabilityState): String = when (state.capability) {
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.APP_LAUNCH -> "Запуск приложений"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.PACKAGE_METADATA -> "Метаданные пакетов"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.USER_SELECTED_FILES -> "Файлы (SAF)"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.NOTIFICATIONS -> "Уведомления"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.DEVICE_DIAGNOSTICS -> "Диагностика устройства"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.HARDWARE_CONTROL -> "Камера и фонарик"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.SYSTEM_SETTINGS -> "Системные настройки"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.PRIVILEGED_PACKAGE_OPERATIONS -> "Привилегированные операции с пакетами"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.PRIVILEGED_FILESYSTEM -> "Привилегированная файловая система"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.PROCESS_INSPECTION -> "Инспекция процессов"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.ACCESSIBLE_UI_TREE -> "Дерево интерфейса (Accessibility)"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.UI_GESTURES -> "Жесты интерфейса"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.SCREEN_CAPTURE -> "Захват экрана"
    ai.hybrid.commandcenter.androidbridge.BridgeCapability.REMOTE_CONNECTOR -> "MCP-коннекторы"
}

private fun batteryLabel(diag: DeviceDiagnostics): String {
    val percent = diag.batteryPercent ?: return "Нет данных от системы"
    val charging = when (diag.charging) {
        true -> ", заряжается"
        false -> ""
        null -> ""
    }
    return "$percent%$charging"
}

private fun ramLabel(diag: DeviceDiagnostics): String {
    val free = diag.ramFreeBytes ?: return "Нет данных от системы"
    val total = diag.ramTotalBytes ?: return "Нет данных от системы"
    return "${formatGb(free)} свободно из ${formatGb(total)}"
}

private fun storageLabel(diag: DeviceDiagnostics): String =
    "${formatGb(diag.storageFreeBytes)} свободно из ${formatGb(diag.storageTotalBytes)}"

private fun formatGb(bytes: Long): String {
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f ГБ", gb)
}

private fun timeLabel(epochMillis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(epochMillis))
