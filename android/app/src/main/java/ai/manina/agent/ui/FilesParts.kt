// Pieces of the Files tab (ios/IPhoneAgent/UI/AgentFileEntry.swift, AgentFileLabel.swift, AgentFileRow.swift,
// FilesMenu.swift, FileNaming.swift): one entry and its row, the swipe to delete, the ⋯ menu, the search field,
// the name and message alerts, and the share sheet.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.files.FileSandbox
import ai.manina.agent.files.FilesLayout
import ai.manina.agent.files.ManageError
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Assignment
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File

/** One name in a folder (or a search hit), with what its row shows. [relative] is from Documents. */
data class FileEntry(val name: String, val relative: String, val isDirectory: Boolean, val bytes: Long, val note: String? = null) {
    val ext get() = name.substringAfterLast('.', "").lowercase()
    val text get() = !isDirectory && ext in FileSandbox.textExtensions
    val markdown get() = !isDirectory && ext in setOf("md", "markdown")
    val image get() = !isDirectory && ext in FileSandbox.imageExtensions
    val memory get() = FilesLayout.isMemoryFile(relative)
}

@Composable
fun folderTitle(relative: String): String = when (relative) {
    "" -> stringResource(R.string.files_title)
    FilesLayout.MEMORY -> stringResource(R.string.memory_title)
    FilesLayout.LOGS -> stringResource(R.string.files_logs)
    FilesLayout.DEVELOPER -> stringResource(R.string.files_developer)
    FilesLayout.PLANS -> stringResource(R.string.files_plans)
    else -> relative.substringAfterLast('/')
}

private val known = mapOf(
    FilesLayout.MEMORY to Icons.Filled.Psychology, FilesLayout.LOGS to Icons.Filled.FindInPage,
    FilesLayout.PLANS to Icons.AutoMirrored.Filled.Assignment, FilesLayout.DEVELOPER to Icons.Filled.Build,
)

private fun FileEntry.icon(): ImageVector = when {
    memory -> Icons.Filled.Psychology
    known[relative] != null -> known.getValue(relative)
    isDirectory -> Icons.Filled.Folder
    image -> Icons.Outlined.Image
    markdown -> Icons.AutoMirrored.Outlined.Article
    text -> Icons.Outlined.Description
    else -> Icons.AutoMirrored.Outlined.InsertDriveFile
}

@Composable
private fun FileEntry.tint(): Color = when {
    memory || known[relative] != null -> p.accent
    isDirectory -> Color(0xFF007AFF)
    image -> Color(0xFFAF52DE)
    text -> Color(0xFF30B0C7)
    else -> p.muted
}

/** The row's icon column, 28 wide like the iOS Label. */
@Composable
fun FileIcon(icon: ImageVector, tint: Color) = Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
    Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
}

/** Title over a footnote, with the icon: the row's label. */
@Composable
fun FileLabel(icon: ImageVector, tint: Color, title: String, detail: String, badge: String? = null) {
    FileIcon(icon, tint)
    Column(Modifier.padding(start = Space.m), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(title, style = Type.body, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
            if (badge != null) Text(badge, style = Type.caption2.copy(fontWeight = FontWeight.SemiBold), color = p.accent)
        }
        Text(detail, style = Type.footnote, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * One row: tap opens, swipe left deletes (when it may change), touch and hold for Share / Rename / Delete.
 * [first] leaves out the inset separator above it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileRow(e: FileEntry, first: Boolean, changeable: Boolean, onOpen: () -> Unit, onShare: (() -> Unit)?, onRename: (() -> Unit)?, onDelete: () -> Unit,
            icon: ImageVector? = null, badge: String? = null) {
    var menu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val detail = when {
        e.note != null -> e.note
        e.memory -> "MEMORY.md"
        e.isDirectory -> stringResource(R.string.files_folder)
        else -> Formatter.formatShortFileSize(context, e.bytes)
    }
    val title = if (e.memory) stringResource(R.string.memory_title) else if (e.note != null) e.name else folderTitle(e.relative)
    Column {
        if (!first) HorizontalDivider(Modifier.padding(start = 56.dp), thickness = 0.5.dp, color = p.line)
        SwipeDelete(changeable, onDelete) {
            Box {
                Row(
                    Modifier.fillMaxWidth().background(p.surface).combinedClickable(onLongClick = { if (changeable || onShare != null) menu = true }, onClick = onOpen)
                        .heightIn(min = 44.dp).padding(horizontal = Space.l, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (e.intentFile && e.note == null) IntentFileLabel(e, detail)
                    else FileLabel(icon ?: e.icon(), if (icon != null) p.accent else e.tint(), title, detail, badge)
                }
                DropdownMenu(menu, { menu = false }) {
                    onShare?.let { MenuItem(stringResource(R.string.files_share), Icons.Outlined.IosShare) { menu = false; it() } }
                    if (changeable) {
                        onRename?.let { MenuItem(stringResource(R.string.files_rename), Icons.Outlined.Edit) { menu = false; it() } }
                        MenuItem(stringResource(R.string.delete), Icons.Outlined.Delete, destructive = true) { menu = false; onDelete() }
                    }
                }
            }
        }
    }
}

/** iOS swipe to delete: the row slides left over red, and a full swipe deletes (as in Mail, no second dialog). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwipeDelete(enabled: Boolean, onDelete: () -> Unit, content: @Composable () -> Unit) {
    if (!enabled) return content()
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { if (it == SwipeToDismissBoxValue.EndToStart) onDelete(); false })
    SwipeToDismissBox(state, enableDismissFromStartToEnd = false, backgroundContent = {
        Box(Modifier.fillMaxSize().background(p.stop).padding(horizontal = Space.xl), contentAlignment = Alignment.CenterEnd) {
            Icon(Icons.Outlined.Delete, stringResource(R.string.delete), tint = Color.White)
        }
    }) { content() }
}

@Composable
fun MenuItem(title: String, icon: ImageVector, destructive: Boolean = false, onClick: () -> Unit) {
    val c = if (destructive) p.stop else p.ink
    DropdownMenuItem({ Text(title, color = c) }, onClick, trailingIcon = { Icon(icon, null, tint = c) })
}

/** The one ⋯ button of a Files page: make something here, bring a file in, send the folder out, delete it. */
@Composable
fun FilesMenu(newFolder: () -> Unit, newNote: () -> Unit, importFile: () -> Unit, export: () -> Unit, delete: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreHoriz, stringResource(R.string.more), tint = p.accent) }
        DropdownMenu(open, { open = false }) {
            MenuItem(stringResource(R.string.files_new_folder), Icons.Outlined.CreateNewFolder) { open = false; newFolder() }
            MenuItem(stringResource(R.string.files_new_note), Icons.Outlined.EditNote) { open = false; newNote() }
            HorizontalDivider(color = p.line)
            MenuItem(stringResource(R.string.files_import), Icons.Outlined.FileDownload) { open = false; importFile() }
            MenuItem(stringResource(R.string.files_export_folder), Icons.Outlined.IosShare) { open = false; export() }
            if (delete != null) {
                HorizontalDivider(color = p.line)
                MenuItem(stringResource(R.string.files_delete_folder), Icons.Outlined.Delete, destructive = true) { open = false; delete() }
            }
        }
    }
}

/** The iOS search bar under a large title. */
@Composable
fun SearchField(value: String, onChange: (String) -> Unit, placeholder: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs).height(36.dp).clip(RoundedCornerShape(10.dp)).background(p.fill)
            .padding(horizontal = Space.s),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Filled.Search, null, tint = p.muted, modifier = Modifier.size(20.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(placeholder, style = Type.body, color = p.muted, maxLines = 1)
            BasicTextField(value, onChange, singleLine = true, textStyle = Type.body.copy(color = p.ink), cursorBrush = SolidColor(p.accent),
                modifier = Modifier.fillMaxWidth())
        }
    }
}

/** An alert with one text field: name a folder or note, rename, add or edit a memory. */
@Composable
fun FieldDialog(title: String, initial: String, confirm: String, onConfirm: (String) -> Unit, onCancel: () -> Unit,
                message: String? = null, placeholder: String? = null) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onCancel, containerColor = p.surface, titleContentColor = p.ink, textContentColor = p.muted,
        title = { Text(title, style = Type.headline) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                if (message != null) Text(message, style = Type.subheadline)
                OutlinedTextField(text, { text = it }, singleLine = true, placeholder = placeholder?.let { { Text(it) } },
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = p.accent, cursorColor = p.accent))
            }
        },
        confirmButton = { TextButton({ onConfirm(text) }) { Text(confirm, style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = p.accent) } },
        dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel), style = Type.body, color = p.accent) } },
    )
}

/** A title and a line: a notice with OK, or a question with a (red) action and Cancel. */
@Composable
fun MessageDialog(title: String, message: String?, onDismiss: () -> Unit, action: String? = null, onAction: () -> Unit = {}) = AlertDialog(
    onDismissRequest = onDismiss, containerColor = p.surface, titleContentColor = p.ink, textContentColor = p.muted,
    title = { Text(title, style = Type.headline) }, text = message?.let { { Text(it, style = Type.subheadline) } },
    confirmButton = {
        if (action != null) TextButton(onAction) { Text(action, style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = p.stop) }
        else TextButton(onDismiss) { Text(stringResource(R.string.ok), style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = p.accent) }
    },
    dismissButton = if (action != null) ({ TextButton(onDismiss) { Text(stringResource(R.string.cancel), style = Type.body, color = p.accent) } }) else null,
)

@Composable
fun manageMessage(e: ManageError): String = when (e) {
    ManageError.BadName -> stringResource(R.string.files_err_name)
    ManageError.Outside -> stringResource(R.string.files_err_outside)
    ManageError.Taken -> stringResource(R.string.files_err_taken)
    ManageError.AppFile -> stringResource(R.string.files_err_app)
    is ManageError.Failed -> e.reason.ifEmpty { stringResource(R.string.files_err_failed) }
}

/** The share sheet for one file (through the FileProvider, `<applicationId>.files`). */
fun shareFile(context: Context, file: File, email: String? = null, subject: String? = null) {
    val uri = runCatching { FileProvider.getUriForFile(context, context.packageName + ".files", file) }.getOrNull() ?: return
    val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
        ?: if (file.extension.lowercase() in setOf("md", "markdown", "jsonl", "log")) "text/plain" else "application/octet-stream"
    val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(file.name, uri)
    email?.let { send.putExtra(Intent.EXTRA_EMAIL, arrayOf(it)) }
    subject?.let { send.putExtra(Intent.EXTRA_SUBJECT, it) }
    runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
