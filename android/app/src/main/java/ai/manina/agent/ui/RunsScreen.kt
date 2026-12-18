// The Runs tab (ios/IPhoneAgent/UI/RunsView.swift): every run as a row with its last screen, outcome, steps and
// time; tap to replay, swipe left or long-press to delete. Import a shared .zip (read-only runs), delete the failed
// ones or all. Export is in Settings › Privacy, as on iOS (Export run data). Runs live on this phone only.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.data.RunShare
import ai.manina.agent.data.SavedRun
import ai.manina.agent.run.RunState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun RunsScreen(vm: AppViewModel, live: RunState?) {
    val liveId = live?.id
    // the run going on is on disk from its start: list it once it is there
    LaunchedEffect(liveId, live?.steps?.size) { if (live != null && vm.runs.none { it.id == live.id }) vm.reloadRuns() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var more by remember { mutableStateOf(false) }
    var bulk by remember { mutableStateOf<Boolean?>(null) } // true: only the failed ones
    var deleting by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            problem = runCatching { vm.importRuns(uri); null }.getOrElse { e ->
                context.getString(if (e is RunShare.NoRuns) R.string.ri_no_runs_in_file else R.string.ri_not_run_archive)
            }
        }
    }
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        LargeTitle(stringResource(R.string.tab_runs)) {
            IconButton(onClick = { importer.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) {
                Icon(Icons.Filled.Download, stringResource(R.string.ri_import_run), tint = p.accent)
            }
            Box {
                IconButton(onClick = { more = true }, enabled = vm.runs.isNotEmpty()) {
                    Icon(Icons.Filled.MoreHoriz, stringResource(R.string.more), tint = if (vm.runs.isEmpty()) p.tertiary else p.accent)
                }
                DropdownMenu(more, { more = false }, containerColor = p.surface) {
                    MenuItem(stringResource(R.string.delete_failed_runs), Icons.Filled.Cancel, destructive = true) { more = false; bulk = true }
                    MenuItem(stringResource(R.string.delete_all_runs), Icons.Filled.Delete, destructive = true) { more = false; bulk = false }
                }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            DemoBanner(vm)
            if (vm.runs.isEmpty()) EmptyState(Mood.Idle, stringResource(R.string.no_runs), stringResource(R.string.no_runs_msg))
            else Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s).clip(RoundedCornerShape(10.dp)).background(p.surface)) {
                vm.runs.forEachIndexed { i, run ->
                    if (i > 0) HorizontalDivider(Modifier.padding(start = 80.dp), thickness = 0.5.dp, color = p.line)
                    val onDelete = if (run.id == liveId) null else ({ deleting = run.id })
                    SwipeDelete(onDelete) {
                        RunRow(run, live?.takeIf { it.id == run.id }, onOpen = { vm.push(Route.Review(run.id)) }, onDelete = onDelete)
                    }
                }
            }
            BottomSpace()
        }
    }
    bulk?.let { failedOnly ->
        ConfirmDialog(stringResource(if (failedOnly) R.string.delete_failed_confirm else R.string.delete_all_confirm),
            stringResource(if (failedOnly) R.string.delete_failed_runs else R.string.delete_all_runs),
            onConfirm = { vm.deleteRuns(failedOnly); bulk = null }, onCancel = { bulk = null })
    }
    deleting?.let { id ->
        ConfirmDialog(stringResource(R.string.delete_run_confirm), stringResource(R.string.delete_run),
            onConfirm = { vm.deleteRun(id); deleting = null }, onCancel = { deleting = null })
    }
    problem?.let { msg -> InfoDialog(stringResource(R.string.ri_could_not_import), msg) { problem = null } }
}

/** Swipe left reveals red with a trash can and asks to delete (iOS swipe to delete); the row springs back. */
@Composable
fun SwipeDelete(onDelete: (() -> Unit)?, content: @Composable () -> Unit) {
    if (onDelete == null) return content()
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
        if (v == SwipeToDismissBoxValue.EndToStart) onDelete()
        false
    })
    SwipeToDismissBox(state, enableDismissFromStartToEnd = false, backgroundContent = {
        Box(Modifier.fillMaxSize().background(p.stop).padding(horizontal = Space.xl), contentAlignment = Alignment.CenterEnd) {
            Icon(Icons.Filled.Delete, stringResource(R.string.delete), tint = Color.White)
        }
    }) { Box(Modifier.background(p.surface)) { content() } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RunRow(run: SavedRun, live: RunState?, onOpen: () -> Unit, onDelete: (() -> Unit)?) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val running = live != null
    // going on: the steps so far, the time since it began (each second) and its newest screen, not the copy saved at its start
    val now by produceState(System.currentTimeMillis(), running) { while (running) { value = System.currentTimeMillis(); delay(1000) } }
    val count = live?.steps?.size ?: run.steps.size
    val seconds = if (running) maxOf(0L, now - run.startedAt) / 1000.0 else run.seconds
    val cover = rememberFrame(live?.steps?.lastOrNull { it.n > 0 }?.let { run.frame(it.n) }?.takeIf { it.exists() } ?: run.cover, maxSide = 360)
    Box {
        Row(
            Modifier.fillMaxWidth().combinedClickable(onLongClick = { if (onDelete != null) menu = true }, onClick = onOpen)
                .padding(horizontal = Space.l, vertical = Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.CenterVertically,
        ) {
            Thumb(cover, Modifier.size(width = 52.dp, height = 112.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(run.goal.lineSequence().firstOrNull().orEmpty().ifBlank { stringResource(R.string.untitled_run) }, style = Type.headline,
                    color = p.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (run.imported) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Icon(Icons.Filled.Download, null, tint = p.muted, modifier = Modifier.size(17.dp))
                    Text(stringResource(R.string.ri_imported), style = Type.subheadline, color = p.muted)
                } else OutcomeLabel(if (running) Outcome.Running else outcome(run.status))
                if (run.answer.isNotEmpty()) Text(run.answer, style = Type.subheadline, color = p.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                else if (!running && !run.imported && run.status !in setOf("done", "stopped", "running")) Text(
                    AppViewModel.describe(context, run.status, run.message, run.steps.size), style = Type.subheadline, color = p.ink, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(stringResource(R.string.run_stats, count, duration(seconds)) + " · " + relativeTime(run.startedAt),
                    style = Type.caption, color = p.muted)
            }
            Icon(Icons.Filled.PlayCircle, null, tint = p.accent, modifier = Modifier.size(34.dp))
        }
        DropdownMenu(menu, { menu = false }, containerColor = p.surface) {
            MenuItem(stringResource(R.string.delete_run), Icons.Filled.Delete, destructive = true) { menu = false; onDelete?.invoke() }
        }
    }
}
