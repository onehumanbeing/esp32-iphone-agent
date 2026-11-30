// The Files tab and every folder page under it (ios/IPhoneAgent/UI/LocalFilesView.swift, ResultsSection.swift,
// FilesLocationFooter.swift, LogsSendSection.swift): the agent's result folders at the top, Memory, Logs and the
// user's own files; search at the root; ⋯ to add a folder or note, import, export the folder as a .zip or delete it.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.api.Links
import ai.manina.agent.files.AgentFiles
import ai.manina.agent.files.FileSandbox
import ai.manina.agent.files.FileSearch
import ai.manina.agent.files.FilesLayout
import ai.manina.agent.files.FolderZip
import ai.manina.agent.files.ManageError
import ai.manina.agent.files.manageError
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What the name alert is for. */
private sealed class Naming {
    data object Folder : Naming()
    data object Note : Naming()
    data class Rename(val entry: FileEntry) : Naming()
}

private data class ResultFolder(val name: String, val changed: Long)

@Composable
fun FilesScreen(vm: AppViewModel, relative: String) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val developer = remember { app.settings.developerFiles }
    val sandbox = remember { AgentFiles.sandbox() }
    val scope = rememberCoroutineScope()
    val atRoot = relative.isEmpty()
    var version by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var results by remember { mutableStateOf<List<ResultFolder>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var naming by remember { mutableStateOf<Naming?>(null) }
    var failure by remember { mutableStateOf<ManageError?>(null) }
    var exportFailed by remember { mutableStateOf(false) }
    var deletingFolder by remember { mutableStateOf(false) }

    LaunchedEffect(relative, version) {
        val (e, r) = withContext(Dispatchers.IO) { list(sandbox, relative, developer) }
        entries = e; results = r; loaded = true
    }
    // Off the main thread, a moment after the last keystroke; the folder a hit is in (by its shown name) is its subtitle.
    val folderNames = listOf(FilesLayout.MEMORY, FilesLayout.LOGS, FilesLayout.DEVELOPER, FilesLayout.PLANS).associateWith { folderTitle(it) }
    LaunchedEffect(query, version) {
        val text = query.trim()
        if (!atRoot || text.isEmpty()) { hits = emptyList(); return@LaunchedEffect }
        delay(200)
        hits = withContext(Dispatchers.IO) { FileSearch.run(text, sandbox.root, developer) }.map { h ->
            val parts = h.relative.split("/")
            FileEntry(parts.last(), h.relative, h.isDirectory, 0, note = listOfNotNull(parts.takeIf { it.size > 1 }?.first()?.let { folderNames[it] ?: it }, h.line)
                .filter { it.isNotEmpty() }.joinToString(" · "))
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            failure = withContext(Dispatchers.IO) { importUri(context, uri, sandbox, relative) }
            version++
        }
    }
    fun export(folder: File) = scope.launch {
        val zip = withContext(Dispatchers.IO) { FolderZip.make(folder, FolderZip.exportsDir(context.cacheDir)) }
        if (zip != null) shareFile(context, zip) else exportFailed = true
    }
    fun delete(path: String) {
        failure = sandbox.remove(path, developer)
        version++
    }
    fun open(e: FileEntry) {
        val file = sandbox.resolve(e.relative) ?: return
        when {
            e.isDirectory || e.memory || e.text || e.image -> vm.push(Route.Files(e.relative))
            file.extension.lowercase() in setOf("intent", "esp32intent") -> vm.openIntentFile(android.net.Uri.fromFile(file)) // iOS: Add to Intents
            else -> shareFile(context, file)
        }
    }
    val here = sandbox.resolve(relative)

    @Composable
    fun rows(list: List<FileEntry>) = list.forEachIndexed { i, e ->
        androidx.compose.runtime.key(e.relative) {
            FileRow(e, first = i == 0, changeable = FileSandbox.canChange(e.relative, developer), onOpen = { open(e) },
                onShare = if (e.isDirectory) null else ({ sandbox.resolve(e.relative)?.let { shareFile(context, it) } }),
                onRename = { naming = Naming.Rename(e) }, onDelete = { delete(e.relative) })
        }
    }

    Column(Modifier.fillMaxSize().background(p.grouped)) {
        val menu: @Composable () -> Unit = {
            FilesMenu(newFolder = { naming = Naming.Folder }, newNote = { naming = Naming.Note }, importFile = { importer.launch(arrayOf("*/*")) },
                export = { here?.let { export(it) } },
                delete = if (!atRoot && FileSandbox.canChange(relative, developer)) ({ deletingFolder = true }) else null)
        }
        if (atRoot) {
            LargeTitle(stringResource(R.string.files_title)) { menu() }
            SearchField(query, { query = it }, stringResource(R.string.files_search))
        } else {
            TitleBar(folderTitle(relative), folderTitle(relative.substringBeforeLast('/', "")), vm::pop) { menu() }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (atRoot && query.isNotBlank()) {
                if (hits.isEmpty()) Section { ListRow(first = true) { Text(stringResource(R.string.files_no_matches), style = Type.body, color = p.muted) } }
                else Section(stringResource(R.string.files_matches, hits.size)) { rows(hits) }
            } else {
                if (relative == FilesLayout.LOGS) LogsSendSection()
                if (relative.isNotEmpty() && '/' !in relative) vm.runs.firstOrNull { it.result == relative }?.let { ResultOriginSection(vm, it) }
                if (atRoot && results.isNotEmpty()) Section(stringResource(R.string.files_results)) {
                    results.forEachIndexed { i, r ->
                        androidx.compose.runtime.key(r.name) { ResultRow(vm, r, i == 0, onOpen = { vm.push(Route.Files(r.name)) }, onDelete = { delete(r.name) }) }
                    }
                }
                if (entries.isEmpty() && loaded && (results.isEmpty() || !atRoot)) {
                    EmptyState(Mood.Sleeping, stringResource(R.string.files_empty), stringResource(R.string.files_empty_msg))
                } else if (entries.isNotEmpty()) {
                    Section(if (atRoot) stringResource(R.string.files_title) else null,
                        footer = stringResource(if (atRoot) R.string.files_footer_root else R.string.files_footer_folder)) { rows(entries) }
                }
            }
            BottomSpace()
        }
    }

    naming?.let { n ->
        val (title, initial) = when (n) {
            Naming.Folder -> stringResource(R.string.files_new_folder) to ""
            Naming.Note -> stringResource(R.string.files_new_note) to ""
            is Naming.Rename -> stringResource(R.string.files_rename) to n.entry.name
        }
        FieldDialog(title, initial, stringResource(R.string.save), placeholder = stringResource(R.string.name), onCancel = { naming = null }, onConfirm = { name ->
            naming = null
            failure = when (n) {
                Naming.Folder -> sandbox.makeFolder(relative, name).manageError
                Naming.Note -> sandbox.makeNote(relative, name).manageError
                is Naming.Rename -> sandbox.rename(n.entry.relative, name, developer)
            }
            version++
        })
    }
    failure?.let { MessageDialog(stringResource(R.string.files_cant), manageMessage(it), { failure = null }) }
    if (exportFailed) MessageDialog(stringResource(R.string.files_export_failed), null, { exportFailed = false })
    if (deletingFolder) MessageDialog(folderTitle(relative), stringResource(R.string.files_delete_folder_msg), { deletingFolder = false },
        stringResource(R.string.delete)) {
        deletingFolder = false
        val error = sandbox.remove(relative, developer)
        if (error == null) vm.pop() else failure = error
    }
}

@Composable
private fun ResultRow(vm: AppViewModel, r: ResultFolder, first: Boolean, onOpen: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val date = DateUtils.formatDateTime(context, r.changed, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
    // iOS ResultsSection: "From: <intent or task> · <date>", and Latest Run on the newest run's folder; Delete only.
    val run = vm.runs.firstOrNull { it.result == r.name }
    val from = run?.let { runTitle(vm, it) }?.takeIf { it.isNotBlank() }
    FileRow(FileEntry(r.name, r.name, true, 0, note = if (from != null) stringResource(R.string.files_from, from, date) else date), first,
        changeable = true, onOpen = onOpen, onShare = null, onRename = null, onDelete = onDelete, icon = Icons.Outlined.Inbox,
        badge = if (run != null && run.id == vm.runs.firstOrNull()?.id) stringResource(R.string.files_latest_run) else null)
}

/** What a run is called in a list: its intent's name, or else the words it ran (iOS AppModel.title(of:)). */
fun runTitle(vm: AppViewModel, run: ai.manina.agent.data.SavedRun): String = run.intent?.let { vm.intent(it)?.name } ?: run.goal

/** A result folder's page: the way back to the run that made it (iOS ResultOriginSection). */
@Composable
private fun ResultOriginSection(vm: AppViewModel, run: ai.manina.agent.data.SavedRun) {
    val context = LocalContext.current
    val date = DateUtils.formatDateTime(context, run.startedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
    Section {
        ListRow({ vm.push(Route.Review(run.id)) }, first = true) {
            Icon(Icons.Filled.SmartDisplay, null, tint = p.accent, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(stringResource(R.string.files_from_this_run), style = Type.body, color = p.accent)
                Text(runTitle(vm, run) + " · " + date, style = Type.footnote, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** At the top of Files › Logs: the logs folder zipped, in the share sheet addressed to support. */
@Composable
private fun LogsSendSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    val subject = stringResource(R.string.files_logs_subject)
    Section(footer = stringResource(R.string.files_logs_footer, Links.SUPPORT_EMAIL)) {
        ListRow(first = true, onClick = if (preparing) null else ({
            preparing = true
            scope.launch {
                val zip = withContext(Dispatchers.IO) { FolderZip.make(AgentFiles.logsDir, FolderZip.exportsDir(context.cacheDir)) }
                preparing = false
                zip?.let { shareFile(context, it, Links.SUPPORT_EMAIL, subject) }
            }
        })) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                FileIcon(Icons.AutoMirrored.Outlined.Send, p.accent)
                Text(stringResource(R.string.files_send_logs), style = Type.body, color = p.accent, modifier = Modifier.padding(start = Space.m))
            }
            if (preparing) CircularProgressIndicator(Modifier.size(18.dp), color = p.muted, strokeWidth = 2.dp)
        }
    }
}

/** The folder's items, the app's own first; at the root the result folders separately, newest first. */
private fun list(sandbox: FileSandbox, relative: String, developer: Boolean): Pair<List<FileEntry>, List<ResultFolder>> {
    val dir = sandbox.resolve(relative) ?: return emptyList<FileEntry>() to emptyList()
    val items = (dir.listFiles() ?: emptyArray()).filter { !it.name.startsWith(".") }
    fun child(name: String) = FileSandbox.join(relative, name)
    val results = if (relative.isNotEmpty()) emptyList() else items.filter { FilesLayout.isResult(it, it.name) }
        .map { ResultFolder(it.name, FilesLayout.lastChange(it)) }.sortedByDescending { it.changed }
    val shown = results.map { it.name }.toSet()
    val entries = items.filter { FilesLayout.isVisible(child(it.name), developer) && sandbox.resolve(child(it.name)) != null && it.name !in shown }
        .map { FileEntry(it.name, child(it.name), it.isDirectory, if (it.isFile) it.length() else 0) }
        .sortedWith(compareBy<FileEntry> { FilesLayout.rank(it.relative) ?: if (it.isDirectory) 10 else 11 }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    return entries to results
}

private fun importUri(context: Context, uri: Uri, sandbox: FileSandbox, folder: String): ManageError? {
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull() ?: return ManageError.Failed("")
    return sandbox.importFile(input, name, folder)
}
