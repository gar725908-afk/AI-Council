package ai.hybrid.commandcenter.androidbridge

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal enum class NexusDocumentFormat(val mime: String, val editableText: Boolean = true) {
    TXT("text/plain"),
    MARKDOWN("text/markdown"),
    CSV("text/csv"),
    JSON("application/json"),
    WORD("application/vnd.openxmlformats-officedocument.wordprocessingml.document", false),
    EXCEL("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", false),
    PDF("application/pdf", false);

    fun write(text: String, output: OutputStream) {
        when (this) {
            WORD -> writeWord(text, output)
            EXCEL -> writeExcel(text, output)
            PDF -> writePdf(text, output)
            else -> output.write(text.toByteArray(Charsets.UTF_8))
        }
    }

    companion object {
        private const val WORD_XML = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        private const val SHEET_XML = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        private const val RELS_XML = "http://schemas.openxmlformats.org/package/2006/relationships"
        private const val OFFICE_RELS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        private const val TYPES_XML = "http://schemas.openxmlformats.org/package/2006/content-types"

        fun forName(name: String): NexusDocumentFormat? = when (name.substringAfterLast('.', "").lowercase()) {
            "txt", "log" -> TXT
            "md", "markdown" -> MARKDOWN
            "csv" -> CSV
            "json" -> JSON
            "docx" -> WORD
            "xlsx" -> EXCEL
            "pdf" -> PDF
            else -> null
        }

        private fun writeWord(text: String, output: OutputStream) {
            val paragraphs = text.lineSequence().joinToString("") { line ->
                "<w:p><w:r><w:t xml:space=\"preserve\">${escapeXml(line)}</w:t></w:r></w:p>"
            }
            writeOfficeArchive(
                output, "word/document.xml", "wordprocessingml.document.main",
                mapOf("word/document.xml" to "<w:document xmlns:w=\"$WORD_XML\"><w:body>$paragraphs</w:body></w:document>")
            )
        }

        private fun writeExcel(text: String, output: OutputStream) {
            val rows = text.lineSequence().mapIndexed { rowIndex, line ->
                val rowNumber = rowIndex + 1
                val cells = line.split('\t').mapIndexed { columnIndex, value ->
                    val address = columnName(columnIndex) + rowNumber
                    "<c r=\"$address\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${escapeXml(value)}</t></is></c>"
                }.joinToString("")
                "<row r=\"$rowNumber\">$cells</row>"
            }.joinToString("")
            val sheet = "xl/worksheets/sheet1.xml"
            val workbook = "xl/workbook.xml"
            writeOfficeArchive(
                output, workbook, "spreadsheetml.sheet.main",
                mapOf(
                    workbook to "<workbook xmlns=\"$SHEET_XML\" xmlns:r=\"$OFFICE_RELS\">" +
                        "<sheets><sheet name=\"Лист1\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>",
                    "xl/_rels/workbook.xml.rels" to relationships("worksheet", "worksheets/sheet1.xml"),
                    sheet to "<worksheet xmlns=\"$SHEET_XML\"><sheetData>$rows</sheetData></worksheet>"
                ),
                "<Override PartName=\"/$sheet\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
            )
        }

        private fun writeOfficeArchive(
            output: OutputStream, mainPart: String, mainType: String, contents: Map<String, String>,
            additionalTypes: String = ""
        ) {
            val types = "<Types xmlns=\"$TYPES_XML\">" +
                "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                "<Override PartName=\"/$mainPart\" ContentType=\"application/vnd.openxmlformats-officedocument.$mainType+xml\"/>" +
                "$additionalTypes</Types>"
            val archiveOutput = object : FilterOutputStream(output) {
                override fun close() = flush()
            }
            ZipOutputStream(archiveOutput).use { zip ->
                val parts = mapOf("[Content_Types].xml" to types, "_rels/.rels" to relationships("officeDocument", mainPart))
                (parts + contents).forEach { (name, xml) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(("<?xml version=\"1.0\" encoding=\"UTF-8\"?>$xml").toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
        }

        private fun relationships(type: String, target: String): String =
            "<Relationships xmlns=\"$RELS_XML\"><Relationship Id=\"rId1\" " +
                "Type=\"$OFFICE_RELS/$type\" Target=\"$target\"/></Relationships>"

        private fun escapeXml(text: String) = buildString {
            text.forEach { ch ->
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\t' -> append("&#9;")
                    else -> if (ch >= ' ' && ch != '\uFFFE' && ch != '\uFFFF') append(ch)
                }
            }
        }

        private fun columnName(zeroBased: Int): String = buildString {
            var column = zeroBased + 1
            while (column > 0) {
                column--
                append(('A'.code + column % 26).toChar())
                column /= 26
            }
            reverse()
        }

        private fun writePdf(text: String, output: OutputStream) {
            val pageWidth = 595
            val pageHeight = 842
            val margin = 44f
            val lineHeight = 18f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                textSize = 12f
            }
            val maxLineWidth = pageWidth - 2 * margin
            val pdf = PdfDocument()
            var page: PdfDocument.Page? = null
            try {
                var number = 0
                var y = pageHeight.toFloat()
                text.lineSequence().forEach { line ->
                    wrappedLines(line, paint, maxLineWidth).forEach { piece ->
                        if (y + lineHeight > pageHeight - margin) {
                            page?.let(pdf::finishPage)
                            page = null
                            page = pdf.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, ++number).create())
                            y = margin
                        }
                        checkNotNull(page).canvas.drawText(piece, margin, y, paint)
                        y += lineHeight
                    }
                }
                page?.let(pdf::finishPage)
                page = null
                pdf.writeTo(output)
            } finally {
                try {
                    page?.let(pdf::finishPage)
                } finally {
                    pdf.close()
                }
            }
        }

        private fun wrappedLines(line: String, paint: Paint, width: Float): Sequence<String> = sequence {
            if (line.isEmpty()) yield("")
            var start = 0
            while (start < line.length) {
                val count = paint.breakText(line, start, line.length, true, width, null)
                var end = if (count > 0) start + count else line.offsetByCodePoints(start, 1)
                if (end < line.length) {
                    val space = line.lastIndexOf(' ', end - 1)
                    if (space > start) end = space + 1
                    if (Character.isHighSurrogate(line[end - 1])) {
                        end = if (end - 1 > start) end - 1 else line.offsetByCodePoints(start, 1)
                    }
                }
                yield(line.substring(start, end))
                start = end
            }
        }
    }
}
