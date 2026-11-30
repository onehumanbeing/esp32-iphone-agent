// A file opened from the Files tab (ios/IPhoneAgent/UI/AgentFileRow.swift link(), MarkdownFilePage.swift,
// TextFileEditor.swift, ImageFilePage.swift, DeleteFileAction.swift): a folder its page, MEMORY.md the Memory page,
// Markdown as it reads, other text in the editor, an image fitted to the screen. Each has Share and, when the user
// may change it, Delete in its ⋯ menu.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.files.AgentFiles
import ai.manina.agent.files.FileSandbox
import ai.manina.agent.files.FilesLayout
import ai.manina.agent.files.FolderZip
import ai.manina.agent.files.ManageError
import ai.manina.agent.files.PlanCache
import androidx.compose.foundation.Image
import androidx.compose.material.icons.outlined.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Route.Files: whatever is at that path. Gone (deleted from inside) pops back. */
@Composable
fun FilesRoute(vm: AppViewModel, relative: String, edit: Boolean) {
    val file = remember(relative) { AgentFiles.sandbox().resolve(relative) }
    if (file == null || !file.exists()) { LaunchedEffect(relative) { vm.pop() }; return }
    val e = FileEntry(file.name, relative, file.isDirectory, file.length())
    when {
        e.isDirectory -> FilesScreen(vm, relative)
        e.memory && !edit -> MemoryScreen(vm, folderTitle(FilesLayout.MEMORY))
        e.markdown && !edit && PlanCache.holds(relative) && readPlan(file) != null -> PlanPage(vm, file, relative)
        e.markdown && !edit -> MarkdownPage(vm, file, relative)
        e.image -> ImagePage(vm, file, relative)
        else -> TextEditorPage(vm, file, relative)
    }
}

/** The bar of an open file: back to its folder, the page's own actions, then ⋯ with Delete when it may change. */
@Composable
internal fun FileBar(vm: AppViewModel, file: File, relative: String, actions: @Composable () -> Unit) {
    val app = LocalContext.current.applicationContext as App
    val developer = remember { app.settings.developerFiles }
    var menu by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<ManageError?>(null) }
    TitleBar(file.name, folderTitle(relative.substringBeforeLast('/', "")), vm::pop) {
        actions()
        if (FileSandbox.canChange(relative, developer)) Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreHoriz, stringResource(R.string.more), tint = p.accent) }
            DropdownMenu(menu, { menu = false }) {
                MenuItem(stringResource(R.string.delete), Icons.Outlined.Delete, destructive = true) { menu = false; asking = true }
            }
        }
    }
    if (asking) MessageDialog(file.name, stringResource(R.string.files_delete_file_msg), { asking = false }, stringResource(R.string.delete)) {
        asking = false
        failure = AgentFiles.sandbox().remove(relative, developer)
        if (failure == null) vm.pop()
    }
    failure?.let { MessageDialog(stringResource(R.string.files_cant), manageMessage(it), { failure = null }) }
}

@Composable
private fun ShareButton(file: File) {
    val context = LocalContext.current
    IconButton(onClick = { shareFile(context, file) }) { Icon(Icons.Outlined.IosShare, stringResource(R.string.files_share), tint = p.accent) }
}

/** Markdown as it reads, with its images. Edit opens the text; Export shares the folder it sits in as one .zip. */
@Composable
private fun MarkdownPage(vm: AppViewModel, file: File, relative: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var exportFailed by remember { mutableStateOf(false) }
    LaunchedEffect(file) { text = withContext(Dispatchers.IO) { runCatching { file.readText() }.getOrDefault("") } }
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        FileBar(vm, file, relative) {
            IconButton(onClick = { vm.push(Route.Files(relative, edit = true)) }) { Icon(Icons.Outlined.Edit, stringResource(R.string.files_edit), tint = p.accent) }
            IconButton(enabled = !exporting, onClick = {
                exporting = true
                scope.launch {
                    val zip = withContext(Dispatchers.IO) { file.parentFile?.let { FolderZip.make(it, FolderZip.exportsDir(context.cacheDir)) } }
                    exporting = false
                    if (zip != null) shareFile(context, zip) else exportFailed = true
                }
            }) { Icon(Icons.Outlined.IosShare, stringResource(R.string.files_export_folder), tint = if (exporting) p.tertiary else p.accent) }
        }
        SelectionContainer(Modifier.weight(1f)) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.l)) {
                text?.let { MarkdownView(it, relative.substringBeforeLast('/', "")) }
                BottomSpace()
            }
        }
    }
    if (exportFailed) MessageDialog(stringResource(R.string.files_export_failed), null, { exportFailed = false })
}

/** A whole text file, editable. Too large or not text: say so, and offer Share. */
@Composable
private fun TextEditorPage(vm: AppViewModel, file: File, relative: String) {
    val app = LocalContext.current.applicationContext as App
    var original by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    var unreadable by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<ManageError?>(null) }
    LaunchedEffect(file) {
        val loaded = withContext(Dispatchers.IO) { AgentFiles.sandbox().textFile(relative) }
        if (loaded == null) unreadable = true else { original = loaded; text = loaded }
    }
    Column(Modifier.fillMaxSize().background(p.surface)) {
        FileBar(vm, file, relative) {
            if (!unreadable) TextButton(enabled = original != null && text != original, onClick = {
                failure = AgentFiles.sandbox().saveUserText(text, relative)
                if (failure == null) {
                    original = text
                    if (FilesLayout.isMemoryFile(relative)) app.memory.reload()
                    saved = true
                }
            }) { Text(stringResource(R.string.save), style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = if (text != original) p.accent else p.tertiary) }
            ShareButton(file)
        }
        if (unreadable) Column(Modifier.fillMaxSize().padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.m, Alignment.CenterVertically)) {
            Text(stringResource(R.string.files_cant_edit), style = Type.title2, color = p.ink)
            Text(stringResource(R.string.files_cant_edit_msg), style = Type.subheadline, color = p.muted, textAlign = TextAlign.Center)
        } else BasicTextField(text, { text = it }, textStyle = Type.body.copy(color = p.ink), cursorBrush = SolidColor(p.accent),
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.l, vertical = Space.s))
    }
    if (saved) MessageDialog(stringResource(R.string.files_saved), stringResource(R.string.files_saved_msg), { saved = false })
    failure?.let { MessageDialog(stringResource(R.string.files_cant_save), manageMessage(it), { failure = null }) }
}

/** One image, fitted to the width. */
@Composable
private fun ImagePage(vm: AppViewModel, file: File, relative: String) {
    val image = rememberFrame(file, maxSide = 2048)
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        FileBar(vm, file, relative) { ShareButton(file) }
        // a file that doesn't decode: say so, as iOS does (it can still be shared)
        val readable by androidx.compose.runtime.produceState<Boolean?>(null, file.path) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    .also { android.graphics.BitmapFactory.decodeFile(file.path, it) }.outWidth > 0
            }
        }
        if (image != null) Image(image, file.name, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s).clip(RoundedCornerShape(12.dp)))
        else if (readable == false) Column(Modifier.fillMaxWidth().padding(Space.xxl), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Space.s)) {
            androidx.compose.material3.Icon(Icons.Outlined.Image, null, tint = p.muted,
                modifier = Modifier.size(44.dp))
            androidx.compose.material3.Text(stringResource(R.string.files_image_unreadable), style = Type.title2, color = p.ink)
            androidx.compose.material3.Text(stringResource(R.string.files_image_unreadable_msg), style = Type.subheadline, color = p.muted)
        }
    }
}
