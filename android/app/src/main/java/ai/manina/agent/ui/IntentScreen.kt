// A saved intent (ios/IPhoneAgent/UI/IntentDetailView.swift, IntentRunsSection.swift): its icon and name, stats
// (last run, success rate, average time), its last runs, the instruction and steps (edited in place), the checklist,
// Reuse Plan (IntentPlan), Edit / Review last run / Delete, Export in the toolbar and Run at the bottom. A changed
// instruction is saved when the field loses focus and the model checks the steps (Replan). The steps are a script
// (IntentSteps.kt). Left out from iOS: Phone call.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.data.SavedIntent
import ai.manina.agent.data.SavedRun
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
fun IntentScreen(vm: AppViewModel, item: SavedIntent, enabled: Boolean, run: (SavedIntent) -> Unit) {
    var prompt by remember(item.id, item.prompt) { mutableStateOf(item.prompt) }
    var steps by remember(item.id, item.steps) { mutableStateOf(item.steps) }
    var deleting by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var allRuns by remember { mutableStateOf(false) }
    val edited = item.copy(prompt = prompt.trim().ifEmpty { item.prompt }, steps = steps.trim())
    fun keep() { if (edited != item) vm.saveIntent(edited) }
    val runs = vm.intentRuns(item.id)
    val replan = rememberReplan(vm, item)
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        TitleBar(item.name, stringResource(R.string.tab_agent), onBack = { keep(); vm.pop() }) {
            IconButton(onClick = { keep(); exporting = true }) { Icon(Icons.Filled.IosShare, stringResource(R.string.ri_export), tint = p.accent) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().padding(vertical = Space.m), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Box(Modifier.size(72.dp).clip(RoundedCornerShape(18.dp)).background(intentTint(item.color)), contentAlignment = Alignment.Center) {
                    Icon(intentIcon(item.icon), null, tint = Color.White, modifier = Modifier.size(38.dp))
                }
                Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable { renaming = true }.padding(horizontal = Space.s),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Text(item.name, style = Type.title2, color = p.ink, textAlign = TextAlign.Center)
                    Icon(Icons.Filled.Edit, stringResource(R.string.ri_rename), tint = p.muted, modifier = Modifier.size(18.dp))
                }
            }
            Stats(item, runs)
            if (runs.isNotEmpty()) Section(stringResource(R.string.tab_runs)) {
                (if (allRuns) runs else runs.take(5)).forEachIndexed { i, r -> RunStatRow(r, i == 0) { keep(); vm.push(Route.Review(r.id)) } }
                if (runs.size > 5 && !allRuns) ListRow(onClick = { allRuns = true }) {
                    Text(stringResource(R.string.ri_all_runs, runs.size), style = Type.body, color = p.accent)
                }
            }
            PlanSection(vm, edited) { vm.saveIntent(it) }
            val note = if (replan.checking) stringResource(R.string.replan_checking) else replan.note
            Section(stringResource(R.string.ri_instruction), footer = note ?: stringResource(R.string.intent_prompt_footer)) {
                // saved when the field loses focus, so the steps are checked against the new words while the page is open
                Box(Modifier.onFocusChanged { if (!it.hasFocus && edited.prompt != item.prompt) keep() }) {
                    Field(prompt, { prompt = it }, stringResource(R.string.ri_instruction_hint), minHeight = 72)
                }
            }
            ScriptSection(edited) { vm.saveIntent(it) }
            // Android's own step lines (older intents, .intent planSteps): kept editable while there are any
            if (item.steps.isNotBlank()) Section(stringResource(R.string.sc_plan_steps), footer = stringResource(R.string.plan_steps_footer)) {
                Field(steps, { steps = it }, stringResource(R.string.plan_steps_hint), minHeight = 96)
            }
            if (item.hints.isNotEmpty()) Section(stringResource(R.string.ri_checklist)) {
                item.hints.forEachIndexed { i, h ->
                    ListRow(first = i == 0) {
                        Icon(Icons.Filled.CheckCircle, null, tint = p.ok, modifier = Modifier.size(20.dp))
                        Text(h, style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
                        // a hint that does not hold: drop it (iOS swipes it away)
                        Icon(Icons.Filled.Close, stringResource(R.string.delete), tint = p.tertiary, modifier = Modifier.size(20.dp).clip(CircleShape)
                            .clickable { vm.saveIntent(edited.copy(hints = item.hints.filterIndexed { j, _ -> j != i })) })
                    }
                }
            }
            item.learnedFrom?.let { from -> LearnedSection(from, failed = vm.run(from)?.let { it.status != "done" } == true,
                open = { keep(); vm.push(Route.Review(from)) }, undo = { vm.undoLearned(item.id) }) }
            Section {
                ListRow(onClick = { keep(); editing = true }, first = true) {
                    Icon(Icons.Filled.Tune, null, tint = p.accent, modifier = Modifier.size(20.dp))
                    Text(stringResource(R.string.ri_edit), style = Type.body, color = p.accent)
                }
                item.refRun?.let { vm.run(it) }?.takeIf { ai.manina.agent.record.DemoRun.isDemo(it) }?.let { demo ->
                    ListRow(onClick = { keep(); vm.push(Route.Review(demo.id)) }) {
                        Icon(Icons.Filled.RadioButtonChecked, null, tint = p.accent, modifier = Modifier.size(20.dp))
                        Text(stringResource(R.string.ri_review_demo), style = Type.body, color = p.accent)
                    }
                }
                (runs.firstOrNull()?.id ?: item.refRun?.takeIf { vm.run(it) != null })?.let { last ->
                    ListRow(onClick = { keep(); vm.push(Route.Review(last)) }) {
                        Icon(Icons.Filled.SmartDisplay, null, tint = p.accent, modifier = Modifier.size(20.dp))
                        Text(stringResource(R.string.ri_review_last_run), style = Type.body, color = p.accent)
                    }
                }
                ListRow(onClick = { deleting = true }) {
                    Icon(Icons.Filled.Delete, null, tint = p.stop, modifier = Modifier.size(20.dp))
                    Text(stringResource(R.string.delete_intent), style = Type.body, color = p.stop)
                }
            }
            BottomSpace()
        }
        BottomBar {
            BigButton(stringResource(R.string.run), Icons.Filled.PlayArrow, { keep(); run(edited) }, enabled = enabled && edited.prompt.isNotEmpty())
            blocker(vm)?.let { b -> Text(stringResource(b.text), style = Type.footnote, color = p.warning) }
        }
    }
    if (deleting) ConfirmDialog(stringResource(R.string.delete_intent_confirm), stringResource(R.string.delete),
        onConfirm = { deleting = false; vm.pop(); vm.deleteIntent(item.id) }, onCancel = { deleting = false })
    if (renaming) TextDialog(stringResource(R.string.ri_rename), null, item.name, stringResource(R.string.name), stringResource(R.string.save), onDone = { n ->
        renaming = false
        if (n.isNotEmpty()) vm.saveIntent(edited.copy(name = n))
    }, onCancel = { renaming = false })
    if (editing) SaveIntentSheet(edited, isNew = false, refRun = null, onSave = { editing = false; vm.saveIntent(it) }, onCancel = { editing = false })
    if (exporting) IntentExportSheet(vm, listOf(item)) { exporting = false }
    replan.proposal?.let { pr -> ReplanSheet(item, pr, onApply = { replan.proposal = null; vm.saveIntent(it) }, onKeep = { replan.proposal = null }) }
}

/** Last run, success rate, average time, runs, recorded steps (iOS's stat rows). */
@Composable
private fun Stats(item: SavedIntent, runs: List<SavedRun>) {
    val last = runs.firstOrNull()
    val ok = runs.count { it.status == "done" }
    Section {
        StatRow(stringResource(R.string.ri_last_run), last?.let { (if (it.status == "done") "✓ " else "✗ ") + relativeTime(it.startedAt) }, true)
        StatRow(stringResource(R.string.ri_success_rate), if (runs.isEmpty()) null else "${Math.round(ok * 100.0 / runs.size)}%")
        StatRow(stringResource(R.string.ri_average_time), if (runs.isEmpty()) null else duration(runs.sumOf { it.seconds } / runs.size))
        StatRow(stringResource(R.string.tab_runs), if (runs.isEmpty()) null else runs.size.toString())
        if (item.recorded.isNotEmpty()) StatRow(stringResource(R.string.ri_recorded_steps), item.recorded.size.toString())
    }
}

@Composable
private fun StatRow(title: String, value: String?, first: Boolean = false) = ListRow(first = first) {
    Text(title, style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
    Text(value ?: "–", style = Type.body, color = p.muted)
}

/** One past run: ✓ / ✗, when, how long; a tap opens its review (iOS IntentRunRow). */
@Composable
private fun RunStatRow(r: SavedRun, first: Boolean, onClick: () -> Unit) = ListRow(onClick, first) {
    val ok = r.status == "done"
    Icon(if (ok) Icons.Filled.CheckCircle else Icons.Filled.Cancel, null, tint = if (ok) p.ok else p.stop, modifier = Modifier.size(20.dp))
    Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.startedAt)), style = Type.body, color = p.ink,
        modifier = Modifier.weight(1f))
    Text(duration(r.seconds), style = Type.body, color = p.muted)
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.tertiary)
}

/** A plain text field in a grouped row, like a Form's TextField. */
@Composable
fun Field(value: String, onChange: (String) -> Unit, hint: String, single: Boolean = false, minHeight: Int = 0) {
    Box(Modifier.fillMaxWidth().heightIn(min = maxOf(minHeight, 44).dp).padding(horizontal = Space.l, vertical = 11.dp)) {
        if (value.isEmpty()) Text(hint, style = Type.body, color = p.tertiary)
        BasicTextField(value, onChange, singleLine = single, textStyle = Type.body.copy(color = p.ink), cursorBrush = SolidColor(p.accent),
            modifier = Modifier.fillMaxWidth())
    }
}

/** The steps came from a run (IntentLearner): open it, or go back to the steps from before (iOS IntentDetailView). */
@Composable
private fun LearnedSection(run: String, failed: Boolean, open: () -> Unit, undo: () -> Unit) =
    Section(footer = stringResource(if (failed) R.string.ri_learned_failed_footer else R.string.ri_learned_footer)) {
        ListRow(open, first = true) {
            Icon(Icons.Filled.AutoFixHigh, null, tint = p.accent, modifier = Modifier.size(20.dp))
            Text(stringResource(R.string.ri_learned_from, run), style = Type.body, color = p.accent)
        }
        ListRow(undo) {
            Icon(Icons.AutoMirrored.Filled.Undo, null, tint = p.accent, modifier = Modifier.size(20.dp))
            Text(stringResource(R.string.ri_learned_undo), style = Type.body, color = p.accent)
        }
    }
