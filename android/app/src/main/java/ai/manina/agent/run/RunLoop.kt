// One task on this phone: the planner writes the steps, Manina's /act picks each action from the screen, the board
// does it. A port of the Manina CLI's internal/run (run.go, do.go), itself the web Playground's loop; keep them in step.
// Differences: no time-wheel setter (it needs uiautomator); the planner's one-line alarm/timer times go to the clock
// app's editor (ClockLine.kt), other wheels are the act model's,
// unattended only (a step only a person can do replans once, then ends as "needs"). An intent's recorded steps and
// scripts run first (ScriptRun.kt); Look ahead is LookAhead.kt.
package ai.manina.agent.run

import ai.manina.agent.act.AUTO_MIN_OP_PROB
import ai.manina.agent.act.Action
import ai.manina.agent.act.ActResult
import ai.manina.agent.act.Decision
import ai.manina.agent.act.appFromStep
import ai.manina.agent.act.decide
import ai.manina.agent.act.formatPlan
import ai.manina.agent.act.historyLine
import ai.manina.agent.act.historyText
import ai.manina.agent.act.lastStepDone
import ai.manina.agent.act.shouldReplan
import ai.manina.agent.act.tapAction
import ai.manina.agent.act.textFromStep
import ai.manina.agent.api.ApiError
import ai.manina.agent.api.Ask
import ai.manina.agent.api.PlanInput
import ai.manina.agent.capture.SecureScreen
import ai.manina.agent.capture.Shot
import ai.manina.agent.capture.StaleFrame
import ai.manina.agent.board.BoardError
import kotlinx.coroutines.ensureActive
import ai.manina.agent.ocr.Ocr
import ai.manina.agent.ocr.OcrStep
import ai.manina.agent.ocr.TapText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import java.util.UUID

/** The planner and /act, as the loop uses them (ApiClient; a fake in tests). */
class RunLoop(
    internal val brain: Brain,
    phone: Phone,
    private val goal: String,
    /** The person's own steps, one per line (a saved intent); empty: the planner writes them. */
    steps: String = "",
    /** The CLI's default: tasks take 3-10 steps, so 100 is 10x the longest; it ends as max_steps, never silently. */
    private val maxSteps: Int = DEFAULT_MAX_STEPS,
    private val update: (RunState) -> Unit = {},
    internal val trace: (n: Int, s: Shot) -> Unit = { _, _ -> },
    internal val control: RunControl = object : RunControl {},
    private val askMode: ai.manina.agent.data.AskMode = ai.manina.agent.data.AskMode.Payments,
    /** What Manina remembers that fits this goal (MemoryStore.promptSection), for the planner only. */
    private val memory: String = "",
    /** The earlier runs this one follows up on (FollowUp.context), for the planner only. */
    private val context: String = "",
    /** Where REMEMBER and LEARN go (iOS AgentLoop+Memory); null: they are refused. */
    private val notes: ai.manina.agent.files.RunMemory? = null,
    /** On-device OCR for the plan lines the app runs itself (tap "X", wait "X", each, collect); null: none. */
    ocr: Ocr? = null,
    /** Saves a list's result (title, Markdown) where the person finds it; the path, or null when not saved. */
    private val saveResult: (title: String, text: String) -> String? = { _, _ -> null },
    /** A saved plan (PlanCache): the first round skips the planner, which still replans when stuck. */
    cachedPlan: String = "",
    /** A saved intent's recorded steps, done first without the model while the screen matches (Replay). */
    private val recorded: List<ReplayStep> = emptyList(),
    /** The intent's Repeat until and its rounds (ScriptRun). */
    private val until: String? = null,
    private val maxLoops: Int = ScriptRun.DEFAULT_LOOPS,
    /** The yes/no look of Repeat until (own model's planner); null: asked of /act. */
    internal val judge: Looker? = null,
    /** Puts text on the clipboard (a script's `write`); null: not available. */
    internal val copy: (suspend (String) -> Boolean)? = null,
    /** Settings › Look ahead: the next look goes once the screen is nearly still, checked against a fresh frame after. */
    private val lookAhead: Boolean = false,
    /** RECORD runs (Record.kt): the reader model that copies the plan's RECORD fields off each screen; null: no RECORD. */
    private val reader: Looker? = null,
    /** The planner model that checks the records before the first done (RecordAudit); null: no check. */
    private val auditor: Looker? = null,
    /** Settings › Keyboard: the Manina keyboard for typing steps when the person turned it on; null: the board types. */
    keyboard: ai.manina.agent.keyboard.ManinaKeyboard? = null,
    private val ocrForRecord: Ocr? = ocr,
    restored: RunState? = null,
    pending: String = "",
    /** This goal's learned flow (Flow.kt): its steps go first, one flow/step call each, while they fit the screen. */
    learned: Learned? = null,
    /** The run may be learned as a flow (a repeat with none saved): its DONE is checked by the planner even with no answer. */
    internal val learnable: Boolean = false,
    /** The learned run's checked end screen (Shot.thumbnail): a replay that ends with every step found on it needs no check. */
    private val learnedEnd: ByteArray? = null,
) {
    companion object {
        private val COUNTED = Regex("""(?i)\b(?:repeat|twice|times|each)\b|重复|次""")
        const val DEFAULT_MAX_STEPS = 100
        const val SETTLE_MS = 700L
        /** Extra wait after launching an app: a cold start on an older phone takes well over SETTLE_MS. */
        const val OPEN_MS = 1500L
        /** The longest a flow's next frame waits for an app it opened to hold still; then it goes on with the newest frame. */
        const val OPEN_SETTLE_MS = 4000L
        /** Longest wait for a learned flow's end screen to settle before it is compared with the learned end. */
        const val END_SETTLE_MS = 1200L
        /** How many times a look outside a step's checks reads a frame that moved (RunLoop.look). */
        const val LOOK_TRIES = 3
        const val LIMIT = "limit"
        /** The help reason while the board is being reconnected (no answer is asked for). */
        const val RECOVER = "recover"
        const val STEER = "steer"
        /** A record the RECORD reader kept (n 0: no frame of its own). */
        const val RECORD = "RECORD"
        /** A done held back by the record check: what it found. */
        const val AUDIT = "audit"
        /** A done with an answer held back by the check on a fresh frame (DoneCheck). */
        const val DONE_CHECK = "done_check"
        /** Ops that move nothing on screen: memory and look-ups. */
        private val KEPT = setOf("REMEMBER", "LEARN", "TOOL", "GUIDE")
        /** A recorded step done without the model. */
        const val REPLAY = "REPLAY"
        /** A help reason that asks the person to allow a tap (PayGuard): "confirm: money|irreversible:<label>". */
        const val CONFIRM = "confirm: "
        /** Help asked because the app on screen limits the run (RateLimit): "app_limit: <the app's words>". */
        const val APP_LIMIT = "app_limit: "
        /** Manina moving to the background after the person used it mid-run, before the next frame. */
        const val LEAVE_MS = 900L
        /** Home at the start, tried again while Manina's own screen still moves: 6 tries, 400 ms apart, ~5 s in all. */
        const val START_TRIES = 6
        const val START_RETRY_MS = 400L
        /**
         * The longest a run asks the model again after a call timed out or the connection dropped: 5 minutes, about half
         * of a model outage seen on our test phone (9 min). Waits 2, 4, 8 s, then every 15 s. The person can stop it.
         */
        const val MODEL_WAIT_MS = 300_000L
        val MODEL_RETRY_MS = listOf(2_000L, 4_000L, 8_000L)
        const val MODEL_RETRY_EVERY_MS = 15_000L
        /** No answer: the call timed out or never reached the server. Anything the server said is final. */
        fun noAnswer(e: ApiError) = e.status == 0 && (e.kind == "offline" || (e.kind == "unavailable" && e.code == "timeout"))
        /** The board can't type this text and the Manina keyboard is off: where to turn it on (shown localized). */
        const val KEYBOARD_HINT = "Turn on Settings › Keyboard to type this text."
        /** A typing step that couldn't be confirmed in the field: the person enters the text. */
        const val TYPE_MANUAL = "Check the field and enter the text yourself."
        const val TYPE_HELP = "type the text"
        const val OPEN_HELP = "open the app"
        /** A step refused because the screen kept moving even when tapped through (BackToModel.MOVING_AFTER). */
        const val MOVED = "The screen kept changing under the last looks, so nothing was done."
        /** Help reasons, in English (run.json, history); ui shows them localized (AppViewModel.helpText). */
        val WHY = mapOf(
            "home" to "go to the Home Screen", "wait" to "wait for the phone", "unsure" to "Manina isn't sure about this step",
            "offscreen" to "what Manina wants to tap isn't on the screen", "lost" to "Manina is lost on this screen",
            "secure" to "this screen is hidden from screen sharing: do this step yourself, then continue",
            "blurred" to "the phone blurs this screen for screen sharing: do this step yourself, then continue",
            "interrupted" to "The last action may already have happened. Check it and finish that step yourself if needed, then continue.",
            "pointer" to "the pointer can't be seen on this screen: do this step yourself, then continue",
            "moving" to "the screen keeps changing: do this step yourself, then continue",
        )
    }

    private val resuming = restored != null
    var state = restored ?: RunState(UUID.randomUUID().toString(), goal)
        private set
    /** The learned flow's cursor; null once there is none or it was left. */
    private var flow: FlowReplay? = learned?.takeIf { !resuming }?.let { l -> brain.flows?.let { FlowReplay(l, it, state.id) } }
    /** The learned flow this run started with (for its counts after the run), if any. */
    val flowUsed: FlowReplay? = flow
    /** The flow's saved steps ran out: the DONE that follows is checked on a fresh frame. */
    private var flowFinished = false
    /** The flow ended, every step found, on the learned run's checked end screen. */
    private var flowEndSame = false
    /** Where the flow's OPEN was made from: the next frame waits until the app's own screen holds still. */
    private var openedFrom: Shot? = null
    /** The run ended on a DONE the planner checked on a fresh frame (Flow.verified learns only from those). */
    var doneChecked = false
        private set

    private var auto = steps.isBlank()
    private var doneCheckedAt: String? = null
    private var plan = restored?.plan ?: formatPlan(ai.manina.agent.act.planLines(steps.ifBlank { cachedPlan }))
    /** The run started from a saved plan. */
    val usedCachedPlan = !resuming && steps.isBlank() && plan.isNotEmpty()
    /** The plan this run started from: the saved one or the planner's first (what PlanCache keeps). */
    var firstPlan = if (usedCachedPlan) plan else ""
        private set
    internal val history = mutableListOf<String>().apply {
        if (restored != null) {
            restored.steps.forEach { step ->
                add(org.json.JSONObject().put("action", step.action).put("step", step.text).put("changed", step.changed).toString())
            }
            add("Task resumed. Check the current screen and do only what remains." +
                if (pending.isEmpty()) "" else " The last ${pending.substringBefore('/')} may have happened. Do not repeat it.")
        }
    }
    private val startsAtHome = phone is BoardPhone
    internal val phone = Delivery(phone, history, ocr, keyboard, control::delivery, pending)
    private var last: Shot? = null
    private var cur: Shot? = null
    private var action: Action? = null
    private var same = 0
    /** Clock lines (ClockLine.kt) already set in this run. */
    private val clockLines = mutableSetOf<String>()
    private var retried = false
    internal var lastOpen = ""
    /** Actions recorded so far, the count when [lastOpen] was opened, and whether its reopen was checked (Reopen.kt). */
    private var acted = 0
    private var openedAt = -1
    private var toldOpen = false
    internal var prev = ""
    private var lastStep = ""
    private var prevStep = ""
    private var prevChanged = false
    private val yesAt = mutableListOf<Pair<ai.manina.agent.act.PayGuard.Kind, Int>>()
    private val noLabels = mutableSetOf<String>()
    internal val ocrRunner = ocr?.let { OcrRunner(this.phone, it, dispatch = { frame, x, y, words -> tap(frame, x, y, words) }, gate = { if (control.gate()) delay(LEAVE_MS) }) }
    private var emptyLists = 0
    /** The step's action when OCR ran it with no Action of its own (wait, each, collect). */
    private var ocrKind = ""
    // Guards.kt: the moves sent (each judged on the next screen), whether the last one changed it, the screen's text.
    private val moves = mutableListOf<Action>()
    private var moveChanged = true
    /** The app the plan's last line opens was just opened: the next step plans afresh (planEndsWithOpen). */
    private var planOut = resuming && plan.isNotEmpty()
    private var pingHeldAt: Int? = null
    private var cycleHeldAt: Int? = null
    private val noProgress = NoProgress()
    private var noProgressTold = false
    private var seenLines = emptyList<String>()
    private var recorder: Recorder? = null
    /** The step going on's stopwatch (StepTiming.kt): stamped on its row with when it began. */
    internal var clock = StepClock()
    /** The plan as the action model sees it (a RECORD line is the app's job, not a step). */
    private fun actPlan(): String = if (recorder?.on == true) Record.forActor(plan) else plan

    private fun emit(s: RunState) { state = s; update(s) }

    /** [call] asked again while the model doesn't answer ([noAnswer]), for up to [MODEL_WAIT_MS]; then its error. */
    private suspend fun <T> patient(what: String, call: suspend () -> T): T {
        var waited = 0L
        var tries = 0
        while (true) {
            val t0 = System.currentTimeMillis()
            try {
                return call().also { if (state.waitingSince != 0L) emit(state.copy(waitingSince = 0)) }
            } catch (e: ApiError) {
                waited += System.currentTimeMillis() - t0
                val pause = MODEL_RETRY_MS.getOrElse(tries++) { MODEL_RETRY_EVERY_MS }
                if (!noAnswer(e) || waited + pause > MODEL_WAIT_MS) {
                    if (state.waitingSince != 0L) emit(state.copy(waitingSince = 0))
                    throw e
                }
                if (state.waitingSince == 0L) emit(state.copy(waitingSince = System.currentTimeMillis()))
                android.util.Log.w("Manina", "$what: no answer (${e.message}), asking again in ${pause / 1000} s (${waited / 1000} s so far)")
                delay(pause)
                waited += pause
            }
        }
    }
    internal fun end(status: String, message: String, error: ApiError? = null, fault: String = "") =
        emit(state.copy(status = status, message = message, error = error, fault = fault, plan = plan))

    private val guard = RequestGuard(phone)

    suspend fun run(): RunState = kotlinx.coroutines.withContext(guard) { execute() }

    private suspend fun execute(): RunState {
        val ctx = currentCoroutineContext()
        recorder = reader?.let { Recorder(it, auditor, ocrForRecord, goal, CoroutineScope(ctx + SupervisorJob(ctx[Job]))) }
        ocrRunner?.recordItem = recorder?.let { r -> r::now }
        try {
            // The task starts from Manina itself: go Home first, or the planner plans for Manina's own screen
            // (Mi Note 2026-11-30: "在设置里搜索蓝牙" planned "tap Start"). Guide mode leaves it to the person.
            if (brain.nativePlan) PlanInput.goal(goal)
            if (resuming) delay(LEAVE_MS) else if (startsAtHome) leaveManina()
            // A recorded script has its own cursor. Never run it again from the beginning.
            var n: Int? = if (resuming) (state.steps.maxOfOrNull { it.n } ?: 0) + 1
                else ScriptRun(this, recorded, until, maxLoops).run(1)
            var budget = maxSteps
            while (n != null) {
                if (budget > 0 && n > budget) {
                    // iOS: "That's N steps", Keep Going gives another N.
                    if (ask(LIMIT) == "stop") { end("max_steps", "stopped after $budget steps without finishing"); break }
                    budget += maxSteps
                }
                if (control.gate()) delay(LEAVE_MS)
                val more = tryStep(n) ?: continue
                if (!more) break
                settle()
                n++
            }
        } catch (e: CancellationException) {
            end("stopped", "stopped")
            recorder?.close()
            throw e
        } catch (e: SecureScreen) {
            end("secure", if (e.blurred) "the phone blurs this screen for screen sharing" else "this screen is protected: Manina doesn't capture it")
        } catch (e: BoardError) {
            recorder?.close()
            throw e
        } catch (e: CheckAction) {
            end("needs", e.message.orEmpty())
        } catch (e: RepeatedTap) {
            end("needs", NoProgress.REASON)
        } catch (e: ApiError) {
            end("error", e.message.orEmpty(), e)
        } catch (e: StaleFrame) {
            // A frame that kept moving outside a step (a check between steps, a recorded part): the person does it, as
            // inside a step (tryStep), never an error.
            end("needs", WHY.getValue("moving"))
        } catch (e: Exception) {
            // not the model: the app's own fault, named so it isn't reported as a model error (TrialWire.runEnd)
            end("error", e.message ?: e.toString(), fault = ai.manina.agent.trial.TrialWire.faultOf(e))
        } finally {
            phone.finish()
        }
        recorder?.close()
        notes?.keepLessons(state.status == "done")
        return state
    }

    /**
     * The run starts on Manina's own screen, which can still be moving: the capture dialog closing, Manina's own
     * keyboard coming back for the task field. Home is pressed once that screen holds; a frame that moved under the
     * check is tried again rather than ending the run (with a third-party keyboard, every run on our test phone
     * ended at step 0). If Home still can't be confirmed the run goes on: a step aimed at Manina's own screen goes Home first.
     */
    private suspend fun leaveManina() {
        for (attempt in 1..START_TRIES) {
            try {
                phone.home()
                delay(SETTLE_MS * 2)
                phone.shot()
                return
            } catch (e: StaleFrame) {
                delay(START_RETRY_MS)
            } catch (e: BoardError) {
                recover(e)
            }
        }
    }

    /** One step; null when the board dropped and came back (the step is asked again on a fresh frame). */
    internal suspend fun tryStep(n: Int): Boolean? = try {
        (if (staleFrames >= BackToModel.MOVING_AFTER) kotlinx.coroutines.withContext(MovingScreen.element) { step(n) } else step(n))
            .also { staleFrames = 0 }
    } catch (e: StaleFrame) {
        // The screen moved under the checks: looked at again; from the MOVING_AFTER-th time in a row the step taps
        // through it (MovingScreen: iOS never refuses a tap on a moving screen); still moving, the model is told, and
        // only past MOVING_ASK_AFTER the person does the step.
        settled = null; cur = null
        when {
            ++staleFrames > BackToModel.MOVING_ASK_AFTER -> { staleFrames = 0; handBack("moving", allowReplan = false) }
            staleFrames > BackToModel.MOVING_AFTER -> refused(n, MOVED, counted = false)
            else -> null
        }
    } catch (e: ai.manina.agent.board.PointerUnseen) {
        // The mouse arrow isn't visible here (a game or a video hides it): nothing was clicked; the model is told.
        refused(n, WHY.getValue("pointer"))
    } catch (e: CheckAction) {
        if (e.person && e.message == WHY["interrupted"]) {
            // Recheck the screen after the person takes over. A repeated request still cannot send the action.
            phone.finish()
            if (!handBack("interrupted", allowReplan = false)) false else {
                action = null
                last = null
                planOut = auto
                null
            }
        } else {
            if (e.person) throw e
            refused(n, e.message.orEmpty())
        }
    } catch (e: RepeatedTap) {
        blocked(RepeatGuard.reason("tap"))
        handBack(NoProgress.REASON)
    } catch (e: SecureScreen) {
        // Resume only on two clear frames from the same display.
        phone.reset()
        if (ask(WHY.getValue(if (e.blurred) "blurred" else "secure")) !in setOf("resume", "skip")) throw e
        val clear = look()
        delay(150)
        phone.fresh(clear)
        history += "The screen was hidden from screen sharing; the user handled it and said to continue."
        action = null; last = null
        null
    } catch (e: BoardError) {
        recover(e)
        null
    }

    private var unobserved: Action? = null
    private var staleFrames = 0
    /** Each refusal's count in this run (BackToModel.ASK_AFTER). */
    private val refusals = mutableMapOf<String, Int>()

    /**
     * A step the app couldn't do ([message]): the model reads what failed and picks the next action on a new look
     * (BackToModel). The same refusal the ASK_AFTER-th time in the run: the person is asked, after one replan.
     */
    private suspend fun refused(n: Int, message: String, counted: Boolean = true): Boolean {
        phone.finish()
        settled = null; cur = null; action = null; last = null
        val times = if (counted) (refusals[message] ?: 0) + 1 else 0
        if (counted) refusals[message] = times
        android.util.Log.i("Manina", "step $n refused ($times): $message")
        if (times >= BackToModel.ASK_AFTER) {
            refusals.remove(message)
            cur = try { look() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            return handBack(message)
        }
        val note = BackToModel.note(message)
        blocked(note)
        addStep(Step(n, "", message, value = note, action = "check"))
        return true
    }

    /**
     * A frame for a look outside a step's own checks: one that moved under the check (the screen turning, an app
     * opening) is read again, [LOOK_TRIES] times in all, before the StaleFrame goes on.
     */
    internal suspend fun look(): Shot {
        repeat(LOOK_TRIES - 1) {
            try { return phone.shot() } catch (e: StaleFrame) { delay(START_RETRY_MS) }
        }
        return phone.shot()
    }

    internal suspend fun recover(e: BoardError) {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        settled = null
        cur = null
        if (e.uncertain) throw e
        val pending = action
        if (pending != null && pending.action in Moves.HELD) {
            unobserved = pending
            moves += pending
            moveChanged = false
        }
        action = null
        last = null
        emit(state.copy(help = RECOVER))
        val back = try { control.recover(e) } finally { emit(state.copy(help = "")) }
        ctx.ensureActive()
        if (!back) throw e
        if (pending != null && pending.action in setOf("open", "type"))
            throw BoardError("Check the last action before continuing.", uncertain = true)
    }

    /** The frame the next look takes when Look ahead found the screen still (LookAhead.settle), else a new one. */
    private var settled: Shot? = null

    /** Between steps: SETTLE_MS, or with Look ahead until the screen is nearly still. */
    internal suspend fun settle() {
        try {
            if (action?.action == "swipe") settled = LookAhead.still(phone, phone.arrows())
            else if (lookAhead) settled = LookAhead.settle(phone) else delay(SETTLE_MS)
        } catch (e: BoardError) {
            recover(e)
        } catch (e: StaleFrame) {
            settled = null; cur = null
        }
    }

    /** The part of a script the model does now (ScriptRun), and whether it said done. */
    private var part: String? = null
    internal var partDone = false
        private set

    internal fun beginPart(text: String): Pair<String, Boolean> {
        val saved = plan to auto
        part = text; partDone = false; plan = formatPlan(listOf(text)); auto = false
        return saved
    }

    internal fun endPart(saved: Pair<String, Boolean>) {
        part = null; plan = saved.first; auto = saved.second
        emit(state.copy(plan = plan))
    }

    /** What the run read so far (OCR lists and RECORD fields). */
    internal fun notebook(): List<String> = ocrRunner?.notebook.orEmpty() + recorder?.book?.all().orEmpty()

    /** A script's Repeat until holds: the run is done (iOS scriptFinished). */
    internal fun scriptDone(answer: String) {
        val listed = notebook().joinToString("\n")
        if (listed.isNotEmpty() && listSaved == null) listSaved = saveResult(goal, "# $goal\n\n" + notebook().joinToString("\n") { "- $it" } + "\n")
        state = state.copy(answer = listOf(answer, listed).filter { it.isNotEmpty() }.joinToString("\n\n"))
        addStep(Step(0, "DONE", answer, action = "done"))
        end("done", listed.ifEmpty { "done" })
    }

    private fun goalText(): String {
        val base = part?.let { "$it\n(This is one part of: $goal. Say done as soon as this part is done.)" } ?: goal
        val added = state.steps.filter { it.op == STEER }.map { it.text }
        if (added.isEmpty()) return base
        return base + "\n\nThe user added while you worked (follow these; the last one wins where they differ):\n" +
            added.joinToString("\n") { "- $it" }
    }

    /** Queued words become steer rows, and the plan is redone with them on a fresh frame (null: there were none). */
    private suspend fun takeSteering(): Shot? {
        val words = control.steering().map { if (brain.nativePlan) it.trim() else it.trim().take(500) }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        delay(LEAVE_MS) // they were typed in Manina, which is on its way out
        for (w in words) addStep(Step(0, STEER, w, action = STEER)) // n 0: no frame of its own
        val wordsForPlan = planGoal(false)
        val s = phone.shot()
        if (auto || plan.isNotEmpty()) {
            val next = try {
                phone.checkReady()
                brain.plan(wordsForPlan, s.base64, state.id, if (plan.isEmpty()) Ask("plan") else Ask("replan", plan, historyText(history)))
            } catch (e: ApiError) {
                if (brain.nativePlan && e.kind == "input") throw e
                ""
            }
            if (next.isNotEmpty()) { plan = next; same = 0; emit(state.copy(plan = plan)) }
        }
        return s
    }

    /** Shows the help panel and waits. Take over lets go of the phone and asks again: Continue or Skip. */
    internal suspend fun ask(reason: String): String {
        disputed = null
        var takingOver = false
        while (true) {
            emit(state.copy(help = reason, takingOver = takingOver))
            val answer = clock.waiting { control.help(reason, takingOver) }
            emit(state.copy(help = "", takingOver = false))
            moves.clear(); pingHeldAt = null; cycleHeldAt = null; noProgress.reset(); noProgressTold = false; moveChanged = true // the person may have changed the screen
            if (answer != "takeover") return answer
            runCatching { phone.reset() }
            takingOver = true
        }
    }

    fun setPaused(p: Boolean) = emit(state.copy(paused = p))

    private fun planGoal(includeContext: Boolean = true): String {
        val words = goalText()
        return when {
            !includeContext -> if (brain.nativePlan) PlanInput.goal(words) else words
            brain.nativePlan -> PlanInput.goal(words, memory, context)
            else -> listOf(words, memory, context).filter { it.isNotEmpty() }.joinToString("\n\n")
        }
    }

    /** [always]: asked with the person's own steps too (a check of the screen against the goal). */
    private suspend fun planner(s: Shot, ask: Ask, always: Boolean = false): String {
        if (!auto && !always) return ""
        return try {
            phone.checkReady()
            clock.model { patient("planner ${ask.kind}") { brain.plan(planGoal(), s.base64, state.id, ask) } }
        } catch (e: ApiError) {
            android.util.Log.w("Manina", "planner ${ask.kind}: ${e.status} ${e.kind} ${e.code} ${e.detail.take(200)}") // else an empty plan says nothing
            // Out for today, or no balance for the planner: carry on with what we have, ask no more this run.
            if (e.kind == "limit" || e.kind == "topup" || e.kind == "billing" || e.kind == "rate_day") auto = false
            if (brain.nativePlan && e.kind == "input") throw e
            if (e.kind == "signin" || e.kind == "content" || e.kind == ai.manina.agent.trial.TrialWire.KIND) throw e // free line: final
            ""
        }
    }

    private fun blocked(reason: String) {
        val note = org.json.JSONObject.quote(reason.replace(" -> ", " → ").take(320))
        val row = "{\"action\": \"blocked\", \"reason\": $note}"
        if (history.lastOrNull()?.startsWith("{\"action\": \"blocked\"") == true) history.removeAt(history.lastIndex)
        history += row
    }

    private val taps = TapGuard(TapGuard.budget(goal))
    private var textFrame: Shot? = null
    private var textBoxes = emptyList<ai.manina.agent.ocr.TextLine>()

    internal suspend fun tap(s: Shot, x: Double, y: Double, words: String): Action {
        if (x !in 0.0..s.width.toDouble() || y !in 0.0..s.height.toDouble()) throw CheckAction("Check the target.")
        if (Safety.staleAddTarget(words, goalText(), phone.words(s), x, y)) {
            planOut = auto
            throw CheckAction("The note editor is already open. Tap the empty body below the title.")
        }
        val point = tapAction(x, y, s.width.toDouble(), s.height.toDouble())
        currentCoroutineContext().ensureActive()
        if (unobserved?.let { Moves.same(it, point) } == true) throw RepeatedTap()
        val counters = if (s === textFrame && COUNTED.containsMatchIn(goal))
            TapGuard.nearby(textBoxes, x, y, s.width, s.height) else emptyList()
        if (taps.blocks(point, s, counters)) {
            delay(500)
            val now = phone.shot()
            if (!s.sameDisplay(now) || !taps.blocks(point, now)) throw StaleFrame()
            throw RepeatedTap()
        }
        if (auto && phone.checksLaunch && CalculatorProgress.copyResult(goalText(), state.steps, words))
            phone.hold(s, x, y)
        else phone.tap(s, x, y, words)
        unobserved = null
        taps.sent(point, s, counters)
        return point
    }

    private fun record(a: Action) {
        disputed = null
        action = a
        acted++
        if (a.action == "open") openedAt = acted
        if (a.action != "wait") {
            unobserved = null
            retried = false
        }
    }

    /**
     * Whether the screen changed after [a]: [before] against [after], leaving out where the mouse arrow was left by
     * this move and the one before it (the frames show the arrow; on its own it isn't a change).
     */
    private fun moved(before: Shot, after: Shot, a: Action): Boolean {
        if (!before.sameDisplay(after)) return true
        val skip = phone.arrows().map { it.cells(after.frameW, after.frameH) }
        val share = Shot.movedShare(before.gray, after.gray, skip)
        if (a.action in Moves.HELD) android.util.Log.i("Manina", String.format(java.util.Locale.US,
            "change: %s %.2f%% (%.2f%% with the arrow)", a.action, share * 100, Shot.movedShare(before.gray, after.gray) * 100))
        return share > Shot.CHANGE_LINE
    }

    /** The last step with a frame learns whether the screen changed after it. */
    private fun markChanged(changed: Boolean) {
        val i = state.steps.indexOfLast { it.n > 0 }.takeIf { it >= 0 } ?: return
        emit(state.copy(steps = state.steps.toMutableList().also { it[i] = it[i].copy(changed = changed) }))
    }

    internal fun addStep(st: Step) {
        val timed = if (st.n > 0 && st.timing == null) st.copy(t = clock.t, timing = clock.timing()) else st
        timed.timing?.takeIf { st.n > 0 && st.timing == null }?.let { t ->
            android.util.Log.i("Manina", "time: step ${st.n} ${st.op} frame ${t.frame} check ${t.check} model ${t.llm} hid ${t.hid} other ${t.other} ms")
        }
        val calls = if (st.n > 0) guard.take() else emptyList()
        emit(state.copy(steps = state.steps + if (calls.isEmpty()) timed else timed.copy(calls = timed.calls + calls), plan = plan))
    }

    /** One /act call, timed as the step's model part. */
    private suspend fun askModel(s: Shot) = clock.model {
        currentCoroutineContext().ensureActive()
        phone.checkReady()
        patient("act") { brain.act(goalText(), s.base64, actPlan(), historyText(history), state.id) }.also {
            if (it.op == "MANUAL") throw CheckAction("Perform this step yourself.", person = true) // the model's own ask
        }
    }

    private suspend fun step(n: Int): Boolean {
        clock = StepClock()
        guard.step = n
        val still = settled.also { settled = null }
        val from = openedFrom.also { openedFrom = null }
        val s = takeSteering() ?: still?.let { if (from != null && flow != null) clock.frame { opened(it, from) } else it }
            ?: clock.frame { phone.shot().let { if (from != null && flow != null) opened(it, from) else it } }
        if (brain.nativePlan) PlanInput.goal(goalText())
        cur = s
        trace(n, s)
        takeRecords()
        val a = action
        val lines = clock.check { screenText(s) }
        var changedNow = true
        if (last != null && a != null) {
            val changed = moved(last!!, s, a)
            changedNow = changed
            same = if (changed) 0 else same + 1
            if (a.action == "wait") history += historyLine(a, changed)
            phone.settledAs(a, changed)
            if (a.action == "swipe") Feed.reached(lines, seenLines)?.let { history[phone.lastRow] += "; " + Feed.result(it) }
            markChanged(changed)
            prev = a.action; action = null
            prevStep = lastStep; prevChanged = changed
            moves += a; moveChanged = changed
            RateLimit.shown(lines, seenLines)?.let { seenLines = lines; return appLimit(it) }
            if (noProgress.note(a, changed)) {
                // Told once, as iOS does: the screen may already show what the task wanted (a search's results under a
                // search button tapped again). The person is asked when it happens again.
                if (noProgressTold) { seenLines = lines; return handBack(NoProgress.REASON) }
                noProgressTold = true
                blocked(NoProgress.NOTE)
            }
        }
        seenLines = lines
        fromFlow(n, s, changedNow)?.let { return it }
        // Keep the same numbered plan throughout. Renumbering the keys while keeping prior actions
        // in the history can make the actor skip a digit.
        if (auto && recorder?.on != true && CalculatorProgress.needsTransfer(goalText(), plan, state.steps)) {
            // A calculation can be one part of the request. Read its result before choosing any more actions.
            history += "The keypad sequence ended with equals. Read the result on screen. Do only the remaining work."
            planOut = true
        } else if (auto && recorder?.on != true && !planOut && CalculatorProgress.needsReadback(goalText(), plan, state.steps)) {
            // No answer is inferred from the key labels. Read it from the screen and keep the usual done check.
            plan = formatPlan(listOf("Read the final result on the calculator. Report the displayed value if it answers the request."))
            emit(state.copy(plan = plan))
        }
        if (plan.isEmpty()) {
            firstPlan = planner(s, Ask("plan"))
            plan = firstPlan.ifEmpty { formatPlan(listOf(goal)) } // no planner: the goal is the one step
            emit(state.copy(plan = plan))
        } else if (planOut) {
            // The plan ended with opening the app: a fresh plan from the app's screen, else the model goes on with no
            // line left. No planner (or it failed): the plan stays as it is.
            planOut = false
            planner(s, Ask("replan", plan, historyText(history))).takeIf { it.isNotEmpty() }?.let { plan = it; emit(state.copy(plan = plan)) }
        }
        if (auto && recorder?.on != true && CalculatorProgress.answerOnly(goalText(), plan)) {
            // A numbered answer is not an instruction to tap. Have the actor read the screen independently.
            plan = formatPlan(listOf("Check the calculation on screen. Report the result only if the requested work is complete."))
            emit(state.copy(plan = plan))
        }
        recorder?.let { it.plan(plan); it.offer(s) }
        val res = askModel(s)
        if (lookAhead) LookAhead.fresh(phone, s)?.let { now -> // the screen moved while the model looked: asked again on it
            cur = now; trace(n, now)
            return actOn(n, now, askModel(now))
        }
        return actOn(n, s, res)
    }

    /** The rest of a step once the model answered for [s]. */
    private suspend fun actOn(n: Int, s: Shot, first: ActResult, fromFlow: Boolean = false): Boolean {
        var res = first
        val scrollEnded = res.op.startsWith("SWIPE_") && res.step == "done"
        val blankAfterScroll = res.op == "DONE" && res.answer.isBlank() && state.steps.lastOrNull()?.action == "swipe" &&
            DoneCheck.needsReading(goalText())
        if (auto && recorder?.on != true && part == null && (scrollEnded || blankAfterScroll)) {
            // A scroll can end one page before the requested information. Check the current page independently.
            val now = phone.shot()
            val reply = planner(now, Ask("check", plan, historyText(history)), always = true)
            if (Reopen.answer(reply).isNotBlank()) return checkedResult(n, now, reply)
            if (reply.isNotEmpty() && !Reopen.done(reply)) {
                plan = reply
                same = 0
                blocked("The screen check found another step. Continue from the current page.")
                addStep(Step(n, res.op, res.text, action = DONE_CHECK))
                return true
            }
        }
        if (auto && recorder?.on != true && res.op == "TAP" && !phone.selfInFront()) {
            val next = CalculatorProgress.nextAfterRestart(goalText(), plan, state.steps, res.text)
            if (next != null) {
                // Keep the full plan and step history for the task. This one lookup just locates the key.
                val found = clock.model {
                    phone.checkReady()
                    patient("act") { brain.act(goalText(), s.base64, formatPlan(listOf(next)), "", state.id) }
                }
                if (found.op == "TAP" && CalculatorProgress.sameKey(next, found.text) &&
                    decide(found, AUTO_MIN_OP_PROB).kind == "tap") res = found
                else throw CheckAction("Check the next calculator key on screen.")
            }
        }
        if (res.op in KEPT) return keep(n, res)
        var d = decide(res, AUTO_MIN_OP_PROB)
        var why = guard(d, s)
        if (fromFlow && why != null) leaveFlow("a guard held the saved step back: $why") // the model is asked below
        if (why == PingPong.STUCK || why == TapCycle.STUCK) return handBack(why)
        for (round in 0 until 2) { // held back: the model is asked again on this screen, a repeat once more plainly
            if (why == null) break
            blocked(why)
            res = askModel(s)
            if (res.op in KEPT) return keep(n, res)
            d = decide(res, AUTO_MIN_OP_PROB)
            why = guard(d, s)?.takeIf { round == 0 && it.startsWith(RepeatGuard.PREFIX) }?.let { RepeatGuard.insist(candidate(d, s)!!.action) }
        }
        // Done with plan lines left (the model skipped one): asked once more per line, naming the line.
        if (d.kind == "done" && part == null && doneCheckedAt != lastStep) ai.manina.agent.act.lineLeftAfter(plan, lastStep)?.let { next ->
            doneCheckedAt = lastStep
            val ocr = if (ocrRunner != null) OcrStep.parse(next, recorder?.fields.orEmpty()) else null
            if (ocr != null && ocr !is OcrStep.Tap) {
                // A line the app runs itself (wait, each, collect): run it, the action model doesn't pick these well.
                // A tap "X" line goes to the model below: its point is the fallback when OCR can't read X (a calculator's
                // "=" isn't a word), else the step only waited and the next done was taken.
                res = res.copy(op = "TAP", stepText = next); d = Decision("handback", reason = "wait")
            } else {
                blocked("Not done yet: the plan still has \"$next\". Do that step now.")
                res = askModel(s)
                d = decide(res, AUTO_MIN_OP_PROB)
            }
        }
        var st = Step(n, res.op, res.text, confidence = res.confidence)
        if (auto && shouldReplan(d, same) && !retried) {
            val next = planner(s, Ask("replan", plan, historyText(history)))
            if (next.isNotEmpty()) {
                plan = next; same = 0
                // Nothing done: once per screen, else a model lost on the same screen replanned to the step limit
                // (a search with no results, our test phone).
                if (d.kind == "handback") { retried = true; addStep(st.copy(value = "replanned")); return true }
            }
        }
        if (d.kind == "tap" && CalculatorProgress.answerOnly(goalText(), res.text))
            throw CheckAction("Read the result instead of tapping the answer.")
        val gesture = res.text.takeIf { it.isNotBlank() && !it.startsWith("swipe_", true) } ?: goalText()
        if (d.kind == "swipe" && (ai.manina.agent.act.Drag.precise.containsMatchIn(gesture) ||
                ai.manina.agent.act.Drag.precise.containsMatchIn(goalText()) && !Regex("""(?i)scroll|滚动|捲動""").containsMatchIn(gesture)))
            throw CheckAction("Perform this gesture yourself.")
        if (res.op == "TAP" && prev == "tap" && lastStepDone(d, res.text, plan, prevStep, prevChanged)) d = Decision("done")
        lastStep = res.text
        ocrKind = ""
        val more = clock.actions { act(d, res, s, n) { st = st.copy(value = it) } }
        action?.let { a -> st = st.copy(action = a.action, x = a.x, y = a.y, value = st.value.ifEmpty { a.direction }) } ?: ocrKind.ifEmpty { null }?.let { st = st.copy(action = it) }
        if (!more && d.kind == "done") st = st.copy(action = "done") // not "" (shown as handed back)
        addStep(st)
        if (more) last = s
        return more
    }

    private suspend fun checkedResult(n: Int, s: Shot, reply: String): Boolean {
        val answer = Reopen.answer(reply)
        val result = ActResult("DONE", 1.0, "done", null, null, null, null, null, answer = answer)
        val more = act(Decision("done"), result, s, n, checked = true) {}
        addStep(Step(n, "DONE", answer, action = if (more) DONE_CHECK else "done"))
        return more
    }

    private var doneChecks = 0
    private var disputed: String? = null

    /**
     * A done with an answer, checked by the planner on a fresh frame (DoneCheck): the reason it goes on, or null to let
     * the done through (no answer, checked [DoneCheck.MAX] times, no planner reply, or the check agrees).
     */
    private suspend fun checkDone(answer: String, confirmed: (String) -> Unit): String? {
        val prior = disputed.takeIf { state.steps.lastOrNull()?.action == DONE_CHECK }
        disputed = null
        val said = answer.trim()
        if (flowEndSame && said.isEmpty()) {
            android.util.Log.i("Manina", "done: the learned run's checked end screen, every saved step found")
            doneChecked = true
            return null
        }
        // A run that may be learned, or that finished a learned flow, is checked with no answer too.
        if ((said.isEmpty() && !learnable && !flowFinished) || doneChecks >= DoneCheck.MAX) {
            // Out of checks, the run now says what the last check read on the screen: that check stands for it.
            if (prior != null && said.isNotEmpty() && !DoneCheck.differs(said, prior)) doneChecked = true
            return null
        }
        doneChecks++
        val now = try { phone.shot() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; return null }
        val reply = planner(now, Ask("check", plan, historyText(history + DoneCheck.row(said))), always = true)
        android.util.Log.i("Manina", "done check $doneChecks: ${reply.replace('\n', ' ').take(160)}")
        if (reply.isEmpty()) return null
        if (Reopen.done(reply)) {
            val read = Reopen.answer(reply)
            if (!DoneCheck.differs(said, read)) { doneChecked = true; return null }
            // Two consecutive checks on fresh frames agree. Do not let a disputed answer through
            // when the check budget runs out. Any intervening action breaks the pair.
            val measurement = DoneCheck.measurement(read)
            if (measurement != null) {
                if (prior == measurement) {
                    confirmed(measurement)
                    doneChecked = true
                    return null
                }
                disputed = measurement
            }
            return DoneCheck.otherValue(said, read)
        }
        if (auto) { plan = reply; same = 0; emit(state.copy(plan = plan)) }
        return if (said.isEmpty()) DoneCheck.left(reply) else DoneCheck.notMet(said, reply)
    }

    /** Where the list's result was saved (each, collect, RECORD), so the done doesn't write it twice. */
    private var listSaved: String? = null

    /** The records the reader kept since the last step: a row each in the run, and a line in the history. */
    private fun takeRecords() {
        val lines = recorder?.drain().orEmpty()
        if (lines.isEmpty()) return
        lines.forEach { history += "recorded (RECORD): $it" }
        emit(state.copy(steps = state.steps + lines.map { Step(0, RECORD, it, action = "record") }, plan = plan))
    }

    /** REMEMBER / LEARN: into memory (or refused), a row in the run and a line in the history; the phone isn't touched. */
    private fun candidate(d: Decision, s: Shot): Action? = when (d.kind) {
        "tap" -> tapAction(d.x, d.y, s.width.toDouble(), s.height.toDouble())
        "swipe" -> Action("swipe", direction = d.direction)
        "back" -> Action("back")
        else -> null
    }

    /** Why [d] isn't sent as it is (Guards.kt), or null; [PingPong.STUCK], [TapCycle.STUCK]: asking the model again won't help. */
    private fun guard(d: Decision, s: Shot): String? {
        val c = candidate(d, s) ?: return null
        if (RepeatGuard.repeated(c, moves.lastOrNull(), moveChanged)) return RepeatGuard.reason(c.action)
        if (PingPong.repeated(moves, c, pingHeldAt)) {
            if (PingPong.again(moves, c, pingHeldAt)) return PingPong.STUCK
            pingHeldAt = moves.size
            return PingPong.REASON
        }
        val rounds = TapCycle.rounds(goal)
        if (!TapCycle.repeated(moves, c, cycleHeldAt, rounds)) return null
        if (TapCycle.again(moves, c, cycleHeldAt, rounds)) return TapCycle.STUCK
        cycleHeldAt = moves.size
        return TapCycle.REASON
    }

    /** The screen's text when the run reads text (OCR), else none: for RateLimit and Feed. */
    private suspend fun screenText(s: Shot): List<String> {
        if (ocrRunner == null) return emptyList()
        textFrame = null
        textBoxes = try { phone.words(s) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        textFrame = s
        return textBoxes.map { it.text }
    }

    /** The app on screen says it limits how often this can be done: the person decides; unattended, it stops (iOS RateLimit). */
    private suspend fun appLimit(line: String): Boolean {
        val msg = RateLimit.reason(line)
        history += msg
        if (ask(APP_LIMIT + line) != "stop") { history += "The user said to go on."; return true }
        end("needs", msg)
        return false
    }

    /**
     * REMEMBER / LEARN: into memory (or refused); TOOL / GUIDE (own model): looked up by the brain, [ActResult.answer] says
     * what came back. A row in the run and a line in the history; the phone isn't touched.
     */
    private fun keep(n: Int, res: ActResult): Boolean {
        val lookup = res.op == "TOOL" || res.op == "GUIDE"
        val line = if (lookup) res.text else res.answer.trim()
        val said = when {
            lookup -> if (res.op == "TOOL") "looked up: " + res.answer.take(160) else res.answer
            notes == null -> "not kept: memory isn't available in this run"
            res.op == "REMEMBER" -> notes.remember(line)
            else -> notes.learn(line)
        }
        history += "{\"action\": \"${res.op.lowercase()}\", \"text\": ${org.json.JSONObject.quote(line)}} -> $said"
        addStep(Step(n, res.op, line, value = said, action = res.op.lowercase()))
        return true
    }

    /**
     * The learned flow's step for this screen, acted on: the step's result, or null when there is no flow or it was left
     * here (the normal loop goes on from this screen). A sensitive step asks the person first, then leaves the flow.
     */
    private suspend fun fromFlow(n: Int, s: Shot, changed: Boolean): Boolean? {
        val f = flow ?: return null
        // A recorded part ran first, or the person added words: the saved steps no longer fit the run.
        if (state.steps.any { it.op == REPLAY || it.op == STEER }) return leaveFlow("the run went another way").let { null }
        var shot = s
        var choice = flowChoice(f, shot, changed)
        if (choice is FlowChoice.Act && lookAhead) LookAhead.fresh(phone, shot)?.let { now ->
            // the screen moved while the service looked: the same saved step is asked again on it (an end of the
            // saved steps stays the end)
            if (f.undo()) { cur = now; trace(n, now); shot = now; choice = flowChoice(f, now, true) }
        }
        when (choice) {
            null -> return leaveFlow("the saved step doesn't fit this screen").let { null }
            is FlowChoice.Ask -> {
                leaveFlow("a saved step needs the person's yes")
                val label = choice.label.take(80)
                val kind = ai.manina.agent.act.PayGuard.kind(label) ?: ai.manina.agent.act.PayGuard.Kind.Irreversible
                if (ask(CONFIRM + kind.name.lowercase() + ":" + label) == "resume") {
                    yesAt += kind to state.steps.size
                    history += "The user allowed \"$label\"."
                } else {
                    blocked("Tap declined.")
                    noLabels += label
                    history += "The user said no to \"$label\": don't do it, do the rest or finish."
                }
                return null
            }
            is FlowChoice.Act -> {
                val res = choice.result
                android.util.Log.i("Manina", "flow: step $n ${res.op} ${res.text.take(60)}${res.point?.let { " at ${it.first.toInt()},${it.second.toInt()}" } ?: ""}")
                if (res.op == "DONE") {
                    flowFinished = true; flow = null
                    val share = learnedEnd?.takeIf { f.recovered == 0 }?.let { endShare(it, shot) }
                    flowEndSame = share != null && share < Flow.SAME_END
                    android.util.Log.i("Manina", "flow: end ${share?.let { String.format(java.util.Locale.US, "%.2f%%", it * 100) } ?: "-"} from the learned end")
                }
                if (res.op == "OPEN") openedFrom = shot
                try {
                    val more = actOn(n, shot, res, fromFlow = true)
                    if (more && action == null && res.op != "DONE") leaveFlow("nothing was done for the saved step")
                    if (flow != null) planOut = false // the flow goes on: no replan after its OPEN
                    return more
                } catch (e: Throwable) {
                    leaveFlow("the saved step failed: ${e.javaClass.simpleName}")
                    throw e
                }
            }
        }
    }

    private suspend fun flowChoice(f: FlowReplay, s: Shot, changed: Boolean): FlowChoice? = try {
        clock.model { phone.checkReady(); f.next(s, historyText(history), changed) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The service failing is no reason to stop: the normal loop goes on.
        android.util.Log.w("Manina", "flow step: ${(e as? ApiError)?.let { "${it.status} ${it.kind} ${it.code}" } ?: e.toString()}")
        null
    }

    private fun leaveFlow(why: String) {
        val f = flow ?: return
        f.stop()
        flow = null
        openedFrom = null
        android.util.Log.i("Manina", "flow: left ($why) after ${f.calls} calls, ${f.hits} hits, ${f.recovered} recovered, ${f.local} made here, ${f.skipped} swipes left out")
    }

    /**
     * After the flow's OPEN: frames until the app's own screen holds still (changed from where it was opened, the same on
     * two looks running), at most [OPEN_SETTLE_MS]; then the newest one goes on either way.
     */
    private suspend fun opened(first: Shot, from: Shot): Shot {
        var shot = first
        var still = 0
        var away = !from.sameDisplay(first) || Shot.changed(from.gray, first.gray)
        val start = System.currentTimeMillis()
        val end = start + OPEN_SETTLE_MS
        var looks = 0
        while ((still < 2 || !away) && System.currentTimeMillis() < end) {
            looks++
            delay(250)
            val next = try { phone.shot() } catch (e: StaleFrame) { still = 0; continue }
            away = away || !from.sameDisplay(next) || Shot.changed(from.gray, next.gray)
            still = if (away && shot.sameDisplay(next) && !Shot.changed(shot.gray, next.gray)) still + 1 else 0
            shot = next
        }
        android.util.Log.i("Manina", "flow: opened app ${if (still >= 2 && away) "still" else "not still"} after ${System.currentTimeMillis() - start} ms, $looks looks")
        return shot
    }

    /**
     * How far the screen is from the learned run's end: a tap's page may still be sliding in, so frames until it
     * matches or holds still, at most [END_SETTLE_MS].
     */
    private suspend fun endShare(end: ByteArray, first: Shot): Double {
        var shot = first
        var share = Shot.movedShare(end, shot.gray)
        val stop = System.currentTimeMillis() + END_SETTLE_MS
        while (share >= Flow.SAME_END && System.currentTimeMillis() < stop) {
            delay(250)
            val next = try { phone.shot() } catch (e: StaleFrame) { continue }
            val moving = !shot.sameDisplay(next) || Shot.changed(shot.gray, next.gray)
            shot = next
            share = Shot.movedShare(end, shot.gray)
            if (!moving) break
        }
        return share
    }

    /** PayGuard: a tap that pays or can't be undone waits for the person's yes; after a no it is never made. */
    internal suspend fun allowed(stepText: String): Boolean {
        val hit = ai.manina.agent.act.PayGuard.guarded(ai.manina.agent.act.PayGuard.labels(stepText)) ?: return true
        val (kind, label) = hit
        val n = state.steps.size
        if (label in noLabels) { blocked("Tap declined."); history += "The user said no to tapping \"$label\": don't tap it, do the rest or finish."; return false }
        if (!ai.manina.agent.act.PayGuard.asks(kind, askMode, yesAt, n)) return true
        if (ask(CONFIRM + kind.name.lowercase() + ":" + label) == "resume") { yesAt += kind to n; return true }
        blocked("Tap declined.")
        noLabels += label
        history += "The user said no to tapping \"$label\": don't tap it, do the rest or finish."
        return false
    }

    /** One step only a person can do: plan again once from this screen, else the run ends as "needs". */
    private suspend fun handBack(reason: String, allowReplan: Boolean = true): Boolean {
        val msg = WHY[reason] ?: reason
        val s = cur
        if (reason == NoProgress.REASON && auto && part == null && recorder?.on != true &&
            state.steps.any { it.action == "type" } && Safety.searchOnly(goalText())) {
            // Repeated Search can be a request to submit a query whose results are already in front.
            val now = phone.shot()
            val reply = planner(now, Ask("check", plan, historyText(history)), always = true)
            if (Reopen.done(reply)) return checkedResult(guard.step, now, reply)
        }
        if (allowReplan && auto && !retried && s != null) {
            retried = true
            val next = planner(s, Ask("replan", plan, historyText(history)))
            if (next.isNotEmpty()) { plan = next; same = 0; return true }
        }
        when (ask(msg)) {
            "resume" -> {
                history += "The user helped with this step and said to continue."
                same = 0
                unobserved = null
                taps.clear()
                return true
            }
            "skip" -> {
                history += "The user skipped the step \"$lastStep\"; go on with the rest."
                if (auto && s != null) planner(s, Ask("replan", plan, historyText(history))).takeIf { it.isNotEmpty() }?.let { plan = it }
                same = 0; action = null; return true
            }
        }
        end("needs", msg)
        return false
    }

    /** Runs what /act chose. Returns false when the run ends here. */
    private suspend fun act(decision: Decision, res: ActResult, s: Shot, n: Int = 0, checked: Boolean = false, value: (String) -> Unit): Boolean {
        currentCoroutineContext().ensureActive()
        var d = decision
        val text = res.text
        if (d.kind == "done") {
            if (part != null) { partDone = true; history += "part done: ${res.answer.trim().ifEmpty { text }}"; return false }
            var answer = res.answer.trim()
            if (!checked) checkDone(answer) { answer = it }?.let { reason ->
                blocked(reason)
                value(reason); action = null; ocrKind = DONE_CHECK
                return true
            }
            recorder?.audit(goalText(), s)?.let { reason ->
                // iOS recordAudit: the run goes on to fix what the check found
                history += reason
                value(reason); action = null; ocrKind = AUDIT
                return true
            }
            takeRecords()
            val records = recorder?.book?.all().orEmpty()
            if (records.isNotEmpty() && listSaved == null) listSaved = saveResult(goal, "# $goal\n\n" + records.joinToString("\n") { "- $it" } + "\n")
            val listed = (ocrRunner?.notebook.orEmpty() + records).joinToString("\n")
            if (checked) doneChecked = true
            state = state.copy(answer = listOf(answer, listed).filter { it.isNotEmpty() }.joinToString("\n\n"))
            end("done", listed.ifEmpty { "done" }); return false
        }
        // Manina's own screen in front (it didn't step aside, or a tap brought it back): never tap or type in it. It
        // gets a moment to step aside, then Home, and the model looks again. The model's Back is the board's Back key
        // there (it leaves a Manina page such as its settings, as the person would).
        if (d.kind in setOf("tap", "type", "swipe", "back") && phone.selfInFront()) {
            delay(LEAVE_MS)
            if (phone.selfInFront()) {
                // Manina's own screen moving under the key's checks: Home instead
                if (d.kind == "back" && (try { phone.back(); true } catch (e: StaleFrame) { false })) {
                    record(Action("back"))
                    delay(SETTLE_MS)
                    if (!phone.selfInFront()) {
                        history += "Manina's own screen was in front; pressed Back. Look at the new screen."
                        return true
                    }
                }
                phone.home(); record(Action("home"))
                history += "Manina's own screen was in front, so nothing was done on it; went Home. Look at the new screen."
            }
            return true
        }
        if (d.kind == "drag") {
            val path = res.drag ?: throw CheckAction("Check the stroke.")
            if (!allowed(text)) return true
            phone.drag(s, path)
            record(Action("path", drag = path))
            return true
        }
        val ocrStep = if (d.kind !in setOf("open", "type") && ocrRunner != null) OcrStep.parse(text, recorder?.fields.orEmpty()) else null
        // The model chose a tap on this frame: a plan line that reads as a wait ("wait until X shows") doesn't replace
        // it with a local wait (the tap was never sent and the run waited for a screen the tap would have brought).
        if (ocrStep != null && !(d.kind == "tap" && ocrStep is OcrStep.Wait)) runOcrStep(ocrStep, s, value)?.let { return it }
        // The planner's alarm/timer line: the clock's own editor opens with the time set (ClockLine.start clears the
        // clock's task, so the editor the plan's "+" line opened is gone) and the plan's next line saves it. Once per
        // line: with an editor left under it the model picked this line again (Redmi Note 11, Android 12: 45 saves).
        if (d.kind !in setOf("open", "type")) ClockLine.parse(text)?.let { line ->
            if (text in clockLines) history += "\"$text\" is already done (the clock app's editor opened with that time). Do the next plan line."
            else {
                clockLines += text
                if (phone.setClock(line)) {
                    // The next frame records the clock intent.
                    value(text); action = null; ocrKind = "clock"
                    delay(OPEN_MS)
                    return true
                }
            }
        }
        val named = appFromStep(text, phone::isInstalled)
        if (d.kind == "handback" && d.reason == "unsure" && named.isNotEmpty()) d = Decision("open")
        if (d.kind == "handback" && d.reason == "wait") { delay(1000); record(Action("wait")); return true }
        if (d.kind == "handback" && d.reason == "home") {
            phone.home(); record(Action("home")); return true
        }
        // Not sure of a step: nothing is done and the model looks again with that said (iOS has no such gate and taps);
        // the person is asked once it stays unsure [BackToModel.ASK_AFTER] times in the run.
        if (d.kind == "handback" && (d.reason == "unsure" || d.reason == "lost")) return refused(n, d.reason)
        if (d.kind == "handback") return handBack(d.reason)

        if (d.kind == "type") {
            val quoted = textFromStep(text).takeIf { text.any { c -> c in "「“\"'" } }.orEmpty()
            val requested = textFromStep(goalText()).takeIf { goalText().any { c -> c in "「“\"'" } }.orEmpty()
            val v = res.argument.ifEmpty { quoted }.ifEmpty { planner(s, Ask("type", plan, historyText(history), text)) }
            if (v.isEmpty() || quoted.isNotEmpty() && v != quoted || requested.isNotEmpty() && v != requested)
                throw CheckAction(TYPE_HELP)
            phone.enter(v, goalText())
            record(Action("type", text = v))
            value(v)
            return true
        }
        if (d.kind == "open") {
            val subject = ai.manina.agent.act.openSubject(text)
            val v = res.argument.ifEmpty { named }.ifEmpty {
                if (subject.isNotEmpty()) subject else planner(s, Ask("open", plan, historyText(history), text))
            }
            if (subject.isNotEmpty() && phone.appKey(subject) != phone.appKey(v)) throw CheckAction(OPEN_HELP)
            if (Reopen.asked(v, lastOpen, acted - openedAt, phone::appKey)) reopened(v, res, s, value)?.let { return it }
            // The app the run opened last, opened again: a screen that stays as it was is that app in front on its
            // first page. Any other app's launch the screen never shows was dropped, and goes to the person.
            val stayed = BooleanArray(1).takeIf { lastOpen.isNotBlank() && phone.appKey(v) == phone.appKey(lastOpen) }
            if (v.isBlank()) throw CheckAction(OPEN_HELP) // no app named: the model names one
            if (!replayOpen(v, s, stayed)) return openFailed(v, value)
            value(v)
            record(Action("open", app = v))
            if (ai.manina.agent.act.planEndsWithOpen(plan, v, phone::appKey) && !ai.manina.agent.act.planOnlyOpens(goal)) planOut = true
            if (stayed?.get(0) == true) return checkOpened(v, res, s, value)
            return true
        }

        if (d.kind == "key") {
            // iOS's `key`: Return submits a search or a form (the Android model asks for it after typing). Escape is Back.
            when (res.argument.lowercase().trim()) {
                "return", "enter", "search", "go", "done", "send", "next" -> { phone.key("enter"); record(Action("key", text = "enter")) }
                "escape", "esc", "back" -> { phone.back(); record(Action("back")) }
                else -> throw CheckAction("Tap the on-screen button instead of a key.")
            }
            return true
        }
        val proposed = candidate(d, s)
        if (proposed != null && unobserved?.let { Moves.same(it, proposed) } == true) {
            blocked("Check the previous gesture before continuing.")
            return handBack(NoProgress.REASON)
        }
        when (d.kind) {
            "tap" -> {
                if (!allowed(text)) return true
                record(tap(s, d.x, d.y, text))
            }
            "swipe" -> {
                // SWIPE_DOWN for the notification shade or quick settings: from the top edge (the middle only scrolls)
                val direction = if (d.direction == "down") ai.manina.agent.board.Coords.downFor(text) else d.direction
                phone.swipe(s, direction); record(Action("swipe", direction = direction))
            }
            "back" -> { phone.back(); record(Action("back")) }
        }
        return true
    }

    /**
     * Opens [app] and waits for it to show. [stayed] given: a screen that stays as it was is not a failure; stayed[0]
     * says so, and the caller checks the screen against the goal.
     */
    internal suspend fun replayOpen(app: String, before: Shot, stayed: BooleanArray? = null): Boolean {
        if (app.isBlank() || app.length > 160 || !phone.open(app)) return false
        if (phone.checksLaunch && phone.shows(app) != true && !startShown(before, stayed)) {
            // Nothing showed: the start was dropped (Android can drop an app start from the background) or never came.
            // The app's icon on this screen is tapped by its name once, as the person would, and the screen looked at again.
            val at = openByIcon(app) ?: return false
            if (!shownOrUnsure(at, null)) return false
            iconOpens++
        }
        lastOpen = app
        return true
    }

    /** [launched], with a screen that changed but couldn't be confirmed as the app taken as shown: the model looks next. */
    private suspend fun shownOrUnsure(before: Shot, stayed: BooleanArray?): Boolean = try {
        launched(before, stayed)
    } catch (e: CheckAction) {
        if (e.message != OPEN_HELP || phone.selfInFront()) throw e
        history += "The app's screen couldn't be confirmed after the open; look at the screen."
        true
    }

    /**
     * [shownOrUnsure], with a start that left Manina's own screen in front taken as not shown: [openFailed] then goes
     * Home with the board's key and taps the app's icon (a phone can drop a start Manina makes from its own screen).
     */
    private suspend fun startShown(before: Shot, stayed: BooleanArray?): Boolean = try {
        shownOrUnsure(before, stayed)
    } catch (e: CheckAction) {
        if (e.message != OPEN_HELP || !phone.selfInFront()) throw e
        false
    }

    /** Opens that failed in this run (iOS AgentLoop.openStuckAfter): the person is asked at BackToModel.ASK_AFTER. */
    private var failedOpens = 0

    /**
     * An open the phone refused or never showed (a Xiaomi phone blocks app starts from the background until the person
     * allows it): Home with the board's key and the app's icon there, as the person would; not there, the model is
     * told to find it (another Home page, the app drawer, search). Only the ASK_AFTER-th failed open asks the person.
     */
    private suspend fun openFailed(app: String, value: (String) -> Unit): Boolean {
        val label = phone.label(app) ?: app
        if (++failedOpens >= BackToModel.ASK_AFTER) { failedOpens = 0; return handBack(OPEN_HELP, allowReplan = false) }
        // The previous fallback already pressed Home, even when it changed the screen by leaving another app.
        val previous = state.steps.lastOrNull()
        if (previous?.action == "home" && previous.op == "OPEN" &&
            phone.appKey(previous.value) == phone.appKey(app) && !phone.selfInFront()) {
            blocked("Open by name failed on this screen. Find the $label icon using the app drawer or launcher search.")
            planOut = auto
            value(app)
            action = null
            ocrKind = "check"
            return true
        }
        // Home was pressed but not confirmed (the screen moved under the check): the next look shows where it is.
        try { phone.home() } catch (e: CancellationException) { throw e } catch (e: StaleFrame) { } catch (e: CheckAction) { }
        catch (e: BoardError) { if (!e.uncertain) throw e }
        delay(SETTLE_MS)
        val at = try { openByIcon(app) } catch (e: CancellationException) { throw e } catch (e: StaleFrame) { null }
        if (at != null && (try { shownOrUnsure(at, null) } catch (e: CheckAction) { false })) {
            iconOpens++
            lastOpen = app
            value(app)
            record(Action("open", app = app))
            return true
        }
        // Told as it is: Home when Manina's screen went out of the way, else that the Home key didn't get there.
        history += if (!phone.selfInFront()) "Opening $label by its name didn't work: the phone didn't start it. Home is in front now: " +
            "find the $label icon (another Home page, the app drawer or the Home search) and tap it."
        else "Opening $label by its name didn't work and Home didn't come up: Manina's own screen is still in front. Do HOME, " +
            "then find the $label icon and tap it."
        android.util.Log.i("Manina", "open $label failed ($failedOpens); the model looks for its icon (manina in front: ${phone.selfInFront()})")
        value(app)
        record(Action("home"))
        // Show the planner the fresh launcher before attempting another start.
        if (!phone.selfInFront()) planOut = auto
        return true
    }

    /** Looks (250 ms apart) for the chooser to hold still after the icon's tap: up to 1.5 s, after its slide-in. */
    private val CHOOSER_LOOKS = 6

    /** How many opens went through the app's icon on screen (openByIcon) in this run. */
    internal var iconOpens = 0
        private set

    /**
     * The app's label on the current screen (a Home screen, a folder) tapped once: the frame it was tapped on, or null
     * when it isn't there or the phone's chooser between it and its dual-app copy didn't open it ([mainCopy]).
     */
    private suspend fun openByIcon(app: String): Shot? {
        val s = look()
        if (phone.selfInFront()) return null
        val label = phone.label(app) ?: return null
        val lines = phone.words(s)
        // The app and its dual-app copy on one Home page: the first is the app itself.
        val at = ai.manina.agent.ocr.TapText.find(label, lines, s.width, s.height) as? ai.manina.agent.ocr.TapText.Found.At
            ?: DualChooser.main(label, lines, s.width, s.height) ?: return null
        history += "The launch of $label didn't show; tapped its icon on the screen."
        tap(s, at.x, at.y, label)
        return if (mainCopy(app, label)) s else null
    }

    /**
     * After the icon's tap: a chooser between the app and its dual-app copy (Xiaomi's 应用双开) is tapped once on its
     * first, the main copy, when the screen holds still (a tap on the sheet while it slides in closes it). False when
     * the chooser's tap didn't bring the app to the front: the model is told and looks.
     */
    private suspend fun mainCopy(app: String, label: String): Boolean {
        // The app in front (Android says so as soon as it is): no chooser, nothing more to wait for.
        if (phone.shows(app) == true || phone.selfInFront()) return true
        var still = look()
        for (i in 1..CHOOSER_LOOKS) {
            delay(250)
            val next = try { phone.fresh(still) } catch (e: CancellationException) { throw e } catch (e: Exception) { break }
            val held = still.sameDisplay(next) && Shot.similar(still.gray, next.gray)
            still = next
            if (held) break
        }
        val at = DualChooser.main(label, phone.words(still), still.width, still.height) ?: return true // no chooser
        history += "The phone asked which copy of $label to open; tapped the first one (the app itself, not its dual-app copy)."
        android.util.Log.i("Manina", "open $label: dual-app chooser, tapped the first copy")
        tap(still, at.x, at.y, label)
        if (phone.shows(app) != false) return true
        history += "The chooser's tap didn't bring $label to the front; look at the screen."
        return false
    }

    /**
     * Whether a launch showed. False only when the screen stayed as it was with Manina out of the way (nothing
     * happened: [openByIcon] may help); other ways it didn't show ask the person (CheckAction).
     */
    private suspend fun launched(before: Shot, stayed: BooleanArray?): Boolean {
        delay(OPEN_MS)
        var current = look()
        var previous: Shot? = null
        // A launch can show a transition first. Observe again without launching a second time. The app is opened by
        // its package, so a new screen that holds still is it; many apps show no title with their name (Calculator
        // and Clock on our MIUI test phone), so none is needed.
        for (sample in 1..4) {
            // The display turned (a game opening in landscape) with Manina out of the way: the app is in front.
            if (!before.sameDisplay(current)) { if (!phone.selfInFront()) break; throw CheckAction(OPEN_HELP) }
            val unmoved = Shot.similar(before.gray, current.gray)
            val shown = !phone.selfInFront() && !unmoved && !Safety.overlay(phone.words(current))
            if (shown && previous != null && Shot.similar(previous.gray, current.gray)) break
            // A new screen on two looks running that never holds still (a feed playing videos, a game): it is the app.
            if (shown && previous != null && sample == 4) break
            // Relaunched on the page it showed (on our test phone: one frame of transition, then the same screen)
            if (sample == 4 && stayed != null && unmoved && !phone.selfInFront() && !Safety.overlay(phone.words(current))) {
                stayed[0] = true
                break
            }
            if (sample == 4) { if (unmoved && !phone.selfInFront()) return false; throw CheckAction(OPEN_HELP) }
            previous = current.takeIf { shown }
            delay(250)
            current = try { phone.fresh(current) } catch (e: Exception) {
                if (e is CancellationException) throw e
                // no newer frame: a still new screen that isn't Manina's is the app; the same screen, nothing
                // happened; anything else goes to the person
                if (shown) break
                if (unmoved && !phone.selfInFront()) return false
                throw CheckAction(OPEN_HELP)
            }
        }
        return true
    }

    /**
     * [app] was opened just now and is asked for again (Reopen.kt): not opened again; the screen is checked against
     * the goal once. Asked for again with nothing done since (or with the person's own steps) the run hands back.
     * Null: open it (the run moved on in the app since, and a fresh start of it is what is asked).
     */
    private suspend fun reopened(app: String, res: ActResult, s: Shot, value: (String) -> Unit): Boolean? {
        if (!toldOpen) return checkOpened(app, res, s, value)
        if (auto && acted > openedAt) return null
        blocked(Reopen.note(app))
        value(app); ocrKind = "check"
        return handBack("lost", allowReplan = false)
    }

    /** [app] is in front: the screen is checked against the goal. Done ends the run as done; otherwise it goes on from here. */
    private suspend fun checkOpened(app: String, res: ActResult, s: Shot, value: (String) -> Unit): Boolean {
        toldOpen = true
        lastOpen = app
        value(app); ocrKind = "check"
        val answer = planner(s, Ask("check", plan, historyText(history)), always = true)
        if (Reopen.done(answer)) return act(Decision("done"), res.copy(answer = Reopen.answer(answer)), s, checked = true) {}
        blocked(Reopen.note(app))
        if (answer.isEmpty()) return handBack("lost", allowReplan = false)
        // A plan that only opens the app again is no plan from here: the person's own steps stay, as with no planner.
        if (auto && !Reopen.onlyOpens(answer, app, { appFromStep(it, phone::isInstalled).ifEmpty { ai.manina.agent.act.openSubject(it) } }, phone::appKey)) {
            plan = answer; same = 0
            emit(state.copy(plan = plan))
        }
        return true
    }

    /** A plan line the app runs itself with OCR; null: not done that way, the model's own action goes on. */
    private suspend fun runOcrStep(step: OcrStep, s: Shot, value: (String) -> Unit): Boolean? {
        val runner = ocrRunner ?: return null
        when (step) {
            is OcrStep.Tap -> {
                if (!allowed(step.words)) return true
                // OCR failing is no reason to stop: the model's own point is the fallback
                val found = try { runner.place(step.words, s) } catch (e: CancellationException) { throw e } catch (e: Exception) { TapText.Found.None }
                if (found !is TapText.Found.At) { history += "tap \"${step.words}\" by its words: ${TapText.miss(step.words, found)}; tapped where the model saw it"; return null }
                value(step.words)
                record(tap(s, found.x, found.y, step.words))
                return true
            }
            is OcrStep.Wait -> {
                val o = runner.wait(step)
                history += "{\"action\": \"wait\", \"text\": ${org.json.JSONObject.quote(step.text)}} -> ${o.line}"
                value(o.line); action = null; ocrKind = "wait"
                return o.ok || handBack("wait: ${o.line}")
            }
            is OcrStep.Each, is OcrStep.Collect -> {
                val o = if (step is OcrStep.Each) runner.each(step) else runner.collect(step as OcrStep.Collect)
                takeRecords()
                emptyLists = if (o.added == 0) emptyLists + 1 else 0
                var line = o.line
                val kept = runner.notebook + recorder?.book?.all().orEmpty()
                if (o.listDone && kept.isNotEmpty()) {
                    val path = saveResult(goal, "# $goal\n\n" + kept.joinToString("\n") { "- $it" } + "\n").also { listSaved = it }
                    line += if (path != null) ". The list is done and saved to $path: finish with done" else ". The list is done: finish with done"
                }
                history += line
                value(line); action = null; ocrKind = if (step is OcrStep.Each) "each" else "collect"
                // the same list step bringing nothing twice: another round would only scroll on
                if (!o.ok || emptyLists >= 2) return handBack(line)
                return true
            }
        }
    }
}
