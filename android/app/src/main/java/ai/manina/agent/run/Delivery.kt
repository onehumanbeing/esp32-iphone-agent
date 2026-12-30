package ai.manina.agent.run

import ai.manina.agent.act.Action
import ai.manina.agent.act.historyLine
import ai.manina.agent.act.tapAction
import ai.manina.agent.board.BoardError
import ai.manina.agent.capture.SecureScreen
import ai.manina.agent.capture.Shot
import ai.manina.agent.capture.StaleFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal class RequestGuard(val phone: Phone) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<RequestGuard>

    /** The step being run, for ModelCalls' log line. */
    @Volatile var step = 0
    private val calls = mutableListOf<String>()

    fun called(line: String) = synchronized(calls) { calls += line }

    /** The calls since the last take, for the step that made them. */
    fun take(): List<String> = synchronized(calls) { calls.toList().also { calls.clear() } }
}

/** A step not done. [person]: only the person may do it (a password or code, a system prompt, a setting to turn on);
 * otherwise the model is told and picks another way (BackToModel). */
internal class CheckAction(message: String, val person: Boolean = false) : Exception(message)

/** A single writer for the actor, recorded steps and local OCR sequences. */
internal class Delivery(
    private val device: Phone,
    private val rows: MutableList<String>,
    private val ocr: ai.manina.agent.ocr.Ocr?,
    /** The Manina keyboard when the person turned it on (keyboard/ManinaKeyboard.kt); null: the board types. */
    private val keyboard: ai.manina.agent.keyboard.ManinaKeyboard? = null,
    private val delivery: (String) -> Unit = {},
    private var interrupted: String = "",
) : Phone by device {
    private fun prepare(a: Action) {
        // No input text goes in the checkpoint. Never resend an unresolved action on recovery.
        val key = if (a.action == "tap") "tap/${a.x}/${a.y}" else a.action
        if (wouldRepeat(interrupted, key)) throw CheckAction(RunLoop.WHY.getValue("interrupted"), person = true)
        delivery(key)
        interrupted = ""
    }

    internal companion object {
        private const val TURN_TRIES = 3
        fun wouldRepeat(previous: String, next: String): Boolean {
            if (previous.isEmpty()) return false
            if (previous == next) return true
            if (!previous.startsWith("tap/") || !next.startsWith("tap/")) return false
            val a = previous.split('/')
            val b = next.split('/')
            return (1..2).all { kotlin.math.abs(a[it].toInt() - b[it].toInt()) <= 40 }
        }
    }

    private data class Pending(val action: Action, val before: Shot, val receipt: Long)
    /** The action the row at [lastRow] answers. */
    private var answered: Action? = null

    /**
     * The run's own answer for [a] once the screen settled (RunLoop: a swipe compared at rest): the row the model reads
     * says the same. The first frame after a swipe can be on the way back from a list's end, read as "changed".
     */
    fun settledAs(a: Action, changed: Boolean) {
        val mine = answered ?: return
        answered = null
        if (mine.action != a.action || mine.direction != a.direction || lastRow !in rows.indices) return
        val row = historyLine(mine, changed)
        if (rows[lastRow] != row) rows[lastRow] = row
    }
    @Volatile private var pending: Pending? = null
    @Volatile private var dispatching = false

    override fun checkReady() {
        if (dispatching || pending != null) throw CheckAction("Wait for the last action.")
        device.checkReady()
    }
    private var latest: Shot? = null
    private var focus: Pair<Double, Double>? = null
    private var focusFrame: Shot? = null
    private var hint: ai.manina.agent.ocr.TextLine? = null
    private var readFrame: Shot? = null
    private var lines = emptyList<ai.manina.agent.ocr.TextLine>()

    suspend fun words(s: Shot): List<ai.manina.agent.ocr.TextLine> {
        if (readFrame !== s) {
            // OCR failing is no reason to end the run (RunLoop.screenText reads the same way): no words on this frame.
            // It ran unguarded before a tap and before each action's system-prompt check, and ended the run as an error.
            lines = try { ocr?.read(s).orEmpty() } catch (e: CancellationException) { throw e } catch (e: SecureScreen) { throw e } catch (e: Exception) { emptyList() }
            readFrame = s
        }
        return lines
    }

    private suspend fun inspect(s: Shot) {
        if ((device is GuidePhone || device.checksLaunch) && Safety.overlay(words(s))) throw CheckAction("Handle the system prompt before continuing.", person = true)
    }

    suspend fun fresh(s: Shot): Shot {
        val now = if (s.sequence == 0L) device.shot() else device.after(s.sequence)
        if (!s.sameDisplay(now) || s.sequence > 0 && now.sequence <= s.sequence) throw StaleFrame()
        inspect(now)
        latest = now
        return now
    }

    var lastRow = -1
        private set

    fun finish() {
        pending?.let { rows += historyLine(it.action, null) }
        pending = null
    }

    /**
     * The first look after an action: the action can turn the screen (an app or game opening in landscape), and a
     * look while the capture follows the turn is read again ([TURN_TRIES] in all), not taken as a doubt about the action.
     */
    private suspend fun look(p: Pending?): Shot {
        repeat(TURN_TRIES - 1) {
            try { return if (p == null || p.receipt == 0L) device.shot() else device.after(p.receipt) } catch (e: StaleFrame) { delay(300) }
        }
        return if (p == null || p.receipt == 0L) device.shot() else device.after(p.receipt)
    }

    override suspend fun shot(): Shot {
        val p = pending
        try {
            val now = look(p)
            inspect(now)
            if (p != null) {
                // The display turned or resized after the action (an app or game opening in landscape): the action
                // changed the screen. Any other new capture is no answer about the action.
                val turned = p.before.rotation != now.rotation || p.before.frameW != now.frameW || p.before.frameH != now.frameH
                if (!turned && !p.before.sameDisplay(now) || p.receipt > 0 && now.sequence <= p.receipt) throw StaleFrame()
                val changed = turned || Shot.changed(p.before.gray, now.gray, device.arrows().map { it.cells(now.frameW, now.frameH) })
                rows += historyLine(p.action, changed)
                lastRow = rows.lastIndex
                answered = p.action
                pending = null
                delivery("")
                if (p.action.drag != null && !changed) throw CheckAction("Check the stroke.")
            }
            latest = now
            return now
        } catch (e: Exception) {
            finish()
            if (p == null || e is CancellationException) throw e
            throw CheckAction("Check the last action before starting again.")
        }
    }

    private suspend fun send(
        a: Action,
        from: Shot? = latest,
        field: ai.manina.agent.ocr.TextLine? = null,
        write: suspend () -> Boolean,
    ): Boolean {
        check(pending == null)
        val before = from ?: shot()
        focus = null
        focusFrame = null
        hint = null
        currentCoroutineContext().ensureActive()
        var started = false
        try {
            if (device is BoardPhone) {
                val now = device.shot()
                inspect(now)
                // A tap checks the control under it, not the whole screen: a game's backdrop or a playing video never
                // holds still, and comparing all of it refused every tap there (the third refusal ended the run).
                val moved = if (a.action == "tap" && a.x != null && a.y != null) before.tapMoved(now, a.x, a.y)
                    else !before.sameDisplay(now) || !Shot.similar(before.gray, now.gray)
                if (moved && !MovingScreen.on()) throw StaleFrame()
                if (field != null && !Safety.empty(field, words(now))) throw CheckAction("Check the field.")
            }
            currentCoroutineContext().ensureActive()
            prepare(a)
            dispatching = true
            started = true
            if (!write()) {
                rows += """{"action": "blocked", "reason": "${a.action} failed before delivery"}"""
                return false
            }
            pending = Pending(a, before, maxOf(before.sequence, device.frameNumber))
            return true
        } catch (e: Exception) {
            val blocked = !started || e is StaleFrame || e is SecureScreen || e is ai.manina.agent.board.PointerUnseen ||
                e is BoardError && !e.uncertain
            rows += if (blocked) """{"action": "blocked", "reason": "${a.action} not sent"}""" else historyLine(a, null)
            if (blocked || e is BoardError || e is CancellationException) throw e
            // typing stopped between chunks (the field didn't show what was typed so far): part of it may be in
            if (e is CheckAction) throw CheckAction(if (a.action == "type") BackToModel.PART_TYPED else e.message.orEmpty(), e.person)
            throw CheckAction("Check the last action before starting again.")
        } finally {
            dispatching = false
        }
    }

    override suspend fun tap(s: Shot, x: Double, y: Double, what: String) {
        val field = if (device.checksLaunch) Safety.field(s, words(s), x to y) else null
        send(tapAction(x, y, s.width.toDouble(), s.height.toDouble()), s) { device.tap(s, x, y, what); true }
        focus = x to y
        focusFrame = s
        hint = field
    }

    override suspend fun hold(s: Shot, x: Double, y: Double) {
        send(tapAction(x, y, s.width.toDouble(), s.height.toDouble()), s) { device.hold(s, x, y); true }
        focus = null
        focusFrame = null
        hint = null
    }

    private val strokes = mutableSetOf<ai.manina.agent.act.Drag>()

    override suspend fun drag(s: Shot, path: ai.manina.agent.act.Drag) {
        if (!path.valid() || !device.precisePointer || path in strokes) throw CheckAction("Check the stroke.")
        send(Action("path", drag = path), s) { device.drag(s, path); true }
        strokes += path
    }

    override suspend fun swipe(s: Shot, direction: String) {
        send(Action("swipe", direction = direction), s) { device.swipe(s, direction); true }
    }
    override suspend fun home() { send(Action("home")) { device.home(); true } }
    override suspend fun back() { send(Action("back")) { device.back(); true } }
    override suspend fun key(name: String) { send(Action("key", text = name)) { device.key(name); true } }
    suspend fun enter(text: String, context: String) {
        fun manual(why: String = RunLoop.TYPE_MANUAL): Nothing = throw CheckAction(why)
        // The text didn't reach the field as typed (a tap on another field, a Chinese keyboard holding the board's
        // letters as pinyin, a paste swallowed). With the Manina keyboard off the board types with the phone's own
        // keyboard, as before that keyboard existed: the model is told and tries again (the person is asked only
        // after BackToModel.ASK_AFTER), never told mid-run to turn the Manina keyboard on (a one-time tip on Home).
        fun notTyped(): Nothing = if (keyboard?.usable() == true) manual() else throw CheckAction(BackToModel.NOT_TYPED)
        if (text.isEmpty() || text.length > 500) manual()
        // A password, a code or digits the task doesn't give: never typed, and the model is told (the person is asked
        // only when it comes back to the same text, BackToModel.ASK_AFTER).
        if (Safety.sensitive(text, context)) throw CheckAction(BackToModel.SECRET_TEXT)
        val kb = keyboard?.takeIf { device.checksLaunch && it.usable() }
        if (kb != null && Safety.keyboardText(text, context) && withKeyboard(kb, text)) return
        suspend fun enterChecked() {
            if (device is BoardPhone && Safety.pasteWords(text, context)) device.pasteWords(text) else device.type(text)
        }
        if (!device.checksLaunch) {
            send(Action("type", text = text)) { device.type(text); true }
            return
        }
        // The screen check (probe/ScreenProbe.kt) on: the focused field read from Android instead of OCR and caret.
        if (device is BoardPhone && Safety.safeQuery(text, context) &&
            (ai.manina.agent.board.HidCommands.isTypable(text) || context.contains(text) || Safety.pasteQuery(text, context))) {
            val f = FieldCheck.field()
            if (f != null) {
                if (f.password) throw CheckAction(BackToModel.SECRET_FIELD)
                if (f.text.isNotEmpty()) manual("Check the field.")
                val checkpoint = ai.manina.agent.board.TextCheckpoint { prefix ->
                    val now = FieldCheck.field()
                    if (now == null || now.password) manual()
                    if (!FieldCheck.holds(now, prefix)) manual(BackToModel.PART_TYPED)
                }
                send(Action("type", text = text), latest) {
                    kotlinx.coroutines.withContext(checkpoint) { enterChecked() }
                    true
                }
                kotlinx.coroutines.delay(RunLoop.SETTLE_MS)
                shot()
                // Read back from Android: other text in the field is the model's to look at (iOS trustedNote), unless
                // it is text the board can't type and the Manina keyboard is off.
                if (!FieldCheck.typed(text)) {
                    if (!ai.manina.agent.board.HidCommands.isTypable(text) && keyboard?.usable() != true) notTyped()
                    rows += BackToModel.TYPED_UNSURE
                }
                return
            }
        }
        val s = latest ?: manual()
        // No tap from Manina before this TYPE (the field already had focus, its caret blinking): typed only where a
        // caret shows, never blind.
        val point = focus
        if (point != null && focusFrame?.sameDisplay(s) != true) manual()
        if (!Safety.safeQuery(text, context)) manual(BackToModel.TYPE_CHARS)
        // Text the board can't type (Chinese): pasted when the task has it or it is a short query of the run's own
        // words; else the model hears why (it was told "no cursor" and tapped the field again and again).
        if (!ai.manina.agent.board.HidCommands.isTypable(text) && !context.contains(text) && !Safety.pasteQuery(text, context))
            manual(BackToModel.TYPE_CHARS)
        // The field: a placeholder we know at the tap (Safety.field), else the caret the tap left, for a field with
        // another placeholder or none, or one that moved when it took focus (a search box opening its own page)
        var field = hint ?: point?.let { Safety.field(s, words(s), it) }
        /** The empty field taking focus: its caret blinking; null when no caret showed. */
        suspend fun focused(start: Shot): Shot? {
            val lines = words(start)
            if (!s.sameDisplay(start)) manual()
            val known = field?.takeIf { Safety.empty(it, lines) }
            var check = start
            // Sample independently of OCR latency. Only a visible caret transition can confirm focus.
            for (pause in listOf(90L, 160L, 230L, 100L, 310L, 120L, 180L)) {
                kotlinx.coroutines.delay(pause)
                val next = device.after(check.sequence)
                if (!start.sameDisplay(next) || next.sequence <= check.sequence) manual()
                if (!Shot.similar(start.gray, next.gray)) return null
                val found = known?.takeIf { Safety.caret(it, check, next) }
                    ?: Safety.caretLine(check, next)?.takeIf { Safety.empty(it, lines) }
                if (found != null) {
                    if (!Safety.empty(found, words(next))) manual()
                    field = found
                    return next
                }
                check = next
            }
            return null
        }
        // No caret showed (a field whose hint keeps changing, a caret Android draws thin or not at all): the text is
        // typed where the tap put the focus, as iOS does, unless the screen has a password or code on it, and read back.
        val check = focused(s) ?: if (point == null) manual() else device.shot().also { now ->
            if (!s.sameDisplay(now) || device.selfInFront()) manual()
            if (Safety.overlay(words(now))) throw CheckAction("Handle the system prompt before continuing.", person = true)
            if (words(now).any { Safety.secretWords(it.text) }) throw CheckAction(BackToModel.SECRET_FIELD)
            field = null
        }
        val target = field
        latest = check
        // Between chunks: Manina still out of the way and the field showing what was typed so far. A results list
        // coming up under a search (the screen changing) is no reason to stop.
        val checkpoint = ai.manina.agent.board.TextCheckpoint { prefix ->
            val now = device.after(device.frameNumber)
            if (device.selfInFront()) manual()
            if (target != null && prefix.isNotEmpty()) {
                val lines = words(now)
                if (Safety.held(target, prefix, now, lines)) notTyped()
                if (!Safety.exact(target, prefix, now, lines)) manual()
            }
        }
        send(Action("type", text = text), check, target) {
            kotlinx.coroutines.withContext(checkpoint) { enterChecked() }
            true
        }
        kotlinx.coroutines.delay(RunLoop.SETTLE_MS)
        val after = shot()
        kotlinx.coroutines.delay(250)
        val stable = try { fresh(after) } catch (e: CancellationException) { throw e } catch (e: Exception) { after }
        val lines = words(stable)
        if (target != null && Safety.held(target, text, stable, lines)) notTyped()
        val seen = if (target != null) Safety.exact(target, text, stable, lines) else lines.any { it.text.contains(text) }
        if (!seen) rows += BackToModel.TYPED_UNSURE
    }

    /**
     * The text through the Manina keyboard. true: it is in the field (recorded as the step's action); false: nothing
     * was typed and the person's keyboard is back, so the board types it the usual way.
     */
    private suspend fun withKeyboard(kb: ai.manina.agent.keyboard.ManinaKeyboard, text: String): Boolean {
        check(pending == null)
        val point = focus
        val pointFrame = focusFrame
        val before = latest ?: device.shot()
        val ui = ai.manina.agent.keyboard.ManinaKeyboard.BoardUi(device::shot, ::words, device::tapKeyboardList) {
            val p = point ?: return@BoardUi
            val now = device.shot()
            if (pointFrame?.sameDisplay(now) == true && !device.selfInFront()) device.tap(now, p.first, p.second, "")
        }
        dispatching = true
        val out = try { prepare(Action("type")); kb.type(text, ui) } finally { dispatching = false }
        rows += """{"action": "keyboard", "result": "${out::class.simpleName}"}"""
        android.util.Log.i("Manina", "keyboard: " + when (out) { // never the text
            is ai.manina.agent.keyboard.ManinaKeyboard.Outcome.Typed -> "typed, read back ${out.readBack != null}, restored ${out.restored}"
            is ai.manina.agent.keyboard.ManinaKeyboard.Outcome.Refused -> "refused: ${out.reason}, restored ${out.restored}"
            is ai.manina.agent.keyboard.ManinaKeyboard.Outcome.Skipped -> "skipped: ${out.reason}, restored ${out.restored}"
        })
        return when (out) {
            is ai.manina.agent.keyboard.ManinaKeyboard.Outcome.Typed -> {
                if (!out.restored) throw CheckAction("Check that your keyboard is back.")
                focus = null; focusFrame = null; hint = null
                pending = Pending(Action("type", text = text), before, maxOf(before.sequence, device.frameNumber))
                true
            }
            is ai.manina.agent.keyboard.ManinaKeyboard.Outcome.Refused -> throw CheckAction(RunLoop.TYPE_MANUAL)
            is ai.manina.agent.keyboard.ManinaKeyboard.Outcome.Skipped -> {
                if (!out.restored) throw CheckAction("Check that your keyboard is back.")
                latest = device.shot()
                focusFrame = pointFrame?.takeIf { it.sameDisplay(latest!!) }?.let { latest }
                false
            }
        }
    }

    override suspend fun type(text: String) = enter(text, "")
    override suspend fun open(app: String) = send(Action("open", app = app)) { device.open(app) }
    override suspend fun setClock(line: ClockLine) = send(Action("clock")) { device.setClock(line) }
}
