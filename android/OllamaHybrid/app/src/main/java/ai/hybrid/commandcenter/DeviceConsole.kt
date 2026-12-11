package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.androidbridge.BridgeAuditEntry
import ai.hybrid.commandcenter.androidbridge.PrivilegedProcessRunner
import ai.hybrid.commandcenter.ui.Cyber
import ai.hybrid.commandcenter.ui.HudPanel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

@Composable
internal fun DeviceConsole() {
    val app = LocalContext.current.applicationContext as NexusApplication
    val scope = rememberCoroutineScope()
    var command by remember { mutableStateOf("") }
    var output by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf<Job?>(null) }
    var showActions by remember { mutableStateOf(false) }

    HudPanel(accent = Cyber.Cyan, title = "Консоль Nexus") {
        Text("Ручные команды Android выполняются от имени Nexus.", color = Cyber.TextDim)
        OutlinedTextField(
            value = command,
            onValueChange = { command = it },
            label = { Text("Команда Android") },
            placeholder = { Text("pwd") },
            modifier = Modifier.fillMaxWidth().testTag("device-console-command"),
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            minLines = 2,
            enabled = running == null
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (running == null) {
                OutlinedButton(enabled = command.isNotBlank(), onClick = {
                    val submitted = command
                    output = "Выполняю…"
                    running = scope.launch {
                        try {
                            val result = runInterruptible(Dispatchers.IO) {
                                PrivilegedProcessRunner.run(
                                    listOf("/system/bin/sh", "-c", submitted),
                                    timeoutMillis = 0,
                                    outputLimitChars = Int.MAX_VALUE,
                                    closeInput = true,
                                    directory = File(app.filesDir, "console").apply {
                                        if (!isDirectory) mkdirs()
                                        check(isDirectory) { "Не удалось открыть рабочую папку консоли." }
                                    }
                                )
                            }
                            output = buildString {
                                if (result.output.isNotBlank()) appendLine(result.output.trimEnd())
                                result.readerError?.let { appendLine(it) }
                                append("Код выхода ${result.exitCode ?: "неизвестен"}")
                            }
                        } catch (cancelled: CancellationException) {
                            output = "Выполнение остановлено."
                            throw cancelled
                        } catch (error: Exception) {
                            output = error.message ?: "Android не запустил команду."
                        } finally {
                            running = null
                        }
                    }
                }) { Text("Выполнить") }
            } else {
                OutlinedButton(onClick = { running?.cancel() }) { Text("Остановить") }
            }
            OutlinedButton(onClick = { showActions = true }) { Text("Действия ИИ") }
        }
        output?.let { result ->
            SelectionContainer {
                Text(result, Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
                    color = Cyber.Text, fontFamily = FontFamily.Monospace)
            }
        }
    }

    if (showActions) {
        var actions by remember { mutableStateOf<List<BridgeAuditEntry>?>(null) }
        LaunchedEffect(Unit) {
            actions = withContext(Dispatchers.IO) {
                app.missionJournal.getRecentToolAudit().filter { it.initiator != "user_interface" && it.outcome != "STARTED" }
            }
        }
        AlertDialog(
            onDismissRequest = { showActions = false },
            title = { Text("Действия ИИ") },
            text = {
                val entries = actions
                if (entries.isNullOrEmpty()) {
                    Text(if (entries == null) "Читаю журнал…" else "ИИ ещё не выполнял команды.")
                } else {
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(entries, key = { it.id }) { entry ->
                            Column(Modifier.fillMaxWidth()) {
                                val channel = when (entry.initiator) {
                                    "voice" -> "Голос"
                                    "council" -> "Совет"
                                    else -> "Чат"
                                }
                                Text("$channel · ${entry.toolId}",
                                    color = if (entry.outcome == "SUCCESS") Cyber.Cyan else Cyber.Amber,
                                    fontFamily = FontFamily.Monospace)
                                SelectionContainer {
                                    Text(entry.detail, Modifier.padding(top = 3.dp), color = Cyber.Text)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showActions = false }) { Text("Закрыть") } }
        )
    }
}
