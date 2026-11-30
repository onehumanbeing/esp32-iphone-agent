// Building blocks that look like the iOS app's: inset grouped sections, Settings-style icons, the big button pinned
// at the bottom, status chips, the inline title bar.
package ai.manina.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

val p: Palette @Composable get() = LocalPalette.current

/** An inset grouped section: an optional header, rows on a rounded card, an optional footer. */
@Composable
fun Section(header: String? = null, footer: String? = null, trailing: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s)) {
        if (header != null || trailing != null) {
            Row(Modifier.fillMaxWidth().padding(start = Space.l, end = Space.s, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(header?.uppercase() ?: "", style = Type.footnote, color = p.muted, modifier = Modifier.weight(1f))
                trailing?.invoke()
            }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.surface), content = content)
        if (footer != null) Text(footer, style = Type.footnote, color = p.muted, modifier = Modifier.padding(start = Space.l, end = Space.l, top = 6.dp))
    }
}

/** A row in a section, with the inset separator above every row but the first ([first]). */
@Composable
fun ListRow(onClick: (() -> Unit)? = null, first: Boolean = false, content: @Composable RowScope.() -> Unit) {
    Column {
        if (!first) HorizontalDivider(Modifier.padding(start = Space.l), thickness = 0.5.dp, color = p.line)
        Row(
            Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .heightIn(min = 44.dp).padding(horizontal = Space.l, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m), content = content,
        )
    }
}

/** A row icon in a rounded colored square, like Settings.app. */
@Composable
fun SettingsIcon(icon: ImageVector, color: Color) {
    Box(Modifier.size(29.dp).clip(RoundedCornerShape(7.dp)).background(color), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}

/** Settings row: icon, title, value, chevron when it opens something. */
@Composable
fun SettingsRow(title: String, icon: ImageVector, color: Color, value: String? = null, first: Boolean = false, chevron: Boolean = true,
                beta: Boolean = false, onClick: (() -> Unit)? = null) {
    ListRow(onClick, first) {
        SettingsIcon(icon, color)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(title, style = Type.body, color = p.ink, modifier = Modifier.weight(1f, fill = false))
            if (beta) BetaBadge()
        }
        // a long value ("Payments and what can't be undone") is cut short, never the title (iOS truncates the detail)
        if (value != null) Text(value, style = Type.body, color = p.muted, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
        if (onClick != null && chevron) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.tertiary)
    }
}

/** Full-width prominent button (50 tall, 14 corners), the screen's one main action. */
@Composable
fun BigButton(text: String, icon: ImageVector?, onClick: () -> Unit, enabled: Boolean = true, tint: Color = p.accent, ink: Color = Color.White, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Row(
        modifier.fillMaxWidth().heightIn(min = 50.dp).scale(if (pressed) 0.98f else 1f).alpha(if (pressed) 0.8f else 1f)
            .clip(RoundedCornerShape(14.dp)).background(if (enabled) tint else p.fill)
            .clickable(source, null, enabled = enabled, onClick = onClick).padding(horizontal = Space.l),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        val c = if (enabled) ink else p.muted
        if (icon != null) { Icon(icon, null, tint = c, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(Space.s)) }
        Text(text, style = Type.headline, color = c)
    }
}

/** The secondary actions next to a screen's one filled button: the same hue, tinted. */
@Composable
fun TintedButton(text: String, icon: ImageVector?, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    BigButton(text, icon, onClick, enabled, tint = p.accent.copy(alpha = 0.15f), ink = p.accent, modifier = modifier)

/** The screen's main action pinned above the navigation bar. */
@Composable
fun BottomBar(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(p.bar).padding(start = Space.xl, end = Space.xl, top = Space.m, bottom = Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.s), horizontalAlignment = Alignment.CenterHorizontally, content = content,
    )
}

/** A readiness chip: green check when ready, orange when it needs setup (tap opens the fix). */
@Composable
fun StatusChip(title: String, icon: ImageVector, ok: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.clip(CircleShape).background(if (ok) p.surface else p.warning.copy(alpha = 0.14f)).clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(if (ok) Icons.Filled.CheckCircle else icon, null, tint = if (ok) p.ok else p.warning, modifier = Modifier.size(16.dp))
        Text(title, style = Type.footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = if (ok) p.ink else p.warning)
    }
}

/** iOS inline navigation bar: a centered title, a back action on the left, actions on the right. */
@Composable
fun TitleBar(title: String, back: String? = null, onBack: (() -> Unit)? = null, beta: Boolean = false, actions: @Composable RowScope.() -> Unit = {}) {
    // The title stays centred between the back button and the actions, on one line, cut with … when long (iOS inline title).
    Layout({
        Box {
            if (onBack != null) Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onBack).padding(end = Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, tint = p.accent, modifier = Modifier.size(30.dp))
                if (back != null) Text(back, style = Type.body, color = p.accent, maxLines = 1)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(title, style = Type.headline, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (beta) BetaBadge()
        }
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }, Modifier.fillMaxWidth().statusBarsPadding().height(44.dp).padding(horizontal = Space.s)) { m, c ->
        val free = c.copy(minWidth = 0, minHeight = 0)
        val right = m[2].measure(free)
        val left = m[0].measure(free.copy(maxWidth = maxOf(0, c.maxWidth - right.width)))
        val side = maxOf(left.width, right.width) + Space.xs.roundToPx()
        val title = m[1].measure(free.copy(maxWidth = maxOf(0, c.maxWidth - 2 * side)))
        layout(c.maxWidth, c.maxHeight) {
            left.place(0, (c.maxHeight - left.height) / 2)
            title.place((c.maxWidth - title.width) / 2, (c.maxHeight - title.height) / 2)
            right.place(c.maxWidth - right.width, (c.maxHeight - right.height) / 2)
        }
    }
}

/** The large title of a tab's root screen. */
@Composable
fun LargeTitle(text: String, actions: @Composable RowScope.() -> Unit = {}) {
    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = Space.s), horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically, content = actions)
        Text(text, style = Type.largeTitle, color = p.ink, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs))
    }
}

/** A centered "nothing here yet" message with the character. */
@Composable
fun EmptyState(mood: Mood, title: String, message: String? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = Space.xl, horizontal = Space.xl), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.m)) {
        AgentFace(mood, Modifier.size(width = 72.dp, height = 80.dp))
        Text(title, style = Type.headline, color = p.ink)
        if (message != null) Text(message, style = Type.subheadline, color = p.muted, textAlign = TextAlign.Center)
    }
}

/** Space under the content so the last section clears the bottom bar. */
@Composable
fun BottomSpace() = Spacer(Modifier.navigationBarsPadding().height(Space.xl))

/** iOS BetaBadge: a small "Beta" capsule next to a title (Tools), hairline and secondary text. */
@Composable
fun BetaBadge() = Text(
    androidx.compose.ui.res.stringResource(ai.manina.agent.R.string.beta), style = Type.caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
    color = p.muted, modifier = Modifier.border(1.dp, p.muted.copy(alpha = 0.6f), CircleShape).padding(horizontal = Space.s, vertical = 2.dp),
)

/** iOS EmptySearch (ContentUnavailableView.search): a magnifying glass, "No Results" and the search text. */
@Composable
fun EmptySearch(text: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = Space.xxl, horizontal = Space.xl), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Icon(Icons.Filled.Search, null, tint = p.muted, modifier = Modifier.size(44.dp))
        Text(androidx.compose.ui.res.stringResource(ai.manina.agent.R.string.no_results), style = Type.title2.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = p.ink)
        Text("\u201C$text\u201D", style = Type.subheadline, color = p.muted, textAlign = TextAlign.Center)
    }
}
