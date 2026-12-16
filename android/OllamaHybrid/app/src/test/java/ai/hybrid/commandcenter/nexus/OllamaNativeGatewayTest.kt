package ai.hybrid.commandcenter.nexus

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.Executors

class OllamaNativeGatewayTest {
    private val server = MockWebServer()
    private val fakeMain = Executors.newSingleThreadExecutor { task -> Thread(task, "fake-main") }

    @Test
    fun incompleteStreamsCannotBecomeCompletedCommands() = runBlocking {
        server.start()
        val request = CompletionRequest(server.url("/").toString(), "model", "",
            listOf(ProviderMessage("user", "тест")))
        for (ending in listOf("", "bad json", """{"done":true,"done_reason":"length"}""")) {
            server.enqueue(MockResponse().setBody("""{"message":{"content":"часть"},"done":false}""" + "\n" + ending))
            val chunks = mutableListOf<String>()
            val error = runCatching { OllamaNativeGateway().stream(request).toList(chunks) }.exceptionOrNull()
            assertTrue(error is java.io.IOException)
            assertEquals(listOf("часть"), chunks)
        }
    }

    @Test
    fun compatibleStreamKeepsLastTokenAndDistinguishesLengthFromStop() = runBlocking {
        server.start()
        val request = CompletionRequest(server.url("/v1").toString(), "model", "",
            listOf(ProviderMessage("user", "тест")))
        for (reason in listOf("stop", "length", "")) {
            val event = """{"choices":[{"delta":{"content":"конец"},"finish_reason":"$reason"}]}"""
            server.enqueue(MockResponse().setBody("data: $event\n\n"))
            val chunks = mutableListOf<String>()
            val error = runCatching { OpenAiCompatibleGateway().stream(request).toList(chunks) }.exceptionOrNull()
            assertEquals(reason == "stop", error == null)
            assertEquals(listOf("конец"), chunks)
        }
    }

    @Test
    fun slowChatReceivesAllQueuedTokensBeforeFailure() = runBlocking {
        val chunks = mutableListOf<String>()
        val stream = kotlinx.coroutines.flow.flow {
            repeat(1000) { emit(it.toString()) }
            throw java.io.IOException("offline")
        }
        val error = runCatching { stream.streamOnIo().streamOnIo().toList(chunks) }.exceptionOrNull()
        assertEquals("offline", error?.message)
        assertEquals(List(1000) { it.toString() }, chunks)
    }

    @After
    fun tearDown() {
        server.shutdown()
        fakeMain.shutdownNow()
    }

    /**
     * Found by the emulator E2E: the chat collects on the main thread, and the
     * Ollama stream did its blocking HTTP call right there — Android answers that
     * with NetworkOnMainThreadException. The JVM has no such guard, so this test
     * checks the thread itself.
     */
    @Test
    fun `the ollama stream never touches the network on the collector's thread`() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                "{\"message\":{\"role\":\"assistant\",\"content\":\"Привет\"},\"done\":false}\n" +
                    "{\"message\":{\"role\":\"assistant\",\"content\":\"!\"},\"done\":true}\n"
            )
        )
        server.start()
        val networkThreads = Collections.synchronizedList(mutableListOf<String>())
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                networkThreads += Thread.currentThread().name
                chain.proceed(chain.request())
            }
            .build()
        val request = CompletionRequest(
            endpoint = server.url("/").toString().trimEnd('/'),
            model = "qwen2.5:0.5b",
            apiKey = "",
            messages = listOf(ProviderMessage("user", "Кто ты?"))
        )
        val pieces = withContext(fakeMain.asCoroutineDispatcher()) {
            OllamaNativeGateway(client).stream(request).toList()
        }
        assertEquals("Привет!", pieces.joinToString(""))
        assertTrue("the request was never made", networkThreads.isNotEmpty())
        // coroutine debug mode appends « @coroutine#N» to thread names, hence startsWith
        assertFalse("HTTP ran on the collector's thread: $networkThreads", networkThreads.any { it.startsWith("fake-main") })
        assertEquals("/api/chat", server.takeRequest().path)
    }
}
