package ai.hybrid.commandcenter.nexus

import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Only built-in destinations use the stored grants. Custom servers have separate identities. */
internal enum class WebPlugin(
    val title: String, val summary: String, val endpoint: String,
    val issuer: String = "", val prefix: String = "", val scope: String = ""
) {
    NOTION("Notion", "Поиск по страницам, заметки и базы данных", "https://mcp.notion.com/mcp", "https://mcp.notion.com"),
    TODOIST("Todoist", "Задачи, проекты и сроки", "https://ai.todoist.net/mcp", "https://todoist.com", "/oauth", "data:read_write"),
    LINEAR("Linear", "Задачи команды, проекты и статусы", "https://mcp.linear.app/mcp", "https://mcp.linear.app", scope = "read write"),
    ATLASSIAN("Atlassian", "Задачи Jira и страницы Confluence", "https://mcp.atlassian.com/v2/mcp", "https://mcp.atlassian.com", "/v1"),
    SENTRY("Sentry", "Ошибки приложений и события проектов", "https://mcp.sentry.dev/mcp", "https://mcp.sentry.dev", "/oauth"),
    LEARN("Microsoft Learn", "Справка Microsoft и примеры кода", "https://learn.microsoft.com/api/mcp"),
    DEEPWIKI("DeepWiki", "Поиск и вопросы по открытым репозиториям", "https://mcp.deepwiki.com/mcp");

    val key get() = name.lowercase()
    val requiresLogin get() = issuer.isNotEmpty()
    val redirect get() = "ai.hybrid.commandcenter://oauth/" + key
    val tokenUrl get() = issuer + prefix + if (this == WebPlugin.TODOIST) "/access_token" else "/token"
    val server get() = McpServer("plugin-" + key, endpoint)
}

internal class PluginOAuth(private val http: OkHttpClient = pluginHttp()) {
    companion object {
        fun pluginHttp() = OkHttpClient.Builder().followRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS).callTimeout(50, TimeUnit.SECONDS).build()

        private val rng = SecureRandom()
        private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        fun nonce() = encode(ByteArray(32).also { rng.nextBytes(it) })
        fun challenge(verifier: String) = encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

        fun code(plugin: WebPlugin, callback: String, pending: JSONObject, now: Long): String {
            val uri = URI(callback)
            require(callback.substringBefore('?') == plugin.redirect && uri.rawFragment == null)
            val params = uri.rawQuery.orEmpty().split('&').associateUnique()
            require(pending.getString("plugin") == plugin.key &&
                now - pending.getLong("created") in 0L..900_000L &&
                pending.getString("state") == params["state"]) { "Вход устарел. Нажмите «Подключить» ещё раз." }
            require(params["iss"] == null || params["iss"] == plugin.issuer) { "Не совпадает сервис входа." }
            check("error" !in params) { "Сервис отклонил запрос или вход отменён." }
            return params["code"]?.takeIf { it.isNotBlank() } ?: error("Нет кода подтверждения.")
        }

        private fun List<String>.associateUnique(): Map<String,String> = buildMap {
            for (field in this@associateUnique) {
                val key = URLDecoder.decode(field.substringBefore('='), "UTF-8")
                require(!containsKey(key)) { "Повтор параметра авторизации." }
                put(key, URLDecoder.decode(field.substringAfter('=', ""), "UTF-8"))
            }
        }
    }

    private fun post(url: String, body: RequestBody): JSONObject {
        val request = Request.Builder().url(url).header("Accept", "application/json").post(body).build()
        return http.newCall(request).execute().use {
            if (!it.isSuccessful) throw IOException("Сервис не подтвердил вход (HTTP " + it.code + ").")
            JSONObject(it.body?.string().orEmpty())
        }
    }

    fun register(p: WebPlugin): String {
        require(p.requiresLogin)
        val data = JSONObject().put("client_name", "NEXUS Android")
            .put("client_uri","https://github.com/gar725908-afk/AI-Council")
            .put("redirect_uris", JSONArray(listOf(p.redirect)))
            .put("grant_types", JSONArray(listOf("authorization_code","refresh_token")))
            .put("response_types", JSONArray(listOf("code")))
            .put("token_endpoint_auth_method","none")
        val response = post(p.issuer + p.prefix + "/register",
            data.toString().toRequestBody("application/json".toMediaType()))
        check(response.optString("token_endpoint_auth_method","none") == "none")
        return response.getString("client_id").also { check(it.isNotBlank()) }
    }

    fun begin(p: WebPlugin, clientId: String): JSONObject = JSONObject()
        .put("plugin", p.key).put("client",clientId).put("state",nonce())
        .put("verifier",nonce()).put("created",System.currentTimeMillis())

    fun loginUrl(p: WebPlugin, pending: JSONObject): String {
        require(p.requiresLogin)
        return (p.issuer + p.prefix + "/authorize").toHttpUrl().newBuilder()
            .addQueryParameter("response_type","code")
            .addQueryParameter("client_id", pending.getString("client"))
            .addQueryParameter("redirect_uri",p.redirect)
            .addQueryParameter("resource",p.endpoint)
            .addQueryParameter("state",pending.getString("state"))
            .addQueryParameter("code_challenge",challenge(pending.getString("verifier")))
            .addQueryParameter("code_challenge_method","S256")
            .apply { if (p.scope.isNotBlank()) addQueryParameter("scope",p.scope) }
            .build().toString()
    }

    fun exchange(p: WebPlugin, session: JSONObject, code: String? = null): JSONObject {
        require(p.requiresLogin)
        val body = FormBody.Builder().add("client_id",session.getString("client")).add("resource",p.endpoint)
        if (code != null) {
            body.add("grant_type","authorization_code").add("code",code)
                .add("redirect_uri",p.redirect).add("code_verifier",session.getString("verifier"))
        } else {
            val refresh = session.optString("refresh").takeIf { it.isNotBlank() } ?: error("Подключите сервис заново.")
            body.add("grant_type","refresh_token").add("refresh_token",refresh)
        }
        val response = post(p.tokenUrl,body.build())
        val access = response.getString("access_token")
        check(access.isNotBlank() && access != "null" && response.optString("token_type","Bearer").equals("Bearer",true))
        val ttl = response.optLong("expires_in",0)
        return JSONObject().put("client",session.getString("client")).put("access",access)
            .put("refresh",response.optString("refresh_token",session.optString("refresh")))
            .put("expires",if (ttl > 0) System.currentTimeMillis() + ttl * 1000 else Long.MAX_VALUE)
    }
}
