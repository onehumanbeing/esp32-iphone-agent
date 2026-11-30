// Plan lines the app runs itself with OCR instead of a model action (iOS Agent/Actions.swift, WaitFor.swift,
// AgentLoop+Each.swift, AgentLoop+Collect.swift):
//   tap "删除"                                   the words' box, tapped at its centre
//   wait "支付成功" [SECONDS] / wait gone "加载中"   until the words show (or go), read about once a second
//   each "已完成" read "店名, 金额" [max N] [open "查看更多"]   open each card on a list, read it, go back, next
//   collect WHAT [max N]                         read the list screen by screen into the notebook, scrolling
package ai.manina.agent.ocr

sealed interface OcrStep {
    data class Tap(val words: String) : OcrStep
    data class Wait(val text: String, val gone: Boolean, val seconds: Double) : OcrStep
    /** [record]: a RECORD run's each with no read "WHAT": the record reader reads each item (run/Record.kt). */
    data class Each(val anchor: String, val what: String, val max: Int, val open: String? = null, val record: Boolean = false) : OcrStep
    data class Collect(val what: String, val max: Int?) : OcrStep

    companion object {
        const val WAIT_SECONDS = 5.0
        /** iOS WaitFor.most: a longer wait would lose the free line's lease (120 s idle on the gateway). */
        const val WAIT_MOST = 90.0
        /** iOS Each.maxItems / defaultItems (30 cut a 50-order list silently; no product-breaking caps). */
        const val EACH_MOST = 300
        const val EACH_DEFAULT = 10

        private val NUMBER = Regex("""^\s*\d+[.)、]\s*""")
        private const val Q = "\"“「"
        private const val EQ = "\"”」"
        private val TAP = Regex("""(?i)^(?:tap|点击|点按|轻点|点)\s*[$Q]([^$EQ]+)[$EQ]\s*(?:precise)?$""")
        private val WAIT = Regex("""(?i)^(?:wait|等待|等)\s*(gone\s+)?[$Q]([^$EQ]+)[$EQ](?:\s*(?:出现|消失))?\s*(\d+(?:\.\d+)?)?\s*(?:s|秒)?$""")
        private val WAIT_GONE_ZH = Regex("""消失\s*(\d+(?:\.\d+)?\s*(?:s|秒)?)?$""")
        private val EACH = Regex("""(?i)^each\s+(.+)$""")
        private val QUOTED = Regex("""[$Q]([^$EQ]+)[$EQ]""")
        private val OPEN = Regex("""(?i)open\s+[$Q]([^$EQ]+)[$EQ]""")
        private val MAX = Regex("""(?i)max\s*[:=]?\s*(\d+)""")
        private val COLLECT = Regex("""(?i)^collect\s+(.+)$""")
        private val COLLECT_MAX = Regex("""(?i)\s*\(?\s*max\s*[:=]?\s*(\d+)\s*\)?\s*$""")

        /** The OCR step a plan line is, or null for a line the model acts on. Numbering ("2. ") is ignored. [record]: the RECORD fields. */
        fun parse(line: String, record: List<String> = emptyList()): OcrStep? {
            val t = NUMBER.replace(line.trim(), "").trim()
            TAP.find(t)?.let { m -> return m.groupValues[1].trim().takeIf { it.isNotEmpty() }?.let { Tap(it) } }
            WAIT.find(t)?.let { m ->
                val text = m.groupValues[2].trim().ifEmpty { return null }
                val gone = m.groupValues[1].isNotEmpty() || WAIT_GONE_ZH.containsMatchIn(t)
                val secs = m.groupValues[3].toDoubleOrNull() ?: WAIT_SECONDS
                return Wait(text, gone, secs.coerceIn(1.0, WAIT_MOST))
            }
            EACH.find(t)?.let { m -> return each(m.groupValues[1], record) }
            COLLECT.find(t)?.let { m -> return collect(m.groupValues[1]) }
            return null
        }

        /** `"ANCHOR" read "WHAT" [max N] [open "X"]`; null when the anchor or WHAT is missing (with RECORD, WHAT may be). */
        private fun each(rest: String, record: List<String>): Each? {
            val open = OPEN.find(rest)
            val body = open?.let { rest.removeRange(it.range) } ?: rest
            val quoted = QUOTED.findAll(body).map { it.groupValues[1].trim() }.toList()
            val byReader = quoted.size == 1 && record.isNotEmpty()
            if (quoted.isEmpty() || quoted[0].isEmpty() || (!byReader && (quoted.size < 2 || quoted[1].isEmpty()))) return null
            val n = MAX.find(body)?.groupValues?.get(1)?.toIntOrNull() ?: EACH_DEFAULT
            val what = if (byReader) record.joinToString(", ") else quoted[1]
            return Each(quoted[0], what, n.coerceIn(1, EACH_MOST), open?.groupValues?.get(1)?.trim(), record.isNotEmpty())
        }

        /** `WHAT [max N]`: max when the goal asks for the first N items. */
        private fun collect(rest: String): Collect? {
            var what = rest.trim()
            var max: Int? = null
            COLLECT_MAX.find(what)?.let { m ->
                max = m.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
                if (max != null) what = what.substring(0, m.range.first)
            }
            what = what.trim().trim('"', '“', '”', '「', '」', ' ')
            return if (what.isEmpty()) null else Collect(what, max)
        }
    }
}

/** The list helpers of each and collect (iOS Each / Collect): which lines are cards, which rows are new. */
object Lists {
    /** Cards outside this band may be cut off by bars or the screen edge. */
    const val TOP = 0.10
    const val BOTTOM = 0.90

    data class Card(val x: Double, val y: Double, val key: String)

    /** The anchor's words, and whether more may follow them (a trailing `*`, e.g. "¥*": each card's price). */
    fun pattern(anchor: String): Pair<String, Boolean> {
        val t = anchor.trim()
        return if (t.endsWith("*")) fold(t.dropLast(1)) to true else norm(t) to false
    }

    fun matches(text: String, anchor: String): Boolean {
        val (want, prefix) = pattern(anchor)
        if (!prefix) return norm(text).contains(want)
        val have = fold(text)
        return have.startsWith(want) && have.length > want.length
    }

    /** The cards on a screen: each line holding the anchor (top to bottom, inside the band), keyed by its row and the two lines under it. */
    fun cards(anchor: String, lines: List<TextLine>, w: Int, h: Int): List<Card> {
        val (words, prefix) = pattern(anchor)
        if (words.isEmpty() || w <= 0 || h <= 0) return emptyList()
        val sorted = lines.sortedBy { it.top }
        return sorted.mapNotNull { line ->
            if (!matches(line.text, anchor) || line.cy <= TOP * h || line.cy >= BOTTOM * h) return@mapNotNull null
            val row = sorted.filter { kotlin.math.abs(it.cy - line.cy) < maxOf(line.height, 8) && it.text != line.text }
            val below = sorted.filter { it.top > line.cy + line.height / 2.0 }.take(2)
            val key = (listOf(line) + row + below).joinToString("|") { norm(it.text) }
            val at = TapText.find(if (prefix) line.text else anchor, listOf(line), w, h) as? TapText.Found.At ?: return@mapNotNull null
            Card(at.x, at.y, key.ifEmpty { "${at.x.toInt()},${at.y.toInt()}" })
        }
    }

    /** The first card not done yet. */
    fun next(cards: List<Card>, done: Set<String>): Card? = cards.firstOrNull { it.key !in done }

    /** The screen's text as rows, top to bottom inside the band: lines side by side joined left to right. */
    fun rows(lines: List<TextLine>, h: Int): List<String> {
        val inBand = lines.filter { it.cy > TOP * h && it.cy < BOTTOM * h && it.text.isNotBlank() }.sortedBy { it.cy }
        val rows = mutableListOf<MutableList<TextLine>>()
        for (l in inBand) {
            val row = rows.lastOrNull()
            if (row != null && kotlin.math.abs(row[0].cy - l.cy) < maxOf(row[0].height, 8) / 2.0 + 1) row += l else rows += mutableListOf(l)
        }
        return rows.map { r -> r.sortedBy { it.left }.joinToString("  ") { it.text.trim() } }
    }
}
