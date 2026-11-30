// New Intent (ios/IPhoneAgent/UI/RecordSheet.swift, RecordingPanel.swift, RecordingControls.swift): record the person
// doing the task, or save the last run as an intent; then the recording in progress on the Agent tab and its controls.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.model.ModelSettings
import ai.manina.agent.record.RecordPhase
import ai.manina.agent.record.RecordState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** [record]: start a recording (capture consent next); [saveRun]: the last run's review with Save as Intent open. */
@Composable
fun RecordSheet(vm: AppViewModel, rec: RecordState, running: Boolean, record: () -> Unit, saveRun: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val ownModel = ModelSettings.of((context.applicationContext as App).store).ownModelReady
    val blocker: Pair<String, (() -> Unit)?>? = when {
        rec.busy -> stringResource(R.string.rec_finish_first) to null
        rec.pending -> stringResource(R.string.rec_retry_first) to null
        running -> stringResource(R.string.rec_wait_task) to null
        !vm.disclosureAccepted -> stringResource(R.string.blocker_disclosure) to { vm.push(Route.Setup(SetupPage.Welcome, true)) }
        else -> null
    }
    val lastRun = vm.runs.firstOrNull { !it.imported && it.steps.isNotEmpty() && it.status != "running" }
    Sheet(stringResource(R.string.rec_new_intent), onClose) {
        val footer = when {
            blocker != null && blocker.second == null -> blocker.first
            rec.error != null && !rec.pending -> rec.error
            ownModel -> stringResource(R.string.rec_footer)
            else -> stringResource(R.string.rec_footer) + " " + stringResource(R.string.rec_footer_guess)
        }
        Section(footer = footer) {
            SourceRow(stringResource(R.string.rec_record_me), stringResource(R.string.rec_record_me_detail), null,
                enabled = blocker == null, first = true) { onClose(); record() }
            val fix = blocker?.second
            if (fix != null) ListRow({ onClose(); fix() }) {
                Text(blocker.first, style = Type.subheadline, color = p.ink, modifier = Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.tertiary, modifier = Modifier.size(18.dp))
            }
        }
        Section(footer = if (lastRun == null) stringResource(R.string.rec_run_first) else null) {
            SourceRow(stringResource(R.string.rec_save_last), stringResource(R.string.rec_save_last_detail), Icons.Filled.BookmarkBorder,
                enabled = lastRun != null && !running && !rec.busy, first = true) { lastRun?.let { onClose(); saveRun(it.id) } }
        }
    }
}

@Composable
private fun SourceRow(title: String, detail: String, icon: ImageVector?, enabled: Boolean, first: Boolean, onClick: () -> Unit) {
    // iOS IntentSourceRow: a monochrome glyph on a neutral block (record: a ring with a small red dot, the only colour)
    ListRow(if (enabled) onClick else null, first = first) {
        val ink = if (enabled) p.ink else p.muted
        Box(Modifier.align(Alignment.Top).size(34.dp).clip(RoundedCornerShape(9.dp)).background(p.fill), contentAlignment = Alignment.Center) {
            if (icon != null) Icon(icon, null, tint = ink, modifier = Modifier.size(18.dp))
            else {
                Box(Modifier.size(18.dp).border(1.8.dp, ink, CircleShape))
                Box(Modifier.size(8.dp).alpha(if (enabled) 1f else 0.4f).clip(CircleShape).background(p.stop))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = Type.headline, color = ink)
            Text(detail, style = Type.subheadline, color = p.muted)
        }
    }
}

/** Seconds since or until [at], ticking. */
@Composable
private fun ticking(at: Long, down: Boolean): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(at) { while (true) { now = System.currentTimeMillis(); delay(500) } }
    return maxOf(0L, if (down) (at - now + 999) / 1000 else (now - at) / 1000)
}

private fun clock(s: Long) = "%d:%02d".format(s / 60, s % 60)

/** A recording in progress, finishing, being worked out, or waiting for Retry / Discard. */
@Composable
fun RecordingPanel(rec: RecordState, retry: () -> Unit, discard: () -> Unit, dismiss: () -> Unit) {
    Section(stringResource(R.string.rec_recording)) {
        when (rec.phase) {
            RecordPhase.Countdown -> {
                ListRow(first = true) {
                    Text(stringResource(R.string.rec_starting_in, ticking(rec.since, down = true)), style = Type.title2.copy(fontWeight = FontWeight.SemiBold), color = p.ink)
                }
                ListRow { Text(stringResource(R.string.rec_go_home), style = Type.subheadline, color = p.muted) }
            }
            RecordPhase.Recording -> {
                ListRow(first = true) {
                    Icon(Icons.Filled.FiberManualRecord, null, tint = p.stop, modifier = Modifier.size(12.dp))
                    Text(clock(ticking(rec.since, down = false)), style = Type.title2.copy(fontWeight = FontWeight.SemiBold), color = p.ink)
                    Spacer(Modifier.weight(1f))
                    Text(pluralStringResource(R.plurals.rec_screens_n, rec.keyframes, rec.keyframes), style = Type.body, color = p.muted)
                }
                ListRow { Text(stringResource(R.string.rec_do_task), style = Type.subheadline, color = p.muted) }
            }
            RecordPhase.Stopping -> ListRow(first = true) {
                CircularProgressIndicator(Modifier.size(18.dp), color = p.muted, strokeWidth = 2.dp)
                Text(stringResource(R.string.rec_finishing), style = Type.body, color = p.ink)
            }
            RecordPhase.Inferring -> ListRow(first = true) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(stringResource(R.string.rec_working, rec.keyframes), style = Type.body, color = p.ink)
                    if (rec.total > 0) {
                        LinearProgressIndicator({ rec.done.toFloat() / rec.total }, Modifier.fillMaxWidth(), color = p.accent, trackColor = p.line)
                        Text(stringResource(R.string.rec_part, minOf(rec.done + 1, rec.total), rec.total) + " · " + clock(ticking(rec.since, down = false)),
                            style = Type.footnote, color = p.muted)
                    } else LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent, trackColor = p.line)
                }
            }
            RecordPhase.Idle -> {
                ListRow(first = true) {
                    Icon(Icons.Filled.WarningAmber, null, tint = p.muted, modifier = Modifier.size(20.dp))
                    Text(rec.error.orEmpty(), style = Type.subheadline, color = p.muted, modifier = Modifier.weight(1f))
                }
                if (rec.pending) ListRow {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                        TintedButton(stringResource(R.string.rec_create_again), Icons.Filled.Refresh, retry, Modifier.weight(1f))
                        TintedButton(stringResource(R.string.rec_discard), Icons.Filled.Delete, discard, Modifier.weight(1f))
                    }
                } else ListRow(dismiss) { Text(stringResource(R.string.rec_ok), style = Type.body, color = p.accent) }
            }
        }
    }
}

/** Stop (or, during the countdown, Cancel) pinned at the bottom while recording. */
@Composable
fun RecordingControls(rec: RecordState, stop: () -> Unit, cancel: () -> Unit) {
    BottomBar {
        if (rec.phase == RecordPhase.Countdown) TintedButton(stringResource(R.string.rec_cancel), Icons.Filled.Close, cancel, Modifier.fillMaxWidth())
        else {
            BigButton(stringResource(R.string.rec_stop), Icons.Filled.Stop, stop, tint = p.ink, ink = p.grouped, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.cancel), style = Type.subheadline, color = p.stop,
                modifier = Modifier.align(Alignment.CenterHorizontally).clickable(onClick = cancel).padding(vertical = Space.xs))
        }
    }
}

/** The title bar's Record: the circle alone was not read as "record" (iOS, Henry 2026-11-15), so a caption says so. */
@Composable
fun RecordButton(recording: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val tint = when { recording -> p.stop; enabled -> p.ink; else -> p.tertiary }
    Column(Modifier.clickable(enabled = enabled, onClick = onClick).padding(horizontal = Space.s, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(if (recording) Icons.Filled.FiberManualRecord else Icons.Filled.RadioButtonChecked, null, tint = tint, modifier = Modifier.size(22.dp))
        Text(stringResource(if (recording) R.string.rec_recording else R.string.rec_record), style = Type.caption2.copy(fontWeight = FontWeight.Medium), color = tint)
    }
}
