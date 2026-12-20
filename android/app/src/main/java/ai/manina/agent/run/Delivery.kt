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
import kotlinx.coroutines.ensureActive

internal class RequestGuard(val phone: Phone) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<RequestGuard>
}

internal class CheckAction(message: String) : Exception(message)

/** A single writer for the actor, recorded steps and local OCR sequences. */
internal class Delivery(private val device: Phone, private val rows: MutableList<String>, private val ocr: ai.manina.agent.ocr.Ocr?) : Phone by device {
    private data class Pending(val action: Action, val before: Shot, val receipt: Long)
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
            lines = ocr?.read(s).orEmpty()
            readFrame = s
        }
        return lines
    }

    private suspend fun inspect(s: Shot) {
        if ((device is GuidePhone || device.checksLaunch) && Safety.overlay(words(s))) throw CheckAction("Handle the system prompt before continuing.")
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

    override suspend fun shot(): Shot {
        val p = pending
        try {
            val now = if (p == null || p.receipt == 0L) device.shot() else device.after(p.receipt)
            inspect(now)
            if (p != null) {
                if (!p.before.sameDisplay(now) || p.receipt > 0 && now.sequence <= p.receipt) throw StaleFrame()
                val changed = Shot.changed(p.before.gray, now.gray)
                rows += historyLine(p.action, changed)
                lastRow = rows.lastIndex
                pending = null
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
                if (!before.sameDisplay(now) || !Shot.similar(before.gray, now.gray)) throw StaleFrame()
                if (field != null && !Safety.empty(field, words(now))) throw CheckAction("Check the field.")
            }
            currentCoroutineContext().ensureActive()
            dispatching = true
            started = true
            if (!write()) {
                rows += """{"action": "blocked", "reason": "${a.action} failed before delivery"}"""
                return false
            }
            pending = Pending(a, before, maxOf(before.sequence, device.frameNumber))
            return true
        } catch (e: Exception) {
            val blocked = !started || e is StaleFrame || e is SecureScreen || e is BoardError && !e.uncertain
            rows += if (blocked) """{"action": "blocked", "reason": "${a.action} not sent"}""" else historyLine(a, null)
            if (blocked || e is BoardError || e is CancellationException) throw e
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
    suspend fun enter(text: String, context: String) {
        fun manual(): Nothing = throw CheckAction("Check the field and enter the text yourself.")
        if (text.isEmpty() || text.length > 500) manual()
        if (!device.checksLaunch) {
            send(Action("type", text = text)) { device.type(text); true }
            return
        }
        val s = latest ?: manual()
        val point = focus ?: manual()
        if (focusFrame?.sameDisplay(s) != true || !Safety.safeQuery(text, context)) manual()
        if (!ai.manina.agent.board.HidCommands.isTypable(text) && !context.contains(text)) manual()
        val field = hint ?: Safety.field(s, words(s), point) ?: manual()
        suspend fun focused(start: Shot, prefix: String): Shot {
            fun matches(frame: Shot, rows: List<ai.manina.agent.ocr.TextLine>) =
                if (prefix.isEmpty()) Safety.empty(field, rows) else Safety.exact(field, prefix, frame, rows)
            val lines = words(start)
            if (!s.sameDisplay(start) || !matches(start, lines)) manual()
            val anchor = if (prefix.isEmpty()) field else {
                val row = lines.single { kotlin.math.abs(it.cy - field.cy) <= field.height }
                row.copy(left = row.right)
            }
            var check = start
            // Sample independently of OCR latency. Only a visible caret transition can confirm focus.
            for (pause in listOf(90L, 160L, 230L, 100L, 310L, 120L, 180L)) {
                kotlinx.coroutines.delay(pause)
                val next = device.after(check.sequence)
                if (!start.sameDisplay(next) || next.sequence <= check.sequence || !Shot.similar(start.gray, next.gray)) manual()
                if (Safety.caret(anchor, check, next)) {
                    if (!matches(next, words(next))) manual()
                    return next
                }
                check = next
            }
            manual()
        }
        val check = focused(s, "")
        latest = check
        val checkpoint = ai.manina.agent.board.TextCheckpoint { prefix ->
            val now = device.after(device.frameNumber)
            if (!Shot.similar(check.gray, now.gray) || device.selfInFront()) manual()
            focused(now, prefix)
        }
        send(Action("type", text = text), check, field) {
            kotlinx.coroutines.withContext(checkpoint) { device.type(text) }
            true
        }
        kotlinx.coroutines.delay(RunLoop.SETTLE_MS)
        val after = shot()
        if (!Safety.exact(field, text, after, words(after))) manual()
        kotlinx.coroutines.delay(250)
        val stable = try { fresh(after) } catch (e: Exception) {
            if (e is CancellationException) throw e
            manual()
        }
        if (!Safety.exact(field, text, stable, words(stable))) manual()
    }

    override suspend fun type(text: String) = enter(text, "")
    override suspend fun open(app: String) = send(Action("open", app = app)) { device.open(app) }
    override suspend fun setClock(line: ClockLine) = send(Action("clock")) { device.setClock(line) }
}
