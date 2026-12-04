// Settings › Model › Tools (iOS UI/ToolsView.swift): what the agent may look up before or while it acts (model/Tools.kt).
// Web Search runs on the person's own Exa key; more tools come from a handsy-tools.json file, the same as on iOS. iOS's
// swipe actions (Key, Delete) are a tap on the row here, opening the key and Remove.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.model.ToolSpec
import ai.manina.agent.model.ToolStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.Locale

/** "Tools · 2 on", the row on the Model page. */
@Composable
fun ToolsRow(vm: AppViewModel) {
    val store = ToolStore.of((LocalContext.current.applicationContext as App).store)
    Section {
        SettingsRow(stringResource(R.string.tools), Icons.Filled.Extension, SettingsColors.Gray, stringResource(R.string.tools_on, store.active.size),
            first = true, beta = true, onClick = { vm.push(Route.Settings(SettingsPage.Tools)) })
    }
}

@Composable
fun ToolsScreen(vm: AppViewModel, a: SettingsActions) {
    val context = LocalContext.current
    val store = remember { ToolStore.of((context.applicationContext as App).store) }
    var revision by remember { mutableIntStateOf(0) } // the store isn't observable: bumped after each change
    var editing by remember { mutableStateOf<ToolSpec?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
        problem = when (if (text == null) ToolStore.Problem.NotToolFile else store.add(text)) {
            null -> null
            ToolStore.Problem.NotToolFile -> context.getString(R.string.tools_not_file)
            ToolStore.Problem.BadId -> context.getString(R.string.tools_bad_id)
            ToolStore.Problem.NotHttps -> context.getString(R.string.tools_not_https)
        }
        revision++
    }
    SubPage(stringResource(R.string.tools), vm::pop, back = stringResource(R.string.m_model), beta = true) {
        val enabled = revision.let { store.enabled } // read here so the page recomposes after a change
        Section(footer = stringResource(R.string.tools_footer)) {
            store.all.forEachIndexed { i, t ->
                ToolRow(t, store.usable(t), t.id in enabled, i == 0, { on -> store.set(t.id, on); revision++ }) { editing = t }
            }
        }
        Section {
            ActionRow(stringResource(R.string.tools_import), first = true, icon = Icons.Filled.Download) {
                importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            }
            if (store.imported.isNotEmpty()) ActionRow(stringResource(R.string.tools_export), icon = Icons.Filled.Upload) {
                val dir = File(context.cacheDir, "share/tools").apply { deleteRecursively(); mkdirs() }
                shareFile(context, File(dir, ToolStore.FILE_NAME).apply { writeText(store.export()) })
            }
        }
        Text(stringResource(R.string.tools_how), style = Type.footnote, color = p.accent,
            modifier = Modifier.padding(horizontal = Space.xxl).clip(RoundedCornerShape(4.dp)).clickable {
                a.openUrl(if (Locale.getDefault().language == "zh") "https://manina.ai/zh/docs/tools?from=app" else "https://manina.ai/docs/tools?from=app")
            })
    }
    editing?.let { t -> ToolDialog(t, store, onClose = { editing = null; revision++ }) }
    problem?.let { Alert(stringResource(R.string.tools_cant_import), { problem = null }, stringResource(R.string.ok), { problem = null }, dismiss = null,
        text = { Text(it, style = Type.subheadline) }) }
}

/** One tool: what it is, whether it can run (its key), on or off. Tapping opens its key (and Remove for an imported one). */
@Composable
private fun ToolRow(t: ToolSpec, usable: Boolean, on: Boolean, first: Boolean, onChange: (Boolean) -> Unit, edit: () -> Unit) =
    ListRow(if (t.needsKey || t.builtin == null) edit else null, first) {
        SettingsIcon(if (t.builtin == "exa") Icons.Filled.Language else Icons.Filled.Extension, if (t.builtin == "exa") SettingsColors.Blue else SettingsColors.Purple)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(t.title, style = Type.body, color = p.ink)
            Text(stringResource(when {
                !usable -> R.string.tools_no_key
                t.builtin == null -> R.string.tools_imported
                else -> R.string.tools_own_key
            }), style = Type.footnote, color = p.muted)
        }
        Switch(on, onChange, colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White, checkedTrackColor = p.ok, checkedBorderColor = p.ok,
            uncheckedThumbColor = Color.White, uncheckedTrackColor = p.fill, uncheckedBorderColor = p.fill,
        ))
    }

/** A tool's own API key (SecureStore), and Remove for an imported tool. */
@Composable
private fun ToolDialog(t: ToolSpec, store: ToolStore, onClose: () -> Unit) {
    var key by remember { mutableStateOf(store.key(t.id)) }
    val imported = t.builtin == null
    Alert(t.title, onClose, stringResource(R.string.save), {
        if (t.needsKey) { store.setKey(t.id, key); if (key.isNotBlank()) store.set(t.id, true) }
        onClose()
    }, dismiss = stringResource(if (imported) R.string.tools_remove else R.string.cancel),
        onDismissButton = if (imported) ({ store.remove(t.id); onClose() }) else null, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t.about, style = Type.subheadline)
                if (t.needsKey) {
                    OutlinedTextField(key, { key = it }, singleLine = true, label = { Text(stringResource(R.string.m_api_key)) },
                        visualTransformation = PasswordVisualTransformation(), colors = fieldColors())
                    Text(stringResource(R.string.tools_key_footer, t.host), style = Type.footnote, color = p.muted)
                }
            }
        })
}
