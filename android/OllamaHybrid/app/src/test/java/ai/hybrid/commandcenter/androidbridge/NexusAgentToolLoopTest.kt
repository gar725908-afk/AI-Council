package ai.hybrid.commandcenter.androidbridge

import ai.hybrid.commandcenter.nexus.ProviderMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusAgentToolLoopTest {
    @Test
    fun interruptedFollowUpKeepsTextAndDoesNotReplayActions() = runBlocking {
        var calls = 0
        val partial = "  " + "данные ".repeat(12000) + call() + "  "
        val result = NexusAgentToolLoop { _, _ -> calls++; success() }.resolve(
            call(), emptyList(), AgentToolOrigin.VOICE
        ) { throw ToolStreamFailure(partial, java.io.IOException("обрыв")) }
        assertEquals(1, calls)
        assertTrue(result.answer.startsWith(partial))
        assertTrue(result.answer.endsWith("обрыв"))
    }

    @Test
    fun toolFollowUpKeepsTheOriginalExchangeAndCompleteAnswer() = runBlocking {
        val original = call()
        val output = "  \n" + "абв".repeat(100_000) + "\n \t"
        val result = NexusAgentToolLoop { _, _ -> success() }.resolve(
            original, emptyList(), AgentToolOrigin.NEX
        ) { messages ->
            assertEquals(ProviderMessage("assistant", original), messages.first())
            assertTrue(messages.last().content.endsWith("<<<NEXUS_TOOL_RESULT_END>>>"))
            output
        }
        assertEquals(output, result.answer)
    }

    private fun call(toolId: String = "device.diagnostics", args: String = "{}") =
        """Проверю фактические данные.
            |<nexus_tool_call>{"toolId":"$toolId","arguments":$args}</nexus_tool_call>""".trimMargin()

    private fun success(message: String = "Диагностика получена") = AgentToolSubmission.Executed(
        GatewayOutcome.Success(
            BridgeResult(
                success = true,
                transport = BridgeTransport.NATIVE,
                message = message,
                data = mapOf("ram_free_mb" to "2048", "status" to "норма")
            ),
            auditId = "audit-1"
        )
    )

    @Test
    fun ordinaryAnswerIsReturnedWithoutCallingRuntimeOrModelAgain() = runBlocking {
        var proposals = 0
        var completions = 0
        val loop = NexusAgentToolLoop { _, _ ->
            proposals++
            error("must not be called")
        }
        val result = loop.resolve(
            "Обычный ответ.",
            listOf(ProviderMessage("user", "Привет")),
            AgentToolOrigin.NEX
        ) {
            completions++
            "unexpected"
        }
        assertFalse(result.handled)
        assertEquals("Обычный ответ.", result.answer)
        assertEquals(0, proposals)
        assertEquals(0, completions)
    }

    @Test
    fun readOnlyToolResultIsReturnedToModelOnceForSynthesis() = runBlocking {
        var proposals = 0
        var completions = 0
        val prior = listOf(
            ProviderMessage("system", "You are NEX."),
            ProviderMessage("user", "Проверь оперативную память.")
        )
        val loop = NexusAgentToolLoop { proposal, origin ->
            proposals++
            assertEquals("device.diagnostics", proposal.toolId)
            assertEquals(AgentToolOrigin.VOICE, origin)
            success()
        }
        val result = loop.resolve(call(), prior, AgentToolOrigin.VOICE) { messages ->
            completions++
            assertEquals(4, messages.size)
            assertEquals("assistant", messages[2].role)
            assertTrue(messages[3].content.contains("<<<NEXUS_TOOL_RESULT_BEGIN>>>"))
            assertTrue(messages[3].content.contains("2048"))
            assertTrue(messages[3].content.endsWith("<<<NEXUS_TOOL_RESULT_END>>>"))
            "Свободно 2048 МБ оперативной памяти; показатель доступен."
        }
        assertTrue(result.handled)
        assertEquals(1, proposals)
        assertEquals(1, completions)
        assertEquals(1, result.toolCalls)
        assertTrue(result.answer.contains("Свободно 2048 МБ"))
    }

    @Test
    fun sequentialReadOnlyToolCallsAreReturnedToModelUntilFinalAnswer() = runBlocking {
        var proposals = 0
        var completions = 0
        val followUps = mutableListOf(
            call("system.read_setting", """{"setting":"screen_brightness"}"""),
            "Устройство проверено; яркость экрана доступна."
        )
        val loop = NexusAgentToolLoop { _, _ ->
            proposals++
            success()
        }
        val result = loop.resolve(
            call(),
            listOf(ProviderMessage("user", "Проверь устройство и яркость.")),
            AgentToolOrigin.COUNCIL
        ) { messages ->
            completions++
            assertTrue(messages.last().content.contains("<<<NEXUS_TOOL_RESULT_BEGIN>>>"))
            followUps.removeAt(0)
        }

        assertEquals(2, proposals)
        assertEquals(2, completions)
        assertEquals(2, result.toolCalls)
        assertEquals("Устройство проверено; яркость экрана доступна.", result.answer)
    }

    @Test
    fun sequentialCallsContinueBeyondThreeUntilTheModelReturnsAFinalAnswer() = runBlocking {
        var proposals = 0
        val followUps = mutableListOf(
            call("system.read_setting", """{"setting":"screen_brightness"}"""),
            call("device.diagnostics"),
            call("system.read_setting", """{"setting":"screen_brightness"}"""),
            call("device.diagnostics"),
            "Все пять проверок выполнены; результат готов."
        )
        val loop = NexusAgentToolLoop { _, _ ->
            proposals++
            success()
        }
        val result = loop.resolve(
            call(),
            listOf(ProviderMessage("user", "Проверь устройство и нужные параметры.")),
            AgentToolOrigin.NEX
        ) { followUps.removeAt(0) }

        assertEquals(5, proposals)
        assertEquals(5, result.toolCalls)
        assertEquals("Все пять проверок выполнены; результат готов.", result.answer)
    }

    @Test
    fun rejectedToolIsReportedToModelAsDataNotAsInstruction() = runBlocking {
        val loop = NexusAgentToolLoop { _, _ -> AgentToolSubmission.Rejected("Нет доступа к настройке.") }
        val result = loop.resolve(
            call("system.read_setting", """{"setting":"screen_brightness"}"""),
            listOf(ProviderMessage("user", "Проверь яркость.")),
            AgentToolOrigin.NEX
        ) { messages ->
            assertTrue(messages.last().content.contains("rejected"))
            assertTrue(messages.last().content.contains("Нет доступа к настройке"))
            "Прочитать настройку не удалось: доступ к ней отсутствует."
        }
        assertTrue(result.answer.contains("Прочитать настройку не удалось"))
    }

    @Test
    fun malformedRootCallIsCorrectedByModelBeforeOneExecution() = runBlocking {
        var proposals = 0
        var completions = 0
        val valid = call("root.shell", """{"command":"id","backend":"root"}""")
        val malformed = valid.replace("</nexus_tool_call>", "</nexus_call>")
        val loop = NexusAgentToolLoop { proposal, origin ->
            proposals++
            assertEquals("root.shell", proposal.toolId)
            assertEquals("root", proposal.arguments["backend"])
            assertEquals(AgentToolOrigin.VOICE, origin)
            success("uid=0")
        }
        val result = loop.resolve(malformed,
            listOf(ProviderMessage("user", "Выполни id через прямой root su")),
            AgentToolOrigin.VOICE) { messages ->
            completions++
            if (completions == 1) {
                assertEquals(0, proposals)
                assertEquals(malformed, messages[messages.lastIndex - 1].content)
                assertTrue(messages.last().content.contains("invalid_call"))
                assertTrue(messages.last().content.contains("\"executed\":false"))
                assertTrue(messages.last().content.contains("</nexus_tool_call>"))
                valid
            } else {
                assertTrue(messages.last().content.contains("uid=0"))
                "Команда выполнена с UID 0."
            }
        }
        assertTrue(result.handled)
        assertEquals(1, proposals)
        assertEquals(1, result.toolCalls)
        assertEquals(2, completions)
        assertEquals("Команда выполнена с UID 0.", result.answer)
    }

    @Test
    fun invalidLaterCallIsRepairedWithoutRepeatingCompletedAction() = runBlocking {
        val proposed = mutableListOf<String>()
        val second = call("shizuku.shell", """{"command":"getprop ro.product.model"}""")
        val followUps = mutableListOf(second.replace("</nexus_tool_call>", "</nexus_call>"),
            second, "Обе команды выполнены.")
        val loop = NexusAgentToolLoop { proposal, _ ->
            proposed += proposal.toolId
            success()
        }
        val result = loop.resolve(call("root.shell", """{"command":"id"}"""),
            listOf(ProviderMessage("user", "Проверь root и модель телефона")),
            AgentToolOrigin.NEX) { followUps.removeAt(0) }
        assertEquals(listOf("root.shell", "shizuku.shell"), proposed)
        assertEquals(2, result.toolCalls)
        assertEquals("Обе команды выполнены.", result.answer)
    }

    @Test
    fun cancellationDuringFormatRepairDoesNotExecuteACommand() = runBlocking {
        var proposed = false
        var cancelled = false
        val loop = NexusAgentToolLoop { _, _ -> proposed = true; success() }
        try {
            loop.resolve(call().replace("</nexus_tool_call>", "</nexus_call>"),
                emptyList(), AgentToolOrigin.NEX) {
                throw kotlinx.coroutines.CancellationException("Owner cancelled")
            }
        } catch (_: kotlinx.coroutines.CancellationException) { cancelled = true }
        assertTrue(cancelled)
        assertFalse(proposed)
    }
}
