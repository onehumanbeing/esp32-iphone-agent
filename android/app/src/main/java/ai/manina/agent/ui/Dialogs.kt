// Alerts in the iOS app's manner: a title, one line why, Cancel and the action (red when it destroys something).
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.api.Report
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun Alert(
    title: String, onDismiss: () -> Unit, confirm: String, onConfirm: () -> Unit, dismiss: String? = stringResource(R.string.cancel),
    destructive: Boolean = false, confirmEnabled: Boolean = true, onDismissButton: (() -> Unit)? = null, text: (@Composable () -> Unit)? = null,
) = AlertDialog(
    onDismissRequest = onDismiss, containerColor = p.surface, titleContentColor = p.ink, textContentColor = p.muted,
    title = { Text(title, style = Type.headline) }, text = text,
    confirmButton = {
        TextButton(onClick = onConfirm, enabled = confirmEnabled) {
            Text(confirm, style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = if (destructive) p.stop else if (confirmEnabled) p.accent else p.tertiary)
        }
    },
    dismissButton = dismiss?.let { { TextButton(onClick = onDismissButton ?: onDismiss) { Text(it, style = Type.body, color = p.accent) } } },
)

@Composable
internal fun fieldColors() = OutlinedTextFieldDefaults.colors(focusedBorderColor = p.accent, cursorColor = p.accent, focusedLabelColor = p.accent)

/** Before each task's system capture dialog: what will be sent. Cancel is not consent. */
@Composable
fun TaskConsentDialog(noBoard: Boolean, onStart: () -> Unit, onCancel: () -> Unit) =
    Alert(stringResource(R.string.task_consent_title), onCancel, stringResource(R.string.start), onStart, text = {
        Text(stringResource(if (noBoard) R.string.task_consent_guide else R.string.task_consent), style = Type.subheadline)
    })

@Composable
fun ConfirmDialog(message: String, action: String, onConfirm: () -> Unit, onCancel: () -> Unit) =
    Alert(message, onCancel, action, onConfirm, destructive = true)

@Composable
fun SaveIntentDialog(initial: String = "", onSave: (String) -> Unit, onCancel: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    Alert(stringResource(R.string.save_as_intent), onCancel, stringResource(R.string.save), { onSave(name.trim()) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.save_as_intent_msg), style = Type.subheadline)
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.name)) }, colors = fieldColors())
        }
    })
}

/** Paste a Manina key (hsk_…). */
@Composable
fun KeyDialog(onSave: (String) -> Boolean, onCancel: () -> Unit) {
    var key by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    Alert(stringResource(R.string.key_title), onCancel, stringResource(R.string.save), { if (!onSave(key)) invalid = true },
        confirmEnabled = key.isNotBlank(), text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.key_msg), style = Type.subheadline)
                OutlinedTextField(key, { key = it; invalid = false }, singleLine = true, placeholder = { Text(stringResource(R.string.key_hint)) },
                    isError = invalid, colors = fieldColors())
                if (invalid) Text(stringResource(R.string.key_invalid), style = Type.footnote, color = p.stop)
            }
        })
}

/** The run's plan, with Report (it is AI output). */
@Composable
fun PlanDialog(plan: String, onReport: () -> Unit, onClose: () -> Unit) =
    Alert(stringResource(R.string.plan), onClose, stringResource(R.string.close), onClose, dismiss = stringResource(R.string.report), onDismissButton = onReport,
        text = { Text(plan, style = Type.subheadline, color = p.ink, modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) })

/** What a report is about: a run, optionally one step, and the AI text shown for it. */
data class ReportTarget(val runId: String, val goal: String, val step: Int?, val aiText: String)

/** The in-app report sheet (Play's AI-generated content policy): reason, comment, optional screenshot. */
@Composable
fun ReportDialog(target: ReportTarget, hasShot: Boolean, onSend: (reason: String, comment: String, withShot: Boolean) -> Unit, onClose: () -> Unit) {
    // Nothing is picked up front, so a report only carries a reason the person chose.
    var reason by remember { mutableStateOf<String?>(null) }
    var comment by remember { mutableStateOf("") }
    var withShot by remember { mutableStateOf(false) }
    val labels = mapOf(
        "offensive" to R.string.report_offensive, "wrong_action" to R.string.report_wrong,
        "typed_unasked" to R.string.report_typed, "other" to R.string.report_other,
    )
    Alert(stringResource(R.string.report), onClose, stringResource(R.string.send), { reason?.let { onSend(it, comment, withShot) } },
        confirmEnabled = reason != null, text = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (target.aiText.isNotEmpty()) Text("“${target.aiText}”", style = Type.footnote, maxLines = 4)
            Report.REASONS.forEach { r ->
                Row(Modifier.fillMaxWidth().clickable { reason = r }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = reason == r, onClick = { reason = r }, colors = RadioButtonDefaults.colors(selectedColor = p.accent))
                    Text(stringResource(labels.getValue(r)), style = Type.subheadline, color = p.ink)
                }
            }
            OutlinedTextField(comment, { comment = it }, placeholder = { Text(stringResource(R.string.report_comment)) }, colors = fieldColors())
            if (hasShot) Row(Modifier.clickable { withShot = !withShot }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(withShot, { withShot = it }, colors = CheckboxDefaults.colors(checkedColor = p.accent))
                Text(stringResource(R.string.report_include_shot), style = Type.subheadline, color = p.ink)
            }
        }
    })
}

@Composable
fun ReportSentDialog(id: String, onClose: () -> Unit) =
    Alert(stringResource(R.string.report_thanks), onClose, stringResource(R.string.ok), onClose, dismiss = null, text = {
        Text(stringResource(R.string.report_id, id.take(8)), style = Type.subheadline)
    })

