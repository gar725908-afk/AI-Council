package ai.hybrid.commandcenter.nexus

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginOAuthTest {
    @Test fun loginUsesUniqueStateAndPkceWithoutSecretsInTheUrl() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            PluginOAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        val oauth = PluginOAuth()
        val seen = mutableSetOf<String>()
        for (plugin in WebPlugin.entries.filter { it.requiresLogin }) {
            val pending = oauth.begin(plugin, "test-app")
            val url = oauth.loginUrl(plugin,pending).toHttpUrl()
            assertTrue(url.isHttps)
            assertEquals(plugin.redirect,url.queryParameter("redirect_uri"))
            assertEquals(plugin.endpoint,url.queryParameter("resource"))
            assertEquals("S256",url.queryParameter("code_challenge_method"))
            assertTrue(seen.add(url.queryParameter("state")!!))
            assertFalse(url.toString().contains(pending.getString("verifier")))
        }
    }

    @Test fun rejectWrongProviderStateExpiredDuplicateAndDeniedReturns() {
        val p = WebPlugin.NOTION
        val pending = PluginOAuth().begin(p,"id")
        val created = pending.getLong("created")
        val valid = p.redirect + "?code=a%2Bb&state=" + pending.getString("state")
        assertEquals("a+b",PluginOAuth.code(p,valid,pending,created))
        assertTrue(runCatching { PluginOAuth.code(p,valid,pending,created + 900_001) }.isFailure)
        for (uri in listOf(valid + "x",valid + "&error=access_denied",valid + "&state=x",
            valid + "&iss=https://other.example",valid.replace(p.redirect,WebPlugin.LINEAR.redirect),
            valid.replace("oauth/","oauth.example/"),valid + "#extra")) {
            assertTrue(runCatching { PluginOAuth.code(p,uri,pending,created) }.isFailure)
        }
    }

    @Test fun registrationExchangeAndRefreshSendOnlyTheExpectedFields() {
        val p = WebPlugin.LINEAR
        val requests = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("mcp.linear.app",request.url.host)
            val buffer = okio.Buffer()
            request.body!!.writeTo(buffer)
            requests.add(buffer.readUtf8())
            val data = when (requests.size) {
                1 -> """{"client_id":"test-app","token_endpoint_auth_method":"none"}"""
                2 -> """{"access_token":"initial","refresh_token":"rotating","expires_in":3600}"""
                else -> """{"access_token":"fresh"}"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(data.toResponseBody()).build()
        }.build()
        val oauth = PluginOAuth(http)
        val pending = oauth.begin(p,oauth.register(p))
        val session = oauth.exchange(p,pending,"the-code")
        val renewed = oauth.exchange(p,session)
        assertEquals(p.redirect,JSONObject(requests.first()).getJSONArray("redirect_uris").getString(0))
        assertTrue(requests[1].contains("code_verifier=" + pending.getString("verifier")))
        assertTrue(requests[2].contains("refresh_token=rotating"))
        assertFalse(requests[2].contains("code_verifier"))
        assertEquals("fresh", renewed.getString("access"))
        assertEquals("rotating",renewed.getString("refresh"))
    }

    @Test fun expiredCredentialRefreshesHandshakeAndPagesButNeverReplaysToolWrites() = runBlocking {
        MockWebServer().use { mock ->
            mock.start()
            val server = McpServer("fake",mock.url("/mcp").toString())
            var refreshes = 0
            val client = McpClient { _, force ->
                if (force) refreshes++
                if (refreshes == 0) "old" else "new"
            }
            fun response(body: String) = MockResponse().setBody(body)
            val init = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18"}}"""
            mock.enqueue(MockResponse().setResponseCode(401))
            mock.enqueue(response(init))
            mock.enqueue(MockResponse().setResponseCode(202))
            mock.enqueue(response("""{"id":3,"result":{"tools":[{"name":"find"}],"nextCursor":"page2"}}"""))
            mock.enqueue(response("""{"id":4,"result":{"tools":[{"name":"save"}]}}"""))
            assertEquals(listOf("find","save"), client.listTools(server).getOrThrow().map { it.name })
            assertEquals("Bearer old",mock.takeRequest().getHeader("Authorization"))
            assertEquals("Bearer new",mock.takeRequest().getHeader("Authorization"))
            assertEquals("2025-06-18",mock.takeRequest().getHeader("MCP-Protocol-Version"))
            mock.takeRequest()
            assertTrue(mock.takeRequest().body.readUtf8().contains("page2"))
            mock.enqueue(response(init))
            mock.enqueue(MockResponse().setResponseCode(202))
            mock.enqueue(MockResponse().setResponseCode(401))
            assertTrue(client.callTool(server,"save",JSONObject()).exceptionOrNull() is IOException)
            assertEquals(1,refreshes)
            assertEquals(8,mock.requestCount)
        }
    }

    @Test fun publicRepoUsesDiscoveredDefaultBranchWithoutAuthHeader() = runBlocking {
        MockWebServer().use { mock ->
            mock.enqueue(MockResponse().setBody("""{"owner":{"login":"owner"},"name":"project","default_branch":"next/test"}"""))
            mock.start()
            val client = GitHubClient("",apiBase = mock.url("/").toString().trimEnd('/'))
            val result = client.resolveRepository("github.com/owner/project.git")
            assertEquals("next/test",result.defaultBranch)
            assertNull(mock.takeRequest().getHeader("Authorization"))
            assertTrue(runCatching { client.resolveRepository("https://fake.example/owner/project") }.isFailure)
        }
    }
}
