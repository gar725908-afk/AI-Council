package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.androidbridge.GITHUB_TOKEN_KEY
import ai.hybrid.commandcenter.androidbridge.GitHubSettings
import ai.hybrid.commandcenter.nexus.*
import ai.hybrid.commandcenter.ui.*
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PluginMarket(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val plugins = (context.applicationContext as NexusApplication).deviceToolRuntime.plugins
    val connected by plugins.connected.collectAsState()
    val notice by plugins.notice.collectAsState()
    val auth = remember { NexusConnectorAuthService(context) }
    var page by remember { mutableIntStateOf(0) }
    var manual by remember { mutableIntStateOf(0) }
    var search by rememberSaveable { mutableStateOf("") }
    var account by remember { mutableStateOf(auth.account(NexusConnectorId.GITHUB)) }
    var repo by remember { mutableStateOf(GitHubSettings.load(context)) }
    var githubOpen by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<WebPlugin?>(null) }
    var message by remember { mutableStateOf("") }

    fun operate(p: WebPlugin, remove: Boolean = false, reconnect: Boolean = false) {
        if (progress != null) return
        message = ""
        progress = p
        scope.launch {
            try {
                if (remove) plugins.disconnect(p) else {
                    val url = plugins.start(p,reconnect)
                    if (url != null) {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                message = p.title + " · не удалось подключиться. Проверьте сеть или повторите вход."
            } finally { progress = null }
        }
    }

    val githubActive = account != null || repo != null
    val total = connected.size + if (githubActive) 1 else 0
    val query = search.trim()
    val showGithub = (page == 0 || githubActive) && "GitHub гитхаб проекты репозитории код".contains(query,true)
    val visible = WebPlugin.entries.filter {
        (page == 0 || it in connected) && (it.title + " " + it.summary).contains(query,true)
    }.sortedByDescending { it in connected }
    LaunchedEffect(search, page) {
        if (page != 2) {
            account = auth.account(NexusConnectorId.GITHUB)
            list.scrollToItem(0)
        }
    }
    BackHandler(enabled = page != 0 || githubOpen || search.isNotBlank()) {
        when {
            githubOpen -> githubOpen = false
            search.isNotBlank() -> search = ""
            else -> page = 0
        }
    }
    Column(modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SegmentedTabs(listOf("Магазин", "Мои · $total", "Вручную"), page, {
            page = it
            githubOpen = false
            search = ""
            message = ""
        })
        if (page == 2) {
            SegmentedTabs(listOf("Ключи", "Серверы MCP"),manual,{ manual = it })
            if (manual == 0) ManualConnections(Modifier.weight(1f)) else McpConnectorsPanel(Modifier.weight(1f))
            return@Column
        }
        HudTextField(search,{ search = it },placeholder = "Поиск по названию или задаче", testTag = "plugin-search")
        val info = message.ifBlank { notice }
        if (info.isNotBlank()) Text(info, style = NexusTypography.bodySmall,
            color = if (message.isBlank()) Cyber.Text else Cyber.Amber)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("plugin-store"),state = list,
            contentPadding = PaddingValues(bottom = 26.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (page == 1 && total == 0) item {
                HudPanel {
                    Text("Здесь появятся подключённые плагины.", color = Cyber.Text)
                    HudButton("Открыть магазин", { page = 0; search = "" }, Modifier.fillMaxWidth())
                }
            } else if (!showGithub && visible.isEmpty()) item {
                Text("Ничего не найдено",color = Cyber.TextDim)
                HudButton("Показать все", { page = 0; search = "" }, Modifier.fillMaxWidth())
            }
            if (showGithub) item(key = "github") {
                PluginTile("GitHub", NexIcons.GitPullRequest, Cyber.Violet,
                    repo?.slug ?: "Файлы репозитория и запросы на изменение",
                    account?.identity ?: if (repo == null) "По ссылке" else "Репозиторий", githubActive,
                    "github", if (githubOpen) "Свернуть" else if (githubActive) "Настроить" else "Подключить",
                    true,{ githubOpen = !githubOpen }) {
                    if (githubOpen) GitHubConnection(auth, account, repo, { account = it }, { repo = it })
                }
            }
            items(visible,key = { it.key }) { p ->
                val count = connected[p]
                val icon = when (p) {
                    WebPlugin.NOTION -> NexIcons.FileText
                    WebPlugin.LINEAR -> NexIcons.ChartColumn
                    WebPlugin.SENTRY -> NexIcons.Bug
                    WebPlugin.ATLASSIAN -> NexIcons.Layers
                    WebPlugin.TODOIST -> NexIcons.CircleCheck
                    WebPlugin.LEARN -> NexIcons.BookOpen
                    WebPlugin.DEEPWIKI -> NexIcons.CodeXml
                }
                val accent = when (p) {
                    WebPlugin.NOTION, WebPlugin.LEARN -> Cyber.Cyan
                    WebPlugin.TODOIST, WebPlugin.SENTRY -> Cyber.Magenta
                    WebPlugin.LINEAR, WebPlugin.DEEPWIKI -> Cyber.Violet
                    WebPlugin.ATLASSIAN -> Cyber.Yellow
                }
                PluginTile(p.title,icon,accent,p.summary,
                    if (count != null) "Инструментов · $count" else if (p.requiresLogin) "Вход на сайте" else "Без входа",
                    count != null,p.key,when {
                        progress == p -> "Подождите…"
                        count != null -> "Обновить"
                        else -> "Подключить"
                    },progress == null,{ operate(p) }) {
                    if (count != null) {
                        if (p.requiresLogin) HudButton("Войти заново", { operate(p,reconnect = true) },
                            Modifier.fillMaxWidth(), style = HudButtonStyle.Ghost, enabled = progress == null)
                        HudButton("Отключить", { operate(p,remove = true) },Modifier.fillMaxWidth(),
                            style = HudButtonStyle.Danger, enabled = progress == null)
                    }
                }
            }
        }
    }
}

@Composable
private fun PluginTile(
    name: String, icon: Int, accent: Color, summary: String, badge: String, active: Boolean, id: String,
    action: String, enabled: Boolean, onClick: () -> Unit, details: @Composable ColumnScope.() -> Unit
) {
    HudPanel(Modifier.fillMaxWidth().testTag("plugin-" + id),accent = if (active) Cyber.Green else accent,
        contentPadding = PaddingValues(14.dp),spacing = 9.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(46.dp).background(accent.copy(alpha = 0.14f),RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center) { NexIcon(icon,tint = accent,size = 24.dp) }
            Column(Modifier.weight(1f)) {
                Text(name,style = NexusTypography.bodyLarge,fontWeight = FontWeight.Bold,color = Cyber.Text)
                Text(badge,style = NexusTypography.bodySmall,color = if (active) Cyber.Green else accent)
            }
            if (active) NexIcon(NexIcons.CircleCheck,tint = Cyber.Green,size = 20.dp)
        }
        Text(summary,style = NexusTypography.bodySmall,color = Cyber.TextDim)
        HudButton(action,onClick,Modifier.fillMaxWidth().testTag("plugin-action-" + id),
            icon = if (active) NexIcons.RefreshCw else NexIcons.Plug,accent = accent,
            style = HudButtonStyle.Secondary,enabled = enabled,height = 42.dp)
        details()
    }
}

@Composable
private fun GitHubConnection(
    auth: NexusConnectorAuthService, account: NexusConnectorAccount?, repo: GitHubRepo?,
    onAccount: (NexusConnectorAccount?) -> Unit, onRepo: (GitHubRepo?) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var slug by remember(repo) { mutableStateOf(repo?.slug.orEmpty()) }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var login by remember { mutableStateOf<Job?>(null) }
    val vault = remember { AndroidCredentialVault(context) }
    Text("Открытый проект можно читать без входа. Для закрытых проектов и отправки изменений нужен аккаунт.",
        color = Cyber.TextDim,style = NexusTypography.bodySmall)
    HudTextField(slug,{ slug = it }, placeholder = "github.com/владелец/проект",testTag = "plugin-github-repo")
    HudButton(if (working) "Проверяю…" else "Выбрать проект", {
        working = true
        status = ""
        val requested = slug
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    GitHubClient(vault.get(GITHUB_TOKEN_KEY).orEmpty(),PluginOAuth.pluginHttp())
                        .resolveRepository(requested)
                }
                GitHubSettings.save(context,result.owner,result.name,result.defaultBranch)
                onRepo(result)
                status = "Проект подключён · " + result.defaultBranch
            } catch (e: Exception) {
                status = e.message ?: "Не удалось открыть проект."
            } finally { working = false }
        }
    },Modifier.fillMaxWidth(),enabled = !working && slug.isNotBlank() && login == null)
    if (account == null) {
        if (BuildConfig.GITHUB_CLIENT_ID.isNotBlank()) {
            if (code.isNotBlank()) {
                Text("Введите этот одноразовый код на github.com и вернитесь в NEXUS.",color = Cyber.Text)
                SelectionContainer { Text(code,style = CyberText.Title,color = Cyber.Cyan) }
                HudButton("Открыть GitHub",{
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/login/device"))) }
                        .onFailure { status = "Не удалось открыть браузер." }
                },Modifier.fillMaxWidth())
            }
            HudButton(if (login == null) "Войти через GitHub" else "Отменить вход",{
                if (login != null) login?.cancel() else {
                    status = ""
                    login = scope.launch {
                        try {
                            onAccount(GitHubDeviceLogin(BuildConfig.GITHUB_CLIENT_ID).signIn(auth) { code = it })
                            status = "Аккаунт GitHub подключён."
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            status = "Вход не завершён. Повторите попытку."
                        } finally { code = ""; login = null }
                    }
                }
            },Modifier.fillMaxWidth(),style = HudButtonStyle.Secondary,enabled = !working)
        } else {
            Text("Вход в аккаунт через сайт пока недоступен. Ранее сохранённые подключения поддерживаются.",
                style = NexusTypography.bodySmall,color = Cyber.Amber)
        }
    }
    if (account != null && auth.hasPreviousGitHub()) HudButton("Сменить аккаунт", {
        working = true
        scope.launch {
            try {
                onAccount(auth.switchGitHub())
                status = "Аккаунт изменён."
            } catch (_: Exception) {
                status = "Прежний аккаунт недоступен."
            } finally { working = false }
        }
    },Modifier.fillMaxWidth(),enabled = !working)
    if (repo != null || account != null) HudButton("Отключить GitHub",{
        auth.disconnect(NexusConnectorId.GITHUB)
        GitHubSettings.clear(context)
        onAccount(null)
        onRepo(null)
        status = "GitHub отключён на устройстве."
    },Modifier.fillMaxWidth(),style = HudButtonStyle.Danger,enabled = !working && login == null)
    if (status.isNotBlank()) Text(status,style = NexusTypography.bodySmall,color = Cyber.Text)
}
