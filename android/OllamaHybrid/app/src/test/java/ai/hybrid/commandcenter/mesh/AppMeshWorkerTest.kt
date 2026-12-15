package ai.hybrid.commandcenter.mesh

import ai.hybrid.commandcenter.NexusApplication
import ai.hybrid.commandcenter.nexus.ProviderSettings
import ai.hybrid.commandcenter.nexus.ProviderSettingsStore
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = NexusApplication::class)
class AppMeshWorkerTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val server = MockWebServer()

    @Before fun setUp() {
        server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
        MeshPolicy.save(app, MeshProfile.PERFORMANCE)
        // MockWebServer can report the Windows computer name, not a local literal.
        ProviderSettingsStore(app).save(ProviderSettings("http://127.0.0.1:${server.port}/", "model", "OLLAMA"))
    }

    @After fun tearDown() = server.shutdown()

    private fun enqueueAnswer(vararg parts: String) {
        val body = parts.mapIndexed { index, text ->
            JSONObject().put("message", JSONObject().put("content", text))
                .put("done", index == parts.lastIndex).toString()
        }.joinToString("\n", postfix = "\n")
        server.enqueue(MockResponse().setBody(body))
    }

    @Test fun noDefaultSystemRoleAndNoClippingBeforePeerValidation() = runBlocking {
        // Exercise the model boundary directly. MeshNode separately enforces a signed peer's limits.
        val prompt = "  " + "вопрос ".repeat(1_500) + "конец\n"
        val first = "\n" + "ответ ".repeat(1_000)
        val tail = "последняя строка 🧭  "
        enqueueAnswer(first, tail)
        val result = AppMeshWorker(app).run(MeshOp.INFERENCE_RUN, JSONObject().put("prompt", prompt)) {}
        val messages = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
        assertEquals(1, messages.length())
        assertEquals("user", messages.getJSONObject(0).getString("role"))
        assertEquals(prompt, messages.getJSONObject(0).getString("content"))
        assertEquals(first + tail, result)
    }

    @Test fun explicitSystemTextReachesTheModelIntact() = runBlocking {
        val system = "  " + "описание ".repeat(400) + "конец\n"
        enqueueAnswer("готово")
        val params = JSONObject().put("prompt", "запрос").put("system", system)
        AppMeshWorker(app).run(MeshOp.INFERENCE_RUN, params) {}
        val messages = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals(system, messages.getJSONObject(0).getString("content"))
        assertEquals("запрос", messages.getJSONObject(1).getString("content"))
    }

    @Test fun cloudConsentStillAppliesBeforeAnyRequest() = runBlocking {
        ProviderSettingsStore(app).save(ProviderSettings(server.url("/").toString(), "model", "OPENAI"))
        server.enqueue(MockResponse().setResponseCode(403))
        val error = runCatching {
            AppMeshWorker(app).run(MeshOp.INFERENCE_RUN, JSONObject().put("prompt", "вопрос")) {}
        }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertEquals(0, server.requestCount)
    }
}
