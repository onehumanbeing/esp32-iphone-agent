// Markdown drawn in the app's type (the iOS app uses MarkdownUI; this is a small renderer of the same blocks).
// Images come from this phone only (ios/IPhoneAgent/UI/LocalImageView.swift): a web link shows a placeholder.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.files.AgentFiles
import ai.manina.agent.files.Markdown
import ai.manina.agent.files.MdBlock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** [folder]: where the file sits, from Documents; image paths are relative to it. */
@Composable
fun MarkdownView(text: String, folder: String) {
    val blocks = remember(text) { Markdown.blocks(text) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        blocks.forEach { Block(it, folder) }
    }
}

@Composable
private fun Block(b: MdBlock, folder: String) {
    val accent = p.accent
    when (b) {
        is MdBlock.Heading -> Text(inline(b.text, accent), color = p.ink, style = when (b.level) {
            1 -> Type.title2.copy(fontSize = 28.sp, lineHeight = 34.sp)
            2 -> Type.title2
            3 -> Type.headline.copy(fontSize = 20.sp, lineHeight = 25.sp)
            else -> Type.headline
        }, modifier = Modifier.padding(top = Space.xs))
        is MdBlock.Paragraph -> Text(inline(b.text, accent), style = Type.body, color = p.ink)
        is MdBlock.Item -> Row(Modifier.padding(start = (b.depth * 20).dp)) {
            Text(b.marker, style = Type.body, color = p.muted, modifier = Modifier.widthIn(min = 20.dp))
            Text(inline(b.text, accent), style = Type.body, color = p.ink)
        }
        is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(p.line))
            Text(inline(b.text, accent), style = Type.body, color = p.muted, modifier = Modifier.padding(start = Space.m))
        }
        is MdBlock.Code -> Text(b.text, style = Type.footnote.copy(fontFamily = FontFamily.Monospace), color = p.ink,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(p.fill).horizontalScroll(rememberScrollState()).padding(Space.m))
        is MdBlock.Table -> Table(b.rows, accent)
        is MdBlock.Image -> LocalImage(Markdown.localImage(folder, b.src), b.alt)
        MdBlock.Rule -> HorizontalDivider(thickness = 0.5.dp, color = p.line)
    }
}

@Composable
private fun Table(rows: List<List<String>>, accent: Color) {
    val columns = rows.maxOf { it.size }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(p.surface)) {
        rows.forEachIndexed { i, row ->
            if (i > 0) HorizontalDivider(thickness = 0.5.dp, color = p.line)
            Row(Modifier.fillMaxWidth().background(if (i == 0) p.fill else Color.Transparent).padding(horizontal = Space.s, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                (0 until columns).forEach { c ->
                    val cell = row.getOrElse(c) { "" }
                    Text(inline(cell, accent), style = if (i == 0) Type.footnote.copy(fontWeight = FontWeight.SemiBold) else Type.footnote,
                        color = p.ink, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun LocalImage(relative: String?, alt: String) {
    val file = remember(relative) { relative?.let { AgentFiles.sandbox().resolve(it) }?.takeIf { it.isFile } }
    val image = rememberFrame(file, maxSide = 1600)
    if (image != null) Image(image, alt, contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)))
    else if (file == null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        Icon(Icons.Outlined.Image, null, tint = p.muted, modifier = Modifier.size(16.dp))
        Text(stringResource(R.string.files_image_missing), style = Type.footnote, color = p.muted)
    }
}

/** **bold**, *italic*, `code`, ~~struck~~ and [links](https://…). */
fun inline(text: String, accent: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    fun span(open: String, close: String = open, style: SpanStyle): Boolean {
        if (!text.startsWith(open, i)) return false
        val end = text.indexOf(close, i + open.length)
        if (end <= i + open.length) return false
        withStyle(style) { append(inline(text.substring(i + open.length, end), accent)) }
        i = end + close.length
        return true
    }
    while (i < text.length) {
        val c = text[i]
        if (c == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i) { withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = accent.copy(alpha = 0.08f))) { append(text.substring(i + 1, end)) }; i = end + 1; continue }
        }
        if (c == '[') {
            val mid = text.indexOf("](", i)
            val end = if (mid > i) text.indexOf(')', mid) else -1
            if (end > mid) {
                val url = text.substring(mid + 2, end).trim()
                val label = inline(text.substring(i + 1, mid), accent)
                if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("manina://run/")) { // a write-up's link to its run
                    withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = accent)))) { append(label) }
                } else withStyle(SpanStyle(color = accent)) { append(label) }
                i = end + 1
                continue
            }
        }
        if (span("**", style = SpanStyle(fontWeight = FontWeight.SemiBold)) || span("__", style = SpanStyle(fontWeight = FontWeight.SemiBold)) ||
            span("~~", style = SpanStyle(textDecoration = TextDecoration.LineThrough)) ||
            (c == '*' && span("*", style = SpanStyle(fontStyle = FontStyle.Italic))) ||
            (c == '_' && (i == 0 || !text[i - 1].isLetterOrDigit()) && span("_", style = SpanStyle(fontStyle = FontStyle.Italic)))) continue
        append(c)
        i++
    }
}

