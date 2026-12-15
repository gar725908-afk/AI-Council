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
    fun localCompatibleEndpointsUseOnlyConversationAndToolData() {
        val text = "  " + "фраза\n".repeat(20_000) + "\t"
        val history = listOf(ChatMessageRecord("1", "chat", "user", text, 0L))
        for (host in listOf("localhost", "127.0.0.1", "[::1]", "192.168.10.3", "172.20.1.1", "model.local")) {
            assertEquals(
                listOf(ProviderMessage("system", "SCHEMA"), ProviderMessage("user", text)),
                buildProviderConversationMessages(history, "PROFILE", "OWNER", "SCHEMA",
                    ProviderKind.OPENAI_COMPATIBLE, "http://$host:8080/v1")
            )
        }
        assertTrue(buildProviderConversationMessages(history, "PROFILE", endpoint = "https://10.example.com")
            .first().content.contains("PROFILE"))
    }

    @Test
    fun typedAndAttachedTextRemainVerbatimWithoutInventingAQuestion() {
        val text = "  \nВопрос:  раз\nВопрос: два\t "
        val attachment = ChatAttachment("input.txt", "  исходный текст\n", "txt")
        assertEquals(text, chatInput(text, null))
        val prompt = chatInput("", attachment)
        assertTrue(prompt.startsWith(ai.hybrid.commandcenter.nexus.MaterialContext.MATERIAL_BEGIN))
        assertTrue(prompt.contains(attachment.text))
        assertTrue(prompt.endsWith("Вопрос: "))
        assertEquals(prompt + text, chatInput(text, attachment))
    }

    @Test
    fun councilHistoryDoesNotAppendAnInstructionOrDuplicateToolMetadata() {
        val goal = buildCouncilConversationContext(
            listOf(ChatMessageRecord("1", "chat", "user", "  вопрос\n", 0L)),
            toolInstructions = "TOOL_METADATA"
        )
        assertTrue(goal.endsWith("  вопрос\n"))
        assertEquals(1, Regex("TOOL_METADATA").findAll(goal).count())
        assertFalse(goal.contains("ТЕКУЩАЯ ЗАДАЧА"))
    }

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
