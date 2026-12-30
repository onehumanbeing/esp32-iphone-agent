// The task's foreground service: runs only while a task the person started is going, with a persistent notification
// and a Stop action. Holds the screen-capture token granted for this task (never reused) and the board link; both
// end with the task. Stops at once, without retrying, when capture stops (lock screen, status-bar chip), the board
// disconnects, or a frame is black (FLAG_SECURE).
package ai.manina.agent.service

import ai.manina.agent.App
import ai.manina.agent.BuildConfig
import ai.manina.agent.MainActivity
import ai.manina.agent.R
import ai.manina.agent.board.AbsPointer
import ai.manina.agent.board.BleBoard
import ai.manina.agent.board.Boards
import ai.manina.agent.board.BoardLink
import ai.manina.agent.board.BoardPicker
import ai.manina.agent.board.MousePointer
import ai.manina.agent.board.PointerMode
import ai.manina.agent.board.PointerModes
import ai.manina.agent.capture.ScreenCapture
import ai.manina.agent.run.BoardPhone
import ai.manina.agent.run.GuidePhone
import ai.manina.agent.run.Instruction
import ai.manina.agent.run.Phone
import ai.manina.agent.run.RunLoop
import ai.manina.agent.run.RunState
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CancellationException
import ai.manina.agent.board.BoardError
import ai.manina.agent.board.HidCommands
import ai.manina.agent.board.Pairing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** The current or last run, for the UI. */
object TaskBus {
    val run = MutableStateFlow<RunState?>(null)
    /** Without a board: what the person should do now (kind "" = nothing). */
    val instruction = MutableStateFlow(Instruction("", ""))
    val next = Channel<Unit>(Channel.CONFLATED)
    /** Words added mid-run (iOS steer), the help panel's answer, and pause. */
    val steer = Channel<String>(Channel.UNLIMITED)
    val answer = Channel<String>(Channel.CONFLATED)
    val paused = MutableStateFlow(false)
    /** This run's frames by step number, for a report that includes the screenshot. */
    val shots = ConcurrentHashMap<Int, ByteArray>()
}

class TaskService : Service() {
    companion object {
        private const val TAG = "Manina"
        private const val CHANNEL = RunNotices.CHANNEL
        private const val CHANNEL_GUIDE = RunNotices.CHANNEL_GUIDE
        private const val ID_RUNNING = 1
        private const val ID_JEV = 5 // 2 finished, 3 health (RunNotices), 4 recording ready
        private const val ID_RESHARE = 7
        const val ACTION_RESHARE = "ai.manina.agent.RESHARE"
        const val EXTRA_GOAL = "goal"
        const val EXTRA_NO_BOARD = "no_board"
        const val EXTRA_STEPS = "steps"
        const val EXTRA_INTENT = "intent"
        const val EXTRA_PREVIOUS = "previous"
        private const val EXTRA_RESUME = "resume"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val ACTION_STOP = "ai.manina.agent.STOP"
        const val ACTION_NEXT = "ai.manina.agent.NEXT"
        const val ACTION_PAUSE = "ai.manina.agent.PAUSE"
        private const val UNATTENDED_WAIT_MS = 120_000L
        const val ACTION_ANSWER = "ai.manina.agent.ANSWER"
        const val EXTRA_ANSWER = "answer"

        fun start(context: Context, goal: String, steps: String, noBoard: Boolean, resultCode: Int, data: Intent, intent: String? = null,
                  previous: String? = null, resume: String? = null) {
            val i = Intent(context, TaskService::class.java).putExtra(EXTRA_GOAL, goal).putExtra(EXTRA_NO_BOARD, noBoard)
                .putExtra(EXTRA_STEPS, steps).putExtra(EXTRA_INTENT, intent).putExtra(EXTRA_PREVIOUS, previous).putExtra(EXTRA_RESUME, resume)
                .putExtra(EXTRA_RESULT_CODE, resultCode).putExtra(EXTRA_RESULT_DATA, data)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }

        /** The person shared the screen again after it stopped mid-task: the run goes on with this consent. */
        fun reshare(context: Context, resultCode: Int, data: Intent) {
            val i = Intent(context, TaskService::class.java).setAction(ACTION_RESHARE)
                .putExtra(EXTRA_RESULT_CODE, resultCode).putExtra(EXTRA_RESULT_DATA, data)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, TaskService::class.java).setAction(ACTION_STOP))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var goal = ""
    private var noBoard = false
    private var steps = ""
    /** The saved intent this run is for, kept in the run (its stats and last runs). */
    private var intentId: String? = null
    /** The run this one continues (FollowUp). */
    private var previous: String? = null
    private var startedAt = 0L
    /** Why the run was cancelled from outside the loop: board, capture (else the person's Stop). */
    @Volatile private var cause = ""
    private var loop: RunLoop? = null
    @Volatile private var capture: ScreenCapture? = null
    /** Unattended: how long a stopped share may wait for the person before the run ends blind. */
    private var shareTimeout: Job? = null
    private var health: HealthWatch? = null

    /** Steps in the last run.json written; -1 before the run's first save. */
    private var savedSteps = -1
    private var savedPlan = ""
    private var canRecover = false
    private var savedChange: Boolean? = null
    private var sentAt = -1
    private var observed = false
    private var restoring: ai.manina.agent.data.InterruptedRun? = null
    private var free = false

    /**
     * A step or the end, as the loop sees it. run.json follows each new step and the end before the UI hears of it,
     * so Runs and a reopened run show the steps so far (and a run killed mid-way keeps them); finished() adds the result.
     */
    private fun publish(s: RunState) {
        val changed = s.steps.lastOrNull()?.changed
        if (s.steps.size != savedSteps || s.plan != savedPlan || s.status != "running" || changed != savedChange) {
            savedChange = changed
            savedPlan = s.plan
            savedSteps = s.steps.size
            if (s.status != "running") {
                (application as App).trial.finishing(s)
                (application as App).realRuns.clearCheckpoint()
            }
            val saved = (application as App).runs.save(s, startedAt, noBoard, intentId, previous)
            canRecover = saved
            if (!saved) (application as App).realRuns.clearCheckpoint()
            else if (s.status == "running") acknowledge(s)
            (application as App).trial.progress(s.steps.size) // the step count a lease left mid-run is given back with
        }
        TaskBus.run.value = s
        ai.manina.agent.entry.AgentWidget.update(this)
    }

    /** Pause holds the run before its next step; the notification and the run card both toggle it. */
    fun setPaused(p: Boolean) {
        TaskBus.paused.value = p
        loop?.setPaused(p)
        if (job != null) notifyRunning(getString(if (p) R.string.notif_paused else R.string.notif_running))
    }

    private fun notifyRunning(title: String, help: Boolean = false) {
        getSystemService(NotificationManager::class.java)?.notify(ID_RUNNING, notification(title, goal, help = help))
    }

    /** Retire the write-ahead marker only once both a newer frame and a saved step exist. */
    private fun acknowledge(state: RunState) {
        if (sentAt >= 0 && observed && state.steps.size > sentAt) {
            (application as App).realRuns.checkpoint(state.id, free)
            sentAt = -1
        }
    }

    private val control = object : ai.manina.agent.run.RunControl {
        override fun delivery(pending: String) {
            if (!canRecover) return
            val state = loop?.state ?: return
            if (pending.isEmpty()) {
                observed = true
                acknowledge(state)
            } else {
                sentAt = state.steps.size
                observed = false
                (application as App).realRuns.checkpoint(state.id, free, pending)
            }
        }

        override suspend fun gate(): Boolean {
            val held = health?.gate() == true
            if (!TaskBus.paused.value) return held
            TaskBus.paused.first { !it }
            return true
        }
        override fun steering(): List<String> = generateSequence { TaskBus.steer.tryReceive().getOrNull() }.toList()
        override suspend fun recover(e: Exception): Boolean {
            if (noBoard || e !is ai.manina.agent.board.BoardError || e.unavailable || e.uncertain) return false
            val app = application as App
            val screen = capture ?: return false
            notifyRunning(getString(R.string.recover_title))
            val back = recovery.reconnect {
                activeBoard = null
                activeBoard = connectBoard(app, app.board, screen)
                screen.refresh()
            }
            if (back) notifyRunning(getString(R.string.notif_running))
            return back
        }

        override suspend fun help(reason: String, takingOver: Boolean): String {
            while (TaskBus.answer.tryReceive().isSuccess) Unit // an answer from before doesn't count
            val confirm = reason.startsWith(RunLoop.CONFIRM)
            val title = when {
                takingOver -> getString(R.string.help_taking_over)
                confirm -> getString(R.string.confirm_title, reason.substringAfter(RunLoop.CONFIRM).substringAfter(":"))
                reason.startsWith(RunLoop.APP_LIMIT) -> getString(R.string.help_app_limit_title)
                else -> getString(R.string.help_title)
            }
            notifyRunning(title, help = true)
            // Unattended (iOS RunPolicy): nobody may be there, so a question waits 2 minutes; then a confirm is a no
            // and anything else ends the run, as if the person had said so.
            val unattended = (application as App).settings.unattended
            val answer = if (unattended) withTimeoutOrNull(UNATTENDED_WAIT_MS) { TaskBus.answer.receive() } ?: if (confirm) "skip" else "stop"
            else TaskBus.answer.receive()
            notifyRunning(getString(R.string.notif_running))
            return answer
        }
    }
    private val tracer by lazy { Tracer(if (BuildConfig.DEBUG) getExternalFilesDir("traces") else null) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { (application as App).realRuns.clearCheckpoint(); job?.cancel() ?: stopSelf(); return START_NOT_STICKY }
            ACTION_NEXT -> { TaskBus.next.trySend(Unit); return START_NOT_STICKY }
            ACTION_PAUSE -> { setPaused(!TaskBus.paused.value); return START_NOT_STICKY }
            ACTION_ANSWER -> { TaskBus.answer.trySend(intent.getStringExtra(EXTRA_ANSWER) ?: "resume"); return START_NOT_STICKY }
            ACTION_RESHARE -> { reshare(intent); return START_NOT_STICKY }
        }
        val g = intent?.getStringExtra(EXTRA_GOAL)
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (g == null || data == null || job != null) return START_NOT_STICKY
        val resumeId = intent.getStringExtra(EXTRA_RESUME)
        restoring = (application as App).interrupted
        if (restoring?.run?.id != resumeId) { stopSelf(); return START_NOT_STICKY }
        ShareService.stop(this, ShareService.BUSY_TASK) // the app wins: the CLI's screen share ends first
        goal = g
        noBoard = intent.getBooleanExtra(EXTRA_NO_BOARD, false)
        steps = intent.getStringExtra(EXTRA_STEPS).orEmpty()
        intentId = intent.getStringExtra(EXTRA_INTENT)
        previous = intent.getStringExtra(EXTRA_PREVIOUS)
        startedAt = restoring?.run?.startedAt ?: System.currentTimeMillis()
        savedPlan = ""
        savedChange = null
        sentAt = -1
        observed = false
        savedSteps = -1
        channels()
        val n = notification(getString(R.string.notif_running), goal)
        if (Build.VERSION.SDK_INT >= 29) {
            val type = if (noBoard) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            startForeground(ID_RUNNING, n, type)
        } else startForeground(ID_RUNNING, n)
        val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        job = scope.launch { runTask(code, data) }
        return START_NOT_STICKY
    }

    private suspend fun runTask(code: Int, data: Intent) {
        val app = application as App
        val projection = (getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data)
        val capture = projection?.let { ScreenCapture(this, it) }
        val board = app.board
        recovery = ai.manina.agent.run.Recovery()
        var phone: Phone? = null
        val ocr = capture?.let { c ->
            runCatching { ai.manina.agent.ocr.MlKitOcr { c.original(it) } }.getOrNull()
        }
        var final: RunState? = null
        var video: kotlinx.coroutines.Job? = null
        TaskBus.shots.clear()
        try {
            if (capture == null) throw IllegalStateException("screen capture wasn't allowed")
            this.capture = capture
            capture.allowReshare = true
            capture.onStop = ::shareStopped
            capture.start()
            phone = if (noBoard) guidePhone(capture) else boardPhone(app, board, capture)
            val nm = getSystemService(NotificationManager::class.java)
            health = HealthWatch(this, app.settings.unattended, notify = { text, urgent -> nm?.notify(RunNotices.ID_HEALTH, RunNotices.health(this, text, urgent)) },
                clear = { RunNotices.cancel(this, RunNotices.ID_HEALTH) })
            var runId = ""
            TaskBus.paused.value = false
            while (TaskBus.steer.tryReceive().isSuccess) Unit
            val context = ai.manina.agent.data.FollowUp.context(ai.manina.agent.data.FollowUp.chain(previous, app.runs::get))
            val intent = intentId?.let { id -> app.intents.list().firstOrNull { it.id == id } }
            val cached = AfterRun.cachedPlan(app, AfterRun.owner(intent, goal), steps)
            val lookers = ai.manina.agent.model.lookers(app) // RECORD runs: own model only
            val brain = ai.manina.agent.model.brainFor(app, ::jevNotice)
            free = brain is ai.manina.agent.model.TrialBrain
            val interrupted = restoring
            if (interrupted != null) {
                check(interrupted.free == free && interrupted.run.goal == goal && interrupted.run.noBoard == noBoard)
                // Check the saved lease before any input.
                (brain as? ai.manina.agent.model.TrialBrain)?.resume(interrupted.run.id)
                capture.refresh()
            }
            val repeat = AfterRun.flowFor(app, brain, goal, steps, intent, interrupted != null)
            val loop = RunLoop(brain, phone, goal, steps, restored = interrupted?.state(), pending = interrupted?.pending.orEmpty(),
                learned = repeat.learned, learnable = repeat.learnable, learnedEnd = repeat.end,
                update = ::publish, trace = { n, s ->
                TaskBus.shots[n] = s.jpeg
                app.runs.frame(runId, n, s.jpeg)
                tracer.frame(n, s.jpeg)
            }, control = control, askMode = app.settings.askMode,
                memory = ai.manina.agent.files.MemoryStore.promptSection(app.memory.recall(goal)), context = context, ocr = ocr, saveResult = ::saveListResult,
                notes = ai.manina.agent.files.RunMemory(app.memory, goal + "\n" + context),
                cachedPlan = cached, recorded = AfterRun.replaySteps(app, intent),
                until = intent?.until, maxLoops = intent?.maxLoops ?: ai.manina.agent.run.ScriptRun.DEFAULT_LOOPS, judge = lookers?.planner,
                copy = ::copyText, lookAhead = app.settings.lookAhead,
                reader = lookers?.reader, auditor = lookers?.planner,
                keyboard = if (noBoard) null else ai.manina.agent.keyboard.ManinaKeyboard(this))
            this.loop = loop
            runId = loop.state.id
            canRecover = app.runs.save(loop.state, startedAt, noBoard, intentId, previous)
            if (canRecover) {
                app.realRuns.checkpoint(runId, free, interrupted?.pending.orEmpty())
            }
            app.trial.progress(loop.state.steps.size)
            app.interrupted = null
            TaskBus.run.value = loop.state
            tracer.begin(loop.state.id)
            if (BuildConfig.DEBUG) video = RunVideo.record(scope, capture, java.io.File(app.runs.dir(runId), RunVideo.DIR)) { TaskBus.paused.value }
            final = loop.run()
        } catch (e: Exception) {
            if (e !is CancellationException) Log.w(TAG, "task failed", e)
            // the loop's own state: a cancel (sharing stopped) already marked it "stopped", and its steps still count
            val s = loop?.state ?: restoring?.state() ?: TaskBus.run.value?.takeIf { it.status == "running" } ?: RunState(java.util.UUID.randomUUID().toString(), goal)
            final = if (e is CancellationException) s.copy(status = "stopped", message = "stopped")
            else if (e is BoardError) s.copy(status = "board", message = e.message.orEmpty())
            else if (e is ai.manina.agent.api.ApiError) s.copy(status = "error", message = e.message.orEmpty(), error = e)
            else s.copy(status = "error", message = e.message ?: e.toString(), fault = ai.manina.agent.trial.TrialWire.faultOf(e))
        } finally {
            withContext(NonCancellable) { withTimeoutOrNull(1500) { phone?.reset() } } // let go of every key and button
            final = final?.let { if (cause.isNotEmpty() && it.status == "stopped") it.copy(status = cause) else it }
            final?.let {
                if (app.interrupted != null) app.trial.abandon(it)
                app.trial.finishing(it)
            }
            app.realRuns.clearCheckpoint()
            app.interrupted = null
            app.trial.end(final?.status, final?.steps?.size ?: 0, final?.message, final?.fault.orEmpty(), final?.error?.kind) // Manina AI Free: the run's lease back, with why it ended
            val ended = loop
            // saved and learned from before the UI hears it ended, so it reloads the intent with what was learned
            final?.let { finished(it) }
            final?.let { s -> runCatching { AfterRun.learn(app, s, intentId, goal, ended?.firstPlan.orEmpty(), ended?.usedCachedPlan == true) }.onFailure { Log.w(TAG, "learning failed", it) } }
            final?.let { s -> ended?.let { l -> runCatching { AfterRun.flow(app, l, s, goal, steps) }.onFailure { Log.w(TAG, "flow learning failed", it) } } }
            TaskBus.run.value = final
            ai.manina.agent.entry.AgentWidget.update(this@TaskService)
            TaskBus.instruction.value = Instruction("", "")
            loop = null
            health = null
            TaskBus.paused.value = false
            video?.cancel()
            shareTimeout?.cancel(); shareTimeout = null
            RunNotices.cancel(this@TaskService, ID_RESHARE)
            this@TaskService.capture = null
            capture?.stop()
            runCatching { ocr?.close() }
            activeBoard = null
            if (!noBoard) board.close()
            job = null
            @Suppress("DEPRECATION") stopForeground(true)
            stopSelf()
        }
    }

    /**
     * Sharing stopped mid-task (the phone locked while the run waited, or the person ended it): the run waits for the
     * person to share again (a tap on the notification) instead of ending blind. Unattended it waits as long as a
     * question does, then ends as before.
     */
    private fun shareStopped() {
        val c = capture ?: return
        if (job == null) { c.awaitingShare = false; return }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val again = PendingIntent.getActivity(this, 7, Intent(this, MainActivity::class.java).setAction(ACTION_RESHARE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val detail = getString(R.string.reshare_detail)
        val b = RunNotices.builder(this, CHANNEL_GUIDE).setSmallIcon(R.drawable.ic_notification).setContentTitle(getString(R.string.reshare_title))
            .setContentText(detail).setStyle(Notification.BigTextStyle().bigText(detail)).setContentIntent(again).setAutoCancel(true)
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH)
        getSystemService(NotificationManager::class.java)?.notify(ID_RESHARE, b.build())
        notifyRunning(getString(R.string.reshare_title))
        shareTimeout?.cancel()
        if ((application as App).settings.unattended) shareTimeout = scope.launch {
            kotlinx.coroutines.delay(UNATTENDED_WAIT_MS)
            c.awaitingShare = false
            cause = "capture"
            job?.cancel()
        }
    }

    private fun reshare(intent: Intent) {
        val c = capture
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (c == null || data == null || job == null) return
        // Android 14+: a new consent goes with the service in front again as a screen capture.
        if (Build.VERSION.SDK_INT >= 29) {
            val type = if (noBoard) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            startForeground(ID_RUNNING, notification(getString(R.string.notif_running), goal), type)
        }
        val p = runCatching {
            (getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(intent.getIntExtra(EXTRA_RESULT_CODE, 0), data)
        }.onFailure { Log.w(TAG, "sharing again failed", it) }.getOrNull() ?: return
        shareTimeout?.cancel(); shareTimeout = null
        RunNotices.cancel(this, ID_RESHARE)
        c.restart(p)
        c.awaitingShare = false
        notifyRunning(getString(R.string.notif_running))
    }

    /** A list read to its end (each, collect): README.md in a result folder named after the goal, like iOS saveListResult. */
    /** The folder a list run already wrote; the run's write-up goes there instead of a second folder. */
    private var listFolder: String? = null

    /** A script's `write`: the notebook on the clipboard. */
    private suspend fun copyText(text: String): Boolean = withContext(kotlinx.coroutines.Dispatchers.Main) {
        runCatching {
            (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .setPrimaryClip(android.content.ClipData.newPlainText("Manina", text))
        }.isSuccess
    }

    private fun saveListResult(title: String, text: String): String? = runCatching {
        val name = title.replace(Regex("[/\\s]+"), " ").trim().trimStart('.').take(60).trim()
        val folder = ai.manina.agent.files.AgentFiles.resultFolder(name) ?: return null
        ai.manina.agent.files.FileSandbox.writeAtomic(java.io.File(folder, "README.md"), text.toByteArray())
        listFolder = folder.name
        "${folder.name}/README.md"
    }.getOrNull()

    private var recovery = ai.manina.agent.run.Recovery()
    @Volatile private var activeBoard: BleBoard? = null

    private suspend fun boardPhone(app: App, board: BoardLink, capture: ScreenCapture): Phone {
        Boards.sim?.let { return BoardPhone(this, it, capture) } // instrumentation tests only (board/Board.kt)
        val initial = recovery.initial { connectBoard(app, board, capture) }
        activeBoard = initial
        return BoardPhone(this, initial, capture) {
            activeBoard ?: throw BoardError(getString(R.string.board_disconnected))
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun connectBoard(app: App, board: BoardLink, capture: ScreenCapture): BleBoard {
        val address = app.store.get("board") ?: throw IllegalStateException(getString(R.string.err_no_board))
        if (runCatching { BoardPicker.adapter(this)?.isEnabled }.getOrNull() != true)
            throw BoardError(getString(R.string.board_disconnected), unavailable = true)
        val device = BoardPicker.device(this, address) ?: throw IllegalStateException(getString(R.string.err_no_board))
        if (runCatching { device.bondState }.getOrNull() != android.bluetooth.BluetoothDevice.BOND_BONDED)
            throw BoardError(getString(R.string.input_missing), unavailable = true)
        board.close()
        board.connect(device)
        board.ok(HidCommands.PING)
        val session = board.session
        val name = app.store.get("board_name")
        val hid = Pairing.waitHid(board, ms = 3_000)
        if (ai.manina.agent.board.CommandReply.busy(board.status.value))
            throw BoardError("Input is busy.", unavailable = true)
        if (hid != null && hid != "ok") throw BoardError(getString(R.string.input_missing), unavailable = true)
        val mode = withTimeoutOrNull(2_000) {
            var source = PointerModes.active(this@TaskService, name)
            while (source == null && board.connected) {
                kotlinx.coroutines.delay(100)
                source = PointerModes.active(this@TaskService, name)
            }
            source
        }
        if (mode == null) throw BoardError(getString(R.string.input_missing), unavailable = true)
        run {
            val result = board.send(HidCommands.RESET)
            if (result.startsWith("err unknown")) board.ok(HidCommands.RELEASE)
            else if (!ai.manina.agent.board.CommandReply.accepted(result)) throw BoardError("Reset failed.")
        }
        val profile = app.mouseProfile()
        val pointer: PointerMode = when (mode) {
            "mouse" -> MousePointer(
                board, app.mouseCalibration(profile) ?: throw IllegalStateException(getString(R.string.need_calibration)),
                frame = { capture.freshFrame(requireNew = true, seen = it) },
                frameNumber = { capture.frameCount }, arrowScale = resources.displayMetrics.densityDpi / 480f,
            )
            else -> AbsPointer(board)
        }
        return BleBoard(this, board, pointer) {
            if (ai.manina.agent.board.CommandReply.busy(board.status.value))
                throw BoardError("Input is busy.", unavailable = true)
            val current = Pairing.hid(board.status.value)
            if (!board.connected || board.session != session || !board.currentDevice(address) || app.store.get("board") != address ||
                (current != null && current != "ok") || (hid == "ok" && current != "ok") ||
                (board.status.value != null && !board.freshStatus()) ||
                PointerModes.active(this, name) != mode || (mode == "mouse" && profile != app.mouseProfile())
            ) throw BoardError(getString(R.string.input_missing))
        }
    }

    private fun guidePhone(capture: ScreenCapture) = GuidePhone(this, capture, show = { ins ->
        TaskBus.instruction.value = ins
        val text = if (ins.kind.isEmpty()) getString(R.string.notif_running) else instructionText(this, ins)
        getSystemService(NotificationManager::class.java)?.notify(ID_RUNNING, notification(text, goal, guide = ins.kind.isNotEmpty()))
    }, awaitNext = {
        while (TaskBus.next.tryReceive().isSuccess) Unit // a Next from before this step doesn't count
        TaskBus.next.receive()
    })

    private fun finished(s: RunState) {
        Log.i(TAG, "run ${s.id} ended: ${s.status} ${s.message} (${s.steps.size} steps)")
        val result = listFolder.also { listFolder = null } ?: if (ai.manina.agent.files.RunResults.wanted(s)) ai.manina.agent.files.RunResults.write(ai.manina.agent.files.AgentFiles.resultsDir, s,
            ai.manina.agent.files.RunResults.Labels(getString(R.string.result_handed_back), getString(R.string.result_done_so_far), getString(R.string.result_open_run)))
        else null
        (application as App).runs.save(s, startedAt, noBoard, intentId, previous, result)
        tracer.result(s)
        val title = getString(
            when (s.status) {
                "done" -> R.string.notif_done
                "stopped" -> R.string.notif_stopped
                else -> R.string.notif_needs
            },
        )
        // Not done: what happened and what to do next (AppViewModel.describe), under the goal.
        val detail = if (s.status == "done") s.goal else s.goal + "\n" + ai.manina.agent.ui.AppViewModel.describe(this, s)
        getSystemService(NotificationManager::class.java)?.notify(RunNotices.ID_FINISHED, RunNotices.finished(this, s.id, s.status == "done", title, detail))
    }

    /** Jev refused on the person's side: told once, the model takes every step of this run (iOS JevAnswer.userSideMessage). */
    private fun jevNotice(reason: String) {
        val text = getString(when (reason) {
            "region_blocked" -> R.string.jev_region_blocked
            "no_credit" -> R.string.jev_no_credit
            else -> R.string.jev_key_invalid
        })
        val n = notification(getString(R.string.jev_title), text, ongoing = false, help = true)
        getSystemService(NotificationManager::class.java)?.notify(ID_JEV, n)
    }

    private fun channels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_GUIDE, getString(R.string.notif_channel_guide), NotificationManager.IMPORTANCE_HIGH))
    }

    private fun notification(title: String, text: String, ongoing: Boolean = true, guide: Boolean = false, help: Boolean = false): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val channel = if (guide || help) CHANNEL_GUIDE else CHANNEL
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else @Suppress("DEPRECATION") Notification.Builder(this)
        b.setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(text)
            .setContentIntent(open).setOngoing(ongoing).setAutoCancel(!ongoing).setOnlyAlertOnce(!guide)
        @Suppress("DEPRECATION")
        if ((guide || help) && Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH)
        if (guide) {
            val next = PendingIntent.getService(this, 2, Intent(this, TaskService::class.java).setAction(ACTION_NEXT), flags)
            @Suppress("DEPRECATION") b.addAction(0, getString(R.string.next), next)
        }
        fun answer(code: Int, a: String) = PendingIntent.getService(
            this, code, Intent(this, TaskService::class.java).setAction(ACTION_ANSWER).putExtra(EXTRA_ANSWER, a), flags,
        )
        if (help) {
            val holding = TaskBus.run.value?.takingOver == true
            val confirm = TaskBus.run.value?.help?.startsWith(RunLoop.CONFIRM) == true && !holding
            val appLimit = TaskBus.run.value?.help?.startsWith(RunLoop.APP_LIMIT) == true && !holding // Continue or Stop
            @Suppress("DEPRECATION") b.addAction(0, getString(if (confirm) R.string.confirm_allow else R.string.help_continue), answer(3, "resume"))
            @Suppress("DEPRECATION")
            if (!appLimit) b.addAction(0, getString(if (holding || confirm) R.string.help_skip else R.string.help_take_over), answer(4, if (holding || confirm) "skip" else "takeover"))
        } else if (ongoing && !guide) {
            val pause = PendingIntent.getService(this, 5, Intent(this, TaskService::class.java).setAction(ACTION_PAUSE), flags)
            @Suppress("DEPRECATION") b.addAction(0, getString(if (TaskBus.paused.value) R.string.resume else R.string.pause), pause)
        }
        if (ongoing) {
            val stop = PendingIntent.getService(this, 1, Intent(this, TaskService::class.java).setAction(ACTION_STOP), flags)
            @Suppress("DEPRECATION") b.addAction(0, getString(R.string.stop), stop)
        }
        return b.build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/** The person-facing text of an instruction, in their language. */
fun instructionText(context: Context, ins: Instruction): String = when (ins.kind) {
    "tap" -> context.getString(R.string.guide_tap, ins.detail)
    "swipe" -> context.getString(
        when (ins.detail) { "up" -> R.string.guide_swipe_up; "down", "shade", "quick" -> R.string.guide_swipe_down; "left" -> R.string.guide_swipe_left; else -> R.string.guide_swipe_right },
    )
    "back" -> context.getString(R.string.guide_back)
    "home" -> context.getString(R.string.guide_home)
    "type" -> context.getString(R.string.guide_type, ins.detail)
    "open" -> context.getString(R.string.guide_open, ins.detail)
    else -> ""
}
