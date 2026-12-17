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
import ai.manina.agent.capture.SecureScreen
import ai.manina.agent.capture.Shot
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
    internal val phone: Phone,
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
    private val ocrForRecord: Ocr? = ocr,
) {
    companion object {
        const val DEFAULT_MAX_STEPS = 100
        const val SETTLE_MS = 700L
        /** Extra wait after launching an app: a cold start on an older phone takes well over SETTLE_MS. */
        const val OPEN_MS = 1500L
        const val LIMIT = "limit"
        /** The help reason while the board is being reconnected (no answer is asked for). */
        const val RECOVER = "recover"
        const val STEER = "steer"
        /** A record the RECORD reader kept (n 0: no frame of its own). */
        const val RECORD = "RECORD"
        /** A done held back by the record check: what it found. */
        const val AUDIT = "audit"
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
        const val TYPE_HELP = "type the text"
        const val OPEN_HELP = "open the app"
        /** Help reasons, in English (run.json, history); ui shows them localized (AppViewModel.helpText). */
        val WHY = mapOf(
            "home" to "go to the Home Screen", "wait" to "wait for the phone", "unsure" to "Manina isn't sure about this step",
            "offscreen" to "what Manina wants to tap isn't on the screen", "lost" to "Manina is lost on this screen",
            "secure" to "this screen is hidden from screen sharing: do this step yourself, then continue",
            "blurred" to "the phone blurs this screen for screen sharing: turn its screen-sharing protection off in Settings, or do this step yourself, then continue",
        )
    }

    var state = RunState(UUID.randomUUID().toString(), goal)
        private set

    private var auto = steps.isBlank()
    private var doneCheckedAt: String? = null
    private var plan = formatPlan(ai.manina.agent.act.planLines(steps.ifBlank { cachedPlan }))
    /** The run started from a saved plan. */
    val usedCachedPlan = steps.isBlank() && plan.isNotEmpty()
    /** The plan this run started from: the saved one or the planner's first (what PlanCache keeps). */
    var firstPlan = if (usedCachedPlan) plan else ""
        private set
    internal val history = mutableListOf<String>()
    private var last: Shot? = null
    private var cur: Shot? = null
    private var action: Action? = null
    private var same = 0
    /** Clock lines (ClockLine.kt) already set in this run. */
    private val clockLines = mutableSetOf<String>()
    private var retried = false
    internal var lastOpen = ""
    internal var prev = ""
    private var lastStep = ""
    private var prevStep = ""
    private var prevChanged = false
    private val yesAt = mutableListOf<Pair<ai.manina.agent.act.PayGuard.Kind, Int>>()
    private val noLabels = mutableSetOf<String>()
    internal val ocrRunner = ocr?.let { OcrRunner(phone, it, gate = { if (control.gate()) delay(LEAVE_MS) }) }
    private var emptyLists = 0
    /** The step's action when OCR ran it with no Action of its own (wait, each, collect). */
    private var ocrKind = ""
    // Guards.kt: the moves sent (each judged on the next screen), whether the last one changed it, the screen's text.
    private val moves = mutableListOf<Action>()
    private var moveChanged = true
    private var pingHeldAt: Int? = null
    private val noProgress = NoProgress()
    private var seenLines = emptyList<String>()
    private var recorder: Recorder? = null
    /** The step going on's stopwatch (StepTiming.kt): stamped on its row with when it began. */
    internal var clock = StepClock()
    /** The plan as the action model sees it (a RECORD line is the app's job, not a step). */
    private fun actPlan() = if (recorder?.on == true) Record.forActor(plan) else plan

    private fun emit(s: RunState) { state = s; update(s) }
    internal fun end(status: String, message: String, error: ApiError? = null) =
        emit(state.copy(status = status, message = message, error = error, plan = plan))

    suspend fun run(): RunState {
        val ctx = currentCoroutineContext()
        recorder = reader?.let { Recorder(it, auditor, ocrForRecord, goal, CoroutineScope(ctx + SupervisorJob(ctx[Job]))) }
        ocrRunner?.recordItem = recorder?.let { r -> r::now }
        try {
            // The task starts from Manina itself: go Home first, or the planner plans for Manina's own screen
            // (Mi Note 2026-11-30: "在设置里搜索蓝牙" planned "tap Start"). Guide mode leaves it to the person.
            if (phone is BoardPhone) { runCatching { phone.home() }; delay(SETTLE_MS * 2) }
            var n = ScriptRun(this, recorded, until, maxLoops).run(1)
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
        } catch (e: ApiError) {
            end("error", e.message.orEmpty(), e)
        } catch (e: Exception) {
            end("error", e.message ?: e.toString())
        }
        recorder?.close()
        notes?.keepLessons(state.status == "done")
        return state
    }

    /** One step; null when the board dropped and came back (the step is asked again on a fresh frame). */
    internal suspend fun tryStep(n: Int): Boolean? = try {
        step(n)
    } catch (e: SecureScreen) {
        // A black frame (a password field, a protected app) or a blurred one (the phone's own screen-sharing
        // protection): the model can't see it. The person does this step (or turns that protection off) and goes on;
        // Stop, or no answer, ends the run as before.
        if (ask(WHY.getValue(if (e.blurred) "blurred" else "secure")) !in setOf("resume", "skip")) throw e
        history += "The screen was hidden from screen sharing; the user handled it and said to continue."
        action = null; last = null
        null
    } catch (e: Exception) {
        if (e is CancellationException || e is ApiError) throw e
        emit(state.copy(help = RECOVER))
        val back = control.recover(e)
        emit(state.copy(help = ""))
        if (!back) throw e
        action = null; last = null
        null
    }

    /** The frame the next look takes when Look ahead found the screen still (LookAhead.settle), else a new one. */
    private var settled: Shot? = null

    /** Between steps: SETTLE_MS, or with Look ahead until the screen is nearly still. */
    internal suspend fun settle() {
        if (lookAhead) settled = LookAhead.settle(phone) else delay(SETTLE_MS)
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
        val words = control.steering().map { it.trim().take(500) }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        delay(LEAVE_MS) // they were typed in Manina, which is on its way out
        val s = phone.shot()
        for (w in words) addStep(Step(0, STEER, w, action = STEER)) // n 0: no frame of its own
        if (auto || plan.isNotEmpty()) {
            val next = runCatching { brain.plan(goalText(), s.base64, state.id, if (plan.isEmpty()) Ask("plan") else Ask("replan", plan, historyText(history))) }.getOrDefault("")
            if (next.isNotEmpty()) { plan = next; same = 0; emit(state.copy(plan = plan)) }
        }
        return s
    }

    /** Shows the help panel and waits. Take over lets go of the phone and asks again: Continue or Skip. */
    internal suspend fun ask(reason: String): String {
        var takingOver = false
        while (true) {
            emit(state.copy(help = reason, takingOver = takingOver))
            val answer = clock.waiting { control.help(reason, takingOver) }
            emit(state.copy(help = "", takingOver = false))
            moves.clear(); pingHeldAt = null; noProgress.reset(); moveChanged = true // the person may have changed the screen
            if (answer != "takeover") return answer
            runCatching { phone.reset() }
            takingOver = true
        }
    }

    fun setPaused(p: Boolean) = emit(state.copy(paused = p))

    private suspend fun planner(s: Shot, ask: Ask): String {
        if (!auto) return ""
        return try {
            clock.model { brain.plan(listOf(goalText(), memory, context).filter { it.isNotEmpty() }.joinToString("\n\n"), s.base64, state.id, ask) }
        } catch (e: ApiError) {
            android.util.Log.w("Manina", "planner ${ask.kind}: ${e.status} ${e.kind} ${e.code} ${e.detail.take(200)}") // else an empty plan says nothing
            // Out for today, or no balance for the planner: carry on with what we have, ask no more this run.
            if (e.kind == "limit" || e.kind == "topup" || e.kind == "rate_day") auto = false
            if (e.kind == "signin" || e.kind == "content" || e.kind == ai.manina.agent.trial.TrialWire.KIND) throw e // free line: final
            ""
        }
    }

    private fun record(a: Action) { action = a; retried = false }

    /** The last step with a frame learns whether the screen changed after it. */
    private fun markChanged(changed: Boolean) {
        val i = state.steps.indexOfLast { it.n > 0 }.takeIf { it >= 0 } ?: return
        emit(state.copy(steps = state.steps.toMutableList().also { it[i] = it[i].copy(changed = changed) }))
    }

    internal fun addStep(st: Step) =
        emit(state.copy(steps = state.steps + if (st.n > 0 && st.timing == null) st.copy(t = clock.t, timing = clock.timing()) else st, plan = plan))

    /** One /act call, timed as the step's model part. */
    private suspend fun askModel(s: Shot) = clock.model { brain.act(goalText(), s.base64, actPlan(), historyText(history), state.id) }

    private suspend fun step(n: Int): Boolean {
        clock = StepClock()
        val still = settled.also { settled = null }
        val s = takeSteering() ?: still ?: clock.frame { phone.shot() }
        cur = s
        trace(n, s)
        takeRecords()
        val a = action
        val lines = clock.check { screenText(s) }
        moveChanged = true
        if (last != null && a != null) {
            val changed = Shot.changed(last!!.gray, s.gray)
            same = if (changed) 0 else same + 1
            history += historyLine(a, changed)
            if (a.action == "swipe") Feed.reached(lines, seenLines)?.let { history[history.lastIndex] += "; " + Feed.result(it) }
            markChanged(changed)
            prev = a.action; action = null
            prevStep = lastStep; prevChanged = changed
            moves += a; moveChanged = changed
            RateLimit.shown(lines, seenLines)?.let { seenLines = lines; return appLimit(it) }
            if (noProgress.note(a, changed)) { seenLines = lines; return handBack(NoProgress.REASON) }
        }
        seenLines = lines
        if (plan.isEmpty()) {
            firstPlan = planner(s, Ask("plan"))
            plan = firstPlan.ifEmpty { formatPlan(listOf(goal)) } // no planner: the goal is the one step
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
    private suspend fun actOn(n: Int, s: Shot, first: ActResult): Boolean {
        var res = first
        if (res.op in KEPT) return keep(n, res)
        var d = decide(res, AUTO_MIN_OP_PROB)
        var why = guard(d, s)
        if (why == PingPong.STUCK) return handBack(why)
        for (round in 0 until 2) { // held back: the model is asked again on this screen, a repeat once more plainly
            if (why == null) break
            history += why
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
                history += "Not done yet: the plan still has \"$next\". Do that step now."
                res = askModel(s)
                d = decide(res, AUTO_MIN_OP_PROB)
            }
        }
        var st = Step(n, res.op, res.text, confidence = res.confidence)
        if (auto && shouldReplan(d, same)) {
            val next = planner(s, Ask("replan", plan, historyText(history)))
            if (next.isNotEmpty()) {
                plan = next; same = 0
                if (d.kind == "handback") { addStep(st.copy(value = "replanned")); return true }
            }
        }
        if (lastStepDone(d, res.text, plan, prevStep, prevChanged)) d = Decision("done")
        lastStep = res.text
        ocrKind = ""
        val more = clock.actions { act(d, res, s) { st = st.copy(value = it) } }
        action?.let { a -> st = st.copy(action = a.action, x = a.x, y = a.y, value = st.value.ifEmpty { a.direction }) } ?: ocrKind.ifEmpty { null }?.let { st = st.copy(action = it) }
        if (!more && d.kind == "done") st = st.copy(action = "done") // not "" (shown as handed back)
        addStep(st)
        if (more) last = s
        return more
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

    /** Why [d] isn't sent as it is (Guards.kt), or null; [PingPong.STUCK]: asking the model again won't help. */
    private fun guard(d: Decision, s: Shot): String? {
        val c = candidate(d, s) ?: return null
        if (RepeatGuard.repeated(c, moves.lastOrNull(), moveChanged)) return RepeatGuard.reason(c.action)
        if (!PingPong.repeated(moves, c, pingHeldAt)) return null
        if (PingPong.again(moves, c, pingHeldAt)) return PingPong.STUCK
        pingHeldAt = moves.size
        return PingPong.REASON
    }

    /** The screen's text when the run reads text (OCR), else none: for RateLimit and Feed. */
    private suspend fun screenText(s: Shot): List<String> {
        val r = ocrRunner ?: return emptyList()
        return try { r.lines(s).map { it.text } } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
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

    /** PayGuard: a tap that pays or can't be undone waits for the person's yes; after a no it is never made. */
    internal suspend fun allowed(stepText: String): Boolean {
        val hit = ai.manina.agent.act.PayGuard.guarded(ai.manina.agent.act.PayGuard.labels(stepText)) ?: return true
        val (kind, label) = hit
        val n = state.steps.size
        if (label in noLabels) { history += "The user said no to tapping \"$label\": don't tap it, do the rest or finish."; return false }
        if (!ai.manina.agent.act.PayGuard.asks(kind, askMode, yesAt, n)) return true
        if (ask(CONFIRM + kind.name.lowercase() + ":" + label) == "resume") { yesAt += kind to n; return true }
        noLabels += label
        history += "The user said no to tapping \"$label\": don't tap it, do the rest or finish."
        return false
    }

    /** One step only a person can do: plan again once from this screen, else the run ends as "needs". */
    private suspend fun handBack(reason: String): Boolean {
        val msg = WHY[reason] ?: reason
        val s = cur
        if (auto && !retried && s != null) {
            retried = true
            val next = planner(s, Ask("replan", plan, historyText(history)))
            if (next.isNotEmpty()) { plan = next; same = 0; return true }
        }
        when (ask(msg)) {
            "resume" -> { history += "The user helped with this step and said to continue."; same = 0; failedOpens.clear(); return true }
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
    private suspend fun act(decision: Decision, res: ActResult, s: Shot, value: (String) -> Unit): Boolean {
        var d = decision
        val text = res.text
        if (d.kind == "done") {
            if (part != null) { partDone = true; history += "part done: ${res.answer.trim().ifEmpty { text }}"; return false }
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
            state = state.copy(answer = listOf(res.answer.trim(), listed).filter { it.isNotEmpty() }.joinToString("\n\n"))
            end("done", listed.ifEmpty { "done" }); return false
        }
        // Manina's own screen in front (it didn't step aside, or a tap brought it back): never tap or type in it. It
        // gets a moment to step aside, then Home, and the model looks again.
        if (d.kind in setOf("tap", "type", "swipe", "back") && phone.selfInFront()) {
            delay(LEAVE_MS)
            if (phone.selfInFront()) {
                phone.home(); record(Action("home"))
                history += "Manina's own screen was in front, so nothing was done on it; went Home. Look at the new screen."
            }
            return true
        }
        val ocrStep = if (ocrRunner != null) OcrStep.parse(text, recorder?.fields.orEmpty()) else null
        if (ocrStep != null) runOcrStep(ocrStep, s, value)?.let { return it }
        // The planner's alarm/timer line: the clock's own editor opens with the time set (ClockLine.start clears the
        // clock's task, so the editor the plan's "+" line opened is gone) and the plan's next line saves it. Once per
        // line: with an editor left under it the model picked this line again (Redmi Note 11, Android 12: 45 saves).
        ClockLine.parse(text)?.let { line ->
            if (text in clockLines) history += "\"$text\" is already done (the clock app's editor opened with that time). Do the next plan line."
            else {
                clockLines += text
                if (runCatching { phone.setClock(line) }.getOrDefault(false)) {
                    history += "{\"action\": \"clock\", \"text\": ${org.json.JSONObject.quote(text)}} -> the clock app's editor opened with that time set; save or start it next"
                    value(text); action = null; ocrKind = "clock"
                    delay(OPEN_MS)
                    return true
                }
            }
        }
        val known = { name: String -> phone.isInstalled(name) }
        // A step "打开X" naming an app we know always goes through Open, whatever op the model picked. Not twice in a
        // row, and not once opening it failed: then the model's own way there (Home, the icon) goes on.
        val stepApp = appFromStep(text, known).takeUnless { it.lowercase() in failedOpens }.orEmpty()
        if (stepApp.isNotEmpty() && d.kind != "type" && !(prev == "open" && lastOpen == stepApp)) d = Decision("open")
        if (d.kind == "handback" && d.reason == "unsure") {
            if (stepApp.isNotEmpty()) d = Decision("open") else {
                val quoted = textFromStep(text)
                if (quoted.isNotEmpty() && runCatching { phone.type(quoted) }.isSuccess) {
                    value(quoted); record(Action("type", text = quoted)); return true
                }
            }
        }
        if (d.kind == "handback" && d.reason == "wait") { delay(1000); record(Action("wait")); return true }
        if (d.kind == "handback" && d.reason == "home") {
            if (runCatching { phone.home() }.isSuccess) { record(Action("home")); return true }
        }
        if (d.kind == "handback" && d.reason == "unsure") return handBack("unsure") // unattended: no guesses
        if (d.kind == "handback") return handBack(d.reason)

        if (d.kind == "type" || d.kind == "open") {
            var v = if (d.kind == "open") stepApp else ""
            if (v.isEmpty()) v = planner(s, Ask(d.kind, plan, historyText(history), text))
            if (v.isEmpty() && d.kind == "open") v = goalApp()
            if (v.isEmpty()) return handBack((if (d.kind == "type") TYPE_HELP else OPEN_HELP) + " ($text)")
            value(v)
            val ok = if (d.kind == "type") {
                record(Action("type", text = v)); runCatching { phone.type(v) }.isSuccess && pasted(v, s)
            } else {
                record(Action("open", app = v)); lastOpen = v
                val launched = runCatching { phone.open(v) }.getOrDefault(false)
                val shown = launched && opened(v, s)
                // The same app failing a second time: the person is asked, instead of the run trying it again and again.
                if (!shown && !failedOpens.add(v.lowercase())) return handBack("$OPEN_HELP ($v)")
                // A launch the screen didn't show goes on too: opened() told the model, which picks the way there.
                // Not installed under that name: go Home and let the next steps find it.
                launched || runCatching { phone.home() }.isSuccess.also { if (it) record(Action("home")) }
            }
            return ok || handBack("${d.kind} \"$v\"")
        }

        when (d.kind) {
            "tap" -> {
                if (!allowed(text)) return true
                phone.tap(s, d.x, d.y, text); record(tapAction(d.x, d.y, s.width.toDouble(), s.height.toDouble()))
            }
            "swipe" -> { phone.swipe(s, d.direction); record(Action("swipe", direction = d.direction)) }
            "back" -> { phone.back(); record(Action("back")) }
        }
        return true
    }

    /** Apps (lowercase) whose open failed this run: a second failure asks the person, and the plan line no longer forces open. */
    private val failedOpens = mutableSetOf<String>()

    /**
     * An open with no app named in its plan line ("tap the icon to open the app"): the app this run opened last, else
     * the installed app the goal names. Otherwise the person would be asked to open an app the goal already names.
     */
    private fun goalApp(): String = lastOpen.ifEmpty { phone.appIn(goal) }

    /**
     * Whether an app launch showed on screen. Some phones drop a launch from the background without an error, and an
     * app already in front looks the same: the model is told and picks the way on (Home and the icon, or carry on).
     */
    private suspend fun opened(app: String, before: Shot): Boolean {
        if (!phone.checksLaunch) return true
        delay(OPEN_MS)
        val after = try { phone.shot() } catch (e: CancellationException) { throw e } catch (e: Exception) { return true }
        if (Shot.changed(before.gray, after.gray)) return true
        history += "{\"action\": \"open\", \"app\": ${org.json.JSONObject.quote(app)}} -> the screen did not change: " +
            "if $app is not on screen, this phone dropped the launch; go Home, find its icon (swipe up for all apps) and tap it instead of open"
        return false
    }

    /**
     * Whether typed text reached the screen. Keys typed while a field is still taking focus are lost (a browser's
     * start page moves its search box into the address bar first): when the screen did not change, select the field's
     * text and type again, then paste it from the clipboard. Still nothing: the person is asked (the text is on the
     * clipboard) instead of the run going on as if it had been typed.
     */
    private suspend fun pasted(text: String, before: Shot): Boolean {
        if (!phone.checksLaunch) return true
        repeat(3) { attempt ->
            delay(SETTLE_MS)
            val after = try { phone.shot() } catch (e: CancellationException) { throw e } catch (e: Exception) { return true }
            if (Shot.changed(before.gray, after.gray)) return true
            if (attempt < 2) runCatching { phone.retype(text, paste = attempt == 1) }
        }
        return false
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
                phone.tap(s, found.x, found.y, step.words); record(tapAction(found.x, found.y, s.width.toDouble(), s.height.toDouble()))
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
