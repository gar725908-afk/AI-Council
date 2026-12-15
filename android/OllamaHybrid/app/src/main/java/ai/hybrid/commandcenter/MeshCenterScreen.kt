package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.mesh.AndroidKeystoreIdentity
import ai.hybrid.commandcenter.mesh.MeshFingerprint
import ai.hybrid.commandcenter.mesh.MeshInvite
import ai.hybrid.commandcenter.mesh.MeshNode
import ai.hybrid.commandcenter.mesh.MeshOp
import ai.hybrid.commandcenter.mesh.MeshPolicy
import ai.hybrid.commandcenter.mesh.MeshTaskOutcome
import ai.hybrid.commandcenter.mesh.MeshProfile
import ai.hybrid.commandcenter.mesh.MeshRuntime
import ai.hybrid.commandcenter.mesh.MeshService
import ai.hybrid.commandcenter.mesh.MeshTaskRecord
import ai.hybrid.commandcenter.mesh.MeshGroup
import ai.hybrid.commandcenter.mesh.MeshMessageStatus
import ai.hybrid.commandcenter.mesh.MeshMessengerIds
import ai.hybrid.commandcenter.mesh.MeshMessageEnvelope
import ai.hybrid.commandcenter.mesh.MeshStoredMessage
import ai.hybrid.commandcenter.mesh.PairingState
import ai.hybrid.commandcenter.mesh.TrustedPeer
import ai.hybrid.commandcenter.ui.Cyber
import ai.hybrid.commandcenter.ui.CyberText
import ai.hybrid.commandcenter.ui.HudButton
import ai.hybrid.commandcenter.ui.HudButtonStyle
import ai.hybrid.commandcenter.ui.HudChip
import ai.hybrid.commandcenter.ui.HudDivider
import ai.hybrid.commandcenter.ui.HudLabel
import ai.hybrid.commandcenter.ui.HudPanel
import ai.hybrid.commandcenter.ui.HudSectionTitle
import ai.hybrid.commandcenter.ui.HudTextField
import ai.hybrid.commandcenter.ui.NexIcons
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import ai.hybrid.commandcenter.ui.HudRow
import ai.hybrid.commandcenter.ui.NexusTypography
import ai.hybrid.commandcenter.ui.SegmentedTabs
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Keep the full input for the selected peer, including when its protocol rejects the task. */
internal suspend fun submitMeshPrompt(
    prompt: String,
    submit: suspend (JSONObject) -> MeshTaskOutcome
): MeshTaskOutcome = try {
    submit(JSONObject().put("prompt", prompt))
} catch (error: IllegalArgumentException) {
    MeshTaskOutcome(false, null, error.message ?: "Не удалось сформировать задание Mesh.", 0)
}

/** Mesh identity, worker, trusted devices, current tasks and security log. */
@Composable
fun MeshCenterScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val node = remember { runCatching { MeshRuntime.node(context) } }
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val messengerRequester = remember { BringIntoViewRequester() }
    Column(
        modifier.fillMaxSize()
            .pointerInput(messengerRequester) {
                var horizontalDistance = 0f
                detectHorizontalDragGestures(
                    onHorizontalDrag = { _, amount -> horizontalDistance += amount },
                    onDragEnd = {
                        if (horizontalDistance < -72f) scope.launch { messengerRequester.bringIntoView() }
                        horizontalDistance = 0f
                    },
                    onDragCancel = { horizontalDistance = 0f }
                )
            }
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        node.fold(
            onSuccess = { MeshContent(it, messengerRequester) },
            onFailure = {
                HudPanel(Modifier.fillMaxWidth(), accent = Cyber.Red, title = "Mesh недоступен", index = "KEY") {
                    Text(
                        "Android Keystore не выдал ключ устройства: " + (it.message ?: it.javaClass.simpleName),
                        style = NexusTypography.bodyMedium, color = Cyber.Text
                    )
                }
            }
        )
        Spacer(Modifier.height(24.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeshContent(node: MeshNode, messengerRequester: BringIntoViewRequester) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val port by node.port.collectAsState()
    val pairing by node.pairing.collectAsState()
    val sessions by node.sessions.collectAsState()
    val tasks by node.tasks.collectAsState()
    val peers by node.peers.collectAsState()
    val messages by node.messages.collectAsState()
    val groups by node.groups.collectAsState()
    val discovered by MeshRuntime.discovered.collectAsState()
    var name by remember { mutableStateOf(MeshRuntime.deviceName(context)) }
    var profile by remember { mutableStateOf(MeshPolicy.load(context).profile) }
    var storagePolicy by remember { mutableStateOf(MeshRuntime.omniMemSharingPolicy(context)) }
    var invite by remember { mutableStateOf<MeshInvite?>(null) }
    var joinLink by remember { mutableStateOf("") }
    var joinError by remember { mutableStateOf<String?>(null) }
    var joining by remember { mutableStateOf(false) }
    var essPrompt by remember { mutableStateOf("") }
    var essBusy by remember { mutableStateOf(false) }
    var essResult by remember { mutableStateOf<String?>(null) }
    val keystore = node.identity is AndroidKeystoreIdentity
    val hardware = remember { runCatching { (node.identity as? AndroidKeystoreIdentity)?.hardwareBacked() == true }.getOrDefault(false) }
    val tls13 = remember {
        runCatching { javax.net.ssl.SSLContext.getDefault().supportedSSLParameters.protocols.contains("TLSv1.3") }.getOrDefault(false)
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // ------------------------------------------------------------ this phone
    HudSectionTitle("Этот телефон", accent = Cyber.Magenta, trailing = "ノード")
    HudPanel(Modifier.fillMaxWidth().testTag("mesh-node"), accent = Cyber.Magenta, title = node.identity.deviceId, index = if (port != null) "ON" else "OFF") {
        HudTextField(name, { name = it.take(40) }, label = "Имя в сети", placeholder = "Мой телефон", accent = Cyber.Magenta,
            onDone = { MeshRuntime.saveDeviceName(context, name) }, testTag = "mesh-name")
        HudLabel("Ключ: " + MeshFingerprint.pretty(node.identity.fingerprint), color = Cyber.TextDim, maxLines = 2)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            HudChip(
                when {
                    hardware -> "Ключ в защищённом чипе"
                    keystore -> "Ключ в Android Keystore"
                    else -> "Программный ключ (тест)"
                },
                if (hardware) Cyber.Green else if (keystore) Cyber.Cyan else Cyber.Amber
            )
            HudChip(if (tls13) "mTLS 1.3" else "mTLS 1.2", Cyber.Cyan)
            HudChip(if (port != null) "Слушает :$port" else "Узел выключен", if (port != null) Cyber.Green else Cyber.TextDim)
        }
        if (port != null) {
            val addresses = remember(port) { MeshRuntime.addresses(port!!) }
            HudLabel(if (addresses.isEmpty()) "Нет адреса Wi-Fi/Tailscale" else "Адреса: " + addresses.joinToString(", "), color = Cyber.TextDim, maxLines = 3)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (port == null) {
                HudButton("Включить узел", {
                    MeshRuntime.saveDeviceName(context, name)
                    if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    MeshService.start(context)
                }, Modifier.weight(1f).testTag("mesh-start"), icon = NexIcons.Power, accent = Cyber.Magenta)
            } else {
                HudButton("Выключить", { MeshService.stop(context) }, Modifier.weight(1f).testTag("mesh-stop"),
                    style = HudButtonStyle.Secondary, icon = NexIcons.CircleStop, accent = Cyber.Magenta)
            }
        }
        Text(
            "Узел принимает только сопряжённые телефоны и только из частных сетей (Wi-Fi, Tailscale). Вычисления ограничены тремя операциями; удалённой командной строки нет.",
            style = NexusTypography.bodySmall, color = Cyber.TextFaint
        )
    }

    // ------------------------------------------------------------ resources
    HudPanel(Modifier.fillMaxWidth(), accent = Cyber.Violet, title = "Сколько ресурсов отдавать", index = "GOV") {
        val profiles = MeshProfile.entries
        SegmentedTabs(
            options = profiles.map { it.title },
            selected = profiles.indexOf(profile),
            onSelect = {
                profile = profiles[it]
                MeshPolicy.save(context, profile)
                node.refreshCapabilities()
            },
            modifier = Modifier.testTag("mesh-resource-profiles")
        )
        Text(profile.note.replaceFirstChar { it.uppercase() } + ".", style = NexusTypography.bodySmall, color = Cyber.TextDim)
        Text(
            if (profile == MeshProfile.OFF) {
                "Вычисления выключены, пока владелец явно не выберет профиль. Это согласие можно отозвать здесь."
            } else {
                "Профиль выбран владельцем: этот телефон принимает ограниченные вычислительные задачи доверенных устройств. Согласие можно отозвать здесь."
            },
            style = NexusTypography.bodySmall, color = Cyber.TextFaint
        )
        var allowCloud by remember { mutableStateOf(MeshPolicy.load(context).allowCloudCore) }
        HudRow(
            "Облачное ядро для чужих задач",
            subtitle = if (allowCloud) "Разрешено: задачи других телефонов тратят ключ API этого телефона и уходят в облако."
            else "Запрещено: чужие задачи выполняет только модель на телефоне или ПК в своей сети.",
            icon = NexIcons.Cloud, accent = if (allowCloud) Cyber.Amber else Cyber.Violet
        ) {
            Switch(
                checked = allowCloud,
                onCheckedChange = { allowCloud = it; MeshPolicy.saveAllowCloud(context, it) },
                modifier = Modifier.testTag("mesh-allow-cloud"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Cyber.OnNeon, checkedTrackColor = Cyber.Amber,
                    uncheckedThumbColor = Cyber.TextDim, uncheckedTrackColor = Cyber.Panel
                )
            )
        }
    }

    HudPanel(Modifier.fillMaxWidth().testTag("mesh-omnimem"), accent = Cyber.Cyan, title = "Хранение OMNIMEM", index = if (storagePolicy.enabled) "SHARE" else "LOCAL") {
        Text(
            "Ваши объекты уже хранятся на телефоне в зашифрованных чанках. Реплики других сопряжённых узлов остаются зашифрованными; этот телефон не получает ключи владельца.",
            style = NexusTypography.bodySmall, color = Cyber.TextDim
        )
        val quotaLabel = if (storagePolicy.enabled) storagePolicy.quotaBytes / (1024 * 1024) else 256
        HudRow(
            "Принимать реплики Mesh",
            subtitle = if (storagePolicy.enabled) "Разрешено до $quotaLabel MiB. Владелец может отключить приём в любой момент."
            else "Выключено. При включении будет выделено 256 MiB для зашифрованных реплик.",
            icon = NexIcons.HardDrive, accent = if (storagePolicy.enabled) Cyber.Cyan else Cyber.TextDim
        ) {
            Switch(
                checked = storagePolicy.enabled,
                onCheckedChange = { enabled ->
                    val quota = if (enabled) 256L * 1024 * 1024 else 0L
                    MeshRuntime.setOmniMemSharing(context, enabled, quota)
                    storagePolicy = MeshRuntime.omniMemSharingPolicy(context)
                    node.refreshCapabilities()
                },
                modifier = Modifier.testTag("mesh-omnimem-share"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Cyber.OnNeon, checkedTrackColor = Cyber.Cyan,
                    uncheckedThumbColor = Cyber.TextDim, uncheckedTrackColor = Cyber.Panel
                )
            )
        }
    }

    // ------------------------------------------------------------ pairing
    HudSectionTitle("Сопряжение", accent = Cyber.Yellow, trailing = "接続")
    val current = pairing
    if (current != null) {
        PairingPanel(current, onConfirm = { node.confirmPairing() }, onReject = { node.rejectPairing() }, onClose = { node.clearPairing() })
    }
    val activeInvite = invite
    if (activeInvite != null && current?.status != PairingState.Status.PAIRED) {
        InvitePanel(activeInvite, onClose = { invite = null; node.cancelInvites() })
    } else if (current == null) {
        HudPanel(Modifier.fillMaxWidth(), accent = Cyber.Yellow, title = "Добавить свой телефон", index = "PAIR") {
            Text(
                "На первом телефоне нажми «Пригласить» — появится QR-код и ссылка. На втором отсканируй код или вставь ссылку. Потом сверь шесть цифр на обоих экранах и подтверди на обоих.",
                style = NexusTypography.bodySmall, color = Cyber.TextDim
            )
            HudButton("Пригласить телефон", {
                val p = port
                if (p == null) {
                    joinError = "Сначала включи узел — приглашению нужен адрес этого телефона."
                } else {
                    invite = node.createInvite(MeshRuntime.addresses(p))
                }
            }, Modifier.fillMaxWidth().testTag("mesh-invite"), icon = NexIcons.Plus, accent = Cyber.Yellow)
            HudDivider(accent = Cyber.Yellow)
            HudTextField(joinLink, { joinLink = it.take(2_000) }, label = "Ссылка приглашения",
                placeholder = "nexus-mesh:1:…", accent = Cyber.Yellow, testTag = "mesh-link")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HudButton("Сканировать QR", {
                    scanQr(context, onResult = { joinLink = it }, onError = { joinError = it })
                }, Modifier.weight(1f), style = HudButtonStyle.Secondary, icon = NexIcons.ScanLine, accent = Cyber.Yellow, height = 44.dp)
                HudButton(if (joining) "Соединяюсь…" else "Подключиться", {
                    joinError = null
                    joining = true
                    scope.launch {
                        runCatching { node.join(MeshInvite.parse(joinLink)) }
                            .onFailure { joinError = it.message ?: "Не удалось соединиться." }
                        joining = false
                    }
                }, Modifier.weight(1f).testTag("mesh-join"), icon = NexIcons.Zap, accent = Cyber.Yellow, enabled = !joining && joinLink.isNotBlank(), height = 44.dp)
            }
        }
    }
    joinError?.let { Text(it, style = NexusTypography.bodyMedium, color = Cyber.Red, modifier = Modifier.testTag("mesh-error")) }

    // ------------------------------------------------------------ devices
    HudSectionTitle("Мои устройства", accent = Cyber.Cyan, trailing = "${peers.count { it.active }}")
    if (peers.isEmpty()) {
        HudLabel("Пока ни одного — пригласи второй телефон", color = Cyber.TextFaint)
    }
    peers.forEach { peer ->
        PeerCard(
            node = node,
            peer = peer,
            online = sessions[peer.fingerprint],
            seenOnLan = discovered.containsKey(peer.fingerprint.take(16))
        )
    }

    MessengerPanel(node, peers, groups, messages, Modifier.bringIntoViewRequester(messengerRequester))

    if (peers.any { it.active }) {
        HudSectionTitle("Neural Fabric · ESS", accent = Cyber.Cyan, trailing = "AUTO")
        HudPanel(Modifier.fillMaxWidth().testTag("mesh-ess"), accent = Cyber.Cyan, title = "Задача сети", index = "ESS") {
            Text(
                "NEXUS запросит свежие capabilities сопряжённых узлов и выберет доступный исполнитель по ядру, свободной памяти, заряду, нагреву и задержке.",
                style = NexusTypography.bodySmall, color = Cyber.TextDim
            )
            HudTextField(
                essPrompt, { essPrompt = it }, label = "Запрос для Neural Fabric",
                placeholder = "Например: кратко объясни, что такое NEXUS", accent = Cyber.Cyan, testTag = "mesh-ess-prompt"
            )
            HudButton(
                if (essBusy) "Выбираю узел…" else "Передать лучшему узлу",
                {
                    essBusy = true
                    essResult = null
                    scope.launch {
                        val outcome = submitMeshPrompt(essPrompt) { node.runOnBestRemote(MeshOp.INFERENCE_RUN, it) }
                        val executorName = peers.firstOrNull { it.fingerprint == outcome.executorFingerprint }?.name
                            ?: outcome.executorFingerprint?.take(12)
                        essResult = if (outcome.ok) "Исполнитель: ${executorName ?: "узел"}. ${outcome.output}"
                        else outcome.error ?: "Подходящий узел не найден."
                        essBusy = false
                    }
                },
                Modifier.fillMaxWidth().testTag("mesh-ess-run"), icon = NexIcons.Send, accent = Cyber.Cyan,
                enabled = !essBusy && essPrompt.isNotBlank(), height = 42.dp
            )
            essResult?.let { Text(it, style = NexusTypography.bodyMedium, color = Cyber.Text, modifier = Modifier.testTag("mesh-ess-result")) }
        }
    }

    // ------------------------------------------------------------ tasks
    if (tasks.isNotEmpty()) {
        HudSectionTitle("Задачи", accent = Cyber.Violet, trailing = "${tasks.size}")
        tasks.take(12).forEach { TaskRow(it) }
    }

    // ------------------------------------------------------------ security log
    val log = remember(peers, pairing, tasks.size) { runCatching { ai.hybrid.commandcenter.mesh.AndroidTrustStore(context).auditLog().takeLast(8).reversed() }.getOrDefault(emptyList()) }
    if (log.isNotEmpty()) {
        HudSectionTitle("Журнал безопасности", accent = Cyber.TextDim)
        val format = remember { SimpleDateFormat("dd.MM HH:mm", Locale.ROOT) }
        log.forEach { event ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(format.format(Date(event.at)), style = CyberText.Label, color = Cyber.TextFaint)
                Text(event.text, style = NexusTypography.bodySmall, color = Cyber.TextDim, modifier = Modifier.weight(1f))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessengerPanel(
    node: MeshNode,
    peers: List<TrustedPeer>,
    groups: List<MeshGroup>,
    messages: List<MeshStoredMessage>,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val activePeers = peers.filter { it.active }
    var selectedPeer by remember { mutableStateOf<String?>(activePeers.firstOrNull()?.fingerprint) }
    var selectedGroup by remember { mutableStateOf<String?>(null) }
    var groupName by remember { mutableStateOf("") }
    var selectedMembers by remember { mutableStateOf<Set<String>>(emptySet()) }
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var cleartext by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    val conversationId = selectedGroup?.let { id -> groups.firstOrNull { it.id == id }?.conversationId }
        ?: selectedPeer?.let { MeshMessengerIds.direct(node.identity.fingerprint, it) }
    val visible = messages.filter {
        it.envelope.conversationId == conversationId && it.envelope.recipientFingerprint == node.identity.fingerprint
    }.sortedBy { it.envelope.createdAtMs }

    LaunchedEffect(conversationId, visible) {
        cleartext = withContext(Dispatchers.IO) {
            visible.associate { item ->
                item.envelope.id to runCatching { node.messageText(item.envelope) }
                    .getOrElse { "Не удалось проверить сообщение: ${it.message ?: "ошибка ключа"}" }
            }
        }
    }

    if (confirmClear && conversationId != null) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Удалить историю на этом телефоне?") },
            text = { Text("Удалятся сохранённые зашифрованные сообщения этого чата. Копии на других устройствах не изменятся.") },
            confirmButton = {
                TextButton(onClick = {
                    node.clearMessageHistory(conversationId)
                    confirmClear = false
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Отмена") } }
        )
    }

    HudSectionTitle("NEXUS Messenger", accent = Cyber.Cyan, trailing = "E2EE")
    HudPanel(modifier.fillMaxWidth().testTag("mesh-messenger"), accent = Cyber.Cyan, title = "Личные и групповые чаты", index = "CHAT") {
        Text(
            "Сообщения шифруются отдельно для каждого устройства; отправитель подписывает envelope своим ключом. Доставка идёт по сопряжённому mTLS каналу, недоступные участники получают зашифрованную очередь.",
            style = NexusTypography.bodySmall, color = Cyber.TextFaint
        )
        if (activePeers.isEmpty()) {
            Text("Сначала сопряги телефон или ПК — затем здесь появятся личные чаты и создание групп.", style = NexusTypography.bodySmall, color = Cyber.TextDim)
        } else {
            Text("Личные чаты", style = CyberText.Label, color = Cyber.Cyan)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                activePeers.forEach { peer ->
                    HudButton(
                        peer.name,
                        {
                            selectedPeer = peer.fingerprint
                            selectedGroup = null
                            status = null
                        },
                        style = if (selectedGroup == null && selectedPeer == peer.fingerprint) HudButtonStyle.Primary else HudButtonStyle.Secondary,
                        accent = Cyber.Cyan,
                        height = 38.dp
                    )
                }
            }
            if (groups.isNotEmpty()) {
                Text("Группы", style = CyberText.Label, color = Cyber.Violet)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    groups.forEach { group ->
                        HudButton(
                            group.name,
                            {
                                selectedGroup = group.id
                                selectedPeer = null
                                status = null
                            },
                            style = if (selectedGroup == group.id) HudButtonStyle.Primary else HudButtonStyle.Secondary,
                            accent = Cyber.Violet,
                            height = 38.dp
                        )
                    }
                }
            }

            HudDivider(accent = Cyber.Cyan)
            HudTextField(groupName, { groupName = it.take(64) }, label = "Создать группу", placeholder = "Телефоны и ПК", accent = Cyber.Violet, testTag = "mesh-group-name")
            Text("Участники", style = CyberText.Label, color = Cyber.TextDim)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                activePeers.forEach { peer ->
                    val chosen = peer.fingerprint in selectedMembers
                    HudButton(
                        if (chosen) "✓ ${peer.name}" else peer.name,
                        {
                            selectedMembers = if (chosen) selectedMembers - peer.fingerprint else selectedMembers + peer.fingerprint
                        },
                        style = if (chosen) HudButtonStyle.Primary else HudButtonStyle.Secondary,
                        accent = Cyber.Violet,
                        height = 36.dp
                    )
                }
            }
            HudButton(
                if (busy) "Создаю…" else "Создать подписанную группу",
                {
                    busy = true
                    status = null
                    scope.launch {
                        runCatching { node.createGroup(groupName, selectedMembers) }
                            .onSuccess { group ->
                                selectedGroup = group.id
                                selectedPeer = null
                                groupName = ""
                                selectedMembers = emptySet()
                                status = "Группа «${group.name}» создана и отправлена участникам."
                            }
                            .onFailure { status = it.message ?: "Не удалось создать группу." }
                        busy = false
                    }
                },
                Modifier.fillMaxWidth().testTag("mesh-group-create"),
                style = HudButtonStyle.Secondary,
                accent = Cyber.Violet,
                height = 40.dp,
                enabled = !busy && groupName.isNotBlank() && selectedMembers.isNotEmpty()
            )

            visible.takeLast(12).forEach { item ->
                val mine = item.envelope.senderFingerprint == node.identity.fingerprint
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                    Text(if (mine) "Вы" else peers.firstOrNull { it.fingerprint == item.envelope.senderFingerprint }?.name ?: "Устройство",
                        style = CyberText.Label, color = if (mine) Cyber.Cyan else Cyber.Violet)
                    Column(Modifier.weight(1f)) {
                        Text(cleartext[item.envelope.id] ?: "Проверяю подпись и расшифровываю…", style = NexusTypography.bodySmall, color = Cyber.Text)
                        Text(
                            when (item.status) {
                                MeshMessageStatus.RECEIVED -> "Получено"
                                MeshMessageStatus.LOCAL -> "На этом устройстве"
                                MeshMessageStatus.SENT -> "Доставлено"
                                MeshMessageStatus.QUEUED -> "В очереди до подключения"
                            },
                            style = CyberText.Label, color = Cyber.TextFaint
                        )
                    }
                }
            }
            if (visible.isNotEmpty()) {
                HudButton(
                    "Очистить локальную историю",
                    { confirmClear = true },
                    Modifier.fillMaxWidth(),
                    style = HudButtonStyle.Secondary,
                    accent = Cyber.Red,
                    height = 38.dp
                )
            }

            HudTextField(draft, { draft = it.take(MeshMessageEnvelope.MAX_TEXT_CHARS) }, label = "Сообщение", placeholder = "Напиши сообщение…", accent = Cyber.Cyan, testTag = "mesh-message-input")
            HudButton(
                if (busy) "Отправляю…" else "Отправить",
                {
                    val groupId = selectedGroup
                    val peerFingerprint = selectedPeer
                    busy = true
                    status = null
                    scope.launch {
                        val result = when {
                            groupId != null -> node.sendGroupMessage(groupId, draft)
                            peerFingerprint != null -> node.sendDirectMessage(peerFingerprint, draft)
                            else -> null
                        }
                        status = when {
                            result == null -> "Выбери собеседника или группу."
                            result.error != null -> result.error
                            result.queued > 0 -> "Доставлено ${result.delivered}; зашифрованных копий в очереди: ${result.queued}."
                            else -> "Доставлено ${result.delivered} участникам."
                        }
                        if (result?.accepted == true) draft = ""
                        busy = false
                    }
                },
                Modifier.fillMaxWidth().testTag("mesh-message-send"),
                icon = NexIcons.Send,
                accent = Cyber.Cyan,
                enabled = !busy && draft.isNotBlank() && conversationId != null,
                height = 42.dp
            )
            status?.let { Text(it, style = NexusTypography.bodySmall, color = if (it.startsWith("Не удалось") || it.startsWith("Устройство")) Cyber.Red else Cyber.TextDim, modifier = Modifier.testTag("mesh-messenger-status")) }
        }
    }
}

@Composable
private fun PairingPanel(state: PairingState, onConfirm: () -> Unit, onReject: () -> Unit, onClose: () -> Unit) {
    val accent = when (state.status) {
        PairingState.Status.WAITING -> Cyber.Yellow
        PairingState.Status.PAIRED -> Cyber.Green
        PairingState.Status.FAILED -> Cyber.Red
    }
    HudPanel(Modifier.fillMaxWidth().testTag("mesh-pairing"), accent = accent,
        title = if (state.incoming) "Запрос от «${state.peerName}»" else "Подключение к «${state.peerName}»", index = state.peerDeviceId) {
        when (state.status) {
            PairingState.Status.WAITING -> {
                Text("Сверь код на обоих телефонах:", style = NexusTypography.bodyMedium, color = Cyber.TextDim)
                Text(state.sas, style = CyberText.Hero.copy(fontSize = 40.sp), modifier = Modifier.fillMaxWidth().testTag("mesh-sas"),
                    textAlign = TextAlign.Center)
                HudLabel(
                    when {
                        state.localConfirmed && !state.remoteConfirmed -> "Ты подтвердил — ждём подтверждения на другом телефоне"
                        state.remoteConfirmed && !state.localConfirmed -> "Другой телефон уже подтвердил"
                        else -> "Если цифры отличаются — отклони: кто-то вмешался в соединение"
                    },
                    color = accent, maxLines = 2
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HudButton("Код совпадает", onConfirm, Modifier.weight(1f).testTag("mesh-confirm"), icon = NexIcons.Check,
                        accent = Cyber.Green, enabled = !state.localConfirmed)
                    HudButton("Отклонить", onReject, Modifier.testTag("mesh-reject"), style = HudButtonStyle.Danger)
                }
            }
            PairingState.Status.PAIRED -> {
                Text("Сопряжено: «${state.peerName}» теперь доверенное устройство. Канал — взаимный TLS с закреплёнными ключами.",
                    style = NexusTypography.bodyMedium, color = Cyber.Text, modifier = Modifier.testTag("mesh-paired"))
                HudButton("Готово", onClose, style = HudButtonStyle.Secondary, accent = Cyber.Green, height = 40.dp)
            }
            PairingState.Status.FAILED -> {
                Text(state.error ?: "Сопряжение не удалось.", style = NexusTypography.bodyMedium, color = Cyber.Text)
                HudButton("Закрыть", onClose, style = HudButtonStyle.Secondary, accent = Cyber.Red, height = 40.dp)
            }
        }
    }
}

@Composable
private fun InvitePanel(invite: MeshInvite, onClose: () -> Unit) {
    val context = LocalContext.current
    val link = remember(invite) { invite.toLink() }
    var left by remember(invite) { mutableStateOf(invite.expiresAtEpochSec - System.currentTimeMillis() / 1000) }
    val mainHandler = remember(invite) { Handler(Looper.getMainLooper()) }
    DisposableEffect(invite, mainHandler) {
        val tick = object : Runnable {
            override fun run() {
                left = invite.expiresAtEpochSec - System.currentTimeMillis() / 1000
                if (left > 0) mainHandler.postDelayed(this, 1_000)
            }
        }
        mainHandler.postDelayed(tick, 1_000)
        onDispose { mainHandler.removeCallbacks(tick) }
    }
    HudPanel(Modifier.fillMaxWidth().testTag("mesh-invite-panel"), accent = Cyber.Yellow, title = "Приглашение", index = if (left > 0) "${left / 60}:${"%02d".format(left % 60)}" else "ИСТЕКЛО") {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QrCode(link, Modifier.size(220.dp)) }
        Text(
            "Отсканируй этот код вторым телефоном в NEXUS → Mesh → «Сканировать QR». Или отправь себе ссылку. Она одноразовая и действует 10 минут, а без подтверждения шести цифр на обоих экранах доступ всё равно не откроется.",
            style = NexusTypography.bodySmall, color = Cyber.TextDim
        )
        Text(link, style = CyberText.Label, color = Cyber.TextFaint, maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("mesh-invite-link"))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HudButton("Копировать", {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("NEXUS Mesh", link))
            }, Modifier.weight(1f), style = HudButtonStyle.Secondary, icon = NexIcons.Copy, accent = Cyber.Yellow, height = 42.dp)
            HudButton("Отправить", {
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), "Ссылка NEXUS Mesh")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }, Modifier.weight(1f), style = HudButtonStyle.Secondary, icon = NexIcons.Send, accent = Cyber.Yellow, height = 42.dp)
        }
        HudButton("Отменить приглашение", onClose, style = HudButtonStyle.Ghost, accent = Cyber.TextDim, height = 38.dp)
    }
}

/** QR code drawn from ZXing's bit matrix: no bitmap, crisp at any size. */
@Composable
private fun QrCode(text: String, modifier: Modifier) {
    val matrix = remember(text) {
        runCatching {
            QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0,
                mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2))
        }.getOrNull()
    }
    Canvas(modifier.background(Color.White).testTag("mesh-qr")) {
        val m = matrix ?: return@Canvas
        val cell = size.minDimension / m.width
        for (y in 0 until m.height) for (x in 0 until m.width) {
            if (m.get(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

private fun scanQr(context: Context, onResult: (String) -> Unit, onError: (String) -> Unit) {
    runCatching {
        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(context).startScan()
            .addOnSuccessListener { barcode -> barcode.rawValue?.let(onResult) ?: onError("QR-код пустой.") }
            .addOnFailureListener { onError("Сканер недоступен: " + (it.message ?: "нет сервисов Google") + ". Вставь ссылку вручную.") }
    }.onFailure { onError("Сканер недоступен на этом телефоне — вставь ссылку вручную.") }
}

@Composable
private fun PeerCard(node: MeshNode, peer: TrustedPeer, online: ai.hybrid.commandcenter.mesh.SessionInfo?, seenOnLan: Boolean) {
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val accent = when {
        !peer.active -> Cyber.TextFaint
        online != null -> Cyber.Green
        seenOnLan -> Cyber.Cyan
        else -> Cyber.Violet
    }
    HudPanel(Modifier.fillMaxWidth().testTag("mesh-peer-" + peer.deviceId), accent = accent, title = peer.name, index = peer.deviceId) {
        HudLabel(
            when {
                !peer.active -> "Доверие отозвано"
                online != null -> "На связи · " + online.tls + (online.rttMs?.let { " · $it мс" } ?: "") + " · " + online.address
                seenOnLan -> "Найден в этой Wi-Fi сети"
                peer.lastSeenAt > 0 -> "Не в сети · был " + SimpleDateFormat("dd.MM HH:mm", Locale.ROOT).format(Date(peer.lastSeenAt))
                else -> "Не в сети"
            },
            color = accent, maxLines = 2
        )
        online?.capabilities?.let { caps ->
            HudLabel(
                "Ядро: " + caps.optString("core") + " · ОЗУ свободно " + caps.optLong("ramFreeMb") + " МБ · заряд " +
                    caps.opt("battery") + "% · режим " + caps.optString("profile"),
                color = Cyber.TextDim, maxLines = 3
            )
        }
        if (peer.active) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HudButton(if (online != null) "Проверить связь" else "Подключить", {
                    busy = true
                    scope.launch {
                        result = runCatching {
                            if (online == null) node.connect(peer, MeshRuntime.addressesFor(peer))
                            val rtt = node.ping(peer.fingerprint)
                            if (rtt != null) "Связь есть: $rtt мс туда-обратно" else "Ответа нет"
                        }.getOrElse { it.message ?: "Не удалось соединиться." }
                        busy = false
                    }
                }, Modifier.weight(1f).testTag("mesh-connect-" + peer.deviceId), style = HudButtonStyle.Secondary,
                    icon = NexIcons.Activity, accent = accent, enabled = !busy, height = 40.dp)
                HudButton("Отозвать", { node.revoke(peer.fingerprint) }, style = HudButtonStyle.Danger, height = 40.dp)
            }
            HudTextField(prompt, { prompt = it }, label = "Задача для этого телефона",
                placeholder = "Например: кратко объясни, что такое NEXUS", accent = accent, testTag = "mesh-task-" + peer.deviceId)
            HudButton(if (busy) "Выполняется…" else "Выполнить там", {
                busy = true
                result = null
                scope.launch {
                    val outcome = submitMeshPrompt(prompt) { node.runRemote(peer.fingerprint, MeshOp.INFERENCE_RUN, it) }
                    result = if (outcome.ok) outcome.output else "Отказ: " + outcome.error
                    busy = false
                }
            }, Modifier.fillMaxWidth().testTag("mesh-run-" + peer.deviceId), icon = NexIcons.Send, accent = accent,
                enabled = !busy && prompt.isNotBlank(), height = 42.dp)
        }
        result?.let { Text(it, style = NexusTypography.bodyMedium, color = Cyber.Text, modifier = Modifier.testTag("mesh-result")) }
    }
}

@Composable
private fun TaskRow(task: MeshTaskRecord) {
    val color = when (task.status) {
        MeshTaskRecord.Status.DONE -> Cyber.Green
        MeshTaskRecord.Status.REJECTED, MeshTaskRecord.Status.FAILED -> Cyber.Red
        MeshTaskRecord.Status.CANCELLED -> Cyber.TextDim
        else -> Cyber.Yellow
    }
    Row(
        Modifier.fillMaxWidth().testTag(
            "mesh-task-" + (if (task.outgoing) "out-" else "in-") + task.op.name.lowercase() + "-" + task.status.name.lowercase()
        ),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top
    ) {
        Text(if (task.outgoing) "→" else "←", style = CyberText.Title, color = color)
        Column(Modifier.weight(1f)) {
            Text(task.op.title + " · " + task.peerName, style = CyberText.Heading.copy(fontSize = 13.sp), color = Cyber.Text, maxLines = 1)
            val duration = task.finishedAt?.let { " · " + String.format(Locale.ROOT, "%.1f с", (it - task.startedAt) / 1000.0) } ?: ""
            HudLabel(task.status.title + duration + if (task.note.isNotBlank()) " · " + task.note else "", color = color, maxLines = 2)
            task.output?.let { Text(it, style = NexusTypography.bodySmall, color = Cyber.TextDim) }
        }
    }
}
