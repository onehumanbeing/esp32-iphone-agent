// A finished run, step by step (ios/IPhoneAgent/Review/ReviewView.swift): the step's screenshot with its tap drawn
// on it (swipe between steps), the step card with its timing, Correct / Wrong, Correct this step (a tap-to-fix point
// and a note, FixSheet), Re-run from here and Delete step, the timeline and the player; Steps / Video when the run has
// a video (debug builds, RunVideo). The median step and where the time went sit under the title. Marks are kept in
// the run folder (RunReview). The run can be saved as an intent, run again or exported. Optimize with AI proposes a
// clearer instruction and checklist (OptimizeSheet); Wrong undoes what the intent learned from the run. Continue
// starts a follow-up run linked to this one (FollowUp). Imported runs are replay only. Left out from iOS: Insert a
// step, Continue from here (the run loop can't resume). In demo mode Optimize and Save as Intent are hidden.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.act.planLines
import ai.manina.agent.data.DraftStep
import ai.manina.agent.data.RunReview
import ai.manina.agent.data.SavedIntent
import ai.manina.agent.data.SavedRun
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Forward5
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.runtime.collectAsState
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ReviewActions(
    val report: (ReportTarget) -> Unit,
    /** Start [goal] again (with [steps], one per line); [intent]: the saved intent it runs for. */
    val runAgain: (goal: String, steps: String, intent: SavedIntent?) -> Unit,
    /** Continue this run with the person's follow-up ("" = the same goal again). */
    val continueRun: (followUp: String) -> Unit = {},
    /** Stop the run this review shows while it is still going. */
    val stop: () -> Unit = {},
)

@Composable
/** [openSave]: New Intent › Save last run: Save as Intent opens at once, for a new intent. */
fun ReviewScreen(vm: AppViewModel, given: SavedRun, a: ReviewActions, openSave: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The run going on shows its steps as they come (read-only); once it ends, its run.json is read again, since the
    // copy handed in can be the one saved when it began.
    val live by ai.manina.agent.service.TaskBus.run.collectAsState()
    val liveSteps = RunReview.liveSteps(given, live)
    val going = liveSteps != null
    val run = remember(given.id, given.status, given.steps.size, going) {
        if (going) given else vm.getApplication<ai.manina.agent.App>().runs.get(given.id) ?: given
    }
    val steps = remember(run.id, run.status, run.steps.size, liveSteps?.size) { mutableStateListOf(*(liveSteps ?: RunReview.load(run)).toTypedArray()) }
    var index by remember(run.id) { mutableIntStateOf(if (going) maxOf(0, steps.lastIndex) else 0) }
    LaunchedEffect(steps.size) { if (going && index >= steps.size - 2) index = maxOf(0, steps.lastIndex) } // on the newest step: follow it
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1f) }
    var blur by remember { mutableStateOf(vm.blurScreens) }
    var revealed by remember(run.id) { mutableStateOf(false) }
    val demo = (androidx.compose.ui.platform.LocalContext.current.applicationContext as ai.manina.agent.App).demo // demo frames aren't private
    var more by remember { mutableStateOf(false) }
    var showPlan by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(openSave) }
    var correcting by remember { mutableStateOf<Int?>(null) }
    var optimizing by remember { mutableStateOf(false) }
    var optimized by remember(run.id) { mutableStateOf<Pair<String, List<String>>?>(null) }
    val video = remember(run.id) { run.video }
    var showVideo by remember(run.id) { mutableStateOf(false) }
    var videoTime by remember(run.id) { mutableDoubleStateOf(steps.firstOrNull()?.step?.t ?: video.firstOrNull()?.second ?: 0.0) }
    val videoMode = showVideo && video.isNotEmpty()
    val intent = run.intent?.let { vm.intent(it) }
    val readOnly = run.imported || going
    val d = steps.getOrNull(index)
    val summary = AppViewModel.describe(context, run.status, run.message, run.steps.size)
    fun save() = RunReview.save(run, steps)
    fun edit(i: Int, f: (DraftStep) -> DraftStep) { steps[i] = f(steps[i]); save() }
    LaunchedEffect(playing, speed, videoMode) {
        if (videoMode) { // a clock at real time (times the speed); the frame and the step follow it
            val end = video.last().second
            var last = System.nanoTime()
            while (playing && videoTime < end) {
                delay(66)
                val now = System.nanoTime()
                videoTime = minOf(end, videoTime + (now - last) / 1e9 * speed)
                last = now
            }
            playing = false
            return@LaunchedEffect
        }
        while (playing) {
            delay((1200 / speed).toLong())
            if (index >= steps.lastIndex) playing = false else index++
        }
    }
    LaunchedEffect(showVideo) { playing = false }
    LaunchedEffect(videoTime) { // the step follows the video
        if (!videoMode) return@LaunchedEffect
        steps.indexOfLast { (it.step.t ?: 0.0) <= videoTime }.takeIf { it >= 0 && it != index }?.let { index = it }
    }
    // a step picked in the Steps view: the video opens at it (in the Video view the step follows the clock instead)
    LaunchedEffect(index) { if (!videoMode) steps.getOrNull(index)?.step?.t?.let { videoTime = it } }
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        TitleBar(run.goal.lineSequence().firstOrNull().orEmpty().ifBlank { stringResource(R.string.untitled_run) }, stringResource(R.string.tab_runs), vm::pop) {
            IconButton(onClick = { a.report(ReportTarget(run.id, run.goal, null, summary)) }) {
                Icon(Icons.Filled.Flag, stringResource(R.string.report), tint = p.accent)
            }
            Box {
                IconButton(onClick = { more = true }) { Icon(Icons.Filled.MoreHoriz, stringResource(R.string.more), tint = p.accent) }
                DropdownMenu(more, { more = false }, containerColor = p.surface) {
                    MenuItem(stringResource(R.string.ri_export_trace), Icons.Filled.IosShare) {
                        more = false
                        scope.launch { runCatching { vm.exportTrace(run) }.onSuccess { shareFile(context, it, "application/zip") } }
                    }
                    if (run.plan.isNotBlank()) MenuItem(stringResource(R.string.show_plan), Icons.Filled.FormatListNumbered) { more = false; showPlan = true }
                    MenuItem(stringResource(R.string.ri_blur_screens), if (blur) Icons.Filled.VisibilityOff else Icons.Filled.Visibility) {
                        more = false; blur = !blur; vm.blurScreens = blur
                    }
                    MenuItem(stringResource(R.string.delete_run), Icons.Filled.Delete, destructive = true) { more = false; deleting = true }
                }
            }
        }
        Subtitle(run)
        timingSummary(steps.map { it.step })?.let { (median, parts) -> // two whole lines, as iOS
            Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl).padding(bottom = Space.xs), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(median, style = Type.caption2, color = p.muted, maxLines = 1)
                Text(parts, style = Type.caption2, color = p.muted, maxLines = 1)
            }
        }
        if (going) StillRunning(a.stop)
        RunLinks(vm, run)
        if (outcome(run.status) == Outcome.Failed && !readOnly) Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.s),
            verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Icon(Icons.Filled.Warning, null, tint = p.warning, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.could_not_finish), style = Type.headline, color = p.ink)
            }
            Text(summary, style = Type.subheadline, color = p.ink)
        }
        if (run.status == "done" && run.answer.isNotEmpty()) ResultCard(run.answer)
        if (d == null) {
            Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center) {
                val failed = outcome(run.status) == Outcome.Failed && !readOnly // the reason is shown above
                EmptyState(Mood.Idle, stringResource(if (going) R.string.no_steps_yet else if (failed) R.string.no_steps_failed else R.string.no_steps),
                    run.plan.ifBlank { null })
            }
        } else {
            if (video.isNotEmpty()) ViewPicker(showVideo) { showVideo = it }
            if (videoMode) {
                RunVideoView(video, videoTime, stepLine(d.step), Modifier.weight(1f))
                VideoScrubber(video.first().second, video.last().second, videoTime) { playing = false; videoTime = it }
                Controls(index, steps.size, playing, speed, onSpeed = { speed = it },
                    onPrev = { playing = false; videoTime = maxOf(video.first().second, videoTime - 5) },
                    onNext = { playing = false; videoTime = minOf(video.last().second, videoTime + 5) },
                    onPlay = { if (!playing && videoTime >= video.last().second) videoTime = video.first().second; playing = !playing }, video = true)
            } else {
                StepPager(run, steps, index, hidden = blur && !revealed && !demo, onReveal = { revealed = true }, onIndex = { index = it; playing = false },
                    modifier = Modifier.weight(1f))
                val startFrom = stringResource(R.string.ri_start_from, stepLine(d.step))
                val next = steps.indices.firstOrNull { it > index && steps[it].uncertain } ?: steps.indices.firstOrNull { it < index && steps[it].uncertain }
                StepCard(d, readOnly, StepCardActions(
                    mark = { ok ->
                        val wasWrong = d.verdict == false
                        edit(index) { it.copy(verdict = if (it.verdict == ok) null else ok, uncertain = false) }
                        if (!ok && !wasWrong) correcting = index // Wrong opens the correction at once, as on iOS
                        if (!ok && !wasWrong) vm.runWrong(run.id) // what was learned from this run is undone (iOS runVerdict)
                    },
                    correct = { correcting = index },
                    rerun = { a.runAgain((intent?.goal() ?: run.goal) + "\n\n" + startFrom, "", null) },
                    delete = {
                        steps.removeAt(index); save()
                        index = index.coerceAtMost(maxOf(0, steps.lastIndex))
                    },
                    report = { a.report(ReportTarget(run.id, run.goal, d.step.n, "${d.step.op} ${d.step.text} ${d.step.value}".trim())) },
                    nextUnsure = next?.let { { index = it; playing = false } },
                ))
                ReviewTimeline(steps, index) { index = it; playing = false }
                Controls(index, steps.size, playing, speed, onSpeed = { speed = it },
                    onPrev = { playing = false; if (index > 0) index-- },
                    onNext = { playing = false; if (index < steps.lastIndex) index++ },
                    onPlay = { if (!playing && index >= steps.lastIndex) index = 0; playing = !playing })
            }
        }
        if (!readOnly && !going) BottomBar {
            // iOS: Retry for a run that failed or was stopped; a finished one has none (its Continue line goes on from it)
            if (run.status != "done") BigButton(stringResource(R.string.ri_retry), Icons.Filled.Refresh, {
                if (intent != null) a.runAgain(intent.goal(), intent.steps, intent) else a.runAgain(run.goal, "", null)
            })
            // demo mode: no AI call (Optimize) and nothing saved among the person's intents
            if (!vm.demo) Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                TintedButton(stringResource(R.string.opt_title), Icons.Filled.AutoAwesome, { optimizing = true }, Modifier.weight(1f))
                TintedButton(stringResource(if (intent == null) R.string.ri_save_as_intent else R.string.ri_save_intent),
                    if (intent == null) Icons.Filled.BookmarkBorder else Icons.Filled.Bookmark, { saving = true }, Modifier.weight(1f))
            }
            ContinueLine(run.goal, a.continueRun)
        }
    }
    if (showPlan) PlanDialog(run.plan, onReport = { showPlan = false; a.report(ReportTarget(run.id, run.goal, null, run.plan)) }) { showPlan = false }
    if (deleting) ConfirmDialog(stringResource(R.string.delete_run_confirm), stringResource(R.string.delete_run),
        onConfirm = { deleting = false; vm.pop(); vm.deleteRun(run.id) }, onCancel = { deleting = false })
    correcting?.let { i ->
        val s = steps.getOrNull(i)
        if (s == null) correcting = null else FixSheet(run, s, onSave = { point, note ->
            correcting = null
            edit(i) { it.copy(fix = point, note = note, verdict = if (point != null || note.isNotEmpty()) false else it.verdict, uncertain = false) }
        }, onCancel = { correcting = null })
    }
    if (optimizing) OptimizeSheet(vm, intent?.prompt ?: run.goal, intent?.hints.orEmpty(), run.status, steps.toList(),
        onAccept = { pr, h -> optimizing = false; optimized = pr to h; saving = true }, onClose = { optimizing = false })
    if (saving) {
        // The person's notes join the checklist (iOS ReviewDraft.intent), and the plan becomes the steps.
        val notes = steps.mapNotNull { fixLine(it) }
        val demo = ai.manina.agent.record.DemoRun.isDemo(run)
        val target = if (openSave) null else intent
        // a recording: its reviewed steps become the recorded steps (DemoRun.intent), not a plan
        val base = target ?: SavedIntent(name = if (demo) run.message else "", prompt = run.goal, steps = if (demo) "" else planLines(run.plan).joinToString("\n"))
        val initial = optimized?.let { (pr, h) -> base.copy(prompt = pr, hints = h) } ?: base.copy(hints = base.hints + notes.filter { it !in base.hints })
        SaveIntentSheet(initial, isNew = target == null, refRun = run.id, onSave = { picked ->
            saving = false
            val folder = vm.getApplication<ai.manina.agent.App>().intents.folder(picked.id)
            val item = if (demo && folder != null) ai.manina.agent.record.DemoRun.intent(picked, run, steps.toList(), folder) else picked
            vm.saveIntent(item)
            vm.pop()
            vm.tab = Tab.Agent
            vm.push(Route.Intent(item.id))
        }, onCancel = { saving = false })
    }
}

/** The run is still going (iOS ReviewView): a spinner, where it goes on, and Stop. */
@Composable
private fun StillRunning(stop: () -> Unit) {
    var stopping by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(Space.l), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s)) {
        androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), color = p.muted, strokeWidth = 2.dp)
        Text(stringResource(R.string.ri_still_running), style = Type.subheadline, color = p.ink, textAlign = TextAlign.Center)
        TintedButton(stringResource(if (stopping) R.string.stopping else R.string.stop), Icons.Filled.Stop, { stopping = true; stop() },
            enabled = !stopping)
    }
}

/** Imported, a demonstration, or the outcome, under the title (iOS subtitle). */
@Composable
private fun Subtitle(run: SavedRun) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.xl).padding(bottom = Space.xs), horizontalArrangement = Arrangement.Center) {
        if (run.imported) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(Icons.Filled.Download, null, tint = p.muted, modifier = Modifier.size(15.dp))
            Text(stringResource(R.string.ri_imported), style = Type.footnote, color = p.muted)
        } else if (ai.manina.agent.record.DemoRun.isDemo(run)) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(Icons.Filled.RadioButtonChecked, null, tint = p.muted, modifier = Modifier.size(15.dp))
            Text(stringResource(R.string.ri_demo_subtitle), style = Type.footnote, color = p.muted)
        } else OutcomeLabel(outcome(run.status))
    }
}

@Composable
private fun Controls(index: Int, count: Int, playing: Boolean, speed: Float, onSpeed: (Float) -> Unit, onPrev: () -> Unit, onNext: () -> Unit, onPlay: () -> Unit,
                     video: Boolean = false) {
    var menu by remember { mutableStateOf(false) }
    fun label(s: Float) = if (s == 0.5f) "0.5×" else if (s == 2f) "2×" else "1×"
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Box {
            Box(Modifier.width(52.dp).height(32.dp).clip(CircleShape).background(p.surface).clickable { menu = true }, contentAlignment = Alignment.Center) {
                Text(label(speed), style = Type.subheadline.copy(fontWeight = FontWeight.SemiBold), color = p.accent)
            }
            DropdownMenu(menu, { menu = false }, containerColor = p.surface) {
                listOf(0.5f, 1f, 2f).forEach { s ->
                    MenuItem(label(s), if (s == speed) Icons.Filled.PlayArrow else null) { menu = false; onSpeed(s) }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (video) IconButton(onClick = onPrev) { Icon(Icons.Filled.Replay5, stringResource(R.string.rv_back_5), tint = p.accent) }
        else IconButton(onClick = onPrev, enabled = index > 0) {
            Icon(Icons.Filled.SkipPrevious, stringResource(R.string.previous_step), tint = if (index > 0) p.accent else p.tertiary)
        }
        IconButton(onClick = onPlay, modifier = Modifier.padding(horizontal = Space.m).size(52.dp)) {
            Icon(if (playing) Icons.Filled.PauseCircle else Icons.Filled.PlayCircle, stringResource(if (playing) R.string.pause else R.string.play),
                tint = p.accent, modifier = Modifier.size(48.dp))
        }
        if (video) IconButton(onClick = onNext) { Icon(Icons.Filled.Forward5, stringResource(R.string.rv_forward_5), tint = p.accent) }
        else IconButton(onClick = onNext, enabled = index < count - 1) {
            Icon(Icons.Filled.SkipNext, stringResource(R.string.next_step), tint = if (index < count - 1) p.accent else p.tertiary)
        }
        Spacer(Modifier.weight(1f))
        Text("${index + 1}/$count", style = Type.subheadline, color = p.muted, textAlign = TextAlign.Center, modifier = Modifier.width(52.dp))
    }
}

/** The steps' screenshots side by side: swipe left or right to move between steps (iOS TabView pages). */
@Composable
private fun StepPager(run: SavedRun, steps: List<DraftStep>, index: Int, hidden: Boolean, onReveal: () -> Unit, onIndex: (Int) -> Unit, modifier: Modifier) {
    val pager = androidx.compose.foundation.pager.rememberPagerState(initialPage = index) { steps.size }
    LaunchedEffect(index) { if (pager.currentPage != index && index in steps.indices) pager.animateScrollToPage(index) }
    val now by androidx.compose.runtime.rememberUpdatedState(index)
    val pick by androidx.compose.runtime.rememberUpdatedState(onIndex)
    LaunchedEffect(pager) {
        androidx.compose.runtime.snapshotFlow { pager.settledPage }.collect { if (it != now && it in steps.indices) pick(it) }
    }
    androidx.compose.foundation.pager.HorizontalPager(pager, modifier.fillMaxWidth(), key = { i -> "${run.id}:$i:${steps.getOrNull(i)?.step?.n}" }) { i ->
        steps.getOrNull(i)?.let { StepMedia(run, it, hidden, onReveal, Modifier.fillMaxSize(), active = i == index) }
    }
}

/** A step's correction as a checklist line (iOS ReviewDraft.intent): its right spot, else its note. */
@Composable
private fun fixLine(d: DraftStep): String? {
    if (d.uncertain) return null
    val fix = d.fix ?: return d.note.ifEmpty { null }
    return "For ${stepLine(d.step)}, use screen position ${fix.first}, ${fix.second} (0–1000). ${d.note}".trim()
}
