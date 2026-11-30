// .intent files on Android: Export (ios/IPhoneAgent/UI/IntentExportSheet.swift) shares one or all intents through
// the share sheet, screenshots off unless switched on; a file opened from another app gets its page
// (UI/IntentFilePage.swift) to pick what to add. One intent can be sent to us too (Send to Developer, SendIntent.kt).
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.data.IntentArchive
import ai.manina.agent.data.SavedIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material3.IconButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Share [list] as one .intent file. */
@Composable
fun IntentExportSheet(vm: AppViewModel, list: List<SavedIntent>, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var screenshots by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    if (sending) return Sheet(stringResource(R.string.sd_title), { sending = false }, cancel = stringResource(R.string.back)) {
        SendIntentContent(vm, list.single())
    }
    val steps = list.flatMap { it.recorded }
    val screens = steps.count { it.frame != null }
    Sheet(stringResource(if (list.size == 1) R.string.ri_export_intent else R.string.ri_export_intents), onClose, cancel = null,
        confirm = stringResource(R.string.setup_done), onConfirm = onClose) {
        Section {
            list.forEachIndexed { i, item ->
                ListRow(first = i == 0) {
                    SettingsIcon(intentIcon(item.icon), intentTint(item.color))
                    Column(Modifier.weight(1f)) {
                        Text(item.name, style = Type.body, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(pluralStringResource(R.plurals.ri_recorded_steps_n, item.recorded.size, item.recorded.size), style = Type.footnote, color = p.muted)
                    }
                }
            }
        }
        Section(footer = stringResource(if (screens == 0) R.string.ri_no_screens else R.string.ri_with_screens)) {
            ListRow(first = true) {
                Text(stringResource(R.string.ri_include_screens), style = Type.body, color = if (screens == 0) p.tertiary else p.ink, modifier = Modifier.weight(1f))
                Switch(screenshots, { screenshots = it }, enabled = screens > 0,
                    colors = SwitchDefaults.colors(checkedTrackColor = p.ok, checkedThumbColor = Color.White, checkedBorderColor = p.ok))
            }
        }
        Section(footer = stringResource(R.string.ri_export_footer, steps.size)) {
            ListRow(onClick = {
                scope.launch {
                    val f = withContext(Dispatchers.IO) { vm.intentFile(list, screenshots) }
                    shareFile(context, f, "application/json")
                }
            }, first = true) {
                Icon(Icons.Filled.IosShare, null, tint = p.accent, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.ri_share_file), style = Type.body, color = p.accent)
            }
        }
        if (list.size == 1) Section(footer = stringResource(R.string.sd_export_footer)) {
            ListRow({ sending = true }, first = true) {
                Icon(Icons.Filled.Email, null, tint = p.accent, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.sd_title), style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
                Chevron()
            }
        }
    }
}

/** A .intent file opened from another app: what each intent does, and Add for those picked (not those that look saved, to start). */
@Composable
fun IntentFileScreen(vm: AppViewModel, file: Route.IntentFile) {
    val items = file.items
    val saved = items.map { IntentArchive.looksSaved(it, vm.intents) }
    var picked by remember(file) { mutableStateOf(items.indices.filter { !saved[it] }.toSet()) }
    var confirming by remember { mutableStateOf(false) }
    val chosen = if (items.size == 1) listOf(0) else picked.sorted()
    fun add() { vm.addIntents(chosen.map { items[it] }); vm.pop() }
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        val context = androidx.compose.ui.platform.LocalContext.current
        TitleBar(file.name, stringResource(R.string.tab_agent), vm::pop) {
            if (items.isNotEmpty()) IconButton(onClick = { // iOS: Share in the toolbar (the same intents, written out again)
                val out = java.io.File(context.cacheDir, "share").apply { mkdirs() }.resolve(file.name.substringBeforeLast('.') + ".intent")
                runCatching { out.writeText(IntentArchive.encode(items)); shareFile(context, out, "application/json") }
            }) { Icon(Icons.Filled.IosShare, stringResource(R.string.files_share), tint = p.accent) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (items.isEmpty()) EmptyState(Mood.Idle, stringResource(R.string.ri_no_intents_in_file))
            items.forEachIndexed { i, item ->
                FileItemSection(item, saved[i], pickable = items.size > 1, picked = i in picked) {
                    picked = if (i in picked) picked - i else picked + i
                }
            }
            if (items.isNotEmpty()) Text(stringResource(R.string.ri_adds_copy), style = Type.footnote, color = p.muted,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.s))
            BottomSpace()
        }
        if (items.isNotEmpty()) BottomBar {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                if (items.size > 1) TintedButton(stringResource(if (picked.size == items.size) R.string.ri_deselect_all else R.string.ri_select_all), null,
                    { picked = if (picked.size == items.size) emptySet() else items.indices.toSet() }, Modifier.weight(1f))
                BigButton(if (items.size == 1) stringResource(R.string.ri_add_to_intents) else stringResource(R.string.ri_add_n_intents, chosen.size),
                    Icons.Filled.Add, { if (chosen.any { saved[it] }) confirming = true else add() }, enabled = chosen.isNotEmpty(), modifier = Modifier.weight(1f))
            }
        }
    }
    if (confirming) ConfirmDialog(stringResource(R.string.ri_maybe_saved), stringResource(R.string.ri_add_anyway),
        onConfirm = { confirming = false; add() }, onCancel = { confirming = false })
}


/** One intent in a .intent file (iOS IntentFileItemSection): glyph, name and pick circle, instruction, checklist, recorded steps and their screens. */
@Composable
private fun FileItemSection(item: IntentArchive.Item, saved: Boolean, pickable: Boolean, picked: Boolean, toggle: () -> Unit) = Section {
    ListRow(onClick = if (pickable) toggle else null, first = true) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(intentTint(item.color)), contentAlignment = Alignment.Center) {
            Icon(intentIcon(item.icon), null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(item.name.ifEmpty { item.prompt.take(30) }, style = Type.headline, color = p.ink)
            if (saved) Text(stringResource(R.string.ri_maybe_saved_short), style = Type.footnote, color = p.muted)
        }
        if (pickable) Icon(if (picked) Icons.Filled.CheckCircle else Icons.Outlined.Circle, null,
            tint = if (picked) p.accent else p.muted, modifier = Modifier.size(26.dp))
    }
    ListRow { Text(item.prompt, style = Type.body, color = p.ink) }
    item.hints.orEmpty().forEach { h ->
        ListRow {
            Icon(Icons.Filled.Checklist, null, tint = p.accent, modifier = Modifier.size(18.dp))
            Text(h, style = Type.subheadline, color = p.ink)
        }
    }
    val steps = item.steps.orEmpty()
    if (steps.isNotEmpty()) {
        ListRow {
            Text(stringResource(R.string.ri_recorded_steps), style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
            Text(steps.size.toString(), style = Type.body, color = p.muted)
        }
        val frames = steps.mapNotNull { it.frame }
        if (frames.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(Space.l),
            horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            frames.forEachIndexed { n, b64 ->
                val bytes = remember(b64) { runCatching { android.util.Base64.decode(b64, android.util.Base64.DEFAULT) }.getOrNull() }
                rememberFrame(bytes)?.let { androidx.compose.foundation.Image(it, stringResource(R.string.ri_step_n, n + 1),
                    Modifier.height(160.dp).clip(RoundedCornerShape(8.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Fit) }
            }
        }
    }
}
