// A recording's steps from what the phone measured alone, when there is no model of one's own (Manina AI Free; iOS's
// free line can't record at all). Per change between two kept screens (blank splash screens already left out):
// - the same screen with the same words (a weather animation, a clock) is no step;
// - landing on the Home screen (its app names) is home; landing on a screen seen before is back;
// - leaving the Home screen for an app is open <app>: the app name on Home whose words the new screen shows;
// - a scroll is a swipe; a small change is a tap there; a new screen is a tap on the line titling it; else a note.
// Words a person reads (the note, the title) come in their language through [Words].
package ai.manina.agent.record

import ai.manina.agent.ocr.norm
import org.json.JSONObject
import kotlin.math.abs

/** The person-facing words of a guessed draft; the defaults are English. Formats take one %s. */
data class Words(
    val unknown: String = "A step the screens don't show",
    val typeText: String = "Type the text the task asks for",
    val title: String = "Repeat these steps: %s",
    val sep: String = ", ",
    val open: String = "open \"%s\"",
    val tap: String = "tap \"%s\"",
    val home: String = "go Home",
    val back: String = "go back",
)

object DemoGuess {
    /** What guessing knows about the kept screens: their text (0-1000), two screens alike, an app's name. */
    class Screens(val lines: List<List<DemoLine>>, val same: (Int, Int) -> Boolean, val isApp: (String) -> Boolean)

    /** Below the status bar (its clock and icons). */
    private const val TOP = 60

    private fun texts(lines: List<DemoLine>) = lines.filter { it.y > TOP }

    /** A line's words without digits: "空气良 78" and "空气良 68" are the same line. */
    private fun key(t: String) = norm(t).filterNot { it.isDigit() }

    /** The same words in the same places (digits aside): an animation or a ticking number, not a step. */
    fun sameWords(a: List<DemoLine>, b: List<DemoLine>): Boolean {
        val ta = texts(a).filter { key(it.text).length >= 2 }
        val tb = texts(b).filter { key(it.text).length >= 2 }
        if (ta.size < 2 || tb.size < 2) return false
        val matched = ta.count { l -> tb.any { key(it.text) == key(l.text) && abs(it.x - l.x) < 40 && abs(it.y - l.y) < 40 } }
        return matched >= 0.8 * maxOf(ta.size, tb.size)
    }

    /** The app names a screen shows (the launcher's icons and their labels). */
    fun appNames(lines: List<DemoLine>, isApp: (String) -> Boolean) = texts(lines).filter { it.text.trim().length >= 2 && isApp(it.text.trim()) }

    /** The Home screen: at least three app names on it. */
    fun isHome(lines: List<DemoLine>, isApp: (String) -> Boolean) = appNames(lines, isApp).size >= 3

    /** The app on Home whose name the next screen shows (its title best); exact: a whole line of the new screen. */
    fun opened(home: List<DemoLine>, next: List<DemoLine>, isApp: (String) -> Boolean): Pair<String, Boolean>? {
        val shown = texts(next).map { norm(it.text) }.filter { it.isNotEmpty() }
        val names = appNames(home, isApp).map { it.text.trim() }
        names.firstOrNull { n -> shown.any { it == norm(n) } }?.let { return it to true }
        return names.filter { n -> shown.any { it.contains(norm(n)) } }.maxByOrNull { it.length }?.let { it to false }
    }

    fun guess(changes: List<Change>, s: Screens, words: Words = Words()): DemoDraft {
        val steps = mutableListOf<DemoStep>()
        changes.forEachIndexed { k, c ->
            val before = s.lines.getOrNull(k).orEmpty()
            val after = s.lines.getOrNull(k + 1).orEmpty()
            if (c == Change.None || (c !is Change.Scroll && sameWords(before, after))) return@forEachIndexed
            val homeBefore = isHome(before, s.isApp)
            val homeAfter = isHome(after, s.isApp)
            val returned = (0 until k).any { s.same(it, k + 1) }
            fun add(a: JSONObject, sure: Boolean) { steps += DemoStep(a, k, sure) }
            when {
                homeAfter && !homeBefore -> add(JSONObject().put("action", "home"), true)
                returned && c !is Change.Scroll -> add(JSONObject().put("action", "back"), true)
                homeBefore && !homeAfter && c !is Change.Scroll -> {
                    val app = opened(before, after, s.isApp)
                        ?: (c as? Change.Small)?.let { DemoAnalysis.labelAt(it.x, it.y, before) }?.takeIf(s.isApp)?.let { it to false }
                    if (app != null) add(JSONObject().put("action", "open").put("app", app.first), app.second)
                    else add(JSONObject().put("action", "note").put("text", words.unknown), false)
                }
                c is Change.Scroll -> add(if (c.dy > 0) DemoAnalysis.swipe(500, 700, 500, 300) else DemoAnalysis.swipe(500, 300, 500, 700), true)
                c is Change.Small -> add(JSONObject().put("action", "tap").put("x", c.x).put("y", c.y)
                    .apply { DemoAnalysis.labelAt(c.x, c.y, before)?.let { put("label", it) } }, false)
                else -> {
                    val titles = after.filter { it.y < 250 && DemoAnalysis.nameable(it) }.map { norm(it.text) }.filter { it.length >= 2 }
                    val hit = before.filter { norm(it.text).length >= 2 && DemoAnalysis.nameable(it) }.firstOrNull { l -> titles.any { it == norm(l.text) } }
                    if (hit != null) add(JSONObject().put("action", "tap").put("x", hit.x).put("y", hit.y).put("label", hit.text.trim()), false)
                    else add(JSONObject().put("action", "note").put("text", words.unknown), false)
                }
            }
        }
        val said = steps.mapNotNull { st ->
            when (st.name) {
                "open" -> words.open.format(st.action.optString("app"))
                "tap" -> st.label?.let { words.tap.format(it) }
                "home" -> words.home
                "back" -> words.back
                else -> null
            }
        }
        return DemoDraft("", if (said.isEmpty()) "" else words.title.format(said.joinToString(words.sep)), steps)
    }
}
