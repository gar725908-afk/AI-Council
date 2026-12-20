package ai.hybrid.commandcenter.nexus

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject

/** Device flow uses only the publisher's public OAuth client id. */
internal class GitHubDeviceLogin(private val clientId: String) {
    private val http = PluginOAuth.pluginHttp()
    private fun post(path: String, data: FormBody.Builder): JSONObject {
        val request = Request.Builder().url("https://github.com/login/" + path)
            .header("Accept","application/json").header("User-Agent","NEXUS-Android")
            .post(data.add("client_id",clientId).build()).build()
        return http.newCall(request).execute().use {
            check(it.isSuccessful) { "GitHub не подтвердил вход." }
            JSONObject(it.body?.string().orEmpty())
        }
    }

    suspend fun signIn(auth: NexusConnectorAuthService, showCode: suspend (String) -> Unit): NexusConnectorAccount =
        withContext(Dispatchers.IO) {
            require(clientId.isNotBlank())
            val session = post("device/code", FormBody.Builder().add("scope","repo"))
            val code = session.getString("user_code")
            check(code.matches(Regex("[A-Za-z0-9]{4}-[A-Za-z0-9]{4}")))
            val deadline = System.nanoTime() + session.getLong("expires_in") * 1_000_000_000L
            var pause = session.optLong("interval",5).coerceAtLeast(1)
            withContext(Dispatchers.Main) { showCode(code) }
            while (System.nanoTime() < deadline) {
                delay(pause * 1000)
                val response = post("oauth/access_token",FormBody.Builder()
                    .add("device_code",session.getString("device_code"))
                    .add("grant_type","urn:ietf:params:oauth:grant-type:device_code"))
                currentCoroutineContext().ensureActive()
                when (response.optString("error")) {
                    "authorization_pending" -> continue
                    "slow_down" -> pause += 5
                    "" -> return@withContext auth.connect(NexusConnectorId.GITHUB, response.getString("access_token"))
                    else -> error("GitHub не подтвердил доступ. Повторите вход.")
                }
            }
            error("Код истёк. Повторите вход.")
        }
}
