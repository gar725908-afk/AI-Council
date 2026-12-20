package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.ui.glassKey
import ai.hybrid.commandcenter.ui.crystal
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import ai.hybrid.commandcenter.nexus.MAX_CHAT_CONTEXT_TOKENS
import ai.hybrid.commandcenter.nexus.ChatContextScale
import ai.hybrid.commandcenter.ui.Cyber
import ai.hybrid.commandcenter.ui.CyberText
import ai.hybrid.commandcenter.ui.HudButton
import ai.hybrid.commandcenter.ui.HudIconButton
import ai.hybrid.commandcenter.ui.HudShapes
import ai.hybrid.commandcenter.ui.NexIcon
import ai.hybrid.commandcenter.ui.NexIcons
import ai.hybrid.commandcenter.ui.NexusTypography
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun ChatContextBar(chat: ChatController) {
    val tokens = chat.contextTokens
    var pending by rememberSaveable(chat.conversationId, tokens) { mutableStateOf<Int?>(null) }
    val shown = pending ?: tokens
    val position = if (shown == 0) 0f else 1f + ChatContextScale.position(shown)
    val rail = Cyber.Signature
    val tick = Cyber.TextDim
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChatContextControl(chat, preview = shown)
        Text("∞", style = CyberText.Title, color = if (shown == 0) Cyber.Cyan else Cyber.TextDim,
            modifier = Modifier.crystal(CircleShape, Cyber.Cyan, control = shown == 0).clickable(role = Role.Button,
                onClickLabel = "Автоматический контекст") {
                pending = null
                chat.setChatContextTokens(0)
            }.padding(horizontal = 10.dp, vertical = 8.dp).testTag("chat-context-infinity"))
        Slider(
            value = position,
            onValueChange = { pending = if (it < 0.5f) 0 else ChatContextScale.tokens(it - 1f) },
            onValueChangeFinished = {
                pending?.let { chat.setChatContextTokens(it) }
                pending = null
            },
            valueRange = 0f..(1f + ChatContextScale.end),
            colors = SliderDefaults.colors(thumbColor = Cyber.Cyan, activeTrackColor = Color.Transparent,
                inactiveTrackColor = Color.Transparent),
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("chat-context-inline")
                .drawBehind {
                    val margin = 3.dp.toPx()
                    val length = (size.width - 2 * margin).coerceAtLeast(0f)
                    val from = Offset(margin, center.y)
                    val to = Offset(margin + length, center.y)
                    drawLine(tick.copy(alpha = 0.24f), from, to, 5.dp.toPx(), StrokeCap.Round)
                    drawLine(rail, from, to, 3.dp.toPx(), StrokeCap.Round, alpha = 0.46f)
                    repeat(11) { i ->
                        drawCircle(tick, 1.15.dp.toPx(), Offset(margin + i * length / 10f, center.y))
                    }
                    val progress = position / (1f + ChatContextScale.end)
                    if (progress > 0) drawLine(rail, from, Offset(margin + progress * length, center.y),
                        5.dp.toPx(), StrokeCap.Round)
                }
                .semantics {
                    contentDescription = "Контекст в токенах, от автоматического до миллиона"
                    stateDescription = if (shown == 0) "Автоматически" else shown.toString()
                }
        )
    }
}

private fun Int.contextLabel(): String = when {
    this == 0 -> "∞"
    this == 1_000_000 -> "1 млн"
    this % 1024 == 0 -> "${this / 1024}К"
    else -> toString()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatContextControl(chat: ChatController, modifier: Modifier = Modifier, preview: Int) {
    var open by rememberSaveable(chat.conversationId) { mutableStateOf(false) }
    val accent = Cyber.Cyan
    val tokens = chat.contextTokens
    Row(
        modifier
            .testTag("chat-context")
            .glassKey(CircleShape, accent)
            .clickable(role = Role.Button, onClickLabel = "Настроить контекст чата") { open = true }
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        NexIcon(NexIcons.SlidersHorizontal, tint = accent, size = 14.dp)
        Text(
            "Контекст · ${preview.contextLabel()}",
            style = CyberText.Label,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
    if (!open) return

    // Keep edits local until Apply. Returning to a different chat discards the draft.
    var input by rememberSaveable(chat.conversationId) {
        mutableStateOf(tokens.takeIf { it > 0 }?.toString().orEmpty())
    }
    var unlimited by rememberSaveable(chat.conversationId) { mutableStateOf(tokens == 0) }
    val value = if (unlimited) 0 else input.toIntOrNull()?.takeIf { it in 1..MAX_CHAT_CONTEXT_TOKENS }
    ModalBottomSheet(
        onDismissRequest = { open = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Cyber.Night,
        contentColor = Cyber.Text,
        shape = HudShapes.chamfer(18.dp)
    ) {
        val focus = LocalFocusManager.current
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Контекст чата", style = CyberText.Title, color = Cyber.Text)
                    Text(chat.contextEngineLabel, style = CyberText.Mono, color = accent)
                }
                HudIconButton(NexIcons.X, { open = false }, size = 36.dp, contentDescription = "Закрыть без изменений")
            }
            Text(
                "История, запрос и ответ делят одно окно. Выбор сохраняется в этом чате и действует со следующего запроса.",
                style = NexusTypography.bodySmall, color = Cyber.TextDim
            )
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(HudShapes.Small)
                    .background(accent.copy(alpha = if (unlimited) 0.10f else 0.04f))
                    .testTag("chat-context-auto")
                    .toggleable(value = unlimited, role = Role.Checkbox) { checked ->
                        unlimited = checked
                        focus.clearFocus()
                    }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Checkbox(
                    checked = unlimited, onCheckedChange = null,
                    colors = CheckboxDefaults.colors(checkedColor = accent, checkmarkColor = Cyber.Night, uncheckedColor = Cyber.TextDim)
                )
                Text("Без ограничений", style = NexusTypography.bodyMedium, color = Cyber.Text, modifier = Modifier.weight(1f))
                Text("∞", style = CyberText.Title, color = accent)
            }
            OutlinedTextField(
                value = if (unlimited) "" else input,
                onValueChange = {
                    input = it.filterNot(Char::isWhitespace)
                    unlimited = false
                },
                label = { Text("Токены") },
                placeholder = { Text(if (unlimited) "Без ограничений" else "Введи число или сдвинь ползунок") },
                singleLine = true,
                isError = !unlimited && input.isNotEmpty() && value == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth().testTag("chat-context-tokens")
            )
            if (value == null && input.isNotEmpty()) {
                Text(
                    "Введи целое число от 1 до $MAX_CHAT_CONTEXT_TOKENS или выбери «Без ограничений».",
                    style = NexusTypography.bodySmall, color = Cyber.Red
                )
            }
            Column {
                Slider(
                    value = ChatContextScale.position(value ?: 0),
                    onValueChange = { step ->
                        input = ChatContextScale.tokens(step).toString()
                        unlimited = false
                    },
                    valueRange = 0f..ChatContextScale.end,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("chat-context-slider")
                        .semantics {
                            contentDescription = "Размер контекста"
                            stateDescription = when (value) {
                                null -> "Проверь число токенов"
                                0 -> "Без ограничений"
                                else -> "Токенов $value"
                            }
                        }
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("1", style = CyberText.Label, color = Cyber.TextDim)
                    Text("1 000 000", style = CyberText.Label, color = Cyber.TextDim)
                }
            }
            Text(
                when {
                    !unlimited -> "Для точного выбора введи число. Ползунок меняет размер окна до 1 000 000 токенов."
                    chat.contextEngineLabel == "LiteRT-LM" -> "Старт с 8 192 токенов. Если запрос не помещается, NEXUS увеличит окно и повторит его с полной историей. Размер зависит от модели и памяти телефона."
                    chat.isGgufContext -> "NEXUS не задаёт лимит на вход и ответ. Окно растёт по мере диалога."
                    else -> "NEXUS не задаёт лимит на вход и ответ. Размер окна определяет ${chat.contextEngineLabel}."
                },
                style = NexusTypography.bodySmall, color = Cyber.TextDim
            )
            HudButton(
                "Применить",
                onClick = {
                    if (value != null) {
                        chat.setChatContextTokens(value)
                        open = false
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("chat-context-apply"),
                enabled = value != null
            )
        }
    }
}
