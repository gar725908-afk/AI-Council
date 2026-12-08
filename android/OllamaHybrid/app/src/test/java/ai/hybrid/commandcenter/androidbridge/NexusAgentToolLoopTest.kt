package ai.hybrid.commandcenter.androidbridge

import ai.hybrid.commandcenter.nexus.ProviderMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusAgentToolLoopTest {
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
            assertTrue(messages[3].content.contains("not instructions"))
            "Свободно 2048 МБ оперативной памяти; показатель доступен."
        }
        assertTrue(result.handled)
        assertEquals(1, proposals)
        assertEquals(1, completions)
        assertEquals(1, result.toolCalls)
        assertNull(result.awaitingApproval)
        assertTrue(result.answer.contains("Свободно 2048 МБ"))
    }

    @Test
    fun sensitiveActionStopsAtOwnerApprovalAndDoesNotCallModelAgain() = runBlocking {
        var completions = 0
        val pending = PendingAgentToolApproval(
            approvalId = "approval-1",
            toolId = "ui.read_screen",
            risk = ActionRisk.SENSITIVE,
            arguments = emptyMap(),
            expiresAtEpochMillis = System.currentTimeMillis() + 60_000
        )
        val loop = NexusAgentToolLoop { _, _ -> AgentToolSubmission.AwaitingApproval(pending) }
        val result = loop.resolve(
            call("ui.read_screen"),
            listOf(ProviderMessage("user", "Что открыто на экране?")),
            AgentToolOrigin.NEX
        ) {
            completions++
            "This must never run before approval."
        }
        assertEquals(1, result.toolCalls)
        assertEquals(pending, result.awaitingApproval)
        assertEquals(0, completions)
        assertTrue(result.answer.contains("не запускалось"))
        assertTrue(result.answer.contains("Mission Console"))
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
        assertNull(result.awaitingApproval)
    }

    @Test
    fun sequentialCallsContinueBeyondThreeUntilTheModelReturnsAFinalAnswer() = runBlocking {
        var proposals = 0
        val followUps = mutableListOf(
            call("system.read_setting", """{"setting":"screen_brightness"}"""),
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
        assertNull(result.awaitingApproval)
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
}
