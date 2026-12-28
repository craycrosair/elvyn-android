package com.elvyn.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.Glyph
import com.elvyn.core.designsystem.GlyphIcon
import com.elvyn.core.designsystem.rimLight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Bullet(val text: String) : MdBlock
    data class Numbered(val number: String, val text: String) : MdBlock
    data class Blockquote(val text: String) : MdBlock
    data class MathBlock(val expression: String) : MdBlock
    data class HorizontalRule(val id: Int = 0) : MdBlock
    data class CodeBlock(val language: String, val code: String) : MdBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock
}

/**
 * Incremental streaming Markdown block parser.
 * Splits completed blocks on paragraph/fence boundaries so streaming updates only re-parse
 * the active tail block rather than re-parsing the entire message on every display frame.
 */
class IncrementalMarkdownState {
    private var cachedText: String = ""
    private var frozenBoundaryIndex: Int = 0
    private var frozenBlocks: List<MdBlock> = emptyList()
    private var lastResult: List<MdBlock> = emptyList()

    fun update(raw: String): List<MdBlock> {
        if (raw == cachedText) return lastResult
        // Handle reset / non-append edits cleanly (e.g., final trimmed text replacement)
        if (!raw.startsWith(cachedText.substring(0, frozenBoundaryIndex))) {
            frozenBoundaryIndex = 0
            frozenBlocks = emptyList()
        }
        val boundary = findSafeSplitOffset(raw, frozenBoundaryIndex)
        if (boundary > frozenBoundaryIndex) {
            val newStableSlice = raw.substring(frozenBoundaryIndex, boundary)
            frozenBlocks = frozenBlocks + MarkdownBlockParser.parse(newStableSlice)
            frozenBoundaryIndex = boundary
        }
        val tail = raw.substring(frozenBoundaryIndex)
        val result = if (tail.isBlank()) frozenBlocks else frozenBlocks + MarkdownBlockParser.parse(tail)
        cachedText = raw
        lastResult = result
        return result
    }

    /**
     * Finds the last blank-line split outside any open fenced code block or $$ math block.
     */
    private fun findSafeSplitOffset(raw: String, from: Int): Int {
        var inCodeFence = false
        var inMathBlock = false
        var lastSafe = from
        var pos = from
        while (pos < raw.length) {
            val nl = raw.indexOf('\n', pos)
            val lineEnd = if (nl < 0) raw.length else nl
            val line = raw.substring(pos, lineEnd).trim()
            if (line.startsWith("```")) {
                inCodeFence = !inCodeFence
            } else if (!inCodeFence && line == "$$") {
                inMathBlock = !inMathBlock
            } else if (!inCodeFence && !inMathBlock && line.isEmpty() && nl >= 0) {
                lastSafe = nl + 1
            }
            if (nl < 0) break
            pos = nl + 1
        }
        return lastSafe
    }
}

/**
 * Lightweight, allocation-conscious Markdown block parser (zero heavy library overhead).
 * Supports headings (H1-H4), paragraphs, bullet & numbered lists, blockquotes, horizontal rules,
 * fenced code blocks, math blocks ($$...$$), pipe tables, inline `code`, $math$, **bold**,
 * *italic*, ~~strikethrough~~, and [label](url) links.
 */
object MarkdownBlockParser {
    private val NUMBERED_ITEM_REGEX = Regex("^(\\d+)\\.\\s+(.+)$")
    private val HR_REGEX = Regex("^(-{3,}|\\*{3,}|_{3,})$")

    fun parse(raw: String): List<MdBlock> {
        if (raw.isBlank()) return emptyList()
        val blocks = mutableListOf<MdBlock>()
        val lines = raw.lines()
        var i = 0
        var hrCount = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.startsWith("```")) {
                val lang = trimmed.removePrefix("```").trim()
                val buf = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    buf.appendLine(lines[i])
                    i++
                }
                i++ // consume closing fence if present
                blocks += MdBlock.CodeBlock(lang, buf.toString().trimEnd())
                continue
            }
            if (trimmed == "$$") {
                val buf = StringBuilder()
                i++
                while (i < lines.size && lines[i].trim() != "$$") {
                    buf.appendLine(lines[i])
                    i++
                }
                i++
                blocks += MdBlock.MathBlock(buf.toString().trim())
                continue
            }
            if (trimmed.isEmpty()) {
                i++
                continue
            }
            if (HR_REGEX.matches(trimmed)) {
                blocks += MdBlock.HorizontalRule(hrCount++)
                i++
                continue
            }
            if (trimmed.startsWith("#")) {
                val level = trimmed.takeWhile { it == '#' }.length.coerceIn(1, 4)
                if (trimmed.length > level && trimmed[level] == ' ') {
                    blocks += MdBlock.Heading(level, trimmed.drop(level).trim())
                    i++
                    continue
                }
            }
            if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                blocks += MdBlock.Bullet(trimmed.drop(2).trim())
                i++
                continue
            }
            val numberedMatch = NUMBERED_ITEM_REGEX.matchEntire(trimmed)
            if (numberedMatch != null) {
                blocks += MdBlock.Numbered(numberedMatch.groupValues[1], numberedMatch.groupValues[2].trim())
                i++
                continue
            }
            if (trimmed.startsWith("> ")) {
                blocks += MdBlock.Blockquote(trimmed.drop(2).trim())
                i++
                continue
            }
            if (trimmed.contains('|') && i + 1 < lines.size && isTableDivider(lines[i + 1].trim())) {
                val headers = splitTableRow(trimmed)
                val rows = mutableListOf<List<String>>()
                i += 2
                while (i < lines.size && lines[i].trim().contains('|')) {
                    rows += splitTableRow(lines[i].trim())
                    i++
                }
                blocks += MdBlock.Table(headers, rows)
                continue
            }
            val pBuf = StringBuilder(trimmed)
            i++
            while (i < lines.size) {
                val next = lines[i].trim()
                if (next.isEmpty() || next.startsWith("#") || next.startsWith("```") || next == "$$" ||
                    HR_REGEX.matches(next) || next.startsWith("- ") || next.startsWith("* ") ||
                    next.startsWith("> ") || NUMBERED_ITEM_REGEX.matches(next)
                ) break
                pBuf.append(' ').append(next)
                i++
            }
            blocks += MdBlock.Paragraph(pBuf.toString())
        }
        return blocks
    }

    private fun isTableDivider(line: String): Boolean =
        line.contains('-') && line.replace(Regex("[|\\s:-]"), "").isEmpty()

    private fun splitTableRow(line: String): List<String> =
        line.trim().trim('|').split('|').map { it.trim() }
}

@Composable
fun ElvynMarkdownContent(
    content: String,
    onCopyCode: (String) -> Unit,
    modifier: Modifier = Modifier,
    streaming: Boolean = false,
) {
    val incParser = remember(streaming) { if (streaming) IncrementalMarkdownState() else null }
    val blocks = remember(content, streaming) {
        incParser?.update(content) ?: MarkdownBlockParser.parse(content)
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (block in blocks) {
            when (block) {
                is MdBlock.Heading -> {
                    val styled = remember(block.text) { inlineStyled(block.text) }
                    Text(
                        text = styled,
                        style = when (block.level) {
                            1 -> MaterialTheme.typography.titleLarge
                            2 -> MaterialTheme.typography.titleMedium
                            else -> MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp)
                        },
                        color = Elvyn.Text,
                    )
                }
                is MdBlock.Paragraph -> {
                    val styled = remember(block.text) { inlineStyled(block.text) }
                    Text(
                        text = styled,
                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                        color = Elvyn.Text,
                    )
                }
                is MdBlock.Bullet -> {
                    val styled = remember(block.text) { inlineStyled(block.text) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("•", style = MaterialTheme.typography.bodyMedium, color = Elvyn.Accent)
                        Text(styled, style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp), color = Elvyn.Text)
                    }
                }
                is MdBlock.Numbered -> {
                    val styled = remember(block.text) { inlineStyled(block.text) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${block.number}.", style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Elvyn.Mono), color = Elvyn.Accent)
                        Text(styled, style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp), color = Elvyn.Text)
                    }
                }
                is MdBlock.Blockquote -> {
                    val styled = remember(block.text) { inlineStyled(block.text) }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Elvyn.Ink)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("|", style = MaterialTheme.typography.bodyMedium, color = Elvyn.Accent)
                        Text(styled, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    }
                }
                is MdBlock.HorizontalRule -> Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .height(1.dp)
                        .background(Elvyn.Line),
                )
                is MdBlock.MathBlock -> {
                    val shape = RoundedCornerShape(12.dp)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(Elvyn.Ink)
                            .rimLight(shape, strength = 0.5f)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(
                            block.expression,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = Elvyn.Mono,
                                fontSize = 14.sp,
                                color = Elvyn.Accent,
                            ),
                        )
                    }
                }
                is MdBlock.CodeBlock -> HighlightedCodeBlock(
                    language = block.language,
                    code = block.code,
                    onCopyCode = onCopyCode,
                )
                is MdBlock.Table -> {
                    val shape = RoundedCornerShape(12.dp)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(Elvyn.Ink)
                            .rimLight(shape, strength = 0.5f)
                            .horizontalScroll(rememberScrollState())
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                            for (h in block.headers) {
                                Text(h, style = MaterialTheme.typography.labelMedium, color = Elvyn.Accent)
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp).background(Elvyn.Line))
                        for (row in block.rows) {
                            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                for (cell in row) {
                                    Text(cell, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp), color = Elvyn.Text)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HighlightedCodeBlock(
    language: String,
    code: String,
    onCopyCode: (String) -> Unit,
) {
    var highlighted by remember(code, language) { mutableStateOf(AnnotatedString(code)) }
    LaunchedEffect(code, language) {
        highlighted = withContext(Dispatchers.Default) {
            SyntaxHighlighter.highlight(code, language)
        }
    }
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Elvyn.Ink)
            .rimLight(shape, strength = 0.6f),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                language.ifBlank { "code" }.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = Elvyn.TertiaryReadable,
            )
            Row(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onCopyCode(code) }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                GlyphIcon(Glyph.COPY, Elvyn.Accent, size = 14.dp)
                Text(say(R.string.copy), style = MaterialTheme.typography.labelMedium, color = Elvyn.Accent)
            }
        }
        Text(
            text = highlighted,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = Elvyn.Mono,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            ),
            color = Elvyn.Text,
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        )
    }
}

private fun inlineStyled(text: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Elvyn.Text))
                    append(text.substring(i + 2, end))
                    pop()
                    i = end + 2
                } else {
                    append("**")
                    i += 2
                }
            }
            text.startsWith("~~", i) -> {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 2) {
                    pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = Elvyn.Dim))
                    append(text.substring(i + 2, end))
                    pop()
                    i = end + 2
                } else {
                    append("~~")
                    i += 2
                }
            }
            text[i] == '*' && (i + 1 >= text.length || !text[i + 1].isWhitespace()) -> {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1 && !text[end - 1].isWhitespace()) {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic, color = Elvyn.Text))
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append('*')
                    i++
                }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    pushStyle(SpanStyle(fontFamily = Elvyn.Mono, background = Elvyn.SurfaceHigh, color = Elvyn.Accent))
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append('`')
                    i++
                }
            }
            text[i] == '$' && (i + 1 >= text.length || !text[i + 1].isWhitespace()) -> {
                val end = text.indexOf('$', i + 1)
                val inner = if (end > i + 1) text.substring(i + 1, end) else ""
                val looksLikeMath = inner.isNotEmpty() &&
                    !inner.last().isWhitespace() &&
                    !inner.contains('\n') &&
                    (!inner[0].isDigit() || inner.any { it in "+-=^_\\/{}*" })
                if (looksLikeMath) {
                    pushStyle(SpanStyle(fontFamily = Elvyn.Mono, background = Elvyn.Ink, color = Elvyn.Accent))
                    append(inner)
                    pop()
                    i = end + 1
                } else {
                    append('$')
                    i++
                }
            }
            text[i] == '[' -> {
                val closeBracket = text.indexOf("](", i + 1)
                val closeParen = if (closeBracket > i + 1) text.indexOf(')', closeBracket + 2) else -1
                if (closeBracket > i + 1 && closeParen > closeBracket + 2) {
                    val label = text.substring(i + 1, closeBracket)
                    pushStyle(SpanStyle(color = Elvyn.Accent, textDecoration = TextDecoration.Underline))
                    append(label)
                    pop()
                    i = closeParen + 1
                } else {
                    append('[')
                    i++
                }
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}
