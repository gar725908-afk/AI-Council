package ai.hybrid.commandcenter.nexus

import org.junit.Assert.assertThrows
import org.junit.Test

class CompletionRequestValidationTest {
    @Test
    fun acceptsNormalCompletionRequest() {
        CompletionRequest(
            endpoint = "https://api.example.com/v1",
            model = "model-1",
            apiKey = "key",
            messages = listOf(
                ProviderMessage("system", "Be precise."),
                ProviderMessage("user", "Hello.")
            ),
            temperature = 0.7
        )
    }

    @Test
    fun acceptsLargeRequestWithoutNexusImposedSizeOrCountCeilings() {
        CompletionRequest(
            endpoint = "x".repeat(2_049),
            model = "model",
            apiKey = "k".repeat(16_385),
            messages = List(129) { ProviderMessage("user", "x".repeat(262_145)) },
            temperature = 2.1
        )
    }

    @Test
    fun rejectsOnlyMissingModelEmptyMessagesUnsupportedRolesAndNonFiniteTemperature() {
        assertThrows(IllegalArgumentException::class.java) {
            CompletionRequest("", "", "", listOf(ProviderMessage("user", "hello")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CompletionRequest("", "model", "", emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            CompletionRequest("", "model", "", listOf(ProviderMessage("developer", "output")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CompletionRequest("", "model", "", listOf(ProviderMessage("user", "x")), Double.NaN)
        }
    }
}
