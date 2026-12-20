package ai.hybrid.commandcenter

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import ai.hybrid.commandcenter.ui.controls.OutlinedButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.hybrid.commandcenter.androidbridge.NexusDocumentTree
import ai.hybrid.commandcenter.ui.Cyber
import ai.hybrid.commandcenter.ui.HudPanel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Android document management for the folder shared with Nexus. */
@Composable
internal fun DeviceDocuments() {
    val context = LocalContext.current
    val tree = remember(context) { NexusDocumentTree(context) }
    val scope = rememberCoroutineScope()
    var folder by remember { mutableStateOf<NexusDocumentTree.Entry?>(null) }
    var entries by remember { mutableStateOf(emptyList<NexusDocumentTree.Entry>()) }
    var pending by remember { mutableStateOf<Transfer?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf<TextDialog?>(null) }
    var deletion by remember { mutableStateOf<NexusDocumentTree.Entry?>(null) }
    var openFolder by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<Uri?>(null) }

    suspend fun show(path: String = "") {
        val (selected, children) = withContext(Dispatchers.IO) {
            val selected = tree.resolve(path)
            selected to tree.list(selected)
        }
        folder = selected
        entries = children
    }

    fun runAction(block: suspend () -> Unit) {
        if (working) return
        working = true
        status = null
        scope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                status = error.message ?: "Android не выполнил действие с файлом."
            } finally {
                working = false
            }
        }
    }

    val chooseTree = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val uri = data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            runAction {
                withContext(Dispatchers.IO) { tree.selectTree(uri, data.flags) }
                pending = null
                folder = null
                entries = emptyList()
                openFolder = true
                show()
            }
        }
    }

    val chooseAction = {
        chooseTree.launch(
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                .addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                )
        )
    }
    LaunchedEffect(Unit) {
        if (tree.selectedTree != null) runAction { show() }
    }

    HudPanel(accent = Cyber.Cyan, title = "Файлы телефона") {
        val current = folder
        Text(current?.name ?: "Папка для документов и локального чата Nexus", color = Cyber.Text)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = chooseAction, enabled = !working) {
                Text(if (current == null) "Выбрать папку" else "Сменить папку", maxLines = 1)
            }
            if (current != null) {
                OutlinedButton(onClick = {
                    openFolder = true
                    runAction { show(current.path) }
                }, enabled = !working) { Text("Открыть", maxLines = 1) }
            }
        }
        if (!openFolder) status?.let { Text(it, color = Cyber.TextDim) }
    }

    if (openFolder) {
        val current = folder
        AlertDialog(
            onDismissRequest = {
                if (!working) {
                    openFolder = false
                    pending = null
                }
            },
            title = { Text(current?.name ?: "Файлы телефона", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (current != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (current.path.isNotEmpty()) {
                                TextButton(enabled = !working, onClick = {
                                    runAction { show(current.path.substringBeforeLast('/', "")) }
                                }) { Text("Вверх") }
                            }
                            TextButton(enabled = !working, onClick = { input = TextDialog.CreateFolder(current) }) {
                                Text("Папка")
                            }
                            TextButton(enabled = !working, onClick = { input = TextDialog.CreateFile(current) }) {
                                Text("Файл")
                            }
                        }
                        pending?.let { transfer ->
                            Text(if (transfer.move) "Переместить «${transfer.entry.name}»" else "Копировать «${transfer.entry.name}»")
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(enabled = !working, onClick = {
                                    runAction {
                                        val placed = withContext(Dispatchers.IO) {
                                            if (transfer.move) tree.move(transfer.entry, current)
                                            else tree.copy(transfer.entry, current)
                                        }
                                        pending = null
                                        show(current.path)
                                        status = "Готово: ${placed.name}"
                                    }
                                }) { Text("Вставить сюда") }
                                TextButton(enabled = !working, onClick = { pending = null }) { Text("Отмена") }
                            }
                        }
                        if (entries.isEmpty() && !working) Text("Папка пуста.", color = Cyber.TextDim)
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp).testTag("nexus-documents")) {
                            items(entries, key = { it.id }) { entry ->
                                Row(
                                    Modifier.fillMaxWidth().clickable(enabled = !working) {
                                        runAction {
                                            if (entry.directory) show(entry.path) else tree.open(entry)
                                        }
                                    }.padding(start = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                        Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(if (entry.directory) "Папка" else entry.name.substringAfterLast('.', "Файл").uppercase(),
                                            color = Cyber.TextDim, maxLines = 1)
                                    }
                                    Box {
                                        TextButton(enabled = !working, onClick = { menu = entry.uri }) { Text("Действия") }
                                        DropdownMenu(expanded = menu == entry.uri, onDismissRequest = { menu = null }) {
                                            if (!entry.directory) {
                                                DropdownMenuItem(text = { Text("Открыть") }, onClick = {
                                                    menu = null
                                                    runAction { tree.open(entry) }
                                                })
                                                if (entry.format?.editableText == true) {
                                                    DropdownMenuItem(text = { Text("Редактировать текст") }, onClick = {
                                                        menu = null
                                                        runAction {
                                                            val text = withContext(Dispatchers.IO) { tree.readText(entry) }
                                                            input = TextDialog.Edit(entry, text)
                                                        }
                                                    })
                                                } else if (entry.format != null) {
                                                    DropdownMenuItem(text = { Text("Открыть в редакторе") }, onClick = {
                                                        menu = null
                                                        runAction { tree.open(entry, edit = true) }
                                                    })
                                                }
                                            }
                                            DropdownMenuItem(text = { Text("Копировать") }, onClick = {
                                                menu = null
                                                pending = Transfer(entry, move = false)
                                            })
                                            DropdownMenuItem(text = { Text("Вырезать") }, onClick = {
                                                menu = null
                                                pending = Transfer(entry, move = true)
                                            })
                                            DropdownMenuItem(text = { Text("Переименовать") }, onClick = {
                                                menu = null
                                                input = TextDialog.Rename(entry)
                                            })
                                            DropdownMenuItem(text = { Text("Удалить", color = Cyber.Red) }, onClick = {
                                                menu = null
                                                deletion = entry
                                            })
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (working) Text("Выполняется…", color = Cyber.TextDim)
                    status?.let { Text(it, color = Cyber.TextDim) }
                }
            },
            confirmButton = {
                TextButton(enabled = !working, onClick = {
                    openFolder = false
                    pending = null
                }) { Text("Закрыть") }
            }
        )
    }

    input?.let { dialog ->
        DocumentInputDialog(dialog, onDismiss = { input = null }) { name, text ->
            input = null
            runAction {
                withContext(Dispatchers.IO) {
                    when (dialog) {
                        is TextDialog.CreateFile -> tree.createDocument(dialog.folder, name, text)
                        is TextDialog.CreateFolder -> tree.createFolder(dialog.folder, name)
                        is TextDialog.Rename -> tree.rename(dialog.entry, name)
                        is TextDialog.Edit -> tree.replaceText(dialog.entry, dialog.previous, text)
                    }
                }
                show(folder?.path.orEmpty())
                status = "Сохранено."
            }
        }
    }

    deletion?.let { entry ->
        AlertDialog(
            onDismissRequest = { deletion = null },
            title = { Text("Удалить «${entry.name}»?") },
            text = if (entry.directory) ({ Text("Будет удалена папка вместе с её содержимым.") }) else null,
            confirmButton = {
                TextButton(onClick = {
                    deletion = null
                    runAction {
                        withContext(Dispatchers.IO) { tree.delete(entry) }
                        if (pending?.entry?.uri == entry.uri) pending = null
                        show(folder?.path.orEmpty())
                        status = "Удалено."
                    }
                }) { Text("Удалить", color = Cyber.Red) }
            },
            dismissButton = { TextButton(onClick = { deletion = null }) { Text("Отмена") } }
        )
    }
}

private data class Transfer(val entry: NexusDocumentTree.Entry, val move: Boolean)

private sealed interface TextDialog {
    data class CreateFile(val folder: NexusDocumentTree.Entry) : TextDialog
    data class CreateFolder(val folder: NexusDocumentTree.Entry) : TextDialog
    data class Rename(val entry: NexusDocumentTree.Entry) : TextDialog
    data class Edit(val entry: NexusDocumentTree.Entry, val previous: String) : TextDialog
}

@Composable
private fun DocumentInputDialog(
    dialog: TextDialog,
    onDismiss: () -> Unit,
    onSubmit: (name: String, text: String) -> Unit
) {
    var name by remember(dialog) {
        mutableStateOf(when (dialog) {
            is TextDialog.CreateFile -> "Документ.txt"
            is TextDialog.Rename -> dialog.entry.name
            else -> ""
        })
    }
    var content by remember(dialog) { mutableStateOf((dialog as? TextDialog.Edit)?.previous.orEmpty()) }
    val title = when (dialog) {
        is TextDialog.CreateFile -> "Новый файл"
        is TextDialog.CreateFolder -> "Новая папка"
        is TextDialog.Rename -> "Переименовать"
        is TextDialog.Edit -> dialog.entry.name
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (dialog !is TextDialog.Edit) {
                    OutlinedTextField(
                        name, { name = it }, Modifier.fillMaxWidth(),
                        label = { Text("Имя") }, singleLine = true
                    )
                }
                if (dialog is TextDialog.CreateFile) {
                    Text(
                        "TXT, MD, JSON, LOG, CSV, DOCX, XLSX, PDF. В XLSX столбцы разделяются табуляцией.",
                        color = Cyber.TextDim
                    )
                }
                if (dialog is TextDialog.CreateFile || dialog is TextDialog.Edit) {
                    OutlinedTextField(
                        content, { content = it }, Modifier.fillMaxWidth(),
                        label = { Text("Содержимое") }, minLines = 4, maxLines = 10
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = dialog is TextDialog.Edit || name.isNotBlank(),
                onClick = { onSubmit(name, content) }
            ) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}
