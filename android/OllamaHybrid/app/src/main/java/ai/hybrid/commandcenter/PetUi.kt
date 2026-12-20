package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.ui.crystal
import ai.hybrid.commandcenter.ui.glassKey
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Brush
import ai.hybrid.commandcenter.androidbridge.DeviceInspector
import ai.hybrid.commandcenter.nexus.NexPetStore
import ai.hybrid.commandcenter.nexus.PetMood
import ai.hybrid.commandcenter.nexus.PetRules
import ai.hybrid.commandcenter.ui.Cyber
import ai.hybrid.commandcenter.ui.CyberText
import ai.hybrid.commandcenter.ui.EffectsMode
import ai.hybrid.commandcenter.ui.HudChip
import ai.hybrid.commandcenter.ui.HudLabel
import ai.hybrid.commandcenter.ui.HudPanel
import ai.hybrid.commandcenter.ui.HudProgress
import ai.hybrid.commandcenter.ui.HudSectionTitle
import ai.hybrid.commandcenter.ui.HudShapes
import ai.hybrid.commandcenter.ui.JpFamily
import ai.hybrid.commandcenter.ui.NexPetRobot
import ai.hybrid.commandcenter.ui.NexusTypography
import ai.hybrid.commandcenter.ui.cjkAware
import ai.hybrid.commandcenter.ui.hud
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val PET_NAME = "Пиксель"

internal fun moodGlyph(mood: PetMood): String = when (mood) {
    PetMood.HAPPY -> "元気"
    PetMood.PROUD -> "誇"
    PetMood.WORRIED -> "不安"
    PetMood.TIRED -> "疲労"
    PetMood.SLEEPY -> "睡眠"
    PetMood.LONELY -> "寂"
    PetMood.CHARGING -> "充電"
}

internal fun moodColor(mood: PetMood): Color = when (mood) {
    PetMood.HAPPY, PetMood.PROUD -> Cyber.Green
    PetMood.WORRIED -> Cyber.Amber
    PetMood.TIRED -> Cyber.Red
    PetMood.SLEEPY, PetMood.LONELY -> Cyber.Violet
    PetMood.CHARGING -> Cyber.Yellow
}

/** Live facts the pet's mood depends on, refreshed while the home screen is visible. */
private class PetVitals(val now: Long, val battery: Int?, val charging: Boolean)

@Composable
private fun rememberPetVitals(): PetVitals {
    val context = LocalContext.current
    var vitals by remember { mutableStateOf(PetVitals(System.currentTimeMillis(), null, false)) }
    LaunchedEffect(Unit) {
        while (true) {
            val diag = withContext(Dispatchers.IO) { runCatching { DeviceInspector(context.applicationContext).diagnostics() }.getOrNull() }
            vitals = PetVitals(System.currentTimeMillis(), diag?.batteryPercent, diag?.charging == true)
            delay(20_000)
        }
    }
    return vitals
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PetStage(chat: ChatController, mode: EffectsMode, size: Dp = 44.dp) {
    val vitals = rememberPetVitals()
    val pet = chat.pet
    val hour = remember(vitals.now) { NexPetStore.hourNow() }
    val idle = (vitals.now - chat.lastActivityAt).coerceAtLeast(0L)
    val mood = PetRules.mood(pet, vitals.battery, vitals.charging, vitals.now, hour, idle)
    val accent = moodColor(mood)
    val level = PetRules.level(pet.xp)
    var bubble by remember { mutableStateOf<String?>(null) }
    var sheet by remember { mutableStateOf(false) }
    val sleeping = !chat.isRunning && !chat.speaking && PetRules.sleeping(idle, hour)
    val openProfile = {
        chat.touchActivity()
        sheet = true
    }

    LaunchedEffect(bubble) {
        if (bubble != null) {
            delay(5_000)
            bubble = null
        }
    }

    Column(Modifier.fillMaxWidth().testTag("pet-status"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .crystal(HudShapes.Card, accent, edge = 0.44f)
                .combinedClickable(
                    onClickLabel = "Поздороваться с Пикселем",
                    onClick = {
                        chat.touchActivity()
                        bubble = PetRules.reaction(pet, mood, vitals.battery, hour, chat.userName)
                    },
                    onLongClickLabel = "Открыть профиль Пикселя",
                    onLongClick = openProfile
                )
                .padding(start = 8.dp, end = 8.dp, top = 7.dp, bottom = 7.dp)
                .testTag("pet"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier.size(size + 6.dp).glassKey(CircleShape, accent),
                contentAlignment = Alignment.Center
            ) {
                NexPetRobot(accent, mode, sleeping, size = size)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(PET_NAME, style = CyberText.Heading, color = Cyber.Text, maxLines = 1)
                Text(
                    "Уровень $level · ${if (sleeping) "спит" else mood.title}",
                    style = NexusTypography.bodySmall,
                    color = Cyber.TextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Box(Modifier.fillMaxWidth().height(3.dp).background(accent.copy(alpha = 0.19f), CircleShape)) {
                    Box(Modifier.fillMaxWidth(PetRules.progress(pet.xp)).height(3.dp)
                        .background(Brush.horizontalGradient(listOf(Cyber.Violet, accent)), CircleShape))
                }
            }
            TextButton(
                onClick = openProfile,
                modifier = Modifier.testTag("pet-profile").glassKey(CircleShape, accent),
                colors = ButtonDefaults.textButtonColors(contentColor = accent)
            ) { Text("Профиль", style = NexusTypography.labelMedium, maxLines = 1) }
        }

        AnimatedVisibility(visible = bubble != null, enter = fadeIn(), exit = fadeOut()) {
            Text(
                bubble.orEmpty(),
                style = NexusTypography.bodyMedium,
                color = Cyber.Text,
                modifier = Modifier.fillMaxWidth().clip(HudShapes.Card)
                    .background(Cyber.Panel.copy(alpha = 0.96f))
                    .border(1.dp, Cyber.Cyan.copy(alpha = 0.14f), HudShapes.Card)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .testTag("pet-bubble")
            )
        }
    }
    chat.petNews?.let { news ->
        LaunchedEffect(news) { delay(9_000); chat.consumePetNews() }
        HudChip(news, Cyber.Yellow, Modifier.testTag("pet-news"), onClick = { chat.consumePetNews() })
    }
    if (sheet) PetSheet(chat, mood, vitals, mode, sleeping) { sheet = false }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PetSheet(
    chat: ChatController,
    mood: PetMood,
    vitals: PetVitals,
    mode: EffectsMode,
    sleeping: Boolean,
    onDismiss: () -> Unit
) {
    val pet = chat.pet
    val level = PetRules.level(pet.xp)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Cyber.Night,
        contentColor = Cyber.Text
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).navigationBarsPadding()
                .testTag("pet-sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(
                    Modifier.size(72.dp).clip(HudShapes.Octagon).background(moodColor(mood).copy(alpha = 0.12f))
                        .border(1.dp, moodColor(mood), HudShapes.Octagon),
                    contentAlignment = Alignment.Center
                ) {
                    NexPetRobot(moodColor(mood), mode, sleeping, size = 66.dp)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(PET_NAME, style = CyberText.Title, color = Cyber.Text)
                    HudLabel("Уровень $level", color = Cyber.TextDim)
                    HudProgress(PetRules.progress(pet.xp), accent = Cyber.Cyan)
                    HudLabel("Опыт ${pet.xp} · до уровня ${level + 1}: ${PetRules.levelStart(level + 1) - pet.xp}", color = Cyber.TextDim)
                }
            }
            HudPanel(Modifier.fillMaxWidth(), accent = moodColor(mood), title = "Настроение", index = moodGlyph(mood)) {
                Text(mood.title + " — " + mood.note + ".", style = NexusTypography.bodyMedium, color = Cyber.Text)
                Text(
                    "Настроение честное: его задают последние ответы, заряд телефона и то, как давно мы общались.",
                    style = NexusTypography.bodySmall, color = Cyber.TextDim
                )
                vitals.battery?.let {
                    HudLabel("Энергия = заряд телефона: $it%" + if (vitals.charging) " · заряжается" else "", color = Cyber.TextDim)
                }
            }
            HudSectionTitle("Счётчики", trailing = "記録")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatBox("Ответов", pet.answers)
                StatBox("Голосом", pet.voiceAnswers)
                StatBox("Миссий совета", pet.councilMissions)
                StatBox("Без интернета", pet.offlineAnswers)
                StatBox("Дней подряд", pet.streakDays)
                StatBox("Ошибок", pet.errors)
            }
            HudSectionTitle("Достижения", trailing = "${pet.achievements.size}/${PetRules.achievements.size}")
            PetRules.achievements.forEach { achievement ->
                val unlocked = achievement.id in pet.achievements
                Row(
                    Modifier.fillMaxWidth().alpha(if (unlocked) 1f else 0.45f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        Modifier.size(40.dp).clip(HudShapes.Small)
                            .background(if (unlocked) Cyber.Yellow.copy(alpha = 0.16f) else Cyber.Panel)
                            .border(1.dp, if (unlocked) Cyber.Yellow else Cyber.TextFaint, HudShapes.Small),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (unlocked) achievement.glyph else "?",
                            style = TextStyle(fontFamily = JpFamily, fontWeight = FontWeight.Bold, fontSize = 18.sp),
                            color = if (unlocked) Cyber.Yellow else Cyber.TextFaint
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(achievement.title, style = CyberText.Heading, color = Cyber.Text)
                        Text(achievement.description, style = NexusTypography.bodySmall, color = Cyber.TextDim)
                    }
                }
            }
            Text(
                "Опыт даётся только за настоящие дела: ответ — 10, голосом — 15, миссия совета — 30, новая модель — 20, первый раз за день — ещё 5.",
                style = NexusTypography.bodySmall, color = Cyber.TextFaint
            )
            Box(Modifier.size(1.dp, 12.dp))
        }
    }
}

@Composable
private fun StatBox(title: String, value: Int) {
    Column(
        Modifier.width(104.dp).hud(Cyber.Violet, cut = 8.dp).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text("$value", style = CyberText.Title.copy(fontSize = 20.sp), color = Cyber.Text)
        Text(cjkAware(title.uppercase()), style = CyberText.Label.copy(letterSpacing = 0.4.sp), color = Cyber.TextDim, maxLines = 2)
    }
}
