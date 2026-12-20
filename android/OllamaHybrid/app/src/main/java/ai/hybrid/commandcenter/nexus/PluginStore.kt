package ai.hybrid.commandcenter.nexus

import ai.hybrid.commandcenter.androidbridge.BridgeToolRegistry
import ai.hybrid.commandcenter.androidbridge.McpBridgeTool
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** App-scoped plugin connections. Tool definitions survive a restart, grants stay in Keystore. */
internal class PluginStore(context: Context, private val registry: BridgeToolRegistry) {
    private val cache = context.getSharedPreferences("nexus_plugin_tools_v1", Context.MODE_PRIVATE)
    private val vault = AndroidCredentialVault(context)
    private val http = PluginOAuth.pluginHttp()
    private val oauth = PluginOAuth(http)
    private val locks = WebPlugin.entries.associateWith { Mutex() }
    private val grants = WebPlugin.entries.associateWith { Any() }
    private val counts = MutableStateFlow<Map<WebPlugin,Int>>(emptyMap())
    val connected = counts.asStateFlow()
    private val _notice = MutableStateFlow("")
    val notice = _notice.asStateFlow()
    private val WebPlugin.prefixId get() = "plugin.$key."
    private val WebPlugin.secret get() = prefixId + "grant"
    private val WebPlugin.pending get() = prefixId + "pending"

    private val client = McpClient(http) { server, force ->
        val p = WebPlugin.entries.single { it.server == server }
        if (!p.requiresLogin) null else synchronized(grants.getValue(p)) {
            val saved = vault.get(p.secret) ?: error("Подключите сервис заново.")
            val token = JSONObject(saved)
            if (force || token.getLong("expires") <= System.currentTimeMillis() + 60_000L) {
                val fresh = oauth.exchange(p, token)
                vault.put(p.secret, fresh.toString())
                fresh.getString("access")
            } else token.getString("access")
        }
    }

    init {
        WebPlugin.entries.forEach { p ->
            cache.getString(p.key,null)?.let { stored ->
                runCatching {
                    val tools = McpProtocol.parseTools(JSONObject(stored))
                    if (tools.isNotEmpty() && (!p.requiresLogin || vault.get(p.secret) != null)) {
                        install(p, tools)
                    }
                }
            }
        }
    }

    private fun install(p: WebPlugin, tools: List<McpTool>) {
        val wrapped = tools.map { McpBridgeTool(p.server, it, client, p.prefixId) }
        registry.replacePrefix(p.prefixId, wrapped)
        counts.update { it + (p to tools.size) }
    }

    private suspend fun discover(p: WebPlugin, grant: JSONObject? = null) {
        val tools = if (grant == null) client.listTools(p.server).getOrThrow()
            else McpClient(http).listTools(p.server.copy(bearerToken = grant.getString("access"))).getOrThrow()
        check(tools.isNotEmpty()) { "Сервис не предоставил инструменты." }
        val definitions = JSONArray()
        for (t in tools) {
            definitions.put(JSONObject().put("name",t.name).put("description",t.description)
                .put("inputSchema",JSONObject(t.inputSchema))
                .put("annotations",JSONObject().put("readOnlyHint",t.readOnlyHint)))
        }
        val saved = JSONObject().put("result",JSONObject().put("tools",definitions)).toString()
        if (grant != null) synchronized(grants.getValue(p)) { vault.put(p.secret,grant.toString()) }
        install(p, tools)
        cache.edit().putString(p.key,saved).apply()
        _notice.value = p.title + " · доступно инструментов " + tools.size
    }

    suspend fun start(p: WebPlugin, reconnect: Boolean = false): String? = withContext(Dispatchers.IO) {
        locks.getValue(p).withLock {
            _notice.value = ""
            if (!p.requiresLogin || (!reconnect && p in counts.value)) {
                discover(p)
                return@withLock null
            }
            val key = p.prefixId + "client"
            val clientId = cache.getString(key,null) ?: oauth.register(p).also {
                cache.edit().putString(key,it).apply()
            }
            val pending = oauth.begin(p,clientId)
            vault.put(p.pending,pending.toString())
            oauth.loginUrl(p,pending)
        }
    }

    suspend fun finish(callback: String) = withContext(Dispatchers.IO) {
        val p = WebPlugin.entries.firstOrNull { it.requiresLogin && it.redirect == callback.substringBefore('?') }
            ?: return@withContext
        locks.getValue(p).withLock {
            val raw = vault.get(p.pending) ?: return@withLock
            _notice.value = p.title + " · проверяю подключение…"
            try {
                val pending = JSONObject(raw)
                val code = PluginOAuth.code(p,callback,pending,System.currentTimeMillis())
                vault.remove(p.pending)
                discover(p,oauth.exchange(p,pending,code))
            } catch (e: Exception) {
                // URI and provider errors can contain credentials. Never include them in logs or UI.
                _notice.value = p.title + " · вход не завершён. Откройте карточку и повторите подключение."
            }
        }
    }

    suspend fun disconnect(p: WebPlugin) = withContext(Dispatchers.IO) {
        locks.getValue(p).withLock {
            synchronized(grants.getValue(p)) {
                vault.remove(p.pending)
                vault.remove(p.secret)
            }
            cache.edit().remove(p.key).apply()
            registry.replacePrefix(p.prefixId,emptyList())
            counts.update { it - p }
            _notice.value = p.title + " отключён на этом устройстве."
        }
    }
}
