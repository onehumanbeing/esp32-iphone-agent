package ai.manina.agent.run

import ai.manina.agent.capture.Shot
import ai.manina.agent.ocr.TextLine
import kotlin.math.abs
import androidx.core.graphics.get

/** All checks are local. A changed background is never evidence of a field value. */
internal object Safety {
    private val chooser = Regex(
        """(?i)^(choose an app|open with|select an app|just once|""" +
            """选择应用|選擇應用|选择打开方式|選擇開啟方式|仅此一次|僅此一次)$"""
    ) // not "Dual apps" / "应用双开" / "Work profile" alone: MIUI's Settings list has those rows (our test phone)
    private val system = Regex(
        """(?i)stylus (tutorial|handwriting|setup)|write with (your |a )?(pen|stylus)|""" +
            """手写笔(教程|引导|书写)|手寫筆(教學|書寫)|开始使用手写笔|使用觸控筆|""" +
            """(allow .+ to access|while using the app|仅在使用中允许|僅在使用時允許)"""
    )
    private val sensitive = Regex(
        """(?i)password|passcode|verification code|one.time|private key|secret|recovery phrase|security code|\b(pin|otp|cvv)\b|""" +
            """密码|密碼|验证码|驗證碼|私钥|私鑰|密钥|金鑰|银行卡|銀行卡|口令"""
    ) // not a keyboard's candidate bar ("候选", "suggestions"): a search page shows one, and nothing there is secret
    private val pen = Regex("""(?i)\b(stylus|digital pen|pen input|handwriting)\b""")
    private val invite = Regex("""(?i)\b(try|practice|start|explore|learn|enable|set up|discover|give .{1,20} a try)\b""")
    private val search = Regex(
        """(?i)^(search|search here|search query|title|add title|enter title|note|add note|description|搜索|搜尋|搜寻|查找|标题|標題|备注|備註|描述)$|""" +
            """^search [\p{L}\p{N} ]{1,30}$|^(搜索|搜尋|搜寻)[\p{L}\p{N}]{1,12}$"""
    ) // and a search box naming what it searches: "Search settings", "搜索设置"

    fun overlay(lines: List<TextLine>): Boolean {
        if (lines.any { chooser.matches(it.text.trim()) || system.containsMatchIn(it.text) }) return true
        return lines.any { pen.containsMatchIn(it.text) && invite.containsMatchIn(it.text) } ||
            lines.zipWithNext().any { (a, b) ->
                abs(a.cy - b.cy) < 4 * maxOf(a.height, b.height) &&
                    (pen.containsMatchIn(a.text) && invite.containsMatchIn(b.text) ||
                        pen.containsMatchIn(b.text) && invite.containsMatchIn(a.text))
            }
    }

    /**
     * Text the Manina keyboard may put in a field: nothing near a password, code or card, no line breaks (a break can
     * send), and a run of 4+ digits only when the task itself has it ("search for 2048"), never one the run made up.
     */
    fun keyboardText(text: String, context: String): Boolean =
        text.isNotBlank() && text.none { it == '\n' || it == '\r' || it.isISOControl() } &&
            !sensitive.containsMatchIn(context) && !sensitive.containsMatchIn(text) &&
            Regex("""\d(?:[ -]?\d){3,}""").findAll(text).all { context.contains(it.value) }

    fun privateText(text: String) = sensitive.containsMatchIn(text) || Regex("""(?:\d[ -]?){4}""").containsMatchIn(text)

    /**
     * Text the board may type into a field: letters, digits, spaces, '-' and '.'; other printable ASCII (an email's
     * '@', a list's commas, a colon) only when the task has that text word for word. Never near a password, code or
     * card, and never a run of 4+ digits the task doesn't have.
     */
    fun safeQuery(text: String, context: String): Boolean =
        text.length in 1..200 && text.isNotBlank() &&
            (text.all { it.isLetterOrDigit() || it in " -." } || context.contains(text) && text.all { it.isLetterOrDigit() || it in ' '..'~' }) &&
            !sensitive(text, context) &&
            (!context.contains(text, ignoreCase = true) || context.contains(text))

    /**
     * Words of the phone's language the run chose to search with ("输入法" in a Chinese Settings): the board can't type
     * them, so they are pasted. Only a short query of letters and digits ([PASTE_QUERY_MAX]), never text near a
     * password, code or card. Longer text that isn't the task's own still goes back to the model.
     */
    fun pasteQuery(text: String, context: String): Boolean =
        text.trim().length in 1..PASTE_QUERY_MAX && text.all { it.isLetterOrDigit() || it == ' ' } && !sensitive(text, context)

    /**
     * The longest pasted query of the run's own words: 40 characters, about 10 times a settings search ("深色模式",
     * "输入法"). Past it the model is told to tap through the menus instead.
     */
    const val PASTE_QUERY_MAX = 40

    private val simpleSearch = Regex("""(?i)(?:open (?:the )?browser and )?search for [\p{L}\p{N} ]+""")

    fun searchOnly(goal: String): Boolean = simpleSearch.matches(goal.trim()) &&
        !Regex("""(?i)\b(?:then|and)\b""").containsMatchIn(goal.lowercase().substringAfterLast("search for "))

    /** A keyboard can consume spaces to accept suggestions, joining words in the search field. */
    internal fun pasteWords(text: String, goal: String): Boolean =
        ' ' in text.trim() && text in goal && pasteQuery(text, goal) && !privateText(text) &&
            Regex("""(?i)\bsearch\b|搜索|搜尋""").containsMatchIn(goal)

    /**
     * Text never typed for the person: near a password, code or card, or a run of 4+ digits the task itself doesn't
     * have (one the run made up). "search for 2048" may type 2048, as with the Manina keyboard ([keyboardText]).
     */
    fun sensitive(text: String, context: String): Boolean =
        sensitive.containsMatchIn(context) || sensitive.containsMatchIn(text) ||
            !Regex("""\d(?:[ -]?\d){3,}""").findAll(text).all { context.contains(it.value) }

    private val add = Regex("""(?i)(?:tap|press|点|点击|點|點擊|按)\s*(?:the |右下角的?|右上角的?)?\s*["“']?(?:[+＋]|plus)["”']?(?: button|按钮|按鈕)?""")
    private val note = Regex("""(?i)\bnotes?\b|便签|便簽|笔记|筆記""")
    private val heading = Regex("""(?i)\btitle(?:d)?\b|标题|標題""")

    /** After the editor opens, the old add instruction can land on the title of the new note. */
    fun staleAddTarget(step: String, goal: String, lines: List<TextLine>, x: Double, y: Double): Boolean {
        if (!add.matches(step.trim()) || !note.containsMatchIn(goal) || heading.containsMatchIn(goal)) return false
        return lines.any { line ->
            heading.matches(line.text.trim()) && line.height > 0 && abs(line.cy - y) <= line.height &&
                x >= line.left - line.height && x <= line.right + 3 * line.height
        }
    }

    fun field(s: Shot, lines: List<TextLine>, tap: Pair<Double, Double>): TextLine? {
        if (overlay(lines) || lines.any { sensitive.containsMatchIn(it.text) }) return null
        val row = lines.singleOrNull {
            search.matches(it.text.trim()) && it.height >= 8 && it.cy < s.height * .8 &&
                abs(it.cy - tap.second) <= it.height && tap.first in (it.left - it.height).toDouble()..s.width * .94
        } ?: return null
        return row.takeIf { lines.none { other -> other !== row && abs(other.cy - row.cy) <= row.height } }
    }

    /** Use the empty field before focus. A hint can float above its row or disappear. */
    fun empty(field: TextLine, lines: List<TextLine>): Boolean {
        if (overlay(lines) || lines.any { sensitive.containsMatchIn(it.text) }) return false
        val row = inField(field, lines).filter { abs(it.cy - field.cy) <= field.height }
        if (row.isEmpty()) return true
        val hint = row.singleOrNull() ?: return false
        return hint.text.trim().equals(field.text.trim(), true) &&
            abs(hint.left - field.left) <= field.height / 2 && abs(hint.cy - field.cy) <= field.height / 2
    }

    fun exact(field: TextLine, text: String, s: Shot, lines: List<TextLine>): Boolean {
        if (overlay(lines) || lines.any { sensitive.containsMatchIn(it.text) }) return false
        val row = inField(field, lines).singleOrNull { abs(it.cy - field.cy) <= field.height } ?: return false
        if (abs(row.left - field.left) > field.height) return false
        return row.text == text && !composing(text, row, s, lines)
    }

    /**
     * A keyboard still holding [text] as unfinished input (letters taken as pinyin): its bar low on the screen repeats
     * the letters with Chinese candidates beside them. A results list repeating the text ("Battery saving" under a
     * search for "battery") is what a search shows, not a sign it wasn't typed (it refused every Settings search on
     * our test phone).
     */
    /** [composing] for the text typed into [field]: a keyboard still holds it. */
    fun held(field: TextLine, text: String, s: Shot, lines: List<TextLine>): Boolean =
        composing(text, inField(field, lines).singleOrNull { abs(it.cy - field.cy) <= field.height }, s, lines)

    /** A password, code or card named on the screen. */
    fun secretWords(text: String) = sensitive.containsMatchIn(text)

    fun composing(text: String, row: TextLine?, s: Shot, lines: List<TextLine>): Boolean {
        fun letters(t: String) = t.lowercase().filter { it.isLetterOrDigit() }
        val key = letters(text)
        if (key.isEmpty()) return false
        return lines.any { echo ->
            echo !== row && echo.cy > s.height * .62 && letters(echo.text) == key &&
                lines.any { it !== echo && CJK.containsMatchIn(it.text) && abs(it.cy - echo.cy) <= 2 * maxOf(it.height, echo.height) }
        }
    }

    private val CJK = Regex("""[㐀-鿿]""")

    /**
     * The lines that can be a field's text. For a field found by its caret ([caretLine]): not an icon left of it read
     * as a letter or two (a magnifier as "Q", a back arrow), which ends clear of the caret; text up to the caret is.
     */
    private fun inField(field: TextLine, lines: List<TextLine>): List<TextLine> =
        if (field.text.isNotEmpty()) lines
        else lines.filterNot { it.right <= field.left - field.height / 2 && it.text.trim().length <= 2 }

    /**
     * A tapped field we have no placeholder for: the one narrow blinking caret on an otherwise still screen (below the
     * status bar, above a keyboard), as an empty line at the caret; null when it isn't one.
     */
    fun caretLine(a: Shot, b: Shot): TextLine? {
        if (!a.sameDisplay(b) || b.sequence <= a.sequence || !Shot.similar(a.gray, b.gray)) return null
        val first = android.graphics.BitmapFactory.decodeByteArray(a.jpeg, 0, a.jpeg.size) ?: return null
        val last = android.graphics.BitmapFactory.decodeByteArray(b.jpeg, 0, b.jpeg.size) ?: return null
        if (first.width != last.width || first.height != last.height) return null
        val w = first.width
        val top = first.height * 3 / 100
        val h = first.height * 8 / 10 - top
        val p = IntArray(w * h).also { first.getPixels(it, 0, w, 0, top, w, h) }
        val q = IntArray(w * h).also { last.getPixels(it, 0, w, 0, top, w, h) }
        return caretAt(p, q, w)?.let { it.copy(top = it.top + top, bottom = it.bottom + top) }
    }

    /** [caretLine] on two frames' ARGB pixels, [w] wide: everything that changed is one column at most 6 wide. */
    fun caretAt(p: IntArray, q: IntArray, w: Int): TextLine? {
        var minX = w; var maxX = -1; var minY = Int.MAX_VALUE; var maxY = -1; var n = 0
        for (i in p.indices) {
            val a = p[i]; val b = q[i]
            if (abs((a and 255) - (b and 255)) > 55 || abs((a shr 16 and 255) - (b shr 16 and 255)) > 55) {
                val x = i % w; val y = i / w
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                n++
            }
        }
        if (maxX < 0) return null
        val height = maxY - minY + 1
        if (maxX - minX > 5 || height < 8 || height > p.size / w / 6 || n * 3 < height * 2) return null
        return TextLine("", minX, minY, maxX + 1, maxY + 1)
    }

    /** A narrow blinking insertion caret next to the empty field on an otherwise stable screen. */
    fun caret(field: TextLine, a: Shot, b: Shot): Boolean {
        if (!a.sameDisplay(b) || b.sequence <= a.sequence || !Shot.similar(a.gray, b.gray)) return false
        val first = android.graphics.BitmapFactory.decodeByteArray(a.jpeg, 0, a.jpeg.size) ?: return false
        val last = android.graphics.BitmapFactory.decodeByteArray(b.jpeg, 0, b.jpeg.size) ?: return false
        if (first.width != last.width || first.height != last.height) return false
        val range = maxOf(0, field.top) until minOf(first.height, field.bottom)
        if (range.count() < 8) return false
        val columns = (maxOf(0, field.left - field.height / 2) until minOf(first.width, field.left + 6)).filter { x ->
            range.count { y ->
                val p = first[x, y]
                val q = last[x, y]
                abs((p and 255) - (q and 255)) > 55 || abs((p shr 16 and 255) - (q shr 16 and 255)) > 55
            } * 3 >= range.count() * 2
        }
        return columns.size in 1..5 && columns.last() - columns.first() <= 5
    }
}
