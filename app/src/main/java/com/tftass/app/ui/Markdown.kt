package com.tftass.app.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Minimal Markdown → AnnotatedString: headings, bullets, **bold**, *italic*, `code`. */
fun markdownToAnnotated(md: String): AnnotatedString = buildAnnotatedString {
    val lines = md.lines()
    lines.forEachIndexed { index, raw ->
        var line = raw
        val heading = Regex("^(#{1,6})\\s+").find(line)
        when {
            heading != null -> {
                line = line.substring(heading.range.last + 1)
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 17.sp))
                appendInline(line)
                pop()
            }
            Regex("^\\s*[-*+]\\s+").containsMatchIn(line) -> {
                val indent = line.takeWhile { it == ' ' }.length / 2
                append("  ".repeat(indent) + "• ")
                appendInline(line.replaceFirst(Regex("^\\s*[-*+]\\s+"), ""))
            }
            Regex("^\\s*-{3,}\\s*$").matches(line) -> append("────────")
            else -> appendInline(line)
        }
        if (index < lines.lastIndex) append('\n')
    }
}

private val inlineRegex = Regex("""\*\*(.+?)\*\*|`([^`]+)`|(?<![*\w])[*_](?!\s)(.+?)(?<!\s)[*_](?![*\w])""")

private fun AnnotatedString.Builder.appendInline(text: String) {
    var last = 0
    for (m in inlineRegex.findAll(text)) {
        append(text.substring(last, m.range.first))
        val (bold, code, italic) = m.destructured
        when {
            bold.isNotEmpty() -> { pushStyle(SpanStyle(fontWeight = FontWeight.Bold)); append(bold); pop() }
            code.isNotEmpty() -> { pushStyle(SpanStyle(fontWeight = FontWeight.Medium)); append(code); pop() }
            else -> { pushStyle(SpanStyle(fontStyle = FontStyle.Italic)); append(italic); pop() }
        }
        last = m.range.last + 1
    }
    append(text.substring(last))
}
