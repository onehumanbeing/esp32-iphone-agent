// An intent's saved plan (ios/IPhoneAgent/UI/IntentPlanSection.swift): Reuse Plan, the plan the next run starts from
// (opens in Files › Plans to edit) and Forget. And Replan (ReplanSheet.swift): after the instruction changed, the
// model's proposal for the name, each saved step and the checklist; Apply writes it, Keep As Is leaves the intent.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.api.ApiError
import ai.manina.agent.data.Replan
import ai.manina.agent.data.SavedIntent
import ai.manina.agent.files.FilesLayout
import ai.manina.agent.model.generalModel
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reuse Plan, the saved plan and Forget; [save] keeps the intent with Reuse Plan switched. */
@Composable
fun PlanSection(vm: AppViewModel, item: SavedIntent, save: (SavedIntent) -> Unit) {
    val app = LocalContext.current.applicationContext as App
    var forgotten by remember { mutableIntStateOf(0) }
    val entry = remember(item.prompt, item.planReuse, item.steps.isBlank(), forgotten) {
        if (item.planReuse && item.steps.isBlank()) app.plans.entry(item.id, item.prompt) else null
    }
    val footer = when {
        !item.planReuse -> R.string.plan_footer_off
        item.steps.isNotBlank() -> R.string.plan_footer_steps
        entry == null -> R.string.plan_footer_none
        entry.file.edited -> R.string.plan_footer_edited
        else -> R.string.plan_footer_saved
    }
    Section(footer = stringResource(footer)) {
        ToggleRow(stringResource(R.string.plan_reuse), null, p.accent, item.planReuse, { save(item.copy(planReuse = it)) }, first = true)
        if (entry != null) {
            ListRow(onClick = { vm.push(Route.Files(FilesLayout.PLANS + "/" + entry.path.name)) }) {
                Text(stringResource(R.string.plan_saved), style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
                Text(relativeTime(entry.file.saved), style = Type.body, color = p.muted)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.tertiary)
            }
            ListRow { Text(entry.file.plan, style = Type.footnote, color = p.muted, maxLines = 8) }
            ListRow(onClick = { app.plans.forget(item.id); forgotten++ }) {
                Text(stringResource(R.string.plan_forget), style = Type.body, color = p.stop)
            }
        }
    }
}

/** Replan's state on the intent page: checking, why it wasn't checked, the proposal to show. */
class ReplanState {
    var checking by mutableStateOf(false)
    var note by mutableStateOf<String?>(null)
    var proposal by mutableStateOf<Replan.Proposal?>(null)
}

/** Each time the saved instruction changes, the model checks the steps (when there are any to check). */
@Composable
fun rememberReplan(vm: AppViewModel, item: SavedIntent): ReplanState {
    val context = LocalContext.current
    val state = remember(item.id) { ReplanState() }
    var checked by remember(item.id) { mutableStateOf(item.prompt) }
    LaunchedEffect(item.id, item.prompt) {
        val old = checked
        checked = item.prompt
        if (old == item.prompt || !Replan.needed(item)) return@LaunchedEffect
        state.note = null
        val model = generalModel(context.applicationContext as App)
        if (model == null) { state.note = context.getString(R.string.replan_no_model); return@LaunchedEffect }
        state.checking = true
        try {
            val reply = withContext(Dispatchers.IO) { model.ask(Replan.PROMPT, Replan.input(old, item)) }
            val found = Replan.parse(reply, Replan.words(item).size) ?: throw IllegalStateException(reply.lineSequence().firstOrNull().orEmpty().take(120))
            // only if nobody edited it meanwhile, and only when something would change
            val now = vm.intent(item.id)
            if (now?.prompt == item.prompt && Replan.changes(found, now)) state.proposal = found
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            val why = if (e is ApiError) AppViewModel.describe(context, e) else e.message.orEmpty()
            state.note = context.getString(R.string.replan_failed, why)
        } finally {
            state.checking = false
        }
    }
    return state
}

/** The proposal next to what the intent has: name, each step, checklist. */
@Composable
fun ReplanSheet(item: SavedIntent, proposal: Replan.Proposal, onApply: (SavedIntent) -> Unit, onKeep: () -> Unit) {
    val words = Replan.words(item)
    Sheet(stringResource(R.string.replan_title), onKeep, cancel = stringResource(R.string.replan_keep), confirm = stringResource(R.string.replan_apply),
        onConfirm = { onApply(Replan.apply(proposal, item)) }) {
        Section(stringResource(R.string.name)) {
            val renamed = proposal.name.isNotEmpty() && proposal.name != item.name
            ListRow(first = true) {
                Text(item.name, style = Type.body, color = if (renamed) p.muted else p.ink,
                    textDecoration = if (renamed) TextDecoration.LineThrough else null)
            }
            if (renamed) ListRow { Text(proposal.name, style = Type.body, color = p.ink) }
        }
        if (words.isNotEmpty()) Section(stringResource(R.string.plan_steps),
            footer = if (proposal.changes == 0) stringResource(R.string.replan_same) else stringResource(R.string.replan_changes, proposal.changes)) {
            words.forEachIndexed { i, was ->
                val edit = proposal.edits.getOrElse(i) { Replan.Edit.Keep }
                val (icon, text) = when (edit) {
                    Replan.Edit.Keep -> Icons.Filled.Check to was
                    Replan.Edit.Drop -> Icons.Filled.RemoveCircleOutline to stringResource(R.string.replan_remove, was)
                    is Replan.Edit.Type -> Icons.Filled.Keyboard to stringResource(R.string.replan_type, edit.text, was)
                    is Replan.Edit.Ai -> Icons.Filled.AutoAwesome to stringResource(R.string.replan_ai, edit.goal, was)
                }
                val kept = edit == Replan.Edit.Keep
                ListRow(first = i == 0) {
                    Icon(icon, null, tint = if (kept) p.muted else p.warning, modifier = Modifier.size(20.dp))
                    Text(text, style = Type.body, color = if (kept) p.muted else p.ink, maxLines = 3, modifier = Modifier.weight(1f))
                }
            }
        }
        if (proposal.hints.isNotEmpty() || item.hints.isNotEmpty()) Section(stringResource(R.string.ri_checklist)) {
            proposal.hints.forEachIndexed { i, h -> ListRow(first = i == 0) { Text(h, style = Type.body, color = p.ink) } }
            item.hints.filter { it !in proposal.hints }.forEachIndexed { i, h ->
                ListRow(first = i == 0 && proposal.hints.isEmpty()) {
                    Text(h, style = Type.body, color = p.muted, textDecoration = TextDecoration.LineThrough)
                }
            }
        }
    }
}
