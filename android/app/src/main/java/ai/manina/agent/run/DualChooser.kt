package ai.manina.agent.run

import ai.manina.agent.ocr.TapText
import ai.manina.agent.ocr.TextLine

/**
 * Dual apps (Xiaomi's 应用双开, other skins' clones): after the tap on an app's icon the phone can ask which copy to
 * open, a sheet with the app's name under two icons. The run taps the first one, the main copy, once.
 */
internal object DualChooser {
    /**
     * The main copy's spot when [lines] show [label] exactly twice, side by side or one above the other (a chooser),
     * else null. The first is the left one, or the upper one when they are stacked.
     */
    fun main(label: String, lines: List<TextLine>, w: Int, h: Int): TapText.Found.At? {
        val spots = (TapText.find(label, lines, w, h) as? TapText.Found.Several)?.spots ?: return null
        if (spots.size != 2) return null
        val (a, b) = spots
        val sideBySide = kotlin.math.abs(a.y - b.y) < h * ROW
        return if (sideBySide) minOf(a, b, compareBy { it.x }) else minOf(a, b, compareBy { it.y })
    }

    /** Two names within this share of the height are one row. */
    private const val ROW = 0.05
}
