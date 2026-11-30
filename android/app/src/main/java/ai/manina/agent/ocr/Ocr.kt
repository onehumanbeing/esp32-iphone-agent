// On-device text recognition: the words on a frame with their boxes, like iOS Agent/UITreeOCR.swift (Apple Vision).
// RunLoop reads plan lines such as tap "删除" / wait "成功" / each / collect with it (OcrSteps.kt).
package ai.manina.agent.ocr

import ai.manina.agent.capture.Shot

/** One line of text, its box in the pixels of the Shot it was read on (upload size, the /act coordinates). */
data class TextLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val cx: Double get() = (left + right) / 2.0
    val cy: Double get() = (top + bottom) / 2.0
    val height: Int get() = bottom - top
}

interface Ocr {
    /** The lines on [s] (or on the full-size frame it was made from), boxes in [s]'s pixels. Empty when none. */
    suspend fun read(s: Shot): List<TextLine>
}

/** Text normalised for matching (iOS TapText.norm): full-width folded, lower case, letters and digits only. */
fun norm(s: String): String {
    val folded = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).lowercase()
    val out = StringBuilder()
    var i = 0
    while (i < folded.length) {
        val cp = folded.codePointAt(i)
        if (Character.isLetterOrDigit(cp)) out.appendCodePoint(cp)
        i += Character.charCount(cp)
    }
    return out.toString()
}

/** Full-width folded, lower case, no spaces: "￥ 75.4" and "¥75.4" are the same (iOS Each.fold). Keeps signs. */
fun fold(s: String): String =
    java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).lowercase().filterNot { it.isWhitespace() }
