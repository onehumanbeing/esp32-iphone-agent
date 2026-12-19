// Runs the OCR plan steps (ocr/OcrStep.kt) on the phone: tap words, wait for words, each item of a list, collect a
// list. The model only picks the step; the moves and the reading are done here, with no model call per screen
// (iOS AgentLoop+Each.swift, AgentLoop+Collect.swift, WaitFor.swift, TapText.swift).
package ai.manina.agent.run

import ai.manina.agent.act.PayGuard
import ai.manina.agent.capture.Shot
import ai.manina.agent.ocr.Lists
import ai.manina.agent.ocr.Ocr
import ai.manina.agent.ocr.OcrStep
import ai.manina.agent.ocr.TapText
import ai.manina.agent.ocr.norm
import kotlinx.coroutines.delay

class OcrRunner(
    private val phone: Phone,
    private val ocr: Ocr,
    /** Waits while the run is paused (RunControl.gate). */
    private val gate: suspend () -> Unit = {},
    private val dispatch: suspend (Shot, Double, Double, String) -> Unit = phone::tap,
    private val settleMs: Long = RunLoop.SETTLE_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** A RECORD run's reader for an item's screen (Recorder.now); each uses it instead of reading rows. */
    var recordItem: (suspend (Shot) -> Recorded)? = null
    /** What each and collect read, one line per item, kept for the whole run (iOS: the notebook). */
    val notebook = mutableListOf<String>()
    private val known = mutableSetOf<String>()
    /** The cards each already opened (iOS eachDone): the same each again goes on with the next one. */
    private val eachDone = mutableSetOf<String>()

    /** How a wait, each or collect ended: [line] for the model's history and the step, [ok] false: hand back. */
    data class Outcome(val ok: Boolean, val line: String, val added: Int = 0, val listDone: Boolean = false)

    companion object {
        const val WAIT_EVERY_MS = 800L
        /** iOS Collect.pages: a list read this far stops and says so. */
        const val PAGES = 25
        /** Screens (collect) or scrolls (each) in a row that bring nothing new. */
        const val DRY = 2
    }

    suspend fun lines(s: Shot) = ocr.read(s)

    /** Where the words are on [s], read now. */
    suspend fun place(words: String, s: Shot): TapText.Found = TapText.find(words, ocr.read(s), s.width, s.height)

    suspend fun wait(step: OcrStep.Wait): Outcome {
        val started = clock()
        val limitMs = (step.seconds * 1000).toLong()
        var polls = 0
        while (true) {
            val shown = shows(step.text, ocr.read(phone.shot()).map { it.text })
            // the clock, or the pauses between reads when the clock says less (a test's virtual time)
            val elapsed = maxOf(clock() - started, polls++ * WAIT_EVERY_MS)
            val secs = elapsed / 1000.0
            if (shown != step.gone) {
                return Outcome(true, "\"${step.text}\" ${if (step.gone) "is gone" else "shows"} after ${"%.1f".format(secs)} s")
            }
            if (elapsed >= limitMs) {
                return Outcome(false, "\"${step.text}\" ${if (step.gone) "is still there" else "did not show"} after ${step.seconds.toInt()} s")
            }
            gate()
            delay(WAIT_EVERY_MS)
        }
    }

    /** `collect WHAT`: read the screen's rows, scroll, read again, until nothing new twice, the list stops or the page limit. */
    suspend fun collect(step: OcrStep.Collect): Outcome {
        var s = phone.shot()
        var (page, dry, added) = Triple(0, 0, 0)
        val end: String
        while (true) {
            val new = keep(Lists.rows(ocr.read(s), s.height), step.max?.let { it - added })
            page++; added += new
            dry = if (new == 0) dry + 1 else 0
            val max = step.max
            if (max != null && added >= max) { end = "the number asked for is read"; break }
            if (dry >= DRY) { end = "$DRY screens in a row brought nothing new"; break }
            if (page >= PAGES) { end = "the page limit ($PAGES screens)"; break }
            gate()
            val next = scroll(s)
            if (next == null) { end = "the list stopped moving (its end)"; break }
            s = next
        }
        val done = end != "the page limit ($PAGES screens)"
        return Outcome(true, "collected \"${step.what}\" over $page screen${if (page == 1) "" else "s"}: $added new; " +
            "${notebook.size} in the notebook; stopped: $end", added, done)
    }

    /** A script's `read WHAT` (iOS read): this screen's rows into the notebook, no scrolling. */
    suspend fun readScreen(what: String, s: Shot): Outcome {
        val added = keep(Lists.rows(ocr.read(s), s.height))
        return Outcome(true, "read \"$what\": $added new; ${notebook.size} in the notebook", added)
    }

    /** `each "ANCHOR" read "WHAT"`: open each card showing the anchor, read the item's screen, go back, next card. */
    suspend fun each(step: OcrStep.Each): Outcome {
        if (PayGuard.kind(step.anchor.trimEnd('*')) != null) {
            return Outcome(false, "each \"${step.anchor}\" not run: those words pay or delete")
        }
        var (read, again, dry) = Triple(0, 0, 0)
        var end = "the item limit (${step.max})"
        var s = phone.shot()
        while (read < step.max && again < step.max) {
            gate()
            val card = Lists.next(Lists.cards(step.anchor, ocr.read(s), s.width, s.height), eachDone)
            if (card == null) {
                val next = scroll(s)
                if (next == null) { end = "the list stopped moving (its end)"; break }
                s = next
                if (++dry >= DRY) { end = "$DRY scrolls in a row brought no new item"; break }
                continue
            }
            dry = 0
            eachDone += card.key
            dispatch(s, card.x, card.y, step.anchor)
            delay(settleMs)
            var item = phone.shot()
            if (!Shot.changed(s.gray, item.gray)) { end = "tapping the item did not open anything"; break }
            step.open?.let { item = expand(it, item) }
            val reader = recordItem
            if (step.record && reader != null) {
                when (reader(item)) {
                    Recorded.NONE -> { end = "nothing to read on the item's screen (it may not be the item page)"; break }
                    Recorded.ALREADY -> again++
                    Recorded.KEPT -> read++
                }
            } else {
                val rows = Lists.rows(ocr.read(item), item.height)
                if (rows.isEmpty()) { end = "nothing to read on the item's screen"; break }
                if (keep(listOf(rows.joinToString(" · "))) == 0) again++ else read++
            }
            phone.back()
            delay(settleMs)
            s = phone.shot()
            if (Lists.cards(step.anchor, ocr.read(s), s.width, s.height).isEmpty()) { end = "after going back the list was not there"; break }
        }
        val ok = read > 0 || again > 0 // nothing opened and read at all: the planner or the person looks
        return Outcome(ok, "each \"${step.anchor}\": $read item${if (read == 1) "" else "s"} opened and read" +
            (if (again > 0) ", $again already noted" else "") + (if (step.record) "" else "; ${notebook.size} in the notebook") + "; stopped: $end", read,
            ok && (end.startsWith("the list") || end.contains("no new item")))
    }

    /** `open "X"` of an each line: tap X on the item's page (it unfolds details); not there: read what shows. */
    private suspend fun expand(words: String, s: Shot): Shot {
        val at = place(words, s) as? TapText.Found.At ?: return s
        dispatch(s, at.x, at.y, words)
        delay(settleMs)
        return phone.shot()
    }

    /** Scrolls the list on; the new screen, or null when it did not move (the list's end). */
    private suspend fun scroll(before: Shot): Shot? {
        phone.swipe(before, "up")
        delay(settleMs)
        val after = phone.shot()
        return if (Shot.changed(before.gray, after.gray)) after else null
    }

    /** Adds the rows not in the notebook yet (up to [max]); how many were new. */
    private fun keep(rows: List<String>, max: Int? = null): Int {
        var n = 0
        for (r in rows) {
            if (max != null && n >= max) break
            val k = norm(r)
            if (k.isEmpty() || !known.add(k)) continue
            notebook += r; n++
        }
        return n
    }

    /** The words show on the screen, spaces and case aside (iOS WaitFor.shows). */
    fun shows(text: String, lines: List<String>): Boolean {
        val want = text.lowercase().filterNot { it.isWhitespace() }
        return lines.any { it.lowercase().filterNot { c -> c.isWhitespace() }.contains(want) }
    }
}
