// Loop guards, pure: the run feeds them its moves and the screen's text. From ios/IPhoneAgent/Agent: RateLimit.swift
// (the app on screen says it's being used too often), Feed.swift (a scroll that reached a recommendations feed),
// AgentLoop+Repeat.swift (RepeatGuard, PingPongGuard) and AgentLoop+Progress.swift (NoProgress).
package ai.manina.agent.run

import ai.manina.agent.act.Action
import kotlin.math.abs

/** The app on screen limits how fast or how often something can be done: the run asks instead of going on. */
object RateLimit {
    val PHRASES = listOf(
        "操作频繁", "操作太频繁", "操作过于频繁", "请求过于频繁", "访问过于频繁", "频繁操作", "已达上限", "达到上限",
        "次数上限", "超出限制", "超过限制", "too many requests", "rate limit", "limit reached", "reached the limit",
    )

    /** The first line that says so, when [before] (the screen ahead of the last move) didn't say the same already. */
    fun shown(lines: List<String>, before: List<String>): String? {
        val old = before.flatMap(::hits).toSet()
        return lines.firstOrNull { line -> hits(line).any { it !in old } }
    }

    fun hits(line: String): List<String> {
        val l = line.lowercase().filter { !it.isWhitespace() || it == ' ' }
        return PHRASES.filter { l.contains(it) }
    }

    fun reason(line: String) =
        "the app says \"${line.take(60)}\": it limits how fast or how often this can be done. Stopped so the account is not blocked; wait before going on"
}

/** A recommendations feed below the page ("猜你喜欢"): scrolling on finds nothing of this page, only more feed. */
object Feed {
    val HEADERS = listOf(
        "猜你喜欢", "为你推荐", "你可能还喜欢", "你可能喜欢", "你可能也喜欢", "大家都在买", "大家还在看",
        "更多推荐", "相关推荐", "热门推荐", "推荐商品", "看了又看", "为你精选", "精选推荐", "附近推荐",
        "you may also like", "you might also like", "recommended for you", "more to explore",
        "customers also bought", "related products",
    )

    fun header(lines: List<String>): String? = lines.firstOrNull { line ->
        val t = line.lowercase().trim().replace("您", "你")
        HEADERS.any { t.contains(it) && t.length <= it.length + 8 }
    }

    /** The header a scroll brought on screen (it wasn't on the screen before). */
    fun reached(lines: List<String>, before: List<String>): String? =
        header(lines)?.takeIf { header(before) == null }

    fun result(header: String) = "this scroll reached \"${header.take(16)}\": below it is a recommendations feed, not this page. " +
        "What this page has is above it: scroll back up; never scroll further down here"
}

object Moves {
    /** Coordinates this close (0-1000) are the same spot. */
    const val NEAR = 30

    /** Moves the guards hold back: Home's second press isn't the same, and type/open/wait aren't gestures on a spot. */
    val HELD = setOf("tap", "swipe", "back")

    fun same(a: Action, b: Action): Boolean = a.action == b.action && a.direction == b.direction && a.text == b.text &&
        a.app == b.app && a.drag == b.drag && near(a.x, b.x) && near(a.y, b.y)

    private fun near(u: Int?, v: Int?) = if (u == null || v == null) u == v else abs(u - v) <= NEAR
}

/**
 * The same gesture right after it left the screen unchanged isn't sent at once: the model is asked again with a line
 * saying so, then once more plainly ([insist]). TapGuard checks the actual point after OCR.
 */
object RepeatGuard {
    const val PREFIX = "Not done: the same "

    fun repeated(next: Action, last: Action?, lastChanged: Boolean): Boolean =
        next.action in Moves.HELD && last != null && !lastChanged && Moves.same(next, last)

    fun reason(action: String) = "$PREFIX$action just left the screen unchanged. " +
        "Choose a different way (another target, scroll, back, open the app, or ask for help)."

    fun insist(action: String) = "Not done: the same $action a second time, and it already changed nothing. Do not repeat it: " +
        "use a different kind of action (another element, a scroll, back, or ask for help)."
}

/**
 * The same two taps (or a tap and Back) in turn, the screen changing each time but the run going nowhere (2026-11-17:
 * about 150 taps on a sort and a search tab). Held once with [REASON]; when the pair goes on after that, the run asks.
 */
object PingPong {
    const val CYCLES = 4 // A, B four times each: 8 moves

    val REASON = "Not done: you have tapped the same two places in turn $CYCLES times. The screen changes, " +
        "but you are not getting closer to the goal. Choose a different way (another element, scroll, back), or ask for help."
    const val STUCK = "stuck: tapped the same two places back and forth again after being told"

    /** [next] would make the [CYCLES]-th round of the same two moves among [sent] since the last hold ([heldAt]). */
    fun repeated(sent: List<Action>, next: Action, heldAt: Int?): Boolean =
        alternating(sent.drop(heldAt ?: 0).takeLast(2 * CYCLES - 1) + next)

    /** Held before, and the moves went on in turn ever since: asking the model again won't help. */
    fun again(sent: List<Action>, next: Action, heldAt: Int?): Boolean {
        val at = heldAt ?: return false
        return alternating(sent.take(at).takeLast(2 * CYCLES - 1) + sent.drop(at) + next)
    }

    private fun alternating(run: List<Action>): Boolean {
        if (run.size < 2 * CYCLES || !run.all { it.action == "tap" || it.action == "back" } || Moves.same(run[0], run[1])) return false
        return run.indices.all { Moves.same(run[it], run[it % 2]) }
    }
}

/**
 * A longer round of taps (or Back) done again and again: [LENGTHS] moves, such as C, 1, 2, +, 3 on a calculator, the screen
 * changing each time but the run going nowhere (our test phone: a 100-step Calculator run). PingPong covers two moves.
 * After [ROUNDS] rounds in a row the model is told once ([REASON]); when the round goes on after that, the run plans
 * again once and then asks the person ([STUCK]), as PingPong does. ROUNDS = 4: retyping a sequence once or twice is a
 * normal retry, four times in a row is not; a goal that asks for N times gets N + 1 rounds.
 */
object TapCycle {
    const val ROUNDS = 4
    val LENGTHS = 3..8

    val REASON = "Not done: you have done the same sequence of taps $ROUNDS times in a row. The screen changes, " +
        "but you are not getting closer to the goal. If the screen already shows what the task asked for, answer DONE; " +
        "otherwise choose a different way, or ask for help."
    const val STUCK = "stuck: did the same sequence of taps again after being told"

    fun rounds(goal: String): Int = TapGuard.requested(goal)?.let { maxOf(ROUNDS, it + 1) } ?: ROUNDS

    /** [next] would complete the [rounds]-th round of one sequence among [sent] since the last hold ([heldAt]). */
    fun repeated(sent: List<Action>, next: Action, heldAt: Int?, rounds: Int = ROUNDS): Boolean =
        LENGTHS.any { l -> periodic((sent.drop(heldAt ?: 0) + next).takeLast(l * rounds).takeIf { it.size == l * rounds }, l) }

    /** Held before, and the same sequence went on ever since: asking the model again won't help. */
    fun again(sent: List<Action>, next: Action, heldAt: Int?, rounds: Int = ROUNDS): Boolean {
        val at = heldAt ?: return false
        return LENGTHS.any { l -> periodic(sent.take(at).takeLast(l * rounds - 1) + sent.drop(at) + next, l) }
    }

    /** [run] is one sequence of [l] moves over and over, with at least three different moves in it. */
    private fun periodic(run: List<Action>?, l: Int): Boolean {
        if (run == null || run.size < l * 2 || !run.all { it.action == "tap" || it.action == "back" }) return false
        val round = run.take(l)
        if (round.filterIndexed { i, a -> round.take(i).none { Moves.same(it, a) } }.size < 3) return false
        return run.indices.all { Moves.same(run[it], run[it % l]) }
    }
}

/**
 * Rounds that repeat the last move and leave the screen unchanged. After [LIMIT] repeats in a row the model is told,
 * after [LIMIT] more the run asks for help: a replan that keeps choosing the same move would otherwise go on to the step limit.
 */
class NoProgress {
    companion object {
        const val LIMIT = 4
        /** What the model is told the first time ([RunLoop]); the person is asked the second. */
        const val NOTE = "The same action changed nothing $LIMIT times in a row. If the screen already shows what the task asked for, answer DONE; otherwise do something different."
        const val REASON = "the screen did not change after the same action repeated. Check that the pointer shows on the phone and the board is connected"
    }

    private var repeats = 0
    private var last: Action? = null

    /** After a move: true = no progress (counted again from zero). */
    fun note(move: Action, changed: Boolean): Boolean {
        val prev = last
        repeats = if (!changed && prev != null && Moves.same(move, prev)) repeats + 1 else 0
        last = move
        if (repeats < LIMIT) return false
        repeats = 0
        return true
    }

    /** The person helped: the screen may be new. */
    fun reset() { repeats = 0; last = null }
}
