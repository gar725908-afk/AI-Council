package ai.hybrid.commandcenter.nexus

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the real LiteRT message classes in Android's DEX runtime. */
@RunWith(AndroidJUnit4::class)
class LiteRtInputTest {
    @Test fun lastToolResultIsTheLiveInputAndAllPriorMessagesRemainIntact() {
        val history = listOf(
            ProviderMessage("user", "  вопрос\n"),
            ProviderMessage("assistant", "call"),
            ProviderMessage("tool", "  " + "ответ 🧮".repeat(12_000) + "\n  "),
            ProviderMessage("assistant", "second call"),
            ProviderMessage("tool", " final result\n")
        )
        val turns = liteRtTurns(listOf(ProviderMessage("system", "config")) + history)
        assertEquals(history.map { it.content }, turns.map { it.toString() })
        assertEquals("TOOL", turns.last().role.name)
    }
}
