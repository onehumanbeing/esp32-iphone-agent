// An intent's recorded steps as a script (ios/IPhoneAgent/UI/ScriptSection.swift): moves run without the model, AI
// steps hand one part to it, Read / Copy / Ask me add notebook and hand-off steps, and Repeat until runs the steps
// again until a condition holds on screen (run/ScriptRun.kt). Swipe a step left to delete it, right to let AI do it
// (iOS has both under one left swipe).
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.data.RecordedStep
import ai.manina.agent.data.SavedIntent
import ai.manina.agent.run.Replay
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.json.JSONObject

private enum class Adding { Ai, Read, Manual, Until }

/** iOS's Repeat until rounds stepper: 1-20, 5 when unset (run/ScriptRun.DEFAULT_LOOPS). */
private val ROUNDS = 1..20

@Composable
fun ScriptSection(item: SavedIntent, save: (SavedIntent) -> Unit) {
    var adding by remember { mutableStateOf<Adding?>(null) }
    var menu by remember { mutableStateOf(false) }
    fun edit(change: (MutableList<RecordedStep>) -> Unit) = save(item.copy(recorded = item.recorded.toMutableList().also(change)))
    val doThis = "Do this step: " // iOS: English words, the step's title in the app's language
    Section(stringResource(R.string.plan_steps), footer = stringResource(R.string.sc_footer)) {
        item.recorded.forEachIndexed { i, step ->
            val act = Replay.parse(step.action) ?: JSONObject()
            val title = stepTitle(act)
            key(i, step.action) {
                StepRow(act, title, first = i == 0, replayable = act.optString("action") in Replay.REPLAYABLE,
                    onDelete = { edit { it.removeAt(i) } },
                    onLetAi = { edit { it[i] = aiStep(doThis + title) } })
            }
        }
        Box {
            ListRow({ menu = true }, first = item.recorded.isEmpty()) {
                Icon(Icons.Filled.Add, null, tint = p.accent, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.sc_add_step), style = Type.body, color = p.accent)
            }
            DropdownMenu(menu, { menu = false }, containerColor = p.surface) {
                MenuItem(R.string.sc_ai_step, Icons.Filled.AutoAwesome) { menu = false; adding = Adding.Ai }
                MenuItem(R.string.sc_read, Icons.Filled.DocumentScanner) { menu = false; adding = Adding.Read }
                MenuItem(R.string.sc_copy_notebook, Icons.Filled.ContentPaste) { menu = false; edit { it += step(JSONObject().put("action", "write")) } }
                MenuItem(R.string.sc_manual, Icons.Filled.PanTool) { menu = false; adding = Adding.Manual }
            }
        }
        ListRow({ adding = Adding.Until }) {
            Text(stringResource(R.string.sc_repeat_until), style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
            Text(item.until ?: "–", style = Type.body, color = p.muted, maxLines = 1)
        }
        if (item.until != null) ListRow {
            val rounds = item.maxLoops ?: ai.manina.agent.run.ScriptRun.DEFAULT_LOOPS
            Text(stringResource(R.string.sc_at_most, rounds), style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
            Stepper(rounds) { save(item.copy(maxLoops = it)) }
        }
    }
    adding?.let { kind ->
        val (title, hint) = when (kind) {
            Adding.Ai -> R.string.sc_ai_step to R.string.sc_ai_hint
            Adding.Read -> R.string.sc_read to R.string.sc_read_hint
            Adding.Manual -> R.string.sc_manual to R.string.sc_manual_hint
            Adding.Until -> R.string.sc_repeat_until to R.string.sc_until_hint
        }
        TextDialog(stringResource(title), null, if (kind == Adding.Until) item.until.orEmpty() else "", stringResource(hint), stringResource(R.string.save),
            onDone = { t ->
                adding = null
                when (kind) {
                    Adding.Ai -> if (t.isNotEmpty()) edit { it += aiStep(t) }
                    Adding.Read -> edit { it += step(JSONObject().put("action", "read").put("what", t)) }
                    Adding.Manual -> if (t.isNotEmpty()) edit { it += step(JSONObject().put("action", "manual").put("reason", t)) }
                    Adding.Until -> save(item.copy(until = t.ifEmpty { null }))
                }
            }, onCancel = { adding = null })
    }
}

private fun step(action: JSONObject) = RecordedStep(action.toString(), sure = true, frame = null)
private fun aiStep(goal: String) = step(JSONObject().put("action", "ai").put("goal", goal))

/** One step; swiped left it is deleted, right (a move only) it becomes an AI step. */
@Composable
private fun StepRow(act: JSONObject, title: String, first: Boolean, replayable: Boolean, onDelete: () -> Unit, onLetAi: () -> Unit) {
    val state = rememberSwipeToDismissBoxState(confirmValueChange = {
        when (it) {
            SwipeToDismissBoxValue.EndToStart -> onDelete()
            SwipeToDismissBoxValue.StartToEnd -> onLetAi()
            SwipeToDismissBoxValue.Settled -> {}
        }
        false // the row goes back; the list changes under it
    })
    SwipeToDismissBox(state, enableDismissFromStartToEnd = replayable, backgroundContent = {
        val toAi = state.dismissDirection == SwipeToDismissBoxValue.StartToEnd
        Row(Modifier.fillMaxSize().background(if (toAi) Color(0xFFAF52DE) else p.stop).padding(horizontal = Space.l),
            verticalAlignment = Alignment.CenterVertically) {
            if (!toAi) Box(Modifier.weight(1f))
            Icon(if (toAi) Icons.Filled.AutoAwesome else Icons.Filled.Delete, null, tint = Color.White, modifier = Modifier.size(20.dp))
            Text(stringResource(if (toAi) R.string.sc_let_ai else R.string.delete), style = Type.body, color = Color.White,
                modifier = Modifier.padding(start = Space.s))
        }
    }) {
        Box(Modifier.background(p.surface)) {
            ListRow(first = first) {
                Icon(stepSymbol(act.optString("action")), null, tint = p.accent, modifier = Modifier.size(20.dp))
                Text(title, style = Type.body, color = p.ink, maxLines = 2, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MenuItem(text: Int, icon: ImageVector, onClick: () -> Unit) = DropdownMenuItem(
    text = { Text(stringResource(text), style = Type.body, color = p.ink) },
    leadingIcon = { Icon(icon, null, tint = p.ink) }, onClick = onClick)

/** iOS Stepper: − and + in one capsule. */
@Composable
private fun Stepper(value: Int, onChange: (Int) -> Unit) = Row(Modifier.clip(CircleShape).background(p.fill)) {
    IconButton(onClick = { onChange(value - 1) }, enabled = value > ROUNDS.first, modifier = Modifier.size(40.dp, 32.dp)) {
        Icon(Icons.Filled.Remove, "−", tint = if (value > ROUNDS.first) p.ink else p.tertiary)
    }
    IconButton(onClick = { onChange(value + 1) }, enabled = value < ROUNDS.last, modifier = Modifier.size(40.dp, 32.dp)) {
        Icon(Icons.Filled.Add, "+", tint = if (value < ROUNDS.last) p.ink else p.tertiary)
    }
}

/** A recorded step for the person (iOS ScriptSection.describe, StepText.title). */
@Composable
fun stepTitle(a: JSONObject): String {
    fun n(k: String) = a.optDouble(k).takeIf { !it.isNaN() }?.toInt() ?: 0
    return when (a.optString("action")) {
        "ai" -> stringResource(R.string.sc_ai_row, a.optString("goal"))
        "manual" -> stringResource(R.string.sc_you_row, a.optString("reason"))
        "tap" -> stringResource(R.string.st_tap, n("x"), n("y"))
        "swipe" -> stringResource(R.string.st_swipe)
        "path" -> stringResource(R.string.st_path)
        "circle" -> stringResource(R.string.st_circle)
        "type" -> stringResource(R.string.st_type, a.optString("text"))
        "clear" -> stringResource(R.string.st_clear)
        "open" -> stringResource(R.string.st_open, a.optString("app"))
        "key" -> stringResource(R.string.st_key, a.optString("combo"))
        "home" -> stringResource(R.string.st_home)
        "back" -> stringResource(R.string.st_back)
        "wait" -> stringResource(R.string.st_wait)
        "read" -> stringResource(R.string.st_read, a.optString("what"))
        "write" -> stringResource(R.string.sc_copy_notebook)
        "done" -> stringResource(R.string.st_done)
        "note", "progress" -> a.optString("text")
        else -> a.toString()
    }
}

/** iOS StepText.symbol, in Material icons. */
private fun stepSymbol(action: String): ImageVector = when (action) {
    "ai" -> Icons.Filled.AutoAwesome
    "manual" -> Icons.Filled.PanTool
    "tap" -> Icons.Filled.TouchApp
    "swipe", "path", "circle" -> Icons.Filled.Draw
    "type", "clear", "key" -> Icons.Filled.Keyboard
    "open" -> Icons.Filled.Apps
    "home" -> Icons.Filled.Home
    "back" -> Icons.AutoMirrored.Filled.ArrowBack
    "wait" -> Icons.Filled.HourglassEmpty
    "done" -> Icons.Filled.CheckCircle
    "note", "progress" -> Icons.Filled.ChatBubbleOutline
    "read" -> Icons.Filled.DocumentScanner
    "write" -> Icons.Filled.ContentPaste
    else -> Icons.Filled.Warning
}
