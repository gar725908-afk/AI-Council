package ai.hybrid.commandcenter.nexus

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatContextTest {
    @Test
    fun sliderReachesOneMillionAndSupportsIntermediateValues() {
        assertEquals(1, ChatContextScale.tokens(0f))
        assertEquals(16_384, ChatContextScale.tokens(5f))
        assertEquals(1_000_000, ChatContextScale.tokens(ChatContextScale.end))
        assertEquals(875_000, ChatContextScale.tokens(11.5f))
        for (n in listOf(1, 200, 4096, 48_001, 524_288, 777_777, 999_999, 1_000_000)) {
            assertEquals(n, ChatContextScale.tokens(ChatContextScale.position(n)))
        }
    }

    @Test
    fun chatSelectionSurvivesReopeningAndDoesNotAffectOtherConversations() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = ChatContextStore(app)
        assertEquals(0, prefs.read("existing-chat"))
        prefs.save("existing-chat", 1_000_000)
        val restored = ChatContextStore(app)
        assertEquals(1_000_000, restored.read("existing-chat"))
        assertEquals(0, restored.read("new-chat"))
        restored.save("new-chat", 12_345)
        restored.save("existing-chat", 0)
        assertEquals(0, prefs.read("existing-chat"))
        assertEquals(12_345, prefs.read("new-chat"))
        MissionJournal(app).use { it.clearMissionsAndChats() }
        assertEquals(0, restored.read("new-chat"))
    }

    @Test
    fun councilKeepsTheSameSelectionForParticipantsAndSynthesis() = runBlocking {
        val received = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        val gateway = object : ModelGateway {
            override fun stream(request: CompletionRequest) = flowOf("ok").also {
                received.add(request.contextTokens)
            }
        }
        val roles = CouncilOrchestrator.defaultAgents().take(2)
        CouncilOrchestrator(gateway).run("цель", "", "model", "", roles, contextTokens = 65536)
        assertEquals(List(roles.size + 1) { 65536 }, received.toList())
    }

    @Test
    fun ollamaSendsTheOwnersExactWindowAndKeepsOutputOpenEnded() {
        val request = CompletionRequest("http://localhost:11434", "model", "",
            listOf(ProviderMessage("user", "слово ".repeat(6000))))
        val auto = OllamaApi.chatPayload(request)
        assertFalse(auto.getJSONObject("options").has("num_ctx"))
        assertEquals(-1, auto.getJSONObject("options").getInt("num_predict"))
        val manual = OllamaApi.chatPayload(request.copy(contextTokens = 1_000_000))
        assertEquals(1_000_000, manual.getJSONObject("options").getInt("num_ctx"))
        assertEquals(-1, manual.getJSONObject("options").getInt("num_predict"))
        assertEquals(request.messages.single().content,
            manual.getJSONArray("messages").getJSONObject(0).getString("content"))
    }
}
