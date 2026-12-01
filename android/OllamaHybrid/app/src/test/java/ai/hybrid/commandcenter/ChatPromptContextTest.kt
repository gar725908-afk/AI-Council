package ai.hybrid.commandcenter

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPromptContextTest {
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
