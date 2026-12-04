package com.socialvoid.app.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.socialvoid.app.core.ui.theme.SvColors

/**
 * Safe Markdown subset (PRD §7.7): bold, italic, strikethrough, inline code, code blocks,
 * blockquotes, safe http(s) links, @mentions and #hashtags. Raw HTML is never interpreted — it is
 * shown as plain text.
 */
sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Code(val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
}

object MarkdownParser {
    fun blocks(source: String): List<MdBlock> {
        val out = mutableListOf<MdBlock>()
        val lines = source.replace("\r\n", "\n").split("\n")
        var i = 0
        val paragraph = StringBuilder()
        fun flush() {
            if (paragraph.isNotEmpty()) { out += MdBlock.Paragraph(paragraph.toString().trimEnd('\n')); paragraph.clear() }
        }
        while (i < lines.size) {
            val line = lines[i]
            when {
                line.trimStart().startsWith("```") -> {
                    flush()
                    val code = StringBuilder()
                    i++
                    while (i < lines.size && !lines[i].trimStart().startsWith("```")) { code.append(lines[i]).append('\n'); i++ }
                    out += MdBlock.Code(code.toString().trimEnd('\n'))
                }
                line.startsWith(">") -> {
                    flush()
                    val quote = StringBuilder()
                    while (i < lines.size && lines[i].startsWith(">")) { quote.append(lines[i].removePrefix(">").removePrefix(" ")).append('\n'); i++ }
                    out += MdBlock.Quote(quote.toString().trimEnd('\n'))
                    continue
                }
                else -> paragraph.append(line).append('\n')
            }
            i++
        }
        flush()
        return out
    }

    private val urlRegex = Regex("""https?://[^\s<>()\[\]]+[^\s<>()\[\].,;:!?'"]""")
    private val mentionRegex = Regex("""(?<![\w@])@([a-zA-Z0-9_.]{3,30})""")
    private val hashtagRegex = Regex("""(?<![\w#&])#([\p{L}\p{N}_]{1,50})""")

    fun isSafeUrl(url: String): Boolean = try {
        val u = java.net.URI(url)
        (u.scheme == "https" || u.scheme == "http") && !u.host.isNullOrBlank() && u.userInfo == null
    } catch (_: Exception) { false }

    /** Builds an AnnotatedString for inline formatting. */
    fun inline(
        text: String,
        linkColor: Color,
        onMention: ((String) -> Unit)?,
        onHashtag: ((String) -> Unit)?,
    ): AnnotatedString = buildAnnotatedString {
        val linkStyles = TextLinkStyles(SpanStyle(color = linkColor, fontWeight = FontWeight.Medium))
        var i = 0
        val plain = StringBuilder()
        fun flushPlain() {
            if (plain.isEmpty()) return
            appendAutoLinks(plain.toString(), linkStyles, onMention, onHashtag)
            plain.clear()
        }
        while (i < text.length) {
            val rest = text.substring(i)
            val (delim, style) = when {
                rest.startsWith("**") -> "**" to SpanStyle(fontWeight = FontWeight.Bold)
                rest.startsWith("~~") -> "~~" to SpanStyle(textDecoration = TextDecoration.LineThrough)
                rest.startsWith("`") -> "`" to SpanStyle(fontFamily = FontFamily.Monospace, background = Color(0x22888888))
                rest.startsWith("*") || rest.startsWith("_") -> rest.substring(0, 1) to SpanStyle(fontStyle = FontStyle.Italic)
                else -> null to null
            }
            if (delim != null && style != null) {
                val end = text.indexOf(delim, i + delim.length)
                val inner = if (end > i + delim.length - 1) text.substring(i + delim.length, end) else null
                // Require non-blank content without surrounding spaces (avoids "2 * 3 * 4").
                if (inner != null && inner.isNotBlank() && !inner.startsWith(" ") && !inner.endsWith(" ") && !inner.contains('\n')) {
                    flushPlain()
                    withStyle(style) {
                        if (delim == "`") append(inner) else append(inline(inner, linkColor, onMention, onHashtag))
                    }
                    i = end + delim.length
                    continue
                }
            }
            if (rest.startsWith("[")) {
                val m = Regex("""^\[([^\]\n]{1,200})]\(([^)\s]{1,2000})\)""").find(rest)
                if (m != null) {
                    val label = m.groupValues[1]
                    val url = m.groupValues[2]
                    flushPlain()
                    if (isSafeUrl(url)) withLink(LinkAnnotation.Url(url, linkStyles)) { append(label) } else append(m.value)
                    i += m.value.length
                    continue
                }
            }
            plain.append(text[i])
            i++
        }
        flushPlain()
    }

    private fun AnnotatedString.Builder.appendAutoLinks(
        text: String, styles: TextLinkStyles, onMention: ((String) -> Unit)?, onHashtag: ((String) -> Unit)?,
    ) {
        data class Hit(val range: IntRange, val kind: Int, val value: String)
        val hits = mutableListOf<Hit>()
        urlRegex.findAll(text).forEach { hits += Hit(it.range, 0, it.value) }
        if (onMention != null) mentionRegex.findAll(text).forEach { m -> if (hits.none { h -> m.range.first in h.range }) hits += Hit(m.range, 1, m.groupValues[1]) }
        if (onHashtag != null) hashtagRegex.findAll(text).forEach { m -> if (hits.none { h -> m.range.first in h.range }) hits += Hit(m.range, 2, m.groupValues[1]) }
        var pos = 0
        for (h in hits.sortedBy { it.range.first }) {
            if (h.range.first < pos) continue
            append(text.substring(pos, h.range.first))
            val shown = text.substring(h.range)
            when (h.kind) {
                0 -> if (isSafeUrl(h.value)) withLink(LinkAnnotation.Url(h.value, styles)) { append(shown) } else append(shown)
                1 -> withLink(LinkAnnotation.Clickable("mention:${h.value}", styles) { onMention?.invoke(h.value.lowercase()) }) { append(shown) }
                2 -> withLink(LinkAnnotation.Clickable("tag:${h.value}", styles) { onHashtag?.invoke(h.value.lowercase()) }) { append(shown) }
            }
            pos = h.range.last + 1
        }
        if (pos < text.length) append(text.substring(pos))
    }

    /** Plain text for previews and notifications. */
    fun plain(text: String): String = text.replace(Regex("""\*\*|~~|`{1,3}|(?<!\w)[*_](?!\s)|(?<!\s)[*_](?!\w)"""), "").replace(Regex("""\[([^\]]+)]\([^)]+\)"""), "$1")
}

@Composable
fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    color: Color = MaterialTheme.colorScheme.onSurface,
    linkColor: Color = SvColors.Red,
    maxLines: Int = Int.MAX_VALUE,
    onMention: ((String) -> Unit)? = null,
    onHashtag: ((String) -> Unit)? = null,
) {
    val blocks = remember(text) { MarkdownParser.blocks(text) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Paragraph -> {
                    val annotated = remember(block.text, linkColor) { MarkdownParser.inline(block.text, linkColor, onMention, onHashtag) }
                    Text(annotated, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
                }
                is MdBlock.Code -> Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0x1A888888)).horizontalScroll(rememberScrollState()).padding(10.dp),
                ) { Text(block.text, style = style.copy(fontFamily = FontFamily.Monospace, fontSize = style.fontSize * 0.9f), color = color) }
                is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(linkColor.copy(alpha = 0.6f)))
                    Spacer(Modifier.width(10.dp))
                    val annotated = remember(block.text, linkColor) { MarkdownParser.inline(block.text, linkColor, onMention, onHashtag) }
                    Text(annotated, style = style.copy(fontStyle = FontStyle.Italic), color = color.copy(alpha = 0.8f))
                }
            }
        }
    }
}
