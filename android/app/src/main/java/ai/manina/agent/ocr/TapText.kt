// `tap "删除"`: the words a plan line names, found by OCR on the screen as it is now (iOS Agent/TapText.swift).
// One place showing the words: tapped there. None or several: no OCR tap, the model's own point is used.
package ai.manina.agent.ocr

object TapText {
    sealed interface Found {
        /** Pixels of the frame the lines were read on. */
        data class At(val x: Double, val y: Double) : Found
        data object None : Found
        data class Several(val spots: List<At>) : Found
    }

    /** Below this share of the height: a tab bar, whose short labels sit under their icons. */
    const val TAB_BAR = 0.88

    /**
     * Where [target] is among [lines] on a [w] x [h] frame. A line that is exactly the words wins over lines that
     * contain them; within a longer line the spot is the words' share of the line's width.
     */
    fun find(target: String, lines: List<TextLine>, w: Int, h: Int): Found {
        val found = match(target, lines, w, h)
        // a store name with its branch, "示例餐厅(中心店)": the screen may show the name alone
        val cut = target.indexOfFirst { it in "(（[【" }
        if (found == Found.None && cut >= 2) return match(target.substring(0, cut), lines, w, h)
        return found
    }

    private fun match(target: String, lines: List<TextLine>, w: Int, h: Int): Found {
        val want = norm(target)
        if (want.isEmpty() || w <= 0 || h <= 0) return Found.None
        val exact = lines.filter { norm(it.text) == want }
        val hits = exact.ifEmpty { lines.filter { norm(it.text).contains(want) } }
        val spots = hits.map { spot(want, it, h) }
        return when (spots.size) {
            0 -> Found.None
            1 -> spots[0]
            else -> Found.Several(spots.take(4))
        }
    }

    private fun spot(want: String, line: TextLine, h: Int): Found.At {
        val text = norm(line.text)
        val len = text.codePointCount(0, text.length)
        val wantLen = want.codePointCount(0, want.length)
        var x = line.cx
        val at = text.indexOf(want)
        if (at >= 0 && len > wantLen) {
            val start = text.codePointCount(0, at)
            x = line.left + (line.right - line.left) * (start + wantLen / 2.0) / len
        }
        var y = line.cy
        // a tab's label under its icon at the screen's foot: the tap goes on the icon
        if (y > TAB_BAR * h && len <= 4) y = maxOf(y - 1.5 * line.height, TAB_BAR * h)
        return Found.At(x, y)
    }

    /** Why there was no OCR tap, for the run's history. */
    fun miss(target: String, found: Found): String = when (found) {
        is Found.At -> ""
        Found.None -> "no \"$target\" read on this screen"
        is Found.Several -> "\"$target\" shows in ${found.spots.size} places"
    }
}
