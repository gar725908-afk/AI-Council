package ai.hybrid.commandcenter.nexus

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalModelInputOutputTest {
    private val context = LocalCouncilContext("задача", 1, Int.MAX_VALUE, emptyList(), emptyList())

    @Test fun freeTextAndFormattedResponsesAreNotRejectedByTheLocalManager() {
        val answer = "  Ответ\n" + "Ж".repeat(90_000) + "\n \t"
        for (text in listOf(answer, "```kotlin\nval a = 1\n```", "{\"message\":\"ответ\"}")) {
            assertEquals(LocalCouncilDecision.Finish(text), parseLocalCouncilDecision(text, context))
        }
        val json = JSONObject().put("action", "finish").put("summary", answer).put("metadata", 1)
        assertEquals(LocalCouncilDecision.Finish(answer), parseLocalCouncilDecision(json.toString(), context))
        assertEquals(LocalCouncilDecision.Finish(answer),
            parseLocalCouncilDecision("```json\n$json\n```", context))
    }

    @Test fun localCouncilKeepsWholeGoalAndOutputWithoutRoleAndProfileDirectives() = runBlocking {
        val goal = "  задание \n"
        val answer = "  " + "строка\n".repeat(30_000) + "\t"
        val seen = mutableListOf<CompletionRequest>()
        val gateway = object : ModelGateway {
            override fun stream(request: CompletionRequest) = flowOf(answer).also { seen += request }
        }
        val result = CouncilOrchestrator(gateway).run(
            goal = "CLOUD_PROFILE\n$goal", localGoal = goal, endpoint = "http://localhost:11434",
            local = true, model = "qwen", apiKey = "", agents = CouncilOrchestrator.defaultAgents().take(1)
        )
        assertEquals(answer, result.synthesis)
        assertEquals(2, seen.size)
        for (request in seen) {
            assertTrue(request.messages.none { it.role == "system" })
            assertFalse(request.messages.any { it.content.contains("CLOUD_PROFILE") })
            assertTrue(request.messages.any { it.content.contains(goal) })
        }
        assertTrue(seen.last().messages.any { it.content.contains(answer) })
    }
}
