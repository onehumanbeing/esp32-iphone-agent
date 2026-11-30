// Record me doing it (ios/IPhoneAgent/App/DemoRecorder.swift): after a 5-second countdown the person does the task while
// the app samples the screen (RecordService, MediaProjection on a fresh consent). A screen that stays still 0.35 s is
// kept when it differs from the last kept one, and never while Manina itself shows. Stop works the keyframes out into
// steps (DemoAnalysis, DemoSteps) and writes them as a run to review and save as an intent (DemoRun). An unfinished
// recording (the model failed, the app was killed) stays in recordings/ for retry until it is discarded.
package ai.manina.agent.record

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.act.matchInstalled
import ai.manina.agent.api.ApiError
import ai.manina.agent.capture.ScreenCapture
import ai.manina.agent.capture.Shot
import ai.manina.agent.model.lookers
import ai.manina.agent.ocr.MlKitOcr
import ai.manina.agent.ocr.norm
import ai.manina.agent.run.launcherApps
import ai.manina.agent.service.RecordNotice
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext

enum class RecordPhase { Idle, Countdown, Recording, Stopping, Inferring }

data class RecordState(
    val phase: RecordPhase = RecordPhase.Idle,
    val keyframes: Int = 0,
    /** When the countdown ends (Countdown) or capture began (Recording), System.currentTimeMillis. */
    val since: Long = 0,
    /** Inferring: parts named of all. */
    val done: Int = 0,
    val total: Int = 0,
    val error: String? = null,
    /** A recording waits for Retry or Discard. */
    val pending: Boolean = false,
    /** The run a finished recording became, for the UI to open once. */
    val draftRun: String? = null,
) {
    val busy: Boolean get() = phase != RecordPhase.Idle
}

object DemoRecorder {
    private const val TAG = "Manina"
    const val COUNTDOWN_MS = 5_000L
    /** A screen kept still this long is a step's result. */
    const val STILL_MS = 350L
    /** iOS captureLimit and its 10 minutes / 30 MB: they bound one recording's model cost; reached, it stops and works out what it has. */
    const val MAX_SCREENS = 120
    const val MAX_MS = 600_000L
    const val MAX_BYTES = 30_000_000

    val state = MutableStateFlow(RecordState())
    /** Manina is on screen (MainActivity resumed): its own screens are never kept. */
    @Volatile var appVisible = false
    private var inference: Job? = null

    private fun root(app: App) = File(app.filesDir, "recordings").apply { mkdirs() }
    private fun pointer(app: App) = File(root(app), "pending.txt")
    fun frames(dir: File) = dir.listFiles { f -> f.name.startsWith("k") && f.name.endsWith(".jpg") }.orEmpty().sortedBy { it.name }

    /** The unfinished recording, if any. */
    private fun pending(app: App): File? = runCatching { pointer(app).readText().trim() }.getOrNull()
        ?.takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains("..") }?.let { File(root(app), it) }?.takeIf { it.isDirectory }

    /** At launch: an unfinished recording is offered for retry. */
    fun restore(app: App) {
        val dir = pending(app) ?: return
        if (state.value.phase == RecordPhase.Idle && frames(dir).isNotEmpty() && !state.value.pending) {
            state.value = RecordState(keyframes = frames(dir).size, pending = true, error = app.getString(R.string.rec_unfinished))
        }
    }

    /** A new recording's folder; the countdown starts now. */
    fun begin(app: App): File {
        val dir = File(root(app), UUID.randomUUID().toString()).apply { mkdirs() }
        pointer(app).writeText(dir.name)
        state.value = RecordState(RecordPhase.Countdown, since = System.currentTimeMillis() + COUNTDOWN_MS)
        return dir
    }

    /** The countdown, then keyframes into [dir] until stopped (cancellation), a limit, or capture ending (throws). */
    suspend fun capture(capture: ScreenCapture, dir: File, onKeyframe: (Int) -> Unit) {
        delay(maxOf(0L, state.value.since - System.currentTimeMillis()))
        val started = System.currentTimeMillis()
        state.value = state.value.copy(phase = RecordPhase.Recording, since = started)
        var kept: ByteArray? = null
        var seen: ByteArray? = null
        var candidate: Bitmap? = null
        var candidateGray: ByteArray? = null
        var candidateSince = 0L
        var bytes = 0
        var n = 0
        while (coroutineContext.isActive) {
            if (System.currentTimeMillis() - started >= MAX_MS || n >= MAX_SCREENS || bytes >= MAX_BYTES) return
            val frame = capture.freshFrame(200)
            if (frame != null) {
                val gray = Shot.thumbnail(frame)
                if (seen == null || Shot.changed(seen, gray)) { candidate = frame; candidateGray = gray; candidateSince = System.currentTimeMillis() }
                seen = gray
            }
            val shot = candidate
            val g = candidateGray
            if (shot != null && g != null && System.currentTimeMillis() - candidateSince >= STILL_MS) {
                candidate = null
                if (!appVisible && (kept == null || Shot.changed(kept, g))) {
                    val jpeg = Shot.make(shot, 0).jpeg
                    File(dir, "k%03d.jpg".format(n + 1)).writeBytes(jpeg)
                    kept = g; n++; bytes += jpeg.size
                    state.value = state.value.copy(keyframes = n)
                    onKeyframe(n)
                }
            }
            delay(120)
        }
    }

    /** Capture ended: [error] keeps the screens for retry; [cancelled] discards them; else the steps are worked out. */
    fun finished(app: App, dir: File, cancelled: Boolean, error: String?) {
        when {
            cancelled -> discard(app)
            error != null -> state.value = RecordState(keyframes = frames(dir).size, error = error, pending = frames(dir).isNotEmpty())
                .also { if (!it.pending) discard(app, error) }
            else -> infer(app, dir)
        }
    }

    fun retry(app: App) { pending(app)?.let { infer(app, it) } }

    /** Discard Recording: the screens go and nothing waits for retry. */
    fun discard(app: App, error: String? = null) {
        inference?.cancel()
        pending(app)?.deleteRecursively()
        runCatching { pointer(app).writeText("") }
        state.value = RecordState(error = error)
    }

    fun consumeDraft() { state.value = state.value.copy(draftRun = null) }
    fun dismissError() { state.value = state.value.copy(error = null) }

    private fun infer(app: App, dir: File) {
        if (inference?.isActive == true) return
        inference = app.scope.launch {
            val frames = frames(dir)
            state.value = RecordState(RecordPhase.Inferring, keyframes = frames.size, since = System.currentTimeMillis())
            try {
                if (frames.size < 2) throw IllegalStateException(app.getString(R.string.rec_two_screens))
                val (draft, kept) = draft(app, dir, frames)
                val run = DemoRun.write(app.runs, dir.name, draft, kept, dir.lastModified())
                    ?: throw IllegalStateException("the recording could not be read back")
                dir.deleteRecursively()
                runCatching { pointer(app).writeText("") }
                state.value = RecordState(draftRun = run.id)
                RecordNotice.draftReady(app, run.id, run.steps.size)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "recording: working out the steps failed", e)
                val why = (e as? ApiError)?.let { ai.manina.agent.ui.AppViewModel.describe(app, it) } ?: e.message ?: e.toString()
                state.value = RecordState(keyframes = frames.size, error = why, pending = true)
            }
        }
    }

    /**
     * The keyframes worked out into steps: by the person's own model when there is one, else from what the phone
     * measured (DemoGuess). Blank screens (an app's splash) are left out first; the draft's frames index the rest.
     */
    private suspend fun draft(app: App, dir: File, all: List<File>): Pair<DemoDraft, List<File>> {
        val decoded = all.mapNotNull { f -> BitmapFactory.decodeFile(f.path)?.let { f to Shot.make(it, 0) } }.filterNot { DemoVision.blank(it.second.gray) }
        val frames = decoded.map { it.first }
        val shots = decoded.map { it.second }
        if (shots.size < 2) throw IllegalStateException(app.getString(R.string.rec_two_screens))
        val same = { a: Int, b: Int -> Shot.similar(shots[a].gray, shots[b].gray) }
        val apps = launcherApps(app)
        val labels = apps.values.map { norm(it) }.filter { it.isNotEmpty() }.toSet()
        val lines = MlKitOcr().use { ocr -> shots.map { s -> DemoLine.of(runCatching { ocr.read(s) }.getOrDefault(emptyList()), s.width, s.height, 80) } }
        val changes = (0 until shots.size - 1).map { DemoVision.change(shots[it].gray, shots[it + 1].gray) }
        val model = lookers(app)
        val draft = if (model == null) DemoGuess.guess(changes, DemoGuess.Screens(lines, same) { norm(it) in labels }, words(app)) else {
            val windows = DemoAnalysis.windows(shots.size)
            val steps = mutableListOf<String>()
            windows.forEachIndexed { i, (a, b) ->
                state.value = state.value.copy(done = i, total = windows.size + 1)
                val saved = File(dir, "analysis-$a.txt") // a retry doesn't ask again
                val text = saved.takeIf { it.exists() }?.readText() ?: model.several(DemoAnalysis.PROMPT,
                    DemoAnalysis.question(a + 1, (a until b).map { k -> DemoVision.hint(changes[k], lines[k].take(30)) +
                        if ((0 until k).any { same(it, k + 1) }) ", and the new screen is one seen earlier (a back, or home)" else "" }, (a until b).map { lines[it].take(30) }),
                    (a..b).map { shots[it].base64 }).also { saved.writeText(it) }
                steps += DemoAnalysis.stepLines(text)
            }
            state.value = state.value.copy(done = windows.size, total = windows.size + 1)
            val summary = model.planner.look(DemoAnalysis.SUMMARY_PROMPT, steps.joinToString("\n"), null)
            DemoAnalysis.draft(summary + "\n" + steps.joinToString("\n"), shots.size)
        }
        val reader = DemoSteps.Reader({ lines.getOrNull(it).orEmpty() }, same, { matchInstalled(it, apps) != null })
        val steps = DemoSteps.refine(draft.steps, draft.prompt, shots.lastIndex, reader, app.getString(R.string.rec_g_type))
        if (steps.none { it.name != "note" }) throw IllegalStateException(app.getString(R.string.rec_no_steps))
        return draft.copy(steps = steps) to frames
    }

    /** A guessed draft's words in the person's language. */
    private fun words(app: App) = Words(
        unknown = app.getString(R.string.rec_g_unknown), typeText = app.getString(R.string.rec_g_type),
        title = app.getString(R.string.rec_g_title), sep = app.getString(R.string.rec_g_sep), open = app.getString(R.string.rec_g_open),
        tap = app.getString(R.string.rec_g_tap), home = app.getString(R.string.rec_g_home), back = app.getString(R.string.rec_g_back),
    )
}
