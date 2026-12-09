package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.androidbridge.BridgeAuditEntry
import ai.hybrid.commandcenter.nexus.AgentJournalRecord
import ai.hybrid.commandcenter.nexus.InstalledNexusModel
import ai.hybrid.commandcenter.nexus.MissionRecord
import ai.hybrid.commandcenter.nexus.MissionStatus
import ai.hybrid.commandcenter.nexus.NexusModelStorage
import ai.hybrid.commandcenter.ui.HairlineDivider
import ai.hybrid.commandcenter.ui.NexIcons
import ai.hybrid.commandcenter.ui.NexusColors
import ai.hybrid.commandcenter.ui.SectionCard
import ai.hybrid.commandcenter.ui.SoftButton
import ai.hybrid.commandcenter.ui.Tag
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class MissionConsoleSnapshot(
    val missions: List<MissionRecord>,
    val selectedMission: MissionRecord?,
    val agents: List<AgentJournalRecord>,
    val audit: List<BridgeAuditEntry>,
    val activeModel: InstalledNexusModel?,
    val installedModelCount: Int,
    val readAtMillis: Long
)

/**
 * Operational console backed by the local mission journal, model registry,
 * and append-only tool audit. No synthetic progress.
 */
@Composable
fun MissionConsoleScreen(
    modifier: Modifier = Modifier,
    chat: ChatController,
    onNavigate: (DeckTarget) -> Unit
) {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as NexusApplication }
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<MissionConsoleSnapshot?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshError by remember { mutableStateOf<String?>(null) }

    suspend fun refreshSnapshot() {
        if (refreshing) return
        refreshing = true
        try {
            snapshot = withContext(Dispatchers.IO) { loadMissionConsoleSnapshot(app) }
            refreshError = null
        } catch (error: Exception) {
            refreshError = error.message ?: "Не удалось прочитать локальный журнал."
        } finally {
            refreshing = false
        }
    }

    LaunchedEffect(chat.isRunning) {
        while (true) {
            refreshSnapshot()
            delay(if (chat.isRunning) 2_500L else 12_000L)
        }
    }

    val data = snapshot
    val mission = data?.selectedMission
    val missionActive = mission?.status in setOf(
        MissionStatus.QUEUED, MissionStatus.RUNNING, MissionStatus.VERIFYING, MissionStatus.AWAITING_INPUT
    )
    val modelName = chat.coreModelName ?: if (chat.needsSetup) "Ядро не подключено" else "Модель не определена"

    Column(
        modifier.fillMaxSize()
            .testTag("mission-console")
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("ОПЕРАТИВНЫЙ ЦЕНТР", style = MaterialTheme.typography.labelSmall, color = NexusColors.NeonCyan)
                Text("Mission Console", style = MaterialTheme.typography.headlineSmall, color = NexusColors.TextPrimary)
                Text(
                    "Миссии, модель, агенты и подтверждённые действия",
                    style = MaterialTheme.typography.bodySmall,
                    color = NexusColors.TextSecondary
                )
            }
            SoftButton(
                if (refreshing) "Читаю…" else "Обновить",
                { scope.launch { refreshSnapshot() } },
                icon = NexIcons.Activity,
                tint = NexusColors.NeonCyan,
                enabled = !refreshing,
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }

        refreshError?.let {
            Tag("Ошибка чтения журнала", NexusColors.SignalRed)
            Text(it, style = MaterialTheme.typography.bodySmall, color = NexusColors.SignalRed)
        }

        SectionCard(
            title = if (missionActive) "Текущая миссия" else "Последняя миссия",
            icon = NexIcons.Activity,
            accent = if (chat.isRunning || missionActive) NexusColors.NeonViolet else NexusColors.NeonCyan
        ) {
            if (chat.isRunning) {
                Tag(if (chat.councilMode) "СОВЕТ РАБОТАЕТ" else "NEX РАБОТАЕТ", NexusColors.NeonViolet)
                Text(
                    chat.status.ifBlank { "Задача выполняется." },
                    style = MaterialTheme.typography.bodyMedium,
                    color = NexusColors.TextPrimary
                )
                SoftButton(
                    "Остановить выполнение",
                    { chat.cancel() },
                    icon = NexIcons.Square,
                    tint = NexusColors.SignalRed,
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            if (mission == null) {
                Text(
                    if (chat.isRunning) "Запись миссии появится после фиксации результата."
                    else "Сохранённых миссий пока нет. Запусти задачу в Studio или Council.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = NexusColors.TextSecondary
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Tag(missionStatusLabel(mission.status), missionStatusColor(mission.status))
                    Spacer(Modifier.weight(1f))
                    Text(timeLabel(mission.updatedAt), style = MaterialTheme.typography.labelSmall, color = NexusColors.TextMuted)
                }
                Text(
                    mission.goal,
                    style = MaterialTheme.typography.titleSmall,
                    color = NexusColors.TextPrimary
                )
                mission.result?.takeIf { it.isNotBlank() }?.let {
                    Text("Результат: " + it.take(260), style = MaterialTheme.typography.bodySmall, color = NexusColors.TextSecondary)
                }
                mission.error?.takeIf { it.isNotBlank() }?.let {
                    Text("Ошибка: " + it.take(220), style = MaterialTheme.typography.bodySmall, color = NexusColors.SignalRed)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftButton("Studio", { onNavigate(DeckTarget.STUDIO) }, icon = NexIcons.MessageSquare, modifier = Modifier.heightIn(min = 48.dp))
                SoftButton("Council", { onNavigate(DeckTarget.COUNCIL) }, icon = NexIcons.Users, modifier = Modifier.heightIn(min = 48.dp))
            }
        }

        SectionCard(title = "Модель и runtime", icon = NexIcons.Cpu, accent = NexusColors.NeonCyan) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(modelName, style = MaterialTheme.typography.titleSmall, color = NexusColors.TextPrimary)
                    Text("Маршрут: " + chat.coreLocation.label, style = MaterialTheme.typography.bodySmall, color = NexusColors.TextSecondary)
                }
                Tag(if (chat.needsSetup) "OFFLINE" else "НАСТРОЕНО", if (chat.needsSetup) NexusColors.SignalAmber else NexusColors.SignalGreen)
            }
            data?.activeModel?.let { active ->
                Text(
                    active.runtime.name + " · " + formatConsoleBytes(active.sizeBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = NexusColors.TextSecondary
                )
                Text(
                    if (active.verifiedAt > 0L) "SHA-256 проверен · " + active.sha256.take(12) + "…"
                    else "Целостность файла ещё не проверена",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active.verifiedAt > 0L) NexusColors.SignalGreen else NexusColors.SignalAmber
                )
            }
            Text(
                "Установлено локальных моделей: " + (data?.installedModelCount?.toString() ?: "—"),
                style = MaterialTheme.typography.bodySmall,
                color = NexusColors.TextSecondary
            )
            chat.lastLatencyMs?.let {
                Text(
                    "Последний ответ: " + String.format(Locale.ROOT, "%.1f с", it / 1000.0),
                    style = MaterialTheme.typography.labelSmall,
                    color = NexusColors.TextMuted
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftButton("Model Center", { onNavigate(DeckTarget.MODELS) }, icon = NexIcons.Boxes, modifier = Modifier.heightIn(min = 48.dp))
                SoftButton("Device Core", { onNavigate(DeckTarget.DEVICE) }, icon = NexIcons.Smartphone, modifier = Modifier.heightIn(min = 48.dp))
            }
        }

        SectionCard(title = "Состояние агентов", icon = NexIcons.Users, accent = NexusColors.NeonViolet) {
            val agents = data?.agents.orEmpty()
            if (agents.isEmpty()) {
                Text(
                    "Для выбранной миссии нет сохранённых результатов агентов.",
                    style = MaterialTheme.typography.bodySmall,
                    color = NexusColors.TextSecondary
                )
            } else {
                agents.forEachIndexed { index, agent ->
                    AgentResultRow(agent)
                    if (index < agents.lastIndex) HairlineDivider()
                }
            }
        }

        SectionCard(title = "Журнал инструментов", icon = NexIcons.History, accent = NexusColors.NeonCyan) {
            val events = data?.audit.orEmpty()
            if (events.isEmpty()) {
                Text("Инструменты ещё не запускались.", style = MaterialTheme.typography.bodySmall, color = NexusColors.TextSecondary)
            } else {
                events.forEachIndexed { index, event ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(event.toolId, style = MaterialTheme.typography.titleSmall, color = NexusColors.TextPrimary)
                            Text(
                                event.initiator + " · " + (event.transport ?: "транспорт не выбран") + " · " + timeLabel(event.createdAtEpochMillis),
                                style = MaterialTheme.typography.labelSmall,
                                color = NexusColors.TextMuted,
                                maxLines = 2
                            )
                        }
                        Tag(event.outcome, auditColor(event.outcome))
                    }
                    Text(event.detail.take(180), style = MaterialTheme.typography.bodySmall, color = NexusColors.TextSecondary)
                    if (index < events.lastIndex) HairlineDivider()
                }
            }
        }

        SectionCard(title = "История миссий", icon = NexIcons.History, accent = NexusColors.NeonViolet) {
            val missions = data?.missions.orEmpty()
            if (missions.isEmpty()) {
                Text("История пока пуста.", style = MaterialTheme.typography.bodySmall, color = NexusColors.TextSecondary)
            } else {
                missions.take(8).forEachIndexed { index, item ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(item.goal, style = MaterialTheme.typography.bodyMedium, color = NexusColors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(timeLabel(item.updatedAt), style = MaterialTheme.typography.labelSmall, color = NexusColors.TextMuted)
                        }
                        Tag(missionStatusLabel(item.status), missionStatusColor(item.status))
                    }
                    if (index < missions.take(8).lastIndex) HairlineDivider()
                }
            }
        }

        data?.let {
            Text(
                "Локальный журнал обновлён: " + timeLabel(it.readAtMillis) +
                    ". Статусы и результаты не генерируются искусственно.",
                style = MaterialTheme.typography.labelSmall,
                color = NexusColors.TextMuted
            )
        }
    }
}

private fun loadMissionConsoleSnapshot(app: NexusApplication): MissionConsoleSnapshot {
    val missions = app.missionJournal.getRecentMissions(12)
    val activeStatuses = setOf(
        MissionStatus.QUEUED, MissionStatus.RUNNING, MissionStatus.VERIFYING, MissionStatus.AWAITING_INPUT
    )
    val selected = missions.firstOrNull { it.status in activeStatuses } ?: missions.firstOrNull()
    val agents = selected?.let { app.missionJournal.getAgentResults(it.id) }.orEmpty()
    val storage = NexusModelStorage(app)
    return MissionConsoleSnapshot(
        missions = missions,
        selectedMission = selected,
        agents = agents,
        audit = app.missionJournal.getRecentToolAudit(12),
        activeModel = storage.activeModel(),
        installedModelCount = storage.listInstalled().size,
        readAtMillis = System.currentTimeMillis()
    )
}

@Composable
private fun AgentResultRow(agent: AgentJournalRecord) {
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(agent.agentName, style = MaterialTheme.typography.titleSmall, color = NexusColors.TextPrimary)
            Text(agent.role + " · " + timeLabel(agent.createdAt), style = MaterialTheme.typography.labelSmall, color = NexusColors.TextMuted)
            val detail = agent.error?.takeIf { it.isNotBlank() } ?: agent.output
            detail?.takeIf { it.isNotBlank() }?.let {
                Text(it.take(220), style = MaterialTheme.typography.bodySmall, color = NexusColors.TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        Tag(agentStatusLabel(agent.status), agentStatusColor(agent.status))
    }
}

private fun missionStatusLabel(status: MissionStatus): String = when (status) {
    MissionStatus.DRAFT -> "Черновик"
    MissionStatus.QUEUED -> "В очереди"
    MissionStatus.RUNNING -> "Работает"
    MissionStatus.VERIFYING -> "Проверка"
    MissionStatus.AWAITING_INPUT -> "Ждёт ответа"
    MissionStatus.COMPLETED -> "Готово"
    MissionStatus.FAILED -> "Ошибка"
    MissionStatus.CANCELLED -> "Отменена"
    MissionStatus.INTERRUPTED -> "Прервана"
}

private fun missionStatusColor(status: MissionStatus): Color = when (status) {
    MissionStatus.QUEUED, MissionStatus.AWAITING_INPUT -> NexusColors.SignalAmber
    MissionStatus.RUNNING, MissionStatus.VERIFYING -> NexusColors.NeonViolet
    MissionStatus.COMPLETED -> NexusColors.SignalGreen
    MissionStatus.FAILED, MissionStatus.INTERRUPTED -> NexusColors.SignalRed
    MissionStatus.DRAFT, MissionStatus.CANCELLED -> NexusColors.TextMuted
}

private fun agentStatusLabel(status: String): String = when (status.uppercase(Locale.ROOT)) {
    "SUCCESS", "COMPLETED" -> "Готов"
    "RUNNING" -> "Работает"
    "FAILED", "ERROR" -> "Ошибка"
    "SKIPPED" -> "Пропущен"
    else -> status
}

private fun agentStatusColor(status: String): Color = when (status.uppercase(Locale.ROOT)) {
    "SUCCESS", "COMPLETED" -> NexusColors.SignalGreen
    "RUNNING" -> NexusColors.NeonViolet
    "FAILED", "ERROR" -> NexusColors.SignalRed
    "SKIPPED" -> NexusColors.TextMuted
    else -> NexusColors.SignalAmber
}

private fun auditColor(outcome: String): Color = when {
    outcome.equals("SUCCESS", true) -> NexusColors.SignalGreen
    outcome.startsWith("DENIED", true) -> NexusColors.SignalAmber
    outcome.contains("TIMEOUT", true) || outcome.contains("FAILED", true) -> NexusColors.SignalRed
    else -> NexusColors.TextMuted
}

private fun formatConsoleBytes(bytes: Long): String {
    val value = bytes.coerceAtLeast(0L)
    val gb = value / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 1.0) String.format(Locale.ROOT, "%.1f ГБ", gb)
    else String.format(Locale.ROOT, "%.0f МБ", value / (1024.0 * 1024.0))
}

private fun timeLabel(epochMillis: Long): String =
    SimpleDateFormat("HH:mm, d MMM", Locale("ru")).format(Date(epochMillis))
