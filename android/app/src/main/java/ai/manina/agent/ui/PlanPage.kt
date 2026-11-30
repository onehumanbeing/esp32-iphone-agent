// A saved plan in Files › Plans (ios/IPhoneAgent/UI/PlanFilePage.swift): which intent (or typed task) it is for,
// whether the next run uses it, and the plan, editable in place. Only the plan is edited; the header the app reads
// stays as it is, and the edited plan is the person's (PlanCache keeps it until the instruction changes).
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.files.PlanCache
import ai.manina.agent.files.PlanFile
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.File

fun readPlan(file: File): PlanFile? = runCatching { PlanFile.parse(file.readText()) }.getOrNull()

@Composable
fun PlanPage(vm: AppViewModel, file: File, relative: String) {
    val app = LocalContext.current.applicationContext as App
    var plan by remember(file) { mutableStateOf(readPlan(file)) }
    var draft by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    val current = plan ?: return
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        FileBar(vm, file, relative) {
            if (!current.newer) draft.let { d ->
                if (d == null) IconButton(onClick = { draft = current.plan }) { Icon(Icons.Outlined.Edit, stringResource(R.string.files_edit), tint = p.accent) }
                else TextButton(onClick = {
                    if (app.plans.update(file, d)) { draft = null; plan = readPlan(file) } else failed = true
                }) { Text(stringResource(R.string.done), style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = p.accent) }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Header(vm, app, current)
            Section(stringResource(R.string.plan)) {
                Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(Space.l)) {
                    val d = draft
                    if (d != null) BasicTextField(d, { draft = it }, textStyle = Type.body.copy(color = p.ink), cursorBrush = SolidColor(p.accent),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 280.dp))
                    else MarkdownView(current.plan, relative.substringBeforeLast('/', ""))
                }
            }
            BottomSpace()
        }
    }
    if (failed) MessageDialog(stringResource(R.string.plan_cant_save), null, { failed = false })
}

/** Which intent it is for, when it was saved, and whether the next run uses it. */
@Composable
private fun Header(vm: AppViewModel, app: App, plan: PlanFile) {
    val intent = vm.intents.firstOrNull { it.id.equals(plan.intent, ignoreCase = true) }
    val goal = intent == null && PlanCache.forGoal(plan.intent)
    val status = when {
        intent == null && !goal -> R.string.plan_intent_gone
        goal -> if (app.plans.fresh(plan)) R.string.plan_used else R.string.plan_too_old
        !intent!!.planReuse -> R.string.plan_reuse_off
        intent.steps.isNotBlank() -> R.string.plan_has_steps
        plan.key != PlanFile.key(intent.prompt) -> R.string.plan_instruction_changed
        !app.plans.fresh(plan) -> R.string.plan_too_old
        else -> R.string.plan_used
    }
    val used = status == R.string.plan_used
    Section(footer = stringResource(if (plan.edited) R.string.plan_edited_footer else R.string.plan_kept_footer)) {
        ListRow(first = true) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(intentTint(intent?.color)), contentAlignment = Alignment.Center) {
                Icon(intentIcon(intent?.icon), null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(intent?.name ?: plan.name, style = Type.headline, color = p.ink)
                Text(if (goal) stringResource(R.string.plan_for_goal) else stringResource(R.string.plan_saved_at, relativeTime(plan.saved)),
                    style = Type.subheadline, color = p.muted)
            }
        }
        ListRow {
            Icon(if (used) Icons.Filled.CheckCircle else Icons.Filled.Warning, null, tint = if (used) p.ok else p.warning, modifier = Modifier.size(20.dp))
            Text(stringResource(status), style = Type.body, color = if (used) p.ok else p.warning)
        }
    }
}
