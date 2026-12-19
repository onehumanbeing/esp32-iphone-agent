// Settings › Privacy › Export run data (ios/IPhoneAgent/UI/PrivacyViews.swift PrivacySettingsView.export): shown once
// "Keep run data for sharing" is on. Pick runs (imported ones aren't offered), Prepare Export writes one redacted .zip
// with the app's log (RunShare.export), then Share hands it to the share sheet. Nothing is uploaded.
package ai.manina.agent.ui

import ai.manina.agent.R
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun ExportRunData(vm: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picked = remember { mutableStateListOf<String>() }
    var file by remember { mutableStateOf<File?>(null) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { vm.reloadRuns() }
    val active by ai.manina.agent.service.TaskBus.run.collectAsState()
    val live = active?.takeIf { it.status == "running" }?.id
    val runs = vm.runs.filter { !it.imported && it.id != live }
    Section(stringResource(R.string.rv_export_run_data)) {
        runs.forEachIndexed { i, run ->
            ListRow({ if (!picked.remove(run.id)) picked += run.id; file = null }, first = i == 0) {
                val on = run.id in picked
                Icon(if (on) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null, tint = if (on) p.accent else p.muted,
                    modifier = Modifier.size(22.dp))
                Text(run.goal.lineSequence().firstOrNull().orEmpty().ifBlank { run.id }, style = Type.body, color = p.ink, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(DateUtils.formatDateTime(context, run.startedAt, DateUtils.FORMAT_SHOW_DATE), style = Type.caption, color = p.muted)
            }
        }
        if (runs.isEmpty()) ListRow(first = true) { Text(stringResource(R.string.no_runs), style = Type.body, color = p.muted) }
    }
    Section(footer = stringResource(R.string.rv_export_footer)) {
        val f = file
        if (f != null) {
            ListRow(first = true) {
                Text(stringResource(R.string.rv_export_summary, picked.size, Formatter.formatShortFileSize(context, f.length())), style = Type.body, color = p.ink)
                Spacer(Modifier.weight(1f))
            }
            ActionRow(stringResource(R.string.rv_share), icon = Icons.Filled.IosShare) { shareFile(context, f, "application/zip") }
        } else ActionRow(stringResource(R.string.rv_prepare_export), first = true, busy = working, enabled = picked.isNotEmpty(), icon = Icons.Filled.FolderZip) {
            working = true
            error = null
            val list = runs.filter { it.id in picked }
            scope.launch {
                runCatching { vm.exportRuns(list) }.onSuccess { file = it }.onFailure { error = it.message ?: it.toString() }
                working = false
            }
        }
        error?.let { ListRow { Text(it, style = Type.footnote, color = p.stop) } }
    }
}
