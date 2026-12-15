package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.nexus.MaterialContext
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTransmissionTest {
    @Test
    fun attachmentQuestionKeepsEveryLabelAndItsWhitespace() {
        val question = "  Сравни:\nВопрос: один\nВопрос: два\n "
        val message = MaterialContext.buildPrompt("notes.txt", "Вопрос: в документе") + question
        assertEquals("notes.txt" to question, userMessageParts(message))
    }

    @Test
    fun plainMessageQuotingAnArchiveMarkerIsNotCutOff() {
        val message = "  Объясни ${MaterialContext.MATERIAL_BEGIN}\nВопрос: зачем?\n"
        assertEquals(null to message, userMessageParts(message))
    }

    @Test
    fun ambiguousArchiveBoundariesKeepTheCompleteMessageVisible() {
        val question = "Начало\n${MaterialContext.MATERIAL_END}\n\nВопрос: продолжение"
        val message = MaterialContext.buildPrompt("notes.txt", "текст") + question
        assertEquals(null to message, userMessageParts(message))
    }
}
