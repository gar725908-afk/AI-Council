package ai.hybrid.commandcenter.androidbridge

import ai.hybrid.commandcenter.nexus.MaterialTextExtractor
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusDocumentWorkspaceTest {
    @Test
    fun documentPathsStayRelativeToTheChosenFolder() {
        assertEquals(emptyList<String>(), NexusDocumentTree.pathParts(""))
        assertEquals(listOf("Проект", "Договор.docx"), NexusDocumentTree.pathParts("Проект/Договор.docx"))
        for (invalid in listOf("/storage", "../notes.txt", "a/../b", "a//b", "a/", "a\\b", "content://files/abc", "x\u0000y")) {
            assertThrows(IllegalArgumentException::class.java) { NexusDocumentTree.pathParts(invalid) }
        }
    }

    @Test
    fun wordDocumentGeneratedByTheWorkspaceIsReadableOffline() {
        val text = "Первый абзац & условия <договора>\nВторой абзац"
        val output = ByteArrayOutputStream()
        NexusDocumentFormat.WORD.write(text, output)
        val parsed = MaterialTextExtractor.extract("Договор.docx", output.toByteArray())
        assertEquals(MaterialTextExtractor.Extraction.Text(text, "docx"), parsed)
    }

    @Test
    fun spreadsheetUsesSeparateCellsAndStoresFormulasAsText() {
        val output = ByteArrayOutputStream()
        NexusDocumentFormat.EXCEL.write("Страна\tСумма\nРоссия\t=1+2", output)
        val parsed = MaterialTextExtractor.extract("Отчёт.xlsx", output.toByteArray()) as MaterialTextExtractor.Extraction.Text
        assertTrue(parsed.text.contains("Лист1!A2 = Россия"))
        assertTrue(parsed.text.contains("Лист1!B2 = =1+2"))
    }
}
