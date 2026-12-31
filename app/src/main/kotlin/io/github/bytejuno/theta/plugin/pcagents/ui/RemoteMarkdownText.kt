package io.github.bytejuno.theta.plugin.pcagents.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.sdk.ui.ThetaText
import io.github.bytejuno.thetacore.sdk.ui.ThetaTextRole
import io.github.bytejuno.thetacore.sdk.ui.ThetaUi
import io.github.bytejuno.thetacore.sdk.ui.ThetaUiTokens
import kotlinx.coroutines.delay

internal sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data class BulletList(val items: List<String>) : MarkdownBlock
    data class OrderedList(val items: List<Pair<String, String>>) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data object Divider : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
}

private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.*)$""")
private val BULLET_REGEX = Regex("""^\s*[-*•]\s+(.*)$""")
private val ORDERED_REGEX = Regex("""^\s*(\d+[.)])\s+(.*)$""")
private val DIVIDER_REGEX = Regex("""^\s*([-*_])\s*\1\s*\1[\s\-*_]*$""")

internal fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> {
    if (raw.isBlank()) return emptyList()
    val lines = raw.replace("\r\n", "\n").split('\n')
    val blocks = mutableListOf<MarkdownBlock>()
    val paragraph = mutableListOf<String>()
    val bullets = mutableListOf<String>()
    val ordered = mutableListOf<Pair<String, String>>()
    val quotes = mutableListOf<String>()

    var inCode = false
    var codeLang = ""
    val codeLines = mutableListOf<String>()

    fun flushParagraph() {
        if (paragraph.isNotEmpty()) {
            blocks += MarkdownBlock.Paragraph(paragraph.joinToString("\n"))
            paragraph.clear()
        }
    }

    fun flushBullets() {
        if (bullets.isNotEmpty()) {
            blocks += MarkdownBlock.BulletList(bullets.toList())
            bullets.clear()
        }
    }

    fun flushOrdered() {
        if (ordered.isNotEmpty()) {
            blocks += MarkdownBlock.OrderedList(ordered.toList())
            ordered.clear()
        }
    }

    fun flushQuotes() {
        if (quotes.isNotEmpty()) {
            blocks += MarkdownBlock.Quote(quotes.joinToString("\n"))
            quotes.clear()
        }
    }

    fun flushAll() {
        flushParagraph()
        flushBullets()
        flushOrdered()
        flushQuotes()
    }

    for (line in lines) {
        val trimmed = line.trimStart()
        if (inCode) {
            if (trimmed.startsWith("```")) {
                blocks += MarkdownBlock.CodeBlock(codeLang, codeLines.joinToString("\n"))
                codeLines.clear()
                codeLang = ""
                inCode = false
            } else {
                codeLines += line
            }
            continue
        }

        if (trimmed.startsWith("```")) {
            flushAll()
            inCode = true
            codeLang = trimmed.removePrefix("```").trim().substringBefore(' ')
            continue
        }

        if (line.isBlank()) {
            flushAll()
            continue
        }

        if (DIVIDER_REGEX.matches(line)) {
            flushAll()
            blocks += MarkdownBlock.Divider
            continue
        }

        HEADING_REGEX.matchEntire(trimmed)?.let { m ->
            flushAll()
            blocks += MarkdownBlock.Heading(m.groupValues[1].length.coerceAtMost(3), m.groupValues[2].trim())
            continue
        }

        if (trimmed.startsWith(">")) {
            flushParagraph()
            flushBullets()
            flushOrdered()
            quotes += trimmed.removePrefix(">").removePrefix(" ")
            continue
        }

        BULLET_REGEX.matchEntire(line)?.let { m ->
            flushParagraph()
            flushOrdered()
            flushQuotes()
            bullets += m.groupValues[1]
            continue
        }

        ORDERED_REGEX.matchEntire(line)?.let { m ->
            flushParagraph()
            flushBullets()
            flushQuotes()
            ordered += m.groupValues[1] to m.groupValues[2]
            continue
        }

        flushBullets()
        flushOrdered()
        flushQuotes()
        paragraph += line
    }

    if (inCode) {
        blocks += MarkdownBlock.CodeBlock(codeLang, codeLines.joinToString("\n"))
    }
    flushAll()
    return blocks
}

internal fun parseInlineMarkdown(text: String, tokens: ThetaUiTokens): AnnotatedString = buildAnnotatedString {
    val codeStyle = SpanStyle(
        fontFamily = FontFamily.Monospace,
        background = tokens.surfaceContainerHigh,
        fontSize = 13.5.sp,
    )
    val boldStyle = SpanStyle(fontWeight = FontWeight.SemiBold)
    val italicStyle = SpanStyle(fontStyle = FontStyle.Italic)
    val strikeStyle = SpanStyle(textDecoration = TextDecoration.LineThrough, color = tokens.onSurfaceVariant)
    val linkStyle = SpanStyle(color = tokens.primary, textDecoration = TextDecoration.Underline)

    var i = 0
    val n = text.length
    while (i < n) {
        when {
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i) {
                    pushStyle(codeStyle)
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append('`')
                    i++
                }
            }
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    pushStyle(boldStyle)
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
                    pushStyle(strikeStyle)
                    append(text.substring(i + 2, end))
                    pop()
                    i = end + 2
                } else {
                    append("~~")
                    i += 2
                }
            }
            text[i] == '[' -> {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i + 1 && closeBracket + 1 < n && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket + 2) {
                        val label = text.substring(i + 1, closeBracket)
                        pushStyle(linkStyle)
                        append(label)
                        pop()
                        i = closeParen + 1
                    } else {
                        append('[')
                        i++
                    }
                } else {
                    append('[')
                    i++
                }
            }
            text[i] == '*' && i + 1 < n && !text[i + 1].isWhitespace() -> {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1 && !text[end - 1].isWhitespace()) {
                    pushStyle(italicStyle)
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append('*')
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

@Composable
fun RemoteMarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    textColor: Color = Color.Unspecified,
    onCopyCode: ((String) -> Unit)? = null,
) {
    val tokens = ThetaUi.tokens
    val resolvedColor = if (textColor == Color.Unspecified) tokens.onSurface else textColor
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    val bodyStyle = TextStyle(
        color = resolvedColor,
        fontSize = 15.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Normal,
    )

    SelectionContainer(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            blocks.forEach { block ->
                when (block) {
                    is MarkdownBlock.Heading -> {
                        val size = when (block.level) {
                            1 -> 19.sp
                            2 -> 17.sp
                            else -> 15.5.sp
                        }
                        val lh = when (block.level) {
                            1 -> 26.sp
                            2 -> 24.sp
                            else -> 22.sp
                        }
                        BasicText(
                            text = remember(block.text, tokens) { parseInlineMarkdown(block.text, tokens) },
                            modifier = Modifier.padding(top = 4.dp),
                            style = bodyStyle.copy(
                                fontSize = size,
                                lineHeight = lh,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    }
                    is MarkdownBlock.Paragraph -> {
                        BasicText(
                            text = remember(block.text, tokens) { parseInlineMarkdown(block.text, tokens) },
                            style = bodyStyle,
                        )
                    }
                    is MarkdownBlock.BulletList -> {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            block.items.forEach { item ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    BasicText(
                                        text = "•",
                                        style = bodyStyle.copy(
                                            color = tokens.onSurfaceVariant,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                    )
                                    BasicText(
                                        text = remember(item, tokens) { parseInlineMarkdown(item, tokens) },
                                        modifier = Modifier.weight(1f),
                                        style = bodyStyle,
                                    )
                                }
                            }
                        }
                    }
                    is MarkdownBlock.OrderedList -> {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            block.items.forEach { (marker, item) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    BasicText(
                                        text = marker,
                                        style = bodyStyle.copy(
                                            color = tokens.onSurfaceVariant,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                    )
                                    BasicText(
                                        text = remember(item, tokens) { parseInlineMarkdown(item, tokens) },
                                        modifier = Modifier.weight(1f),
                                        style = bodyStyle,
                                    )
                                }
                            }
                        }
                    }
                    is MarkdownBlock.Quote -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .padding(vertical = 2.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(tokens.primary.copy(alpha = 0.45f)),
                            )
                            Spacer(Modifier.width(10.dp))
                            BasicText(
                                text = remember(block.text, tokens) { parseInlineMarkdown(block.text, tokens) },
                                style = bodyStyle.copy(color = tokens.onSurfaceVariant),
                            )
                        }
                    }
                    is MarkdownBlock.Divider -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .height(0.6.dp)
                                .background(tokens.outlineVariant.copy(alpha = 0.4f)),
                        )
                    }
                    is MarkdownBlock.CodeBlock -> {
                        MarkdownCodeBlock(
                            language = block.language,
                            code = block.code,
                            onCopyCode = onCopyCode,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownCodeBlock(
    language: String,
    code: String,
    onCopyCode: ((String) -> Unit)?,
) {
    val tokens = ThetaUi.tokens
    var copied by remember(code) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800L)
            copied = false
        }
    }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tokens.surfaceContainer),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(tokens.surfaceContainerHigh.copy(alpha = 0.55f))
                .heightIn(min = 36.dp)
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            ThetaText(
                text = language.ifBlank { "code" },
                modifier = Modifier.weight(1f),
                role = ThetaTextRole.LABEL_SMALL,
                color = tokens.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
            )
            if (onCopyCode != null) {
                val copyTint by animateColorAsState(
                    if (copied) tokens.primary else tokens.onSurfaceVariant,
                    animationSpec = tween(160),
                    label = "code_copy",
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            onCopyCode(code)
                            copied = true
                        }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    CopyIcon(tint = copyTint, size = 13.dp)
                    ThetaText(
                        text = if (copied) "已复制" else "复制",
                        role = ThetaTextRole.LABEL_SMALL,
                        color = copyTint,
                    )
                }
            }
        }
        if (language.equals("diff", ignoreCase = true)) {
            UnifiedDiffView(diffText = code)
        } else {
            val hScroll = rememberScrollState()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(hScroll)
                    .padding(12.dp),
            ) {
                BasicText(
                    text = code,
                    style = TextStyle(
                        color = tokens.onSurface,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                    ),
                )
            }
        }
    }
}

@Composable
fun UnifiedDiffView(
    diffText: String,
    modifier: Modifier = Modifier,
) {
    val tokens = ThetaUi.tokens
    val isDark = tokens.isDark
    val addBg = if (isDark) Color(0x2E34A853) else Color(0x1E188038)
    val addFg = if (isDark) Color(0xFF81C995) else Color(0xFF137333)
    val delBg = if (isDark) Color(0x2EEA4335) else Color(0x1CD93025)
    val delFg = if (isDark) Color(0xFFF28B82) else Color(0xFFC5221F)
    val hScroll = rememberScrollState()
    val lines = remember(diffText) { diffText.replace("\r\n", "\n").split('\n') }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(hScroll)
            .padding(vertical = 6.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 4.dp)) {
            lines.forEach { line ->
                val isFileHeader = line.startsWith("### ") || line.startsWith("+++") || line.startsWith("---") || line.startsWith("diff --git")
                val isHunk = line.startsWith("@@")
                val isAdd = !isFileHeader && line.startsWith("+")
                val isDel = !isFileHeader && line.startsWith("-")
                val bg = when {
                    isAdd -> addBg
                    isDel -> delBg
                    isHunk -> tokens.primaryContainer.copy(alpha = 0.35f)
                    else -> Color.Transparent
                }
                val fg = when {
                    isAdd -> addFg
                    isDel -> delFg
                    isHunk -> tokens.primary
                    isFileHeader -> tokens.onSurface
                    else -> tokens.onSurfaceVariant
                }
                BasicText(
                    text = line.ifEmpty { " " },
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(bg)
                        .padding(horizontal = 8.dp, vertical = 1.dp),
                    style = TextStyle(
                        color = fg,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        fontWeight = if (isFileHeader) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                )
            }
        }
    }
}
