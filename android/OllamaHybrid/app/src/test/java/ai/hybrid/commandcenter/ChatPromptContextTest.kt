package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.nexus.ChatMessageRecord
import ai.hybrid.commandcenter.nexus.ProviderKind
import ai.hybrid.commandcenter.nexus.ProviderMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPromptContextTest {
    @Test
    fun localChatKeepsConversationAndToolProtocolWithoutInjectingPersonaOrProfile() {
        val history = listOf(ChatMessageRecord("1", "chat", "user", "  Мой запрос\n", 0L))
        val expected = listOf(ProviderMessage("system", "TOOL_PROTOCOL"), ProviderMessage("user", "  Мой запрос\n"))
        for (provider in listOf(ProviderKind.ON_DEVICE_LLAMA_CPP, ProviderKind.ON_DEVICE_LITERT, ProviderKind.OLLAMA)) {
            assertEquals(expected, buildProviderConversationMessages(history, "PROFILE", "OWNER", "TOOL_PROTOCOL", provider))
            assertEquals(expected.drop(1), buildProviderConversationMessages(history, provider = provider))
        }
    }

    @Test
    fun councilContextIncludesEvolutionAndToolInstructionsTogether() {
        val context = buildCouncilConversationContext(
            history = emptyList(),
            evolutionInstructions = "EVOLUTION_PROFILE",
            toolInstructions = "NEXUS_DEVICE_DIAGNOSTICS_PROTOCOL"
        )

        assertTrue(context.contains("EVOLUTION_PROFILE"))
        assertTrue(context.contains("NEXUS_DEVICE_DIAGNOSTICS_PROTOCOL"))
    }

    @Test
    fun councilContextOmitsToolBlockWhenNoToolsAreAvailable() {
        val context = buildCouncilConversationContext(
            history = emptyList(),
            evolutionInstructions = "EVOLUTION_PROFILE"
        )

        assertTrue(context.contains("EVOLUTION_PROFILE"))
        assertFalse(context.contains("ПРОТОКОЛ ИНСТРУМЕНТОВ NEXUS"))
    }
}
