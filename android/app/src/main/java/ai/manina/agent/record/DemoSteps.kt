// A demonstration is saved as what was meant, not where the finger went (ios/IPhoneAgent/App/DemoSteps.swift). After
// each change is named (DemoAnalysis), these local passes (no model call) tidy the steps:
// - a tap's label is the text at its spot (OCR); the model's name only when the screen shows it;
// - Home (+ paging) + a tap on an app, or search + the app's name, become `open <app>`;
// - taps on the on-screen keyboard are typing, which the `type` step already holds: left out, and the return key
//   ("发送", "Send") becomes `key enter`;
// - a detour (in and back out to the same screen) is marked: the review shows it as wrong, and marking it correct keeps it.
package ai.manina.agent.record

import ai.manina.agent.ocr.norm
import org.json.JSONObject
import kotlin.math.hypot

object DemoSteps {
    /** What refining needs to know about the recording's screens (keyframe index → its text, two frames alike, an app's name). */
    class Reader(val lines: (Int) -> List<DemoLine>, val same: (Int, Int) -> Boolean, val isApp: (String) -> Boolean)

    val RETURN_KEYS = setOf("发送", "send", "搜索", "search", "go", "前往", "完成", "done", "return", "换行", "确定", "next", "下一项", "join", "加入")
    val BACK_LABELS = setOf("返回", "back", "<", "‹", "取消", "cancel", "关闭", "close")
    val SEARCH_LABELS = setOf("搜索", "search", "q search")

    /** [after]: the keyframe after the last step (the last one captured). */
    fun refine(steps: List<DemoStep>, prompt: String, after: Int?, reader: Reader, typeText: String = Words().typeText): List<DemoStep> {
        val typedNear = steps.indices.filter { steps[it].name == "type" }.flatMap { (it - 3)..(it + 3) }.toSet()
        var lostTyping = false
        val tidy = mutableListOf<DemoStep>()
        steps.forEachIndexed { i, step ->
            val lines = step.frame?.let(reader.lines).orEmpty()
            val x = step.action.optInt("x", -1)
            val y = step.action.optInt("y", -1)
            if (step.name != "tap" || x < 0 || y < 0 || lines.isEmpty()) { tidy += step; return@forEachIndexed }
            val top = keyboardTop(lines)
            if (top != null && y >= top) {
                val key = DemoAnalysis.labelAt(x, y, lines)?.lowercase()
                if (key != null && key in RETURN_KEYS) tidy += step.copy(action = JSONObject().put("action", "key").put("combo", "enter"), sure = true)
                else if (i !in typedNear && !lostTyping) {
                    lostTyping = true // letters with no type step: the AI types what the task says
                    tidy += DemoStep(JSONObject().put("action", "note").put("text", typeText), step.frame, sure = false)
                }
                return@forEachIndexed
            }
            tidy += name(step, x, y, lines)
        }
        return markDetours(collapseOpens(tidy, prompt, reader.isApp), after, reader)
    }

    /** The tap named by what reads at its spot; the model's name kept when it reads there (moved there when its spot was off), unsure when it doesn't. */
    fun name(step: DemoStep, x: Int, y: Int, lines: List<DemoLine>): DemoStep {
        val seen = DemoAnalysis.labelAt(x, y, lines)
        val said = step.label
        if (said == null) return if (seen == null) step else step.copy(action = JSONObject(step.action.toString()).put("label", seen))
        val hit = locate(said, x, y, lines)
        if (hit != null) {
            if (hypot((hit.x - x).toDouble(), (hit.y - y).toDouble()) <= 2 * DemoAnalysis.REACH) return step
            return step.copy(action = JSONObject(step.action.toString()).put("x", hit.x).put("y", hit.y))
        }
        val a = JSONObject(step.action.toString())
        if (seen != null) a.put("label", seen)
        return step.copy(action = a, sure = false)
    }

    /** The line showing [label] nearest a spot. */
    fun locate(label: String, x: Int, y: Int, lines: List<DemoLine>): DemoLine? {
        val want = norm(label).ifEmpty { return null }
        return lines.filter { norm(it.text).contains(want) }.minByOrNull { it.distance(x, y) }
    }

    /** The top of the on-screen keyboard (0-1000), from its letter keys read low on the screen; null: no keyboard. */
    fun keyboardTop(lines: List<DemoLine>): Int? {
        val keys = lines.filter { it.y > 500 && it.text.length == 1 && it.text.lowercase() in "qwertyuiopasdfghjklzxcvbnm" }
        if (keys.size < 8) return null
        return keys.minOf { it.y } - 45
    }

    private fun plain(s: String?) = (s ?: "").lowercase().trim()

    fun isApp(label: String, prompt: String, known: (String) -> Boolean): Boolean {
        val name = norm(label)
        return name.length >= 2 && (known(label) || norm(prompt).contains(name))
    }

    fun collapseOpens(steps: List<DemoStep>, prompt: String, known: (String) -> Boolean): List<DemoStep> {
        val out = mutableListOf<DemoStep>()
        var i = 0
        while (i < steps.size) {
            val hit = openAt(i, steps) { isApp(it, prompt, known) }
            if (hit != null) {
                out += DemoStep(JSONObject().put("action", "open").put("app", hit.first), steps[i].frame, sure = true)
                i = hit.second + 1
            } else out += steps[i++]
        }
        return out
    }

    /** (app, index of the last step it replaces) when an `open` starts at step [i]. */
    fun openAt(i: Int, s: List<DemoStep>, app: (String) -> Boolean): Pair<String, Int>? {
        var j = i
        val home = s[i].name == "home"
        if (home) j++
        if (!home && i != 0) return search(i, s, app)
        while (j < s.size && s[j].name == "swipe" && !isSearchSwipe(s[j])) j++ // paging the Home screen or the app drawer
        if (j >= s.size) return null
        s[j].label?.takeIf(app)?.let { return it to j }
        if (home && j + 1 < s.size && s[j].label != null) s[j + 1].label?.takeIf(app)?.let { return it to j + 1 } // a folder, then the app
        return search(j, s, app)
    }

    private fun isSearchSwipe(s: DemoStep): Boolean {
        val a = s.action
        return a.optDouble("y2", 0.0) - a.optDouble("y1", 0.0) > 80 && kotlin.math.abs(a.optDouble("x2", 0.0) - a.optDouble("x1", 0.0)) < 150
    }

    /** Search (a swipe down, or the Search field), the name typed, then the result tapped or Enter. */
    private fun search(i: Int, s: List<DemoStep>, app: (String) -> Boolean): Pair<String, Int>? {
        if (i + 2 >= s.size || !(isSearchSwipe(s[i]) || plain(s[i].label) in SEARCH_LABELS) || s[i + 1].name != "type") return null
        val typed = s[i + 1].action.optString("text").ifEmpty { return null }
        val next = s[i + 2]
        if (next.name == "key" && next.action.optString("combo") == "enter") return typed to i + 2
        val label = next.label ?: return null
        val a = norm(label)
        val t = norm(typed)
        return if (a.contains(t) || t.contains(a) || app(label)) label to i + 2 else null
    }

    fun isBack(s: DemoStep): Boolean {
        if (s.name == "back") return true
        if (s.name != "tap") return false
        if (plain(s.label) in BACK_LABELS) return true
        return s.action.optInt("x", 500) < 150 && s.action.optInt("y", 500) < 130 && s.label == null // the back arrow at the top left
    }

    /** Steps i…j, ending in a back, that left the screen as it was before step i. Typing and opens are never a detour. */
    fun markDetours(steps: List<DemoStep>, after: Int?, reader: Reader): List<DemoStep> {
        val out = steps.toMutableList()
        for (j in steps.indices) {
            if (!isBack(steps[j])) continue
            val then = (if (j + 1 < steps.size) steps[j + 1].frame else after) ?: continue
            for (i in maxOf(0, j - 4)..j) {
                val before = steps[i].frame ?: continue
                if (!reader.same(before, then) || (i..j).any { steps[it].name in setOf("type", "open", "key") }) continue
                for (k in i..j) out[k] = out[k].copy(detour = true, sure = true)
                break
            }
        }
        return out
    }
}
