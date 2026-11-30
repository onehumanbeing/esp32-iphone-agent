// Dialogs opened from outside the app: the quick task sheet (tiles, widget, shortcut, manina://quick) and the
// confirmation for a key handed over by manina.ai (manina://key).
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.data.SavedIntent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * iOS QuickAskSheet: type a task or pick one of the most run intents. While a run goes ([runningGoal]), what is typed
 * is added to it instead.
 */
@Composable
fun QuickAskDialog(runningGoal: String?, picks: List<SavedIntent>, onSend: (String) -> Unit, onPick: (SavedIntent) -> Unit, onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    // The dialog's window attaches after the first frame; asking sooner throws (seen on Android 6).
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(150); runCatching { focus.requestFocus() } }
    val running = runningGoal != null
    Alert(stringResource(if (running) R.string.entry_add_title else R.string.entry_new_task), onClose, stringResource(if (running) R.string.entry_add else R.string.run),
        { onSend(text.trim()) }, confirmEnabled = text.isNotBlank(), text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, minLines = 2, maxLines = 5, colors = fieldColors(),
                    placeholder = { Text(stringResource(if (running) R.string.entry_quick_add_hint else R.string.entry_quick_hint)) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus))
                if (runningGoal != null) {
                    Text(runningGoal, style = Type.footnote, color = p.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                } else if (picks.isNotEmpty()) {
                    Text(stringResource(R.string.entry_intents), style = Type.footnote, color = p.muted)
                    picks.forEach { i -> // iOS: each with its own icon in its colour
                        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().clickable { onPick(i) }.padding(vertical = 6.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            androidx.compose.material3.Icon(intentIcon(i.icon), null, tint = intentTint(i.color), modifier = Modifier.size(22.dp))
                            Text(i.name.ifBlank { i.prompt }, style = Type.body, color = p.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        })
}

/** iOS HandsyKeySheet: a key from a manina.ai link is used only after the person says so. */
@Composable
fun KeyOfferDialog(key: String, onUse: () -> Unit, onCancel: () -> Unit) =
    Alert(stringResource(R.string.entry_key_title), onCancel, stringResource(R.string.entry_key_use), onUse, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.entry_key_msg), style = Type.subheadline)
            Text("hsk_…" + key.takeLast(4), style = Type.footnote, color = p.muted)
        }
    })
