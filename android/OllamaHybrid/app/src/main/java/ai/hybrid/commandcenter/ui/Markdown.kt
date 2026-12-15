package ai.hybrid.commandcenter.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * A small, safe Markdown subset for model answers: headings, paragraphs,
 * bullet and numbered lists, quotes, code blocks, rules, and inline bold,
 * italic, code and links (shown as text, never opened automatically).
 */
sealed class MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class Paragraph(val text: String) : MdBlock()
    data class Bullet(val text: String, val depth: Int) : MdBlock()
    data class Numbered(val number: String, val text: String) : MdBlock()
    data class Quote(val text: String) : MdBlock()
    data class Code(val language: String, val code: String) : MdBlock()
    object Rule : MdBlock()
}

object MarkdownParser {
    private val heading = Regex("^(#{1,6})\\s+(.*)$")
    private val bullet = Regex("^(\\s*)([-*•+])\\s+(.*)$")
    private val numbered = Regex("^\\s*(\\d{1,3})[.)]\\s+(.*)$")
    private val rule = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")

    fun parse(source: String): List<MdBlock> {
        val blocks = mutableListOf<MdBlock>()
        val lines = source.replace("\r\n", "\n").split("\n")
        val paragraph = StringBuilder()
        fun flush() {
            if (paragraph.isNotBlank()) blocks += MdBlock.Paragraph(paragraph.toString().trim())
            paragraph.clear()
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            when {
                trimmed.startsWith("```") -> {
                    flush()
                    val language = trimmed.removePrefix("```").trim()
                    val code = StringBuilder()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("```")) {
                        if (code.isNotEmpty()) code.append('\n')
                        code.append(lines[i])
                        i++
                    }
                    blocks += MdBlock.Code(language, code.toString())
                }
                trimmed.isEmpty() -> flush()
                rule.matches(trimmed) -> { flush(); blocks += MdBlock.Rule }
                heading.matches(trimmed) -> {
                    flush()
                    val m = heading.find(trimmed)!!
                    blocks += MdBlock.Heading(m.groupValues[1].length, m.groupValues[2].trim().trimEnd('#').trim())
                }
                bullet.matches(line) -> {
                    flush()
                    val m = bullet.find(line)!!
                    blocks += MdBlock.Bullet(m.groupValues[3], (m.groupValues[1].length / 2).coerceAtMost(3))
                }
                numbered.matches(line) -> {
                    flush()
                    val m = numbered.find(line)!!
                    blocks += MdBlock.Numbered(m.groupValues[1], m.groupValues[2])
                }
                trimmed.startsWith(">") -> {
                    flush()
                    blocks += MdBlock.Quote(trimmed.removePrefix(">").trim())
                }
                else -> {
                    if (paragraph.isNotEmpty()) paragraph.append(' ')
                    paragraph.append(trimmed)
                }
            }
            i++
        }
        flush()
        return blocks
    }

    /** Plain text for speech: Markdown markers removed, structure kept. */
    fun plain(source: String): String = parse(source).joinToString("\n") { block ->
        fun clean(t: String) = inline(t, Color.Unspecified, Color.Unspecified).text
        when (block) {
            is MdBlock.Heading -> clean(block.text).trimEnd('.', ':') + "."
            is MdBlock.Paragraph -> clean(block.text)
            is MdBlock.Bullet -> clean(block.text)
            is MdBlock.Numbered -> block.number + ". " + clean(block.text)
            is MdBlock.Quote -> clean(block.text)
            is MdBlock.Code -> block.code
            MdBlock.Rule -> ""
        }
    }.trim()

    /** Copy each plain run and span directly from the source, without allocating a suffix per character. */
    fun inline(text: String, codeColor: Color, linkColor: Color): AnnotatedString = buildAnnotatedString {
        var i = 0
        var plainStart = 0
        var linksPossible = true
        fun span(style: SpanStyle, start: Int, end: Int, next: Int) {
            if (plainStart < i) append(text, plainStart, i)
            withStyle(style) { append(text, start, end) }
            i = next
            plainStart = next
        }
        while (i < text.length) {
            when (val marker = text[i]) {
                '*', '_' -> {
                    if (marker == '*' && text.startsWith("**", i)) {
                        val end = text.indexOf("**", i + 2)
                        if (end > i + 2) {
                            span(SpanStyle(fontWeight = FontWeight.SemiBold), i + 2, end, end + 2)
                            continue
                        }
                    }
                    if (text.length - i > 2 && !text[i + 1].isWhitespace()) {
                        val end = text.indexOf(marker, i + 1)
                        if (end > i + 1) {
                            span(SpanStyle(fontStyle = FontStyle.Italic), i + 1, end, end + 1)
                            continue
                        }
                    }
                }
                '`' -> {
                    val end = text.indexOf('`', i + 1)
                    if (end > i + 1) {
                        val style = SpanStyle(fontFamily = FontFamily.Monospace, color = codeColor, background = Color(0x1FFFFFFF))
                        span(style, i + 1, end, end + 1)
                        continue
                    }
                }
                '[' -> if (linksPossible) {
                    val close = text.indexOf("](", i + 1)
                    val end = if (close >= 0) text.indexOf(')', close + 2) else -1
                    if (end >= 0) {
                        span(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline), i + 1, close, end + 1)
                        continue
                    }
                    // This suffix has no complete link, even if it contains many more '[' characters.
                    linksPossible = false
                }
            }
            i++
        }
        if (plainStart < text.length) append(text, plainStart, text.length)
    }
}

@Composable
fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = NexusColors.TextPrimary,
    trailing: AnnotatedString? = null
) {
    val blocks = remember(text) { MarkdownParser.parse(text) }
    val body = MaterialTheme.typography.bodyLarge.copy(lineHeight = 1.55.em, color = color)
    val code = Cyber.CyanSoft
    val link = Cyber.CyanSoft
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        blocks.forEachIndexed { index, block ->
            val last = index == blocks.lastIndex
            fun withTrailing(s: AnnotatedString): AnnotatedString =
                if (last && trailing != null) s + trailing else s
            when (block) {
                is MdBlock.Heading -> Text(
                    withTrailing(MarkdownParser.inline(block.text, code, link)),
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.headlineSmall
                        2 -> MaterialTheme.typography.titleLarge
                        else -> MaterialTheme.typography.titleMedium
                    },
                    color = color
                )
                is MdBlock.Paragraph -> Text(withTrailing(MarkdownParser.inline(block.text, code, link)), style = body)
                is MdBlock.Bullet -> Row(Modifier.padding(start = (block.depth * 16).dp)) {
                    Text("•", style = body.copy(color = Cyber.CyanSoft), modifier = Modifier.width(18.dp))
                    Text(withTrailing(MarkdownParser.inline(block.text, code, link)), style = body)
                }
                is MdBlock.Numbered -> Row {
                    Text(block.number + ".", style = body.copy(color = Cyber.CyanSoft), modifier = Modifier.width(26.dp))
                    Text(withTrailing(MarkdownParser.inline(block.text, code, link)), style = body)
                }
                is MdBlock.Quote -> Row {
                    Box(
                        Modifier
                            .width(3.dp)
                            .height(22.dp)
                            .clip(NexusShapes.Pill)
                            .background(Cyber.Violet)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        withTrailing(MarkdownParser.inline(block.text, code, link)),
                        style = body.copy(color = NexusColors.TextSecondary, fontStyle = FontStyle.Italic)
                    )
                }
                is MdBlock.Code -> Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(NexusShapes.Control)
                        .background(Color(0xCC05060F))
                        .padding(12.dp)
                ) {
                    if (block.language.isNotBlank()) {
                        Text(block.language, style = MaterialTheme.typography.labelSmall, color = NexusColors.TextMuted)
                        Spacer(Modifier.height(6.dp))
                    }
                    Text(
                        block.code,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                        color = Color(0xFFD6E2FF),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    )
                }
                MdBlock.Rule -> Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(NexusColors.Hairline)
                )
            }
        }
        if (blocks.isEmpty() && trailing != null) Text(trailing, style = body)
    }
}
