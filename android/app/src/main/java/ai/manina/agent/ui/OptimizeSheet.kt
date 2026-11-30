// Optimize with AI (ios/IPhoneAgent/Review/ReviewSheets.swift OptimizeSheet): the run's steps and the person's marks
// go to a model, which writes a clearer instruction and checklist, shown before and after. Accept opens Save as
// Intent with them. Manina AI Free sends it to a job on the gateway, as iOS (an enrolled install, freeOptimizer);
// with neither, the sheet says so and links to Settings › Model.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.api.ApiError
import ai.manina.agent.data.DraftStep
import ai.manina.agent.data.Optimizer
import ai.manina.agent.model.freeOptimizer
import ai.manina.agent.model.generalModel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** [prompt] and [hints]: what the intent says now; [onAccept] gets the improved ones. */
@Composable
fun OptimizeSheet(vm: AppViewModel, prompt: String, hints: List<String>, status: String, steps: List<DraftStep>,
                  onAccept: (String, List<String>) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val model = remember { (context.applicationContext as App).let { generalModel(it) ?: freeOptimizer(it) } }
    var result by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        if (model == null) return@LaunchedEffect
        failure = null
        try {
            val reply = withContext(Dispatchers.IO) { model.ask(Optimizer.PROMPT, Optimizer.input(prompt, hints, outcome(status).name.lowercase(), steps)) }
            result = Optimizer.parse(reply) ?: throw IllegalStateException(context.getString(R.string.opt_no_prompt))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            failure = if (e is ApiError) AppViewModel.describe(context, e) else e.message.orEmpty()
        }
    }
    Sheet(stringResource(R.string.opt_title), onClose, cancel = stringResource(R.string.opt_keep), confirm = stringResource(R.string.opt_accept),
        confirmEnabled = result != null, onConfirm = { result?.let { onAccept(it.first, it.second) } }) {
        val r = result
        val f = failure
        when {
            model == null -> Message(Mood.Idle, stringResource(R.string.opt_failed), stringResource(R.string.opt_no_model)) {
                TintedButton(stringResource(R.string.opt_open_model), Icons.Filled.Settings, { onClose(); vm.push(Route.Settings(SettingsPage.Model)) })
            }
            r != null -> {
                Section(stringResource(R.string.opt_before)) { Words(prompt, hints, muted = true) }
                Section(stringResource(R.string.opt_after)) { Words(r.first, r.second, muted = false) }
            }
            f != null -> Message(Mood.Failure, stringResource(R.string.opt_failed), f) {
                TintedButton(stringResource(R.string.fw_try_again), Icons.Filled.Refresh, { attempt++ })
            }
            else -> Message(Mood.Thinking, stringResource(R.string.opt_learning, Optimizer.corrections(steps)), stringResource(R.string.opt_reading))
        }
    }
}

@Composable
private fun Message(mood: Mood, title: String, text: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.m)) {
        AgentFace(mood, Modifier.size(width = 96.dp, height = 108.dp))
        Text(title, style = Type.headline, color = p.ink, textAlign = TextAlign.Center)
        Text(text, style = Type.subheadline, color = p.muted, textAlign = TextAlign.Center)
        action?.invoke()
    }
}

@Composable
private fun Words(prompt: String, hints: List<String>, muted: Boolean) {
    val c = if (muted) p.muted else p.ink
    ListRow(first = true) { Text(prompt, style = Type.body, color = c) }
    hints.forEach { h ->
        ListRow {
            Icon(Icons.Filled.CheckCircle, null, tint = if (muted) p.muted else p.ok, modifier = Modifier.size(18.dp))
            Text(h, style = Type.subheadline, color = c, modifier = Modifier.weight(1f))
        }
    }
}
