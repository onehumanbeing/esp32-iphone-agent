// Settings › Memory (ios/IPhoneAgent/UI/MemoryView.swift): what the agent remembers across runs (MEMORY.md).
// Swipe to delete, tap to edit, + to add. The ⋯ menu shares the file or folds another copy in (the CLI's
// `esp32agent memory export` / `import`, or this app on another phone).
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.files.MemoryEntry
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MemoryScreen(vm: AppViewModel, back: String) {
    val context = LocalContext.current
    val store = (context.applicationContext as App).memory
    val scope = rememberCoroutineScope()
    var entries by remember { store.reload(); mutableStateOf(store.entries) }
    var editing by remember { mutableStateOf<MemoryEntry?>(null) }
    var adding by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var imported by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    fun changed() { entries = store.entries }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull() }
            if (text == null) unreadable = true else { imported = store.merge(text); changed() }
        }
    }

    Column(Modifier.fillMaxSize().background(p.grouped)) {
        TitleBar(stringResource(R.string.memory_title), back, vm::pop) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreHoriz, stringResource(R.string.more), tint = p.accent) }
                DropdownMenu(menu, { menu = false }) {
                    MenuItem(stringResource(R.string.memory_export), Icons.Outlined.IosShare) { menu = false; shareFile(context, store.exportFile()) }
                    MenuItem(stringResource(R.string.memory_import), Icons.Outlined.FileDownload) {
                        menu = false
                        importer.launch(arrayOf("text/markdown", "text/plain", "text/*", "application/octet-stream"))
                    }
                }
            }
            IconButton(onClick = { adding = true }) { Icon(Icons.Filled.Add, stringResource(R.string.memory_add), tint = p.accent) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Section {
                if (entries.isEmpty()) ListRow(first = true) { Text(stringResource(R.string.memory_empty), style = Type.body, color = p.muted) }
                entries.asReversed().forEachIndexed { i, e ->
                    androidx.compose.runtime.key(e.id) {
                        Column {
                            if (i > 0) HorizontalDivider(Modifier.padding(start = Space.l), thickness = 0.5.dp, color = p.line)
                            SwipeDelete(true, { store.remove(e.id); changed() }) { MemoryRow(e) { editing = e } }
                        }
                    }
                }
            }
            BottomSpace()
        }
    }

    editing?.let { e ->
        FieldDialog(stringResource(R.string.memory_edit), e.text, stringResource(R.string.save), placeholder = stringResource(R.string.memory_title),
            onCancel = { editing = null }, onConfirm = { store.update(e.id, it); changed(); editing = null })
    }
    if (adding) FieldDialog(stringResource(R.string.memory_add), "", stringResource(R.string.memory_add_button), message = stringResource(R.string.memory_never_kept),
        placeholder = stringResource(R.string.memory_add_hint), onCancel = { adding = false }, onConfirm = { store.add(it, MemoryEntry.Kind.Preference); changed(); adding = false })
    imported?.let { (added, updated) ->
        MessageDialog(stringResource(R.string.memory_import_title), stringResource(R.string.memory_imported, added, updated), { imported = null })
    }
    if (unreadable) MessageDialog(stringResource(R.string.memory_import_title), stringResource(R.string.memory_unreadable), { unreadable = false })
}

@Composable
private fun MemoryRow(e: MemoryEntry, onClick: () -> Unit) {
    val kind = stringResource(when (e.kind) {
        MemoryEntry.Kind.Preference -> R.string.memory_preference
        MemoryEntry.Kind.Fact -> R.string.memory_fact
        MemoryEntry.Kind.App -> R.string.memory_app
    })
    Column(Modifier.fillMaxWidth().background(p.surface).clickable(onClick = onClick).heightIn(min = 44.dp).padding(horizontal = Space.l, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(e.text, style = Type.body, color = p.ink)
        Text(listOf(kind, e.topic).filter { it.isNotEmpty() }.joinToString(" · "), style = Type.caption, color = p.muted)
    }
}

/** The Memory row's value in Settings: how many entries. */
@Composable
fun memoryCount(): String = (LocalContext.current.applicationContext as App).memory.entries.size.toString()
