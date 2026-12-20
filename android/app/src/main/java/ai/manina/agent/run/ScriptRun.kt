// A saved intent's recorded steps, run before the model (ios/IPhoneAgent/Agent/ScriptRunner.swift, Replay.swift):
// - a move (tap, swipe, type, home, back, open, wait) is done without the model while the screen matches its
//   reference screen; a tap that names what it tapped ("label") is found by those words when the run reads text;
// - `ai GOAL` hands one part to the action model, with no planner, until it says done;
// - `read WHAT` reads this screen's rows into the run's notebook (on-device OCR, as `collect` does), `write` puts the
//   notebook on the clipboard, `progress` notes where the run is; `manual REASON` waits for the person;
// - with `until`, the steps run again until the condition holds on screen, at most maxLoops rounds.
// A plain recording (moves only, no until) keeps the old behaviour: the first miss hands the rest of the task to the
// model for good. In a script a missed move is repaired by the model and the script goes on; a missed tap nothing
// names is skipped. Android has no full reference screen, so an unlabelled tap is never named by the text near it.
package ai.manina.agent.run

import ai.manina.agent.act.Action
import ai.manina.agent.act.historyLine
import ai.manina.agent.api.ApiError
import ai.manina.agent.capture.SecureScreen
import ai.manina.agent.capture.Shot
import ai.manina.agent.ocr.TapText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject

internal class ScriptRun(private val loop: RunLoop, private val steps: List<ReplayStep>, until: String?, maxLoops: Int) {
    private val until = until?.trim()?.ifEmpty { null }
    private val maxLoops = maxOf(1, maxLoops)
    /** A script runs to its end and repairs a missed move with the model; a plain recording hands over at the first miss. */
    val isScript = this.until != null || steps.any { it.name in KINDS }
    private var n = 1

    companion object {
        /** Steps a script runs itself besides moves (iOS Replay.scriptKinds). */
        val KINDS = setOf("ai", "read", "progress", "write", "manual")
        /** iOS subGoalSteps: the model's steps for one part before the person is asked (Keep going: as many again). */
        const val PART_STEPS = 12
        /** iOS's rounds for Repeat until when the intent sets none. */
        const val DEFAULT_LOOPS = 5
        private const val REFUSED = "refused"

        /** iOS repairGoal: the step in words, never its x/y; the model may skip a step this screen doesn't need. */
        fun repairGoal(a: JSONObject, i: Int) = "Recorded step $i was: ${Replay.words(a)}. Do that on this screen if it still applies. " +
            "If it does not apply on this screen, or the task does not need it, say done to skip it."
    }

    /** Runs the steps from frame number [first]: the next frame number, or null when the run ended here. */
    suspend fun run(first: Int): Int? {
        n = first
        if (steps.isEmpty()) return n
        if (!isScript) { plain(); return n }
        var loops = 0
        while (true) {
            for ((i, r) in steps.withIndex()) if (!scriptStep(i + 1, r)) return null
            val cond = until ?: return n // the model checks the goal and finishes
            if (holds(cond)) {
                val kept = loop.notebook().size
                loop.scriptDone(if (kept == 0) cond else "$kept items collected")
                return null
            }
            if (loops + 1 >= maxLoops) { loop.end("needs", "still not true after $maxLoops rounds: $cond"); return null }
            loops++
            row("PROGRESS", "round ${loops + 1} of at most $maxLoops", "progress")
        }
    }

    private suspend fun screen(): Shot = try {
        loop.phone.shot()
    } catch (e: ai.manina.agent.board.BoardError) {
        loop.recover(e)
        loop.phone.shot()
    }

    /** Moves only: done while each screen matches; the first miss (or a move that changed nothing) hands over. */
    private suspend fun plain() {
        for (r in steps) {
            if (loop.control.gate()) delay(RunLoop.LEAVE_MS)
            val why = move(r, screen()) ?: continue
            loop.history += "replay: \"${Replay.words(r.action)}\" $why; the model goes on from here"
            return
        }
    }

    /** One step of a script; false when the run ended. */
    private suspend fun scriptStep(i: Int, r: ReplayStep): Boolean {
        if (loop.control.gate()) delay(RunLoop.LEAVE_MS)
        val o = r.action
        when (r.name) {
            "ai" -> return part(o.optString("goal"), o.optInt("budget", PART_STEPS).takeIf { it > 0 } ?: PART_STEPS)
            "manual" -> return manual(o.optString("reason"))
            "read" -> read(o.optString("what"))
            "write" -> write()
            "progress" -> row("PROGRESS", o.optString("text"), "progress")
        }
        if (r.name in KINDS) return true
        val why = move(r, screen()) ?: return true
        if (why == REFUSED || (r.name == "tap" && why.startsWith("miss") && o.optString("label").length < 2)) {
            // only its spot is known, and on another screen that spot is something else: skipped, not repaired by it
            row("SKIPPED", if (why == REFUSED) "skipped recorded step $i: you said no" else "skipped recorded tap: screen differs, nothing names it", "skipped")
            return true
        }
        loop.history += "script step $i: $why; the model repairs it"
        return part(repairGoal(o, i), PART_STEPS)
    }

    /** A recorded move on [s]: null when it was done and changed the screen, else why not. */
    private suspend fun move(r: ReplayStep, s: Shot): String? {
        val o = r.action
        if (r.name in setOf("path", "drag", "drag_v1", "hold_drag", "flick") ||
            (r.name in setOf("tap", "swipe") && ai.manina.agent.act.extendedGesture(o)))
            throw CheckAction("Check the recorded gesture.")
        val words = Replay.words(o)
        // a clock read as a label (older records) is a position, not words: the time has changed since
        val label = o.optString("label").takeIf { r.name == "tap" && it.length >= 2 && !ai.manina.agent.record.DemoAnalysis.clockLike(it) }
        val runner = loop.ocrRunner
        var at: Pair<Double, Double>? = null
        if (label != null && runner != null) {
            val found = try { runner.place(label, s) } catch (e: CancellationException) { throw e } catch (e: Exception) { TapText.Found.None }
            at = (found as? TapText.Found.At)?.let { it.x to it.y } ?: return "\"$label\" not on screen"
        } else {
            Replay.decide(r, s.gray)?.let { return it }
        }
        loop.clock = StepClock(); loop.trace(n, s) // each script step is timed on its own
        val a = try {
            perform(r, s, words, at) ?: return if (r.name == "open") "miss (app not opened)" else REFUSED
        } catch (e: Exception) {
            if (e is ai.manina.agent.board.BoardError) {
                loop.recover(e)
                return "connection changed"
            }
            if (e is CheckAction || e is CancellationException || e is ApiError || e is SecureScreen || e is RepeatedTap) throw e
            return "failed (${e.message})"
        }
        delay(RunLoop.SETTLE_MS)
        val after = try {
            loop.phone.shot()
        } catch (e: ai.manina.agent.board.BoardError) {
            loop.recover(ai.manina.agent.board.BoardError("Check the recorded action.", uncertain = true))
            throw e
        }
        val changed = r.name == "wait" || Shot.changed(s.gray, after.gray)
        if (a.action == "wait") loop.history += historyLine(a, changed)
        loop.prev = a.action
        loop.addStep(Step(n, RunLoop.REPLAY, words, value = listOf(a.text, a.app, a.direction).firstOrNull { it.isNotEmpty() }.orEmpty(),
            action = a.action, x = a.x, y = a.y, changed = changed))
        n++
        return if (changed) null else "no change"
    }

    /** Does one recorded move; null when it can't (an app that isn't there, a guarded tap the person said no to). */
    private suspend fun perform(r: ReplayStep, s: Shot, words: String, at: Pair<Double, Double>?): Action? {
        val o = r.action
        val phone = loop.phone
        return when (r.name) {
            "tap" -> {
                if (at == null && (o.optDouble("x") !in 0.0..1000.0 || o.optDouble("y") !in 0.0..1000.0))
                    throw CheckAction("Check the recorded position.")
                if (!loop.allowed(words)) return null
                val (x, y) = at ?: (o.optDouble("x") * s.width / 1000.0 to o.optDouble("y") * s.height / 1000.0)
                loop.tap(s, x, y, words)
            }
            "swipe" -> Replay.direction(o).let { phone.swipe(s, it); Action("swipe", direction = it) }
            "type" -> o.optString("text").let { phone.enter(it, loop.state.goal); Action("type", text = it) }
            "home" -> { phone.home(); Action("home") }
            "back" -> { phone.back(); Action("back") }
            "open" -> o.optString("app").let {
                if (!loop.replayOpen(it, s)) throw CheckAction(RunLoop.OPEN_HELP)
                Action("open", app = it)
            }
            else -> { delay(1000); Action("wait") }
        }
    }

    /** The model does one part from this screen with no planner (iOS subGoal). True: it said done; false: the run ended. */
    private suspend fun part(text: String, budget: Int): Boolean {
        val saved = loop.beginPart(text)
        try {
            var left = budget
            while (true) {
                if (left == 0) {
                    if (loop.ask(RunLoop.LIMIT) == "stop") { loop.end("max_steps", "part not done in $budget steps: $text"); return false }
                    left = budget
                }
                if (loop.control.gate()) delay(RunLoop.LEAVE_MS)
                val more = loop.tryStep(n) ?: continue
                n++
                if (loop.partDone) return true
                if (!more) return false
                loop.settle()
                left--
            }
        } finally {
            loop.endPart(saved)
        }
    }

    /** "Is it over?": one yes/no look at the screen (iOS holds). */
    private suspend fun holds(cond: String): Boolean {
        val s = screen()
        val kept = loop.notebook()
        val q = "Is this true on the current screen: $cond?" + (if (kept.isEmpty()) "" else "\n\nRead so far:\n" + kept.joinToString("\n")) +
            "\nReply YES or NO, then one short reason."
        loop.phone.checkReady()
        val yes = loop.judge?.look("You check an Android phone screenshot against a condition.", q, s.base64)?.trim()?.uppercase()?.startsWith("YES")
            ?: (loop.brain.act("Check only, do not act: is this true on the screen now: $cond? If it is true, reply DONE. If it is not, reply WAIT.",
                s.base64, "", ai.manina.agent.act.historyText(loop.history), loop.state.id).op == "DONE")
        loop.clock = StepClock(); loop.trace(n, s) // each script step is timed on its own
        loop.addStep(Step(n, "CHECK", "$cond → ${if (yes) "yes" else "no"}", action = "check"))
        loop.history += "check \"$cond\" -> ${if (yes) "yes" else "no"}"
        n++
        return yes
    }

    /** A step only the person can do: they do it (Continue) or skip it; Stop ends the run. */
    private suspend fun manual(reason: String): Boolean {
        when (loop.ask(reason)) {
            "resume" -> row("TAKEOVER", "the user did this part by hand: $reason", "takeover")
            "skip" -> row("SKIPPED", "the user skipped: $reason", "skipped")
            else -> { loop.end("stopped", "stopped"); return false }
        }
        return true
    }

    /** iOS `read WHAT`: this screen's rows into the notebook. */
    private suspend fun read(what: String) {
        val runner = loop.ocrRunner
        val line = if (runner == null) "read \"$what\": not read, this run can't read the screen's text" else runner.readScreen(what, screen()).line
        row("READ", line, "read")
    }

    /** iOS `write`: the notebook on the clipboard. */
    private suspend fun write() {
        val items = loop.notebook()
        if (items.any(Safety::privateText)) throw CheckAction("Review the text before copying it.")
        val copy = loop.copy
        row("WRITE", when {
            items.isEmpty() -> "nothing to write: the notebook is empty (read first)"
            copy == null -> "the clipboard is not available here: type the items instead"
            !copy(items.joinToString("\n")) -> "could not put the notebook on the clipboard: type the items instead"
            else -> "the clipboard holds all ${items.size} items: tap the text field where they go, then paste"
        }, "write")
    }

    /** A row without a frame of its own, and the same line in the model's history. */
    private fun row(op: String, text: String, action: String) {
        loop.history += text
        loop.addStep(Step(0, op, text, action = action))
    }
}
