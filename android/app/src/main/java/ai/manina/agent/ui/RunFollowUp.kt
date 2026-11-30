// Continue a finished run with a follow-up (iOS: the task field's "Reply, or give a new task" after a run, which joins
// the chat thread), the links between a run, the run it continues and its write-up in Files, and Rename Agent
// (iOS HomeView RenameSheet).
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.data.SavedRun
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Asks for the follow-up; empty goes on with the same goal. */
@Composable
fun ContinueDialog(goal: String, onStart: (String) -> Unit, onCancel: () -> Unit) =
    TextDialog(stringResource(R.string.continue_title), goal.lineSequence().first() + "\n\n" + stringResource(R.string.continue_msg), "",
        stringResource(R.string.continue_hint), stringResource(R.string.start), onDone = onStart, onCancel = onCancel)

/** A row in the run card's section: Continue, then the follow-up dialog. */
@Composable
fun ContinueRow(goal: String, onStart: (String) -> Unit) {
    var asking by remember { mutableStateOf(false) }
    ListRow({ asking = true }) {
        Icon(Icons.AutoMirrored.Filled.Reply, null, tint = p.accent, modifier = Modifier.size(20.dp))
        Text(stringResource(R.string.continue_run), style = Type.body, color = p.accent)
    }
    if (asking) ContinueDialog(goal, onStart = { asking = false; onStart(it) }, onCancel = { asking = false })
}

/** Under a screen's buttons (like Home's setup line): Continue, then the follow-up dialog. */
@Composable
fun ContinueLine(goal: String, onStart: (String) -> Unit) {
    var asking by remember { mutableStateOf(false) }
    Row(Modifier.clickable { asking = true }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        Icon(Icons.AutoMirrored.Filled.Reply, null, tint = p.accent, modifier = Modifier.size(16.dp))
        Text(stringResource(R.string.continue_run), style = Type.subheadline, color = p.accent)
    }
    if (asking) ContinueDialog(goal, onStart = { asking = false; onStart(it) }, onCancel = { asking = false })
}

/** The run this one continues and its write-up in Files, each a plain accent line that opens it. */
@Composable
fun RunLinks(vm: AppViewModel, run: SavedRun) {
    val previous = run.previous?.let { vm.run(it) }
    val folder = run.result?.takeIf { runCatching { java.io.File(ai.manina.agent.files.AgentFiles.resultsDir, it).isDirectory }.getOrDefault(false) }
    if (previous != null) LinkLine(Icons.Outlined.Link, stringResource(R.string.follows_up_on, previous.goal.lineSequence().first())) {
        vm.push(Route.Review(previous.id))
    }
    if (folder != null) LinkLine(Icons.Outlined.Inbox, stringResource(R.string.result_in_files, folder)) { vm.push(Route.Files(folder)) }
}

@Composable
private fun LinkLine(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Space.xl, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Icon(icon, null, tint = p.accent, modifier = Modifier.size(16.dp))
        Text(text, style = Type.footnote, color = p.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Rename Agent: blank goes back to the default name. */
@Composable
fun RenameAgentDialog(current: String, onSave: (String) -> Unit, onCancel: () -> Unit) =
    FieldDialog(stringResource(R.string.rename_agent), current, stringResource(R.string.save), onConfirm = onSave, onCancel = onCancel,
        message = stringResource(R.string.rename_agent_footer), placeholder = stringResource(R.string.name))
