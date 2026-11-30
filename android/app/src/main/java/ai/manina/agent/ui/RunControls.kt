// The person's say while a run goes, after iOS HomeParts.HelpPanel and QuickAskSheet.SteerField: the help panel when
// Manina waits for them, and a field that adds words to the running task.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.run.RunLoop
import androidx.compose.ui.platform.LocalContext
import ai.manina.agent.run.RunState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

/** iOS HelpPanel: what Manina is stuck on, and the two answers that fit (Take Over / Skip, Continue / Skip, Keep Going). */
@Composable
fun HelpPanel(run: RunState, steps: Int, answer: (String) -> Unit) {
    if (run.help == RunLoop.RECOVER) return RecoveryPanel()
    val limit = run.help == RunLoop.LIMIT
    val confirm = run.help.startsWith(RunLoop.CONFIRM)
    val appLimit = run.help.startsWith(RunLoop.APP_LIMIT)
    val (kind, label) = run.help.removePrefix(RunLoop.CONFIRM).split(":", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
    val title = when {
        limit -> stringResource(R.string.help_limit, steps)
        confirm -> stringResource(R.string.confirm_title, label)
        appLimit -> stringResource(R.string.help_app_limit_title)
        else -> AppViewModel.helpText(LocalContext.current, run.help) // iOS: any other reason is the title itself, under the "Needs your help" header
    }
    val detail = when {
        run.takingOver -> stringResource(R.string.help_taking_over)
        limit -> stringResource(R.string.help_limit_detail)
        confirm -> stringResource(if (kind == "money") R.string.confirm_money else R.string.confirm_irreversible)
        appLimit -> stringResource(R.string.help_app_limit, run.help.removePrefix(RunLoop.APP_LIMIT))
        else -> ""
    }
    Section(stringResource(R.string.help_title)) {
        Column(Modifier.fillMaxWidth().padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Icon(Icons.Filled.PanTool, null, tint = p.warning, modifier = Modifier.size(18.dp))
                Text(title, style = Type.headline, color = p.ink)
            }
            if (detail.isNotBlank()) Text(detail, style = Type.subheadline, color = p.muted)
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                val m = Modifier.weight(1f)
                when {
                    confirm && !run.takingOver -> {
                        BigButton(stringResource(R.string.confirm_allow), null, { answer("resume") }, modifier = m)
                        TintedButton(stringResource(R.string.help_skip), null, { answer("skip") }, modifier = m)
                    }
                    run.takingOver -> {
                        BigButton(stringResource(R.string.help_continue), Icons.Filled.PlayArrow, { answer("resume") }, modifier = m)
                        TintedButton(stringResource(R.string.help_skip), null, { answer("skip") }, modifier = m)
                    }
                    limit -> {
                        BigButton(stringResource(R.string.help_keep_going), Icons.Filled.PlayArrow, { answer("resume") }, modifier = m)
                        TintedButton(stringResource(R.string.help_take_over), null, { answer("takeover") }, modifier = m)
                    }
                    appLimit -> {
                        BigButton(stringResource(R.string.help_continue), Icons.Filled.PlayArrow, { answer("resume") }, modifier = m)
                        TintedButton(stringResource(R.string.stop), null, { answer("stop") }, modifier = m)
                    }
                    else -> {
                        BigButton(stringResource(R.string.help_take_over), Icons.Filled.PanTool, { answer("takeover") }, modifier = m)
                        TintedButton(stringResource(R.string.help_skip), null, { answer("skip") }, modifier = m)
                    }
                }
            }
        }
    }
}

/** iOS SteerField: words typed here join the next round and go to the planner. */
@Composable
fun SteerRow(send: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val go = { if (text.isNotBlank()) { send(text.trim()); text = "" } }
    ListRow {
        Box(Modifier.weight(1f)) {
            if (text.isEmpty()) Text(stringResource(R.string.steer_hint), style = Type.body, color = p.tertiary)
            BasicTextField(
                text, { text = it }, textStyle = Type.body.copy(color = p.ink), cursorBrush = SolidColor(p.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { go() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        IconButton(onClick = go, enabled = text.isNotBlank(), modifier = Modifier.size(28.dp)) {
            Icon(Icons.Filled.ArrowUpward, stringResource(R.string.steer_send), tint = if (text.isNotBlank()) p.accent else p.tertiary)
        }
    }
}

/** iOS RecoveryPanel: the board dropped; the run waits and goes on by itself once it is back. Stop stays below. */
@Composable
private fun RecoveryPanel() {
    val since = remember { System.currentTimeMillis() }
    var now by remember { mutableStateOf(since) }
    androidx.compose.runtime.LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1000); now = System.currentTimeMillis() } }
    Section(stringResource(R.string.recover_header)) {
        Row(Modifier.fillMaxWidth().padding(Space.l), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), color = p.accent, strokeWidth = 2.dp)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.recover_title), style = Type.body, color = p.ink)
                Text(stringResource(R.string.recover_detail), style = Type.subheadline, color = p.muted)
                val sec = (now - since) / 1000 // iOS: the time since the link dropped, counting up
                Text("%d:%02d".format(sec / 60, sec % 60), style = Type.footnote.copy(fontFeatureSettings = "tnum"), color = p.muted)
            }
        }
    }
}
