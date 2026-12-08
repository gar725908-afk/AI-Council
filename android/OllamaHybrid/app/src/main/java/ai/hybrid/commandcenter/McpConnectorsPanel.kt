package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.androidbridge.AgentToolOrigin
import ai.hybrid.commandcenter.androidbridge.AgentToolProposal
import ai.hybrid.commandcenter.androidbridge.AgentToolSubmission
import ai.hybrid.commandcenter.androidbridge.ActionRisk
import ai.hybrid.commandcenter.androidbridge.PendingAgentToolApproval
import ai.hybrid.commandcenter.androidbridge.GatewayOutcome
import ai.hybrid.commandcenter.androidbridge.McpBridgeTool
import ai.hybrid.commandcenter.nexus.McpClient
import ai.hybrid.commandcenter.nexus.McpServer
import ai.hybrid.commandcenter.nexus.McpServerStore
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Void: Color get() = ai.hybrid.commandcenter.ui.Cyber.Void
private val SurfaceDeep = Color(0x14FFFFFF)
private val SurfaceRaised = Color(0x0DFFFFFF)
private val Cyan: Color get() = ai.hybrid.commandcenter.ui.Cyber.Cyan
private val Violet: Color get() = ai.hybrid.commandcenter.ui.Cyber.Violet
private val SignalGreen = Color(0xFF2BFF9A)
private val SignalAmber = Color(0xFFFFB547)
private val SignalRed = Color(0xFFFF3B5C)
private val PrimaryText: Color get() = ai.hybrid.commandcenter.ui.Cyber.Text
private val SecondaryText: Color get() = ai.hybrid.commandcenter.ui.Cyber.TextDim

/**
 * Connectors (handoff 8) on the open MCP standard: the user adds a server,
 * NEXUS discovers its tools, and every call runs through the Gateway —
 * read-only tools directly, mutating tools only after an explicit one-shot
 * approval — with the result and audit visible right here.
 */
@Composable
fun McpConnectorsPanel(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { McpServerStore(context.applicationContext) }
    val client = remember { McpClient() }

    var servers by remember { mutableStateOf<List<McpServer>>(emptyList()) }
    var newName by remember { mutableStateOf("") }
    var newUrl by remember { mutableStateOf("") }
    var statusLine by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var activeServer by remember { mutableStateOf<McpServer?>(null) }
    var tools by remember { mutableStateOf<List<McpBridgeTool>>(emptyList()) }
    var loadingTools by remember { mutableStateOf(false) }
    var argsByTool by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var pendingApproval by remember { mutableStateOf<PendingAgentToolApproval?>(null) }
    var lastOutcome by remember { mutableStateOf<String?>(null) }

    fun setStatus(text: String, error: Boolean) {
        statusLine = text
        statusIsError = error
    }

    fun refresh() {
        servers = store.list()
    }

    LaunchedEffect(Unit) { refresh() }

    fun discover(server: McpServer) {
        loadingTools = true
        activeServer = server
        tools = emptyList()
        lastOutcome = null
        scope.launch {
            val result = client.listTools(server)
            result.fold(
                onSuccess = { list ->
                    val discoveredTools = list.map { McpBridgeTool(server, it, client) }
                    (context.applicationContext as NexusApplication).deviceToolRuntime
                        .replaceMcpTools(server, discoveredTools)
                    tools = discoveredTools
                    setStatus("Сервер «${server.name}» отвечает: инструментов ${list.size}. Добавлены в общий Agent Runtime.", false)
                },
                onFailure = { setStatus("«${server.name}»: " + (it.message ?: "ошибка"), true) }
            )
            loadingTools = false
        }
    }

    fun run(tool: McpBridgeTool) {
        lastOutcome = "Передаю вызов в общий NEXUS Agent Runtime…"
        scope.launch {
            val runtime = (context.applicationContext as NexusApplication).deviceToolRuntime
            val submission = withContext(Dispatchers.IO) {
                runtime.propose(
                    AgentToolProposal(tool.id, parseArgs(argsByTool[tool.id].orEmpty())),
                    AgentToolOrigin.USER_INTERFACE
                )
            }
            when (submission) {
                is AgentToolSubmission.Executed -> lastOutcome = when (val outcome = submission.outcome) {
                    is GatewayOutcome.Success -> "✓ " + outcome.result.message.take(1_500)
                    is GatewayOutcome.Denied -> "Отклонено (${outcome.stage}): " + outcome.reason
                    is GatewayOutcome.Failed -> "Ошибка (${outcome.stage}): " + outcome.reason
                }
                is AgentToolSubmission.AwaitingApproval -> {
                    pendingApproval = submission.pending
                    lastOutcome = "Запрос ожидает подтверждения владельца в этом экране."
                }
                is AgentToolSubmission.Rejected -> lastOutcome = "Вызов отклонён: " + submission.reason
            }
        }
    }

    fun approvePending(item: PendingAgentToolApproval) {
        lastOutcome = "Повторно проверяю разрешения и запускаю подтверждённое действие…"
        scope.launch {
            val runtime = (context.applicationContext as NexusApplication).deviceToolRuntime
            val submission = withContext(Dispatchers.IO) { runtime.approve(item.approvalId) }
            pendingApproval = null
            lastOutcome = when (submission) {
                is AgentToolSubmission.Executed -> when (val outcome = submission.outcome) {
                    is GatewayOutcome.Success -> "✓ " + outcome.result.message.take(1_500)
                    is GatewayOutcome.Denied -> "Отклонено (${outcome.stage}): " + outcome.reason
                    is GatewayOutcome.Failed -> "Ошибка (${outcome.stage}): " + outcome.reason
                }
                is AgentToolSubmission.AwaitingApproval -> "Действие всё ещё ожидает подтверждения."
                is AgentToolSubmission.Rejected -> "Не выполнено: " + submission.reason
            }
        }
    }

    fun rejectPending(item: PendingAgentToolApproval) {
        scope.launch {
            val runtime = (context.applicationContext as NexusApplication).deviceToolRuntime
            withContext(Dispatchers.IO) { runtime.reject(item.approvalId) }
            pendingApproval = null
            lastOutcome = "Действие отменено. Отказ записан в аудит."
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {

        item {
            PanelCard(title = "Добавить сервер", accent = Cyan) {
                Text(
                    "Укажите адрес MCP-сервера (Streamable HTTP). Инструменты только для чтения выполняются сразу, " +
                        "изменяющие — после вашего подтверждения. Каждый вызов записывается в аудит.",
                    color = SecondaryText, fontSize = 11.sp
                )
                OutlinedTextField(value = newName, onValueChange = { newName = it.take(60) }, label = { Text("Имя") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = newUrl, onValueChange = { newUrl = it.take(2048) }, label = { Text("URL, например https://host/mcp") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedButton(
                    onClick = {
                        val problem = store.add(newName, newUrl)
                        if (problem == null) {
                            setStatus("Сервер добавлен: $newName", false)
                            newName = ""; newUrl = ""
                            refresh()
                        } else setStatus(problem, true)
                    },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)
                ) { Text("Добавить", fontSize = 12.sp) }
                val status = statusLine
                if (status != null) Text(status, color = if (statusIsError) SignalRed else SignalGreen, fontSize = 11.sp)
            }
        }

        item { Text(ai.hybrid.commandcenter.ui.prettyTitle("Серверы (${servers.size})"), color = Violet, style = androidx.compose.material3.MaterialTheme.typography.titleSmall) }

        if (servers.isEmpty()) {
            item { Text("Серверов пока нет.", color = SecondaryText, fontSize = 13.sp) }
        }

        items(servers.size) { index ->
            val server = servers[index]
            Surface(color = SurfaceDeep, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(server.name, color = PrimaryText, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Text(server.url.take(80), color = SecondaryText, fontSize = 10.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { discover(server) },
                            enabled = !loadingTools,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan)
                        ) { Text(if (loadingTools && activeServer == server) "Опрос…" else "Инструменты", fontSize = 11.sp) }
                        OutlinedButton(
                            onClick = {
                                store.remove(server.name)
                                (context.applicationContext as NexusApplication).deviceToolRuntime.removeMcpTools(server.name)
                                if (activeServer == server) { activeServer = null; tools = emptyList() }
                                refresh()
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = SignalRed)
                        ) { Text("Удалить", fontSize = 11.sp) }
                    }
                }
            }
        }

        val active = activeServer
        if (active != null && tools.isNotEmpty()) {
            item {
                Text(
                    "Инструменты «${active.name}» (${tools.size})",
                    color = Cyan, style = androidx.compose.material3.MaterialTheme.typography.titleSmall
                )
            }
            items(tools.size) { index ->
                val tool = tools[index]
                val sensitive = tool.risk != ActionRisk.READ_ONLY
                Surface(color = SurfaceRaised, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(tool.remote.name, color = PrimaryText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text(
                                if (sensitive) "Требует одобрения" else "Только чтение",
                                color = if (sensitive) SignalAmber else SignalGreen, fontSize = 9.sp, fontWeight = FontWeight.Bold
                            )
                        }
                        if (tool.remote.description.isNotBlank()) Text(tool.remote.description.take(200), color = SecondaryText, fontSize = 11.sp)
                        OutlinedTextField(
                            value = argsByTool[tool.id].orEmpty(),
                            onValueChange = { argsByTool = argsByTool + (tool.id to it.take(4_000)) },
                            label = { Text("Аргументы JSON") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 1
                        )
                        OutlinedButton(
                            onClick = { run(tool) },
                            enabled = pendingApproval == null,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Violet)
                        ) { Text("Вызвать через NEXUS Runtime", fontSize = 11.sp) }
                    }
                }
            }
            val pending = pendingApproval
            if (pending != null) {
                item {
                    Surface(color = SurfaceDeep, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Подтверждение действия", color = SignalAmber, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text("Инструмент: ${pending.toolId} · риск: ${pending.risk.name}", color = PrimaryText, fontSize = 11.sp)
                            Text("Аргументы: " + pending.arguments.entries.joinToString("; ") { it.key + "=" + it.value.take(500) }, color = SecondaryText, fontSize = 10.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { approvePending(pending) }, colors = ButtonDefaults.outlinedButtonColors(contentColor = SignalGreen)) {
                                    Text("Подтвердить", fontSize = 11.sp)
                                }
                                OutlinedButton(onClick = { rejectPending(pending) }, colors = ButtonDefaults.outlinedButtonColors(contentColor = SignalRed)) {
                                    Text("Отклонить", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
            item {
                val outcome = lastOutcome
                if (outcome != null) {
                    Surface(color = SurfaceDeep, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(outcome, color = PrimaryText, fontSize = 11.sp, modifier = Modifier.padding(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelCard(title: String, accent: Color, content: @Composable () -> Unit) {
    ai.hybrid.commandcenter.ui.SectionCard(
        title = title,
        icon = ai.hybrid.commandcenter.ui.iconForTitle(title),
        accent = accent
    ) { content() }
}

/** `{"json":...}` for raw JSON, otherwise `key=value;key2=value2`. */
private fun parseArgs(raw: String): Map<String, String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return emptyMap()
    if (trimmed.startsWith("{")) return mapOf("json" to trimmed)
    return trimmed.split(';').mapNotNull { pair ->
        val index = pair.indexOf('=')
        if (index <= 0) null else pair.substring(0, index).trim() to pair.substring(index + 1).trim()
    }.toMap()
}
