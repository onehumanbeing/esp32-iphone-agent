// The Agent tab (ios/IPhoneAgent/UI/HomeView.swift): the character, what is ready, the run in progress or the last
// one, the task, saved intents, and Start pinned at the bottom.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.data.IntentArchive
import ai.manina.agent.data.IntentStore
import ai.manina.agent.data.SavedIntent
import ai.manina.agent.run.Instruction
import ai.manina.agent.run.RunState
import ai.manina.agent.record.DemoRecorder
import ai.manina.agent.record.RecordPhase
import ai.manina.agent.service.TaskBus
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

class HomeActions(
    val start: (goal: String, steps: String, noBoard: Boolean) -> Unit,
    val stop: () -> Unit,
    val next: () -> Unit,
    val report: (ReportTarget) -> Unit,
    /** ▶ on a saved intent: its instruction and checklist, its steps, the run linked to it. */
    val startIntent: (SavedIntent) -> Unit,
    val answer: (String) -> Unit = {},
    val steer: (String) -> Unit = {},
    val pause: () -> Unit = {},
    /** Continue a finished run [runId] with the person's follow-up ("" = the same goal again). */
    val continueRun: (runId: String, followUp: String) -> Unit = { _, _ -> },
    /** Record me doing it (capture consent next), and its Stop / Cancel. */
    val record: () -> Unit = {},
    val stopRecording: () -> Unit = {},
    val cancelRecording: () -> Unit = {},
)

/** The first thing missing before a run, and what fixes it. */
data class Blocker(val text: Int, val fix: () -> Unit)

fun blocker(vm: AppViewModel, guide: Boolean = false): Blocker? = when {
    vm.demo -> null // nothing is needed for the scripted run
    !vm.disclosureAccepted -> Blocker(R.string.blocker_disclosure) { vm.push(Route.Setup(SetupPage.Welcome, true)) }
    // Your own model (Settings › Model) needs no Manina sign-in, nor Manina AI Free on an enrolled install.
    vm.credentials == null && !vm.freeEnrolled && !ai.manina.agent.model.ModelSettings.of((vm.getApplication<ai.manina.agent.App>()).store).ownModelReady ->
        if (ai.manina.agent.BuildConfig.ACCOUNTS) Blocker(R.string.blocker_sign_in) { vm.push(Route.Setup(SetupPage.Account, true)) }
        else Blocker(R.string.blocker_model) { vm.push(Route.Settings(SettingsPage.Model)) }
    needsAiConsent(vm) -> Blocker(R.string.blocker_ai_consent) { vm.push(Route.Settings(SettingsPage.Model)) }
    guide -> null
    vm.boardAddress == null -> Blocker(R.string.blocker_board) { vm.push(Route.Setup(SetupPage.Board, true)) }
    !vm.hidPresent -> Blocker(R.string.input_missing) { vm.push(Route.Setup(SetupPage.Board, true)) }
    vm.needsCalibration -> Blocker(R.string.blocker_calibrate) { vm.push(Route.Calibrate) }
    else -> null
}

/** A run on the person's own provider, whose host hasn't had their yes to screenshots and the task (AIConsent). */
fun needsAiConsent(vm: AppViewModel): Boolean {
    val store = vm.getApplication<ai.manina.agent.App>().store
    val m = ai.manina.agent.model.ModelSettings.of(store)
    return m.provider != ai.manina.agent.model.Provider.Manina && m.isConfigured(m.provider) &&
        !ai.manina.agent.model.AIConsent.of(store).granted(m.baseUrl())
}

@Composable
fun HomeScreen(vm: AppViewModel, run: RunState?, instruction: Instruction, instructionText: String, a: HomeActions) {
    val running = run?.status == "running"
    var editing by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val name = vm.agentName ?: stringResource(R.string.agent_name)
    val block = blocker(vm)
    val last = if (run == null) vm.runs.firstOrNull() else null
    val rec by DemoRecorder.state.collectAsState()
    var recordSheet by remember { mutableStateOf(false) }
    LaunchedEffect(rec.draftRun) { rec.draftRun?.let { DemoRecorder.consumeDraft(); vm.reloadRuns(); vm.push(Route.Review(it)) } }
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        TitleBar(name) {
            IconButton(onClick = { renaming = true }) {
                Icon(Icons.Filled.Edit, stringResource(R.string.rename_agent_a11y, name), tint = p.muted, modifier = Modifier.size(18.dp))
            }
            if (!vm.demo) RecordButton(rec.phase == RecordPhase.Recording || rec.phase == RecordPhase.Countdown, enabled = !rec.busy) { vm.reloadRuns(); recordSheet = true }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Hero(vm, run, block, editing, instruction, name)
            DemoBanner(vm)
            if (vm.miuiPopupsOff && vm.boardAddress != null && !running) MiuiPopupsHint()
            if (vm.popupsAsk && vm.boardAddress != null && !running && !vm.miuiAsked) MiuiPopupsAsk(vm)
            else if (vm.boardAddress != null && !running && !vm.keyboardTipShown) KeyboardTip(vm)
            vm.notice?.let { Notice(it, vm.noticeOk) }
            if (rec.busy || rec.error != null) {
                val app = vm.getApplication<ai.manina.agent.App>()
                RecordingPanel(rec, retry = { DemoRecorder.retry(app) }, discard = { DemoRecorder.discard(app) }, dismiss = DemoRecorder::dismissError)
            }
            if (running && run!!.help.isNotEmpty()) HelpPanel(run, run.steps.count { it.n > 0 }, a.answer)
            if (run != null) LiveSection(vm, run, running, instruction, instructionText, a)
            else if (last != null) LastRunSection(vm, last, a)
            TaskSection(vm, running, onFocus = { editing = it }, onSave = { naming = true })
            if (!vm.demo) IntentSection(vm, enabled = block == null && !running && !rec.busy, run = a.startIntent)
            Spacer(Modifier.heightIn(min = Space.l))
        }
        if (rec.phase == RecordPhase.Countdown || rec.phase == RecordPhase.Recording) RecordingControls(rec, a.stopRecording, a.cancelRecording)
        else BottomBar {
            when {
                running -> Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    if (instruction.kind.isEmpty()) TintedButton(
                        stringResource(if (run!!.paused) R.string.resume else R.string.pause),
                        if (run.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, a.pause, modifier = Modifier.weight(1f),
                    )
                    BigButton(stringResource(R.string.stop), Icons.Filled.Stop, a.stop, tint = p.stop, modifier = Modifier.weight(1f))
                }
                else -> {
                    val ready = vm.goal.isNotBlank() && block == null && !rec.busy
                    val guideOnly = blocker(vm, guide = true) == null && !rec.busy
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        BigButton(stringResource(R.string.start), Icons.Filled.PlayArrow, { a.start(vm.goal.trim(), "", false) },
                            enabled = ready, modifier = Modifier.weight(1f))
                        if ((vm.boardAddress == null || !vm.hidPresent) && !vm.demo) TintedButton(stringResource(R.string.without_board), Icons.Filled.PanTool,
                            { a.start(vm.goal.trim(), "", true) }, enabled = guideOnly && vm.goal.isNotBlank(), modifier = Modifier.weight(1f))
                    }
                    if (block != null) Row(
                        Modifier.clickable(onClick = block.fix).padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        Icon(Icons.Filled.ErrorOutline, null, tint = p.warning, modifier = Modifier.size(15.dp))
                        Text(stringResource(block.text), style = Type.footnote, color = p.warning)
                    }
                }
            }
        }
    }
    if (recordSheet) RecordSheet(vm, rec, running, record = a.record, saveRun = { vm.push(Route.Review(it, save = true)) }) { recordSheet = false }
    if (renaming) RenameAgentDialog(name, onSave = { renaming = false; vm.renameAgent(it) }, onCancel = { renaming = false })
    if (naming) SaveIntentDialog(onSave = { name ->
        naming = false
        vm.saveIntent(SavedIntent(name = name.ifBlank { vm.goal.take(30) }, prompt = vm.goal.trim()))
    }, onCancel = { naming = false })
}

/** "0:42": how long the model hasn't answered, counted on each second. */
@Composable
private fun waitedFor(since: Long): String {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    val s = ((now - since) / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Hero(vm: AppViewModel, run: RunState?, block: Blocker?, editing: Boolean, instruction: Instruction, name: String) {
    val running = run?.status == "running"
    val mood = when {
        editing -> Mood.Listening
        running && run!!.steps.isEmpty() -> Mood.Thinking
        running -> Mood.Acting
        run != null && outcome(run.status) == Outcome.Done -> Mood.Success
        run != null && outcome(run.status) == Outcome.Failed -> Mood.Failure
        vm.boardAddress == null && !vm.demo -> Mood.Sleeping
        else -> Mood.Idle
    }
    val greeting = when {
        running && instruction.kind.isNotEmpty() -> R.string.greet_help
        running && run!!.help.isNotEmpty() -> R.string.greet_help
        running && run!!.paused -> R.string.greet_paused
        running -> R.string.greet_working
        run != null && outcome(run.status) == Outcome.Done -> R.string.greet_done
        run != null && outcome(run.status) == Outcome.Failed -> if (run.steps.none { it.n > 0 }) R.string.greet_failed_no_steps else R.string.greet_failed
        vm.demo -> R.string.demo_greet
        vm.boardAddress == null && vm.credentials != null -> R.string.greet_no_board
        block != null -> R.string.greet_setup
        else -> null
    }
    Column(Modifier.fillMaxWidth().padding(top = Space.s, bottom = Space.s), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.m)) {
        UpdateBanners(vm, busy = running)
        AgentFace(mood, Modifier.size(width = 128.dp, height = 143.dp))
        val since = run?.waitingSince?.takeIf { running && it > 0 && run.help.isEmpty() && !run.paused }
        Text(if (since != null) stringResource(R.string.greet_waiting_model, waitedFor(since)) else if (greeting != null) stringResource(greeting) else stringResource(R.string.greet_hello_named, name), style = Type.subheadline, color = p.muted, textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = Space.xl))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(horizontal = Space.l)) {
            // iOS StatusChips order: Board, Screen Recording, (Mouse,) Pointer, Model. Android reads the board's input only
            // while connected, so there is no Mouse chip; the pointer needs calibrating in mouse mode only.
            StatusChip(stringResource(R.string.chip_board), Icons.Filled.Bluetooth, vm.boardAddress != null || vm.demo) {
                vm.push(Route.Setup(SetupPage.Board, true))
            }
            // Sharing starts with a task (Android asks then), so between runs this chip is not a fault (iOS).
            StatusChip(stringResource(R.string.chip_screen_recording), Icons.Filled.RadioButtonChecked, true) { vm.tab = Tab.Settings }
            if (vm.boardAddress != null && vm.pointerMode == "mouse" && !vm.demo) StatusChip(stringResource(R.string.chip_pointer), Icons.Filled.Mouse,
                vm.mouseCal != null) { vm.push(Route.Calibrate) }
            val signedOut = block?.text == R.string.blocker_sign_in || block?.text == R.string.blocker_model
            StatusChip(stringResource(R.string.chip_model), Icons.Filled.Psychology, (!signedOut && !needsAiConsent(vm)) || vm.demo) {
                if (signedOut && ai.manina.agent.BuildConfig.ACCOUNTS) vm.push(Route.Setup(SetupPage.Account, true)) else vm.push(Route.Settings(SettingsPage.Model))
            }
        }
        if (vm.boardAddress == null && !vm.demo && !running) DemoOffer(vm)
    }
}

/** A problem worth a line: plain warning text, no card. */
@Composable
fun Notice(text: String, ok: Boolean = false) = Row(Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.xs),
    horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    Icon(if (ok) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline, null, tint = if (ok) p.ok else p.warning, modifier = Modifier.size(17.dp).padding(top = 1.dp))
    Text(text, style = Type.footnote, color = p.muted)
}

/** Xiaomi only: a tap opens MIUI's permission page for this app (the run still works without it, slower). */
@Composable
private fun MiuiPopupsHint() {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().clickable { ai.manina.agent.run.BackgroundStart.openPermissions(context) }
        .padding(horizontal = Space.xl, vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Icon(Icons.Filled.ErrorOutline, null, tint = p.warning, modifier = Modifier.size(17.dp).padding(top = 1.dp))
        Text(stringResource(R.string.miui_popups_off), style = Type.footnote, color = p.accent)
    }
}

/**
 * Once after pairing, on a skin that can block opens from the background (Xiaomi while it is off; ColorOS, vivo):
 * ask for the permission up front rather than learning mid-run that opens are blocked.
 */
@Composable
private fun MiuiPopupsAsk(vm: AppViewModel) {
    val context = LocalContext.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { vm.markMiuiAsked() }, containerColor = p.surface, titleContentColor = p.ink, textContentColor = p.muted,
        title = { Text(stringResource(R.string.miui_popups_ask_title), style = Type.headline) },
        text = {
            val xiaomi = ai.manina.agent.run.BackgroundStart.skin() == ai.manina.agent.run.BackgroundStart.Skin.MIUI
            Text(stringResource(if (xiaomi) R.string.miui_popups_ask else R.string.popups_ask), style = Type.subheadline)
        },
        confirmButton = {
            androidx.compose.material3.TextButton({ vm.markMiuiAsked(); ai.manina.agent.run.BackgroundStart.openPermissions(context) }) {
                Text(stringResource(R.string.miui_popups_ask_open), style = Type.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = p.accent)
            }
        },
        dismissButton = { androidx.compose.material3.TextButton({ vm.markMiuiAsked() }) { Text(stringResource(R.string.miui_popups_ask_later), style = Type.body, color = p.accent) } },
    )
}

@Composable
private fun LiveSection(vm: AppViewModel, run: RunState, running: Boolean, instruction: Instruction, instructionText: String, a: HomeActions) {
    val context = LocalContext.current
    val summary = AppViewModel.describe(context, run)
    val lastStep = run.steps.lastOrNull { it.n > 0 && it.action != "done" } // the status line says done
    val frame = rememberFrame(lastStep?.let { TaskBus.shots[it.n] })
    Section(stringResource(if (running) R.string.now else R.string.last_run), trailing = {
        RunOptions(
            report = { a.report(ReportTarget(run.id, run.goal, lastStep?.n, lastStep?.let { "${it.op} ${it.text} ${it.value}".trim() } ?: summary)) },
            delete = if (running) null else ({ TaskBus.run.value = null; vm.deleteRun(run.id) }),
        )
    }) {
        Row(Modifier.fillMaxWidth().clickable { vm.push(Route.Review(run.id)) }.padding(Space.m), // during the run too: its steps so far
            horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            Thumb(frame, Modifier.size(width = 64.dp, height = 138.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(run.goal, style = Type.headline, color = p.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (lastStep != null) Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Icon(stepIcon(lastStep.action), null, tint = p.muted, modifier = Modifier.size(17.dp).padding(top = 2.dp))
                    Text(stepLine(lastStep), style = Type.subheadline, color = p.muted, maxLines = 3)
                }
                if (running) {
                    LinearProgressIndicator({ (run.steps.size / 100f).coerceIn(0f, 1f) }, Modifier.fillMaxWidth(), color = p.accent, trackColor = p.fill)
                    Text(stringResource(R.string.step_n, run.steps.size), style = Type.caption, color = p.muted)
                } else {
                    OutcomeLabel(outcome(run.status))
                    if (run.status != "done") Text(summary, style = Type.footnote, color = p.muted)
                }
            }
        }
        if (running && instruction.kind.isNotEmpty()) ListRow {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.guide_title), style = Type.caption, color = p.muted)
                Text(instructionText, style = Type.headline, color = p.ink)
                Text(stringResource(R.string.guide_help), style = Type.footnote, color = p.muted)
            }
            Box(Modifier.width(120.dp)) { BigButton(stringResource(R.string.next), Icons.Filled.SkipNext, a.next) }
        }
        if (running && instruction.kind.isEmpty() && run.help.isEmpty()) SteerRow(a.steer)
        if (!running) ContinueRow(run.goal) { a.continueRun(run.id, it) }
    }
    if (run.status == "done" && run.answer.isNotEmpty()) ResultCard(run.answer)
}

@Composable
private fun LastRunSection(vm: AppViewModel, run: ai.manina.agent.data.SavedRun, a: HomeActions) {
    val cover = rememberFrame(run.cover, maxSide = 400)
    Section(stringResource(R.string.last_run), trailing = {
        RunOptions(report = { a.report(ReportTarget(run.id, run.goal, null, run.goal)) }, delete = { vm.deleteRun(run.id) })
    }) {
        Row(Modifier.fillMaxWidth().clickable { vm.push(Route.Review(run.id)) }.padding(Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            Thumb(cover, Modifier.size(width = 64.dp, height = 138.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(run.goal.ifBlank { stringResource(R.string.untitled_run) }, style = Type.headline, color = p.ink, maxLines = 2)
                run.steps.lastOrNull { it.action != "done" }?.let { s ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                        Icon(stepIcon(s.action), null, tint = p.muted, modifier = Modifier.size(17.dp).padding(top = 2.dp))
                        Text(stepLine(s), style = Type.subheadline, color = p.muted, maxLines = 3)
                    }
                }
                OutcomeLabel(outcome(run.status))
                Text(relativeTime(run.startedAt), style = Type.caption, color = p.muted)
            }
        }
        if (!run.imported) ContinueRow(run.goal) { a.continueRun(run.id, it) }
    }
    if (run.status == "done" && run.answer.isNotEmpty()) ResultCard(run.answer)
}

@Composable
private fun TaskSection(vm: AppViewModel, running: Boolean, onFocus: (Boolean) -> Unit, onSave: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val zh = Locale.getDefault().language == "zh"
    Section(stringResource(R.string.task), trailing = {
        Box {
            Row(Modifier.clickable { menu = true }.padding(horizontal = Space.xs, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                Icon(Icons.Filled.AutoAwesome, null, tint = p.accent, modifier = Modifier.size(14.dp))
                Text(stringResource(R.string.examples), style = Type.footnote, color = p.accent)
            }
            DropdownMenu(menu, { menu = false }) {
                (if (zh) IntentStore.EXAMPLES_ZH else IntentStore.EXAMPLES_EN).forEach { (name, prompt) ->
                    DropdownMenuItem({ Text(name) }, onClick = { vm.goal = prompt; menu = false })
                }
            }
        }
    }) {
        Box(Modifier.fillMaxWidth().heightIn(min = 88.dp).padding(horizontal = Space.l, vertical = 11.dp)) {
            if (vm.goal.isEmpty()) Text(stringResource(R.string.task_hint), style = Type.body, color = p.tertiary)
            BasicTextField(vm.goal, { vm.goal = it }, enabled = !running, textStyle = Type.body.copy(color = p.ink),
                cursorBrush = SolidColor(p.accent), modifier = Modifier.fillMaxWidth().onFocusChanged { onFocus(it.isFocused) })
        }
        if (vm.goal.isNotBlank() && !running && !vm.demo) ListRow(onSave) {
            Icon(Icons.Filled.BookmarkBorder, null, tint = p.accent, modifier = Modifier.size(20.dp))
            Text(stringResource(R.string.save_as_intent), style = Type.body, color = p.accent)
        }
    }
}

/** Phone-number-like runs (7+ digits) keep their first 3 and last 2 digits in list subtitles (iOS IntentStore.maskingNumbers). */
fun maskingNumbers(text: String): String = Regex("""\+?\d[\d \-]{5,}\d""").replace(text) { m ->
    val digits = m.value.filter { it.isDigit() }
    if (digits.length < 7) m.value
    else (if (m.value.startsWith("+")) "+" else "") + digits.take(3) + "•".repeat(digits.length - 5) + digits.takeLast(2)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun IntentSection(vm: AppViewModel, enabled: Boolean, run: (SavedIntent) -> Unit) {
    var menuFor by remember { mutableStateOf<String?>(null) }
    var more by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importIntents(uri) }
    Section(stringResource(R.string.my_intents), footer = stringResource(R.string.intents_footer), trailing = {
        Box {
            IconButton(onClick = { more = true }, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Filled.MoreHoriz, stringResource(R.string.ri_import_export_intents), tint = p.accent, modifier = Modifier.size(20.dp))
            }
            DropdownMenu(more, { more = false }, containerColor = p.surface) {
                MenuItem(stringResource(R.string.ri_import), Icons.Filled.Download) {
                    more = false
                    importer.launch(arrayOf("application/json", "application/octet-stream", IntentArchive.MIME))
                }
                MenuItem(stringResource(R.string.ri_export_all), Icons.Filled.IosShare, enabled = vm.intents.isNotEmpty()) { more = false; exporting = true }
            }
        }
    }) {
        vm.intents.forEachIndexed { i, item ->
            SwipeDelete({ vm.deleteIntent(item.id) }) {
                Box {
                    Column(Modifier.combinedClickable(onLongClick = { menuFor = item.id }) { vm.push(Route.Intent(item.id)) }) {
                        ListRow(first = i == 0) {
                            SettingsIcon(intentIcon(item.icon), intentTint(item.color))
                            Column(Modifier.weight(1f)) {
                                Text(item.name, style = Type.body, color = p.ink, maxLines = 1)
                                Text(maskingNumbers(item.prompt), style = Type.caption, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { if (enabled) run(item) }, modifier = Modifier.size(36.dp).alpha(if (enabled) 1f else 0.35f)) {
                                Icon(Icons.Filled.PlayCircle, stringResource(R.string.run_intent, item.name), tint = p.accent, modifier = Modifier.size(30.dp))
                            }
                        }
                    }
                    DropdownMenu(menuFor == item.id, { menuFor = null }, containerColor = p.surface) {
                        MenuItem(stringResource(R.string.edit_as_task), Icons.Filled.Edit) { vm.goal = item.prompt; menuFor = null }
                        MenuItem(stringResource(R.string.delete), Icons.Filled.Delete, destructive = true) { vm.deleteIntent(item.id); menuFor = null }
                    }
                }
            }
        }
        if (vm.intents.isEmpty()) ListRow(first = true) {
            Icon(Icons.Filled.RadioButtonChecked, null, tint = p.muted, modifier = Modifier.size(20.dp))
            Text(stringResource(R.string.intents_empty), style = Type.body, color = p.muted)
        }
    }
    if (exporting) IntentExportSheet(vm, vm.intents) { exporting = false }
}

/** The Now / Last run header's ellipsis (iOS "Last run options": Delete run), plus Android's Report. */
@Composable
private fun RunOptions(report: () -> Unit, delete: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(28.dp)) {
            Icon(Icons.Filled.MoreHoriz, stringResource(R.string.last_run_options), tint = p.muted, modifier = Modifier.size(20.dp))
        }
        DropdownMenu(open, { open = false }, containerColor = p.surface) {
            MenuItem(stringResource(R.string.report), Icons.Filled.Flag) { open = false; report() }
            if (delete != null) MenuItem(stringResource(R.string.delete_run), Icons.Filled.Delete, destructive = true) { open = false; delete() }
        }
    }
}

/**
 * Once, on Home after pairing, while the Manina keyboard is off in Android: the board types with the phone's own
 * keyboard, and the Manina keyboard is offered for exact text in any language. Never asked in a run.
 */
@Composable
private fun KeyboardTip(vm: AppViewModel) {
    val context = LocalContext.current
    val on = androidx.compose.runtime.remember { ai.manina.agent.keyboard.ManinaKeyboard(context).installed() }
    if (on) { androidx.compose.runtime.LaunchedEffect(Unit) { vm.markKeyboardTip() }; return }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { vm.markKeyboardTip() }, containerColor = p.surface, titleContentColor = p.ink, textContentColor = p.muted,
        title = { Text(stringResource(R.string.kb_tip_title), style = Type.headline) },
        text = { Text(stringResource(R.string.kb_tip), style = Type.subheadline) },
        confirmButton = {
            androidx.compose.material3.TextButton({ vm.markKeyboardTip(); vm.push(Route.Settings(SettingsPage.Keyboard)) }) {
                Text(stringResource(R.string.kb_tip_open), style = Type.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = p.accent)
            }
        },
        dismissButton = { androidx.compose.material3.TextButton({ vm.markKeyboardTip() }) { Text(stringResource(R.string.miui_popups_ask_later), style = Type.body, color = p.accent) } },
    )
}
