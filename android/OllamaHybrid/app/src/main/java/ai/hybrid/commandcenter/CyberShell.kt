package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.ui.crystal
import ai.hybrid.commandcenter.ui.glassKey
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.animation.core.animateDpAsState
import ai.hybrid.commandcenter.nexus.VoiceInput
import ai.hybrid.commandcenter.ui.Cyber
import ai.hybrid.commandcenter.ui.CyberText
import ai.hybrid.commandcenter.ui.EffectsMode
import ai.hybrid.commandcenter.ui.HudButton
import ai.hybrid.commandcenter.ui.HudButtonStyle
import ai.hybrid.commandcenter.ui.HudIconButton
import ai.hybrid.commandcenter.ui.HudLabel
import ai.hybrid.commandcenter.ui.HudShapes
import ai.hybrid.commandcenter.ui.HudTile
import ai.hybrid.commandcenter.ui.LocalEffects
import ai.hybrid.commandcenter.ui.MarkdownParser
import ai.hybrid.commandcenter.ui.MotionPolicy
import ai.hybrid.commandcenter.ui.NexIcon
import ai.hybrid.commandcenter.ui.NexIcons
import ai.hybrid.commandcenter.ui.NexState
import ai.hybrid.commandcenter.ui.NexHoloStage
import ai.hybrid.commandcenter.ui.NexusTypography
import ai.hybrid.commandcenter.ui.holoColorsFor
import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The five primary spaces; voice remains the central global action. */
enum class AppTab(val label: String, @DrawableRes val icon: Int) {
    HOME("Главная", NexIcons.House),
    CHAT("Чат", NexIcons.MessageSquare),
    COUNCIL("Совет", NexIcons.Users),
    MODULES("Модули", NexIcons.LayoutGrid),
    SETTINGS("Настройки", NexIcons.Settings2)
}

/** Tools that open as a full page from «Модули» (or from other screens). */
enum class ModulePage(val title: String, val subtitle: String, @DrawableRes val icon: Int, private val tint: () -> Color) {
    BROWSER("Браузер", "Сайты и агент в браузере", NexIcons.Globe, { Cyber.Cyan }),
    CONNECTORS("Плагины", "Магазин и аккаунты", NexIcons.Plug, { Cyber.Magenta }),
    ARCHIVE("Архив", "Файлы, PDF и поиск по материалам", NexIcons.Archive, { Cyber.Violet }),
    MODELS("Модели", "ИИ прямо на телефоне", NexIcons.Boxes, { Cyber.Cyan }),
    MESH("Mesh", "Сеть своих телефонов", NexIcons.Network, { Cyber.Magenta }),
    DEVICE("Устройство", "Состояние и управление телефоном", NexIcons.Smartphone, { Cyber.Green }),
    REPAIRS("Ремонт", "Журнал ошибок и самоисправление", NexIcons.Wrench, { Cyber.Amber }),
    STATUS("Мостик", "Состояние всех систем", NexIcons.Gauge, { Cyber.Cyan }),
    PLATFORM("Платформа", "Расширения и обновления", NexIcons.Layers, { Cyber.Violet }),
    SYSTEM("Система", "Хранилище и приватность", NexIcons.HardDrive, { Cyber.TextDim }),
    MISSIONS("Миссии", "Текущая задача, агенты и журнал действий", NexIcons.Activity, { Cyber.Violet });

    val accent: Color get() = tint()
}

/** Bottom dock with a separate touch area for every destination and voice. */
@Composable
fun CyberDock(
    selected: AppTab,
    onSelect: (AppTab) -> Unit,
    coreState: NexState,
    onCore: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(29.dp)
    val motion = MotionPolicy.animates(LocalEffects.current.effective)
    BoxWithConstraints(
        modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp)
            .crystal(shape, Cyber.Violet, base = Cyber.Panel, edge = 0.54f)
            .padding(horizontal = 4.dp, vertical = 5.dp)
    ) {
        val cell = maxWidth / (AppTab.entries.size + 1)
        val index = selected.ordinal + if (selected.ordinal >= AppTab.COUNCIL.ordinal) 1 else 0
        val x by animateDpAsState(cell * index, tween(if (motion) 260 else 0), label = "destination")
        Box(
            Modifier.offset(x = x).width(cell).height(54.dp).padding(horizontal = 1.dp)
                .glassKey(RoundedCornerShape(21.dp)),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(Modifier.width(20.dp).height(2.dp).background(Cyber.Cyan, CircleShape))
        }
        val compact = maxWidth < 355.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.18f
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AppTab.entries.forEach { tab ->
                if (tab == AppTab.COUNCIL) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { CoreButton(coreState, onCore) }
                }
                DockItem(tab, selected == tab, compact, Modifier.weight(1f)) { onSelect(tab) }
            }
        }
    }
}

@Composable
private fun DockItem(tab: AppTab, active: Boolean, compact: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color by animateColorAsState(if (active) Cyber.Cyan else Cyber.TextDim, tween(160), label = "dock")
    val shape = RoundedCornerShape(21.dp)
    Column(
        modifier
            .heightIn(min = 54.dp)
            .clip(shape)
            .clickable(role = Role.Tab, onClick = onClick)
            .testTag("tab-" + tab.name.lowercase())
            .semantics {
                contentDescription = tab.label
                selected = active
            }
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
    ) {
        NexIcon(tab.icon, tint = color, size = if (active) 23.dp else 21.dp)
        if (!compact || active) {
            Text(tab.label, style = CyberText.Label.copy(fontSize = if (compact) 9.sp else 10.sp, letterSpacing = 0.sp), color = color,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

/** The voice core: a lit disc with a spectral ring, coloured by the real state. */
@Composable
private fun CoreButton(state: NexState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val accent = when (state) {
        NexState.ERROR, NexState.ATTENTION -> Cyber.Red
        NexState.LISTENING -> Cyber.Cyan
        NexState.THINKING -> Cyber.Violet
        else -> Cyber.Cyan
    }
    Box(
        modifier.size(52.dp).clip(CircleShape)
            .background(Brush.sweepGradient(listOf(accent, Cyber.Violet, Cyber.Magenta, accent)))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("voice-core")
            .semantics { contentDescription = "Голос: говорить с NEX" },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(49.dp).background(Cyber.Void, CircleShape).padding(3.dp)
                .glassKey(CircleShape, accent, filled = true),
            contentAlignment = Alignment.Center
        ) {
            NexIcon(NexIcons.Mic, tint = Cyber.OnNeon, size = 24.dp)
        }
    }
}

/** Page header used by the Council, Modules and Settings tabs. */
@Composable
fun TabHeader(title: String, subtitle: String, @DrawableRes icon: Int, accent: Color = Cyber.Cyan, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            Modifier.size(48.dp).glassKey(HudShapes.Card, accent),
            contentAlignment = Alignment.Center
        ) { NexIcon(icon, tint = accent, size = 25.dp) }
        Column(Modifier.weight(1f)) {
            Text(title, style = CyberText.Title.copy(fontSize = 22.sp, lineHeight = 27.sp, letterSpacing = 0.4.sp), color = Cyber.Text)
            Text(subtitle, style = NexusTypography.bodySmall, color = Cyber.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

/** «Модули»: every tool as a tile — one tap opens it as a page. */
@Composable
fun ModulesTab(onOpen: (ModulePage) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        TabHeader("Модули", "Инструменты NEXUS: браузер, архив, модели, устройство и другое", NexIcons.LayoutGrid)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val pages = ModulePage.entries
            for (row in pages.chunked(2)) {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (page in row) {
                        HudTile(
                            page.icon, page.title, Modifier.weight(1f).fillMaxHeight().testTag("module-" + page.name.lowercase()),
                            subtitle = page.subtitle,
                            index = String.format(java.util.Locale.ROOT, "%02d", page.ordinal + 1),
                            accent = page.accent
                        ) { onOpen(page) }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** A full page over the shell: back button, title, then the tool itself. */
@Composable
fun ToolPage(title: String, onBack: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HudIconButton(NexIcons.ArrowLeft, onBack, size = 40.dp, contentDescription = "Назад")
            Text(title.uppercase(), style = CyberText.Title.copy(letterSpacing = 3.sp), color = Cyber.Text, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        content()
    }
}

/**
 * Talk mode: NEX listens, thinks and answers aloud — the big hologram does it
 * all on screen. Every phase is real: the recogniser's level drives the
 * mouth while listening, the request state drives thinking, the synthesiser
 * drives speaking.
 */
@Composable
fun VoiceOverlay(chat: ChatController, onClose: () -> Unit, onNeedSetup: () -> Unit) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val voice = remember(context, scope) { VoiceInput(context.applicationContext, scope) }
    var transcript by remember { mutableStateOf("") }
    var line by remember { mutableStateOf("Подготовка микрофона…") }
    var listening by remember { mutableStateOf(false) }
    var processing by remember { mutableStateOf(false) }
    var level by remember { mutableFloatStateOf(0f) }
    var asked by remember { mutableStateOf(false) }
    val smooth by animateFloatAsState(level, tween(120), label = "mic")

    fun submit(text: String) {
        val question = text
        if (question.isBlank()) return
        if (chat.isRunning) {
            line = "В чате ещё готовится ответ."
            return
        }
        if (!chat.send(question, fromVoice = true)) {
            if (!chat.settingsLoaded || chat.conversationId == null) {
                line = "Чат ещё загружается."
                return
            }
            onClose()
            onNeedSetup()
            return
        }
        asked = true
    }

    fun listen() {
        if (chat.isRunning) return
        transcript = ""
        asked = false
        line = "Подготовка микрофона…"
        listening = true
        voice.start { event ->
            when (event) {
                VoiceInput.Event.Listening -> line = "Говори по-русски"
                is VoiceInput.Event.Level -> level = ((event.rmsDb + 2f) / 12f).coerceIn(0f, 1f)
                is VoiceInput.Event.Partial -> transcript = event.text
                VoiceInput.Event.Processing -> {
                    level = 0f
                    processing = true
                    listening = false
                    line = "Распознаю запись…"
                }
                is VoiceInput.Event.Final -> {
                    level = 0f
                    processing = false
                    listening = false
                    transcript = event.text
                    submit(event.text)
                }
                is VoiceInput.Event.Error -> {
                    line = event.reason
                    level = 0f
                    processing = false
                    listening = false
                }
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else line = "Без доступа к микрофону голос не работает. Разреши его в настройках Android."
    }
    LaunchedEffect(Unit) {
        if (!chat.isRunning && !chat.speaking) permission.launch(Manifest.permission.RECORD_AUDIO)
        else line = "Можно задать вопрос после ответа."
    }
    DisposableEffect(Unit) { onDispose { voice.stop() } }
    BackHandler { voice.stop(); chat.stopSpeaking(); onClose() }

    val state = when {
        listening -> NexState.LISTENING
        processing || chat.isRunning -> NexState.THINKING
        chat.lastRunFailed && asked -> NexState.ERROR
        chat.speaking -> NexState.SUCCESS
        else -> chat.nexState
    }
    val answer = if (asked) {
        if (chat.isRunning) chat.streamingAnswer
        else chat.messages.lastOrNull()?.takeIf { it.role == "assistant" }?.content.orEmpty()
    } else ""

    ai.hybrid.commandcenter.ui.CyberBackdrop(
        Modifier
            .fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .testTag("voice-overlay"),
        scene = ai.hybrid.commandcenter.ui.BackdropScene.CITY,
        accent = Cyber.Magenta
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val speaker = chat.selectedChatAgent?.displayName ?: "Голос"
                HudLabel(
                    when (state) {
                        NexState.LISTENING -> "$speaker · слушаю"
                        NexState.THINKING -> "$speaker · думаю"
                        NexState.ERROR -> "$speaker · сбой"
                        else -> if (chat.speaking) "$speaker · говорю" else speaker
                    },
                    color = Cyber.Cyan,
                    modifier = Modifier.weight(1f)
                )
                HudIconButton(NexIcons.X, { voice.stop(); chat.stopSpeaking(); onClose() }, size = 40.dp, contentDescription = "Закрыть")
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                NexHoloStage(state, LocalEffects.current.effective, size = 204.dp, speaking = chat.speaking, level = smooth)
                Text(
                    transcript.ifBlank { if (asked) "" else line },
                    style = CyberText.Heading.copy(fontSize = 18.sp, lineHeight = 24.sp),
                    color = if (transcript.isBlank()) Cyber.TextDim else Cyber.Text,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!asked && transcript.isNotBlank()) HudLabel(line, color = Cyber.Violet)
                if (asked) {
                    val shown = MarkdownParser.plain(answer)
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        when {
                            chat.isRunning && shown.isBlank() -> HudLabel("Обрабатываю запрос…", color = Cyber.Violet)
                            chat.lastRunFailed -> Text(chat.lastError.orEmpty(), style = NexusTypography.bodyMedium, color = Cyber.Red,
                                textAlign = TextAlign.Center)
                            else -> Text(shown, style = NexusTypography.bodyLarge, color = Cyber.Text, textAlign = TextAlign.Center)
                        }
                        chat.speakError?.let { Text(it, style = CyberText.Label, color = Cyber.Amber, textAlign = TextAlign.Center) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    listening -> HudButton("Готово", {
                        voice.finish()
                        processing = true
                        listening = false
                        line = "Распознаю запись…"
                    }, icon = NexIcons.Check)
                    processing -> HudButton("Отменить", {
                        voice.stop()
                        processing = false
                        line = "Запись отменена."
                    }, style = HudButtonStyle.Secondary, icon = NexIcons.X)
                    chat.isRunning -> HudButton("Стоп", { chat.cancel() }, style = HudButtonStyle.Danger, icon = NexIcons.Square)
                    chat.speaking -> HudButton("Тише", { chat.stopSpeaking() }, style = HudButtonStyle.Secondary, icon = NexIcons.Square)
                    else -> HudButton(if (asked) "Ещё вопрос" else "Говорить", {
                        permission.launch(Manifest.permission.RECORD_AUDIO)
                    }, icon = NexIcons.Mic, accent = Cyber.Magenta)
                }
            }
        }
    }
}
