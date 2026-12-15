package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.nexus.MAX_CHAT_CONTEXT_TOKENS
import ai.hybrid.commandcenter.ui.Cyber
import ai.hybrid.commandcenter.ui.CyberText
import ai.hybrid.commandcenter.ui.HudButton
import ai.hybrid.commandcenter.ui.HudButtonStyle
import ai.hybrid.commandcenter.ui.HudIconButton
import ai.hybrid.commandcenter.ui.HudShapes
import ai.hybrid.commandcenter.ui.NexIcon
import ai.hybrid.commandcenter.ui.NexIcons
import ai.hybrid.commandcenter.ui.NexusTypography
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import kotlin.math.abs
import kotlin.math.roundToInt

private val contextPresets = intArrayOf(0, 1024, 2048, 4096, 8192, 16384, 32768, 65536, 131072, 262144)

private fun Int.contextLabel(): String = when {
    this == 0 -> "Авто"
    this % 1024 == 0 -> "${this / 1024}К"
    else -> toString()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatContextControl(chat: ChatController, modifier: Modifier = Modifier) {
    var open by rememberSaveable(chat.conversationId) { mutableStateOf(false) }
    val accent = Cyber.Cyan
    val tokens = chat.contextTokens
    Row(
        modifier
            .testTag("chat-context")
            .clip(HudShapes.Small)
            .background(accent.copy(alpha = 0.06f))
            .border(1.dp, accent.copy(alpha = 0.22f), HudShapes.Small)
            .clickable(role = Role.Button, onClickLabel = "Настроить контекст чата") { open = true }
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        NexIcon(NexIcons.SlidersHorizontal, tint = accent, size = 14.dp)
        Text(
            "Контекст · ${tokens.contextLabel()}",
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
    val value = if (input.isEmpty()) 0 else input.toIntOrNull()?.takeIf { it in 0..MAX_CHAT_CONTEXT_TOKENS }
    val position = when (value) {
        null, 0 -> 0
        else -> (1..contextPresets.lastIndex).minBy { abs(contextPresets[it] - value) }
    }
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
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filterNot(Char::isWhitespace) },
                    label = { Text("Токены") },
                    placeholder = { Text("Авто") },
                    singleLine = true,
                    isError = value == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                    modifier = Modifier.weight(1f).testTag("chat-context-tokens")
                )
                HudButton(
                    "Авто", { input = ""; focus.clearFocus() },
                    modifier = Modifier.testTag("chat-context-auto"),
                    style = if (value == 0) HudButtonStyle.Primary else HudButtonStyle.Secondary
                )
            }
            if (value == null) {
                Text(
                    "Введи целое число от 1 до $MAX_CHAT_CONTEXT_TOKENS или выбери «Авто».",
                    style = NexusTypography.bodySmall, color = Cyber.Red
                )
            }
            Column {
                Slider(
                    value = position.toFloat(),
                    onValueChange = { step ->
                        input = contextPresets[step.roundToInt()].takeIf { it > 0 }?.toString().orEmpty()
                    },
                    valueRange = 0f..contextPresets.lastIndex.toFloat(),
                    steps = contextPresets.size - 2,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("chat-context-slider")
                        .semantics {
                            contentDescription = "Размер контекста"
                            stateDescription = when (value) {
                                null -> "Проверь число токенов"
                                0 -> "Авто"
                                else -> "Токенов $value"
                            }
                        }
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Авто", style = CyberText.Label, color = Cyber.TextDim)
                    Text("256К", style = CyberText.Label, color = Cyber.TextDim)
                }
            }
            Text(
                when {
                    value != 0 -> "Можно ввести точное число, в том числе больше 256К."
                    chat.isGgufContext -> "В режиме «Авто» окно растёт по мере диалога. NEXUS не задаёт предел токенов."
                    else -> "В режиме «Авто» размер окна определяет ${chat.contextEngineLabel}."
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
