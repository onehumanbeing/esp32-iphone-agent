// Save as Intent (ios/IPhoneAgent/Review/ReviewSheets.swift SaveIntentSheet): name, icon, color, instruction,
// checklist and the reference run, in an iOS-style sheet. Also the icons and tints intents share with iOS: the SF
// Symbols name and the tint name are kept, so a .intent file looks the same on both.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.data.SavedIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.RemoveCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** The icons Save as Intent offers (iOS SaveIntentSheet.icons), by their SF Symbols names. */
val INTENT_ICONS = listOf("bolt.fill", "alarm.fill", "message.fill", "note.text", "gearshape.fill", "cart.fill",
    "music.note", "map.fill", "camera.fill", "envelope.fill", "paintbrush.fill", "star.fill")

/** The closest Material icon for an SF Symbols name. */
fun intentIcon(symbol: String?): ImageVector = when (symbol) {
    "alarm.fill" -> Icons.Filled.Alarm
    "message.fill" -> Icons.AutoMirrored.Filled.Chat
    "note.text" -> Icons.Filled.Description
    "gearshape.fill" -> Icons.Filled.Settings
    "cart.fill" -> Icons.Filled.ShoppingCart
    "music.note" -> Icons.Filled.MusicNote
    "map.fill" -> Icons.Filled.Map
    "camera.fill" -> Icons.Filled.CameraAlt
    "envelope.fill" -> Icons.Filled.Email
    "paintbrush.fill" -> Icons.Filled.Brush
    "star.fill" -> Icons.Filled.Star
    "phone.fill" -> Icons.Filled.Phone
    "paperplane", "paperplane.fill" -> Icons.AutoMirrored.Filled.Send
    "play.rectangle" -> Icons.Filled.SmartDisplay
    else -> Icons.Filled.Bolt
}

/** iOS IntentTint: the names a .intent file uses and their system colors. */
object IntentTints {
    val NAMES = listOf("accent", "red", "pink", "purple", "indigo", "blue", "teal", "green", "yellow", "gray")
    fun color(name: String?, accent: Color): Color = when (name) {
        "red" -> Color(0xFFFF3B30)
        "pink" -> Color(0xFFFF2D55)
        "purple" -> Color(0xFFAF52DE)
        "indigo" -> Color(0xFF5856D6)
        "blue" -> Color(0xFF007AFF)
        "teal" -> Color(0xFF30B0C7)
        "green" -> Color(0xFF34C759)
        "yellow" -> Color(0xFFFFCC00)
        "gray" -> Color(0xFF8E8E93)
        else -> accent
    }
}

@Composable
fun intentTint(name: String?) = IntentTints.color(name, p.accent)

/** An iOS sheet: Cancel on the left, the title, the confirming action on the right, grouped sections below. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(
    title: String, onCancel: () -> Unit, cancel: String? = stringResource(R.string.cancel), confirm: String? = null,
    confirmEnabled: Boolean = true, onConfirm: () -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(onCancel, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = p.grouped,
        dragHandle = null, shape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)) {
        Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = Space.l)) {
            if (cancel != null) Text(cancel, style = Type.body, color = p.accent, modifier = Modifier.align(Alignment.CenterStart).clickable(onClick = onCancel))
            Text(title, style = Type.headline, color = p.ink, maxLines = 1, modifier = Modifier.align(Alignment.Center).padding(horizontal = 72.dp))
            if (confirm != null) Text(confirm, style = Type.headline, color = if (confirmEnabled) p.accent else p.tertiary,
                modifier = Modifier.align(Alignment.CenterEnd).clickable(enabled = confirmEnabled, onClick = onConfirm))
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding(), content = content)
        BottomSpace()
    }
}

/** Name, icon, color, instruction, checklist; [refRun] shown as the reference run. */
@Composable
fun SaveIntentSheet(initial: SavedIntent, isNew: Boolean, refRun: String?, onSave: (SavedIntent) -> Unit, onCancel: () -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var icon by remember { mutableStateOf(initial.symbol) }
    var color by remember { mutableStateOf(initial.color ?: "accent") }
    var prompt by remember { mutableStateOf(initial.prompt) }
    val hints = remember { mutableStateListOf(*initial.hints.toTypedArray()) }
    Sheet(stringResource(if (isNew) R.string.ri_save_as_intent else R.string.ri_save_intent), onCancel, confirm = stringResource(R.string.save),
        confirmEnabled = prompt.isNotBlank(), onConfirm = {
            val p2 = prompt.trim()
            onSave(initial.copy(name = name.trim().ifEmpty { p2.take(30) }, prompt = p2, icon = icon, color = color.takeIf { it != "accent" },
                hints = hints.map { it.trim() }.filter { it.isNotEmpty() }, refRun = refRun ?: initial.refRun))
        }) {
        Section {
            Field(name, { name = it }, stringResource(R.string.ri_name_hint), single = true)
            ListRow {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    INTENT_ICONS.chunked(6).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            row.forEach { s ->
                                Box(Modifier.clip(RoundedCornerShape(7.dp)).clickable { icon = s }) {
                                    SettingsIcon(intentIcon(s), if (icon == s) intentTint(color) else Color(0xFFC7C7CC))
                                }
                            }
                        }
                    }
                }
            }
            ListRow {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    IntentTints.NAMES.forEach { n ->
                        Box(Modifier.size(32.dp).clip(CircleShape).clickable { color = n }
                            .then(if (color == n) Modifier.border(2.dp, p.ink.copy(alpha = 0.7f), CircleShape) else Modifier),
                            contentAlignment = Alignment.Center) {
                            Box(Modifier.size(22.dp).clip(CircleShape).background(intentTint(n)))
                        }
                    }
                }
            }
        }
        Section(stringResource(R.string.ri_instruction)) { Field(prompt, { prompt = it }, stringResource(R.string.ri_instruction_hint), minHeight = 72) }
        ChecklistSection(hints)
        if (refRun != null) Section(stringResource(R.string.ri_reference_run)) {
            ListRow(first = true) {
                Icon(Icons.Filled.SmartDisplay, null, tint = p.accent, modifier = Modifier.size(20.dp))
                Text(refRun, style = Type.body, color = p.ink, maxLines = 1)
            }
        }
    }
}

/** The checklist: one hint per row, remove with ⊖, add at the bottom (iOS ChecklistSection). */
@Composable
fun ChecklistSection(hints: MutableList<String>) {
    Section(stringResource(R.string.ri_checklist), footer = stringResource(R.string.ri_checklist_footer)) {
        hints.forEachIndexed { i, h ->
            ListRow(first = i == 0) {
                Icon(Icons.Filled.RemoveCircle, stringResource(R.string.delete), tint = p.stop,
                    modifier = Modifier.size(22.dp).clip(CircleShape).clickable { hints.removeAt(i) })
                Box(Modifier.weight(1f).heightIn(min = 22.dp)) {
                    if (h.isEmpty()) Text(stringResource(R.string.ri_hint), style = Type.body, color = p.tertiary)
                    androidx.compose.foundation.text.BasicTextField(h, { hints[i] = it }, textStyle = Type.body.copy(color = p.ink),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent), modifier = Modifier.fillMaxWidth())
                }
            }
        }
        ListRow(onClick = { hints.add("") }, first = hints.isEmpty()) {
            Icon(Icons.Filled.AddCircle, null, tint = p.ok, modifier = Modifier.size(22.dp))
            Text(stringResource(R.string.ri_add_hint), style = Type.body, color = p.accent)
        }
    }
}
