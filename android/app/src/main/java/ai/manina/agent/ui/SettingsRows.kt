// Settings building blocks beyond Kit.kt, after the iOS ones: Toggle rows, ValueRow, LinkRow (the arrow.up.forward.app
// trailing mark), a Picker shown as a menu of choices, and the pushed sub-page frame with "‹ Settings".
package ai.manina.agent.ui

import ai.manina.agent.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

object SettingsColors {
    val Blue = Color(0xFF007AFF)
    val Gray = Color(0xFF8E8E93)
    val Green = Color(0xFF34C759)
    val Red = Color(0xFFFF3B30)
    val Orange = Color(0xFFFF9500)
    val Purple = Color(0xFFAF52DE)
    val Indigo = Color(0xFF5856D6)
    val Pink = Color(0xFFFF2D55)
    val Teal = Color(0xFF30B0C7)
}

/** A pushed Settings page: the inline title bar with "‹ [back]", the grouped background, scrolling sections. */
@Composable
fun SubPage(title: String, onBack: () -> Unit, back: String = stringResource(R.string.settings), beta: Boolean = false,
            content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        TitleBar(title, back, onBack, beta)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            content()
            BottomSpace()
        }
    }
}

/** iOS Toggle with a SettingsLabel: the switch in the system green. */
@Composable
fun ToggleRow(title: String, icon: ImageVector?, color: Color, checked: Boolean, onChange: (Boolean) -> Unit, first: Boolean = false) {
    ListRow({ onChange(!checked) }, first) {
        if (icon != null) SettingsIcon(icon, color)
        Text(title, style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
        Switch(checked, onChange, colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White, checkedTrackColor = p.ok, checkedBorderColor = p.ok,
            uncheckedThumbColor = Color.White, uncheckedTrackColor = p.fill, uncheckedBorderColor = p.fill,
        ))
    }
}

/** LabeledContent: a title and its value on the right, nothing to tap. */
@Composable
fun ValueRow(title: String, value: String, first: Boolean = false, mono: Boolean = false) {
    ListRow(first = first) {
        Text(title, style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
        Text(value, style = if (mono) Type.body.copy(fontFamily = FontFamily.Monospace) else Type.body, color = p.muted, maxLines = 2)
    }
}

/** A row that leaves the app (a web page, system settings): the arrow-out mark instead of a chevron. */
@Composable
fun LinkRow(title: String, icon: ImageVector, color: Color, first: Boolean = false, value: String? = null, onClick: () -> Unit) {
    ListRow(onClick, first) {
        SettingsIcon(icon, color)
        Text(title, style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
        if (value != null) Text(value, style = Type.body, color = p.muted, maxLines = 1)
        Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = p.tertiary, modifier = Modifier.size(18.dp))
    }
}

/** A button row in a list: accent text (red when it destroys something), a spinner while it works. */
@Composable
fun ActionRow(title: String, first: Boolean = false, destructive: Boolean = false, busy: Boolean = false, enabled: Boolean = true,
              icon: ImageVector? = null, onClick: () -> Unit) {
    ListRow(if (enabled && !busy) onClick else null, first) {
        val c = if (!enabled) p.tertiary else if (destructive) p.stop else p.accent
        if (icon != null) Icon(icon, null, tint = c, modifier = Modifier.size(22.dp))
        Text(title, style = Type.body, color = c, modifier = Modifier.weight(1f))
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = p.muted, strokeWidth = 2.dp)
    }
}

/** Monospaced text in a section card (raw JSON, a log), selectable by long press. */
@Composable
fun CodeBlock(text: String) {
    androidx.compose.foundation.text.selection.SelectionContainer {
        Text(text, style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Type.caption.fontSize, lineHeight = Type.caption.lineHeight),
            color = p.ink, modifier = Modifier.fillMaxWidth().padding(Space.l))
    }
}

/** The iOS menu Picker: the row shows the choice; tapping lists them with a check on the current one. */
@Composable
fun <T> PickerDialog(title: String, options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit, onClose: () -> Unit) =
    AlertDialog(
        onDismissRequest = onClose, containerColor = p.surface, titleContentColor = p.ink,
        title = { Text(title, style = Type.headline) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                options.forEach { (value, label) ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(value); onClose() }.padding(vertical = Space.m),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
                        if (value == selected) Icon(Icons.Filled.Check, null, tint = p.accent, modifier = Modifier.size(20.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.cancel), style = Type.body, color = p.accent) } },
    )
