// RECORD runs (ios/IPhoneAgent/Agent/Recorder.swift, RecordAudit.swift, Notebook.swift place). When the plan has a line
// `RECORD: field, field, …`, every screen the run looks at is also handed to a reader model in the background, which
// copies those fields when the screen is one item's own page; each with RECORD needs no read "WHAT". Before the first
// done, the planner model checks the records against every text line the run's screens showed (twice at most), and
// the run goes on to fix what it found. Left out from iOS: the date-range check of a record (NoteCheck) and keeping each
// record's screen beside it in notes.md (the records go into the result's README.md at the end).
package ai.manina.agent.run

import ai.manina.agent.capture.Shot
import ai.manina.agent.ocr.Ocr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.text.Normalizer

/** A question to a vision model: a system prompt, the text, a base64 JPEG or none. */
fun interface Looker {
    suspend fun look(system: String, text: String, image: String?): String
}

enum class Recorded { NONE, ALREADY, KEPT }

object Record {
    const val MAX_FIELDS = 8
    private val NUMBER = Regex("""^\s*\d+[.)、]\s*""")

    /** The fields of the plan's `RECORD:` line (numbering ignored), or [] for none. */
    fun fields(plan: String): List<String> {
        for (raw in plan.lines()) {
            val t = NUMBER.replace(raw.trim(), "").trim()
            val colon = t.indexOfFirst { it == ':' || it == '：' }
            if (colon < 0 || t.substring(0, colon).trim().uppercase() != "RECORD") continue
            val list = t.substring(colon + 1).split(',', '，', '、', ';', '；').map { it.trim() }.filter { it.isNotEmpty() }
            if (list.isNotEmpty()) return list.take(MAX_FIELDS)
        }
        return emptyList()
    }

    /** The plan as the actor sees it: the RECORD line is the app's, not a step to do. */
    fun forActor(plan: String): String = plan.lines().joinToString("\n") { raw ->
        val t = NUMBER.replace(raw.trim(), "")
        if (fields(t).isEmpty()) raw else raw.substring(0, raw.length - t.length) +
            "(done by the app in the background, not a step: a reader copies these facts off every item page shown) " + t
    }

    const val SYSTEM = "You copy one record from a phone screenshot. You do not operate the phone.\n" +
        "If the screen is ONE item's own page (one order, one booking, one message) and shows at least two of the " +
        "fields asked for, reply with one line per field it shows, in the order asked: FIELD: value, the value copied " +
        "exactly as written (keep the original language). Leave out a field the screen does not show; never guess, " +
        "never take a value from an ad or a recommendation.\n" +
        "If the screen is a list of several items, a recommendations feed, a shop, a search or a home page, reply NONE."

    fun prompt(fields: List<String>, goal: String) = "Fields: " + fields.joinToString(", ") + "\nGoal: " + goal

    /** The reply as one notebook line, values in the fields' order joined by " · "; null for NONE, under two values, or without the first field. */
    fun line(reply: String, fields: List<String>): String? {
        val values = mutableMapOf<String, String>()
        for (raw in reply.lines()) {
            val t = raw.trim().trim('-', '*', '•', ' ')
            val colon = t.indexOfFirst { it == ':' || it == '：' }
            if (colon < 0) continue
            val name = key(t.substring(0, colon))
            val value = t.substring(colon + 1).trim()
            if (value.isEmpty() || value.uppercase() == "NONE") continue
            val field = fields.firstOrNull { key(it) == name } ?: continue
            if (field !in values) values[field] = value
        }
        // the first field names the item (the shop, the title): without it a line can't be told from another item's
        if (fields.isEmpty() || values[fields[0]] == null) return null
        val shown = fields.mapNotNull { values[it] }
        return if (shown.size >= 2) shown.joinToString(" · ") else null
    }

    private fun key(s: String) = s.lowercase().filter { !it.isWhitespace() && !isPunct(it) }

    private fun isPunct(c: Char) = when (Character.getType(c).toByte()) {
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
        Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION -> true
        else -> false
    }
}

/** The records kept, one line per item; a line that says more about an item already kept takes its place (iOS Notebook.place). */
class RecordBook {
    val lines = mutableListOf<String>()

    @Synchronized fun add(line: String): Recorded {
        val t = line.trim()
        if (t.isEmpty()) return Recorded.NONE
        if (lines.any { key(it) == key(t) }) return Recorded.ALREADY
        val i = lines.indexOfFirst { completes(t, it) || sameItem(t, it) }
        if (i < 0) { lines += t; return Recorded.KEPT }
        if (!completes(t, lines[i]) && !richer(t, lines[i])) return Recorded.ALREADY
        lines[i] = t
        return Recorded.KEPT
    }

    @Synchronized fun all(): List<String> = lines.toList()

    companion object {
        private val TIME = Regex("""\d{4}-\d{1,2}-\d{1,2}\s+\d{1,2}:\d{2}(?::\d{2})?""")
        private val YUAN = Regex("""[¥￥]\s*(\d+(?:\.\d+)?)""")
        private val DECIMAL = Regex("""\d+\.\d+""")
        private val NUMBERS = Regex("""\d+(?:[.:]\d+)*""")

        private fun key(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        private fun times(s: String) = TIME.findAll(s).map { it.value }.toSet()
        private fun amounts(s: String): Set<String> {
            val out = YUAN.findAll(s).map { it.groupValues[1] }.toMutableSet()
            s.split(" · ").map { it.trim() }.filter { DECIMAL.matches(it) }.forEach { out += it }
            return out
        }
        private fun name(s: String): String { val first = s.split(" · ")[0]; return if (amounts(first).isEmpty() && times(first).isEmpty()) first else "" }

        /** The same full time and no other, or without times on both, the same name and amount. */
        fun sameItem(a: String, b: String): Boolean {
            val ta = times(a); val tb = times(b); val pa = amounts(a); val pb = amounts(b)
            if (pa.isNotEmpty() && pb.isNotEmpty() && pa.intersect(pb).isEmpty()) return false
            if (ta.isNotEmpty() && tb.isNotEmpty()) return ta == tb
            return pa.isNotEmpty() && pb.isNotEmpty() && key(name(a)).isNotEmpty() && key(name(a)) == key(name(b))
        }

        fun richer(a: String, b: String): Boolean {
            val na = a.split(" · ").size; val nb = b.split(" · ").size
            return na > nb || (na == nb && a.length > b.length)
        }

        /** [new] says all [old] said and more: every number of old is in new, most of its words are, and new is longer. */
        fun completes(new: String, old: String): Boolean {
            if (new.length <= old.length) return false
            val had = NUMBERS.findAll(old).map { it.value }.toSet()
            if (had.isEmpty() || !NUMBERS.findAll(new).map { it.value }.toSet().containsAll(had)) return false
            fun pairs(s: String): Set<String> {
                val c = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase().filter { it.isLetterOrDigit() }
                return if (c.length < 2) c.map { it.toString() }.toSet() else (0 until c.length - 1).map { c.substring(it, it + 2) }.toSet()
            }
            val a = pairs(old)
            return a.isNotEmpty() && a.intersect(pairs(new)).size.toDouble() / a.size >= 0.5
        }
    }
}

object RecordAudit {
    const val MAX_ROUNDS = 2
    const val MAX_LINES = 4000
    const val MAX_REPLY = 1200

    const val SYSTEM = "You check what a phone agent collected before it finishes. You get the goal, the facts to keep for every " +
        "item (RECORD), the records kept, and every text line the agent's screens showed during the run, in the order " +
        "first seen: lists, item pages, ads and recommendations mixed.\n" +
        "Find, for items the goal asks for:\n" +
        "MISSING: an item shown in a list of the user's own items (orders, bookings, messages) within the goal's range " +
        "that has no record. Name it as the list shows it, with its amount or date when shown next to it.\n" +
        "NAME: a record whose name is not the item's own name on the screens (a product, a brand or a generic word " +
        "instead of the shop or title). Give the right name.\n" +
        "FIELD: a record missing a fact the goal needs, which the screens show or should show on its page.\n" +
        "EXTRA: a record outside the goal's range, or two records for one item.\n" +
        "Never count recommendations, ads, shops or items the user did not order. When an item's place in a list " +
        "sorted by time shows it is in or out of the range, say so.\n" +
        "Reply OK when nothing is wrong. Else one line per problem, at most 12, each starting with MISSING:, NAME:, " +
        "FIELD: or EXTRA:."

    fun prompt(goal: String, fields: List<String>, records: List<String>, seen: List<String>) =
        "Goal: $goal\nRECORD: ${fields.joinToString(", ")}\n\nRecords kept (${records.size}):\n" +
            records.mapIndexed { i, r -> "${i + 1}. $r" }.joinToString("\n") +
            "\n\nText the screens showed (${seen.size} lines, first seen first):\n" + seen.joinToString("\n")

    /** The problems in the reply, null when it says OK (or names none). */
    fun problems(reply: String): String? {
        val lines = reply.lines().map { it.trim().trim('-', '*', '•', ' ') }
            .filter { l -> listOf("MISSING:", "NAME:", "FIELD:", "EXTRA:").any { l.uppercase().startsWith(it) } }
        if (lines.isEmpty()) return null
        return lines.take(12).joinToString("\n").take(MAX_REPLY)
    }

    fun reason(problems: String) = "Not done yet: a check of the records against the screens of this run found:\n" + problems +
        "\nFix these first: open each missing item (the reader records it), unfold what is folded; a wrong name " +
        "or a record that does not count: open the item again as its page shows it. Then finish."

    /** Lines worth keeping from a screen: not the clock or bare numbers alone. */
    fun keep(text: String): Boolean {
        val t = text.trim()
        return t.length in 2..80 && !t.all { it.isDigit() || it == ':' }
    }
}

/** Unique screen lines of the run, in the order first seen. */
class SeenLines {
    private val list = mutableListOf<String>()
    private val known = mutableSetOf<String>()

    @Synchronized fun add(texts: List<String>) {
        for (t in texts) {
            if (list.size >= RecordAudit.MAX_LINES || !RecordAudit.keep(t)) continue
            val line = t.trim()
            if (known.add(line)) list += line
        }
    }

    @Synchronized fun all(): List<String> = list.toList()
}

/**
 * The background reader of a RECORD run: one read at a time; a newer screen waiting replaces the one before it, so it
 * never falls behind (every screen's text still goes into [seen] for the audit).
 */
class Recorder(
    private val reader: Looker,
    private val auditor: Looker?,
    private val ocr: Ocr?,
    private val goal: String,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) {
    val book = RecordBook()
    val seen = SeenLines()
    @Volatile var fields: List<String> = emptyList()
    private val queue = Channel<Shot>(Channel.UNLIMITED)
    private val fresh = java.util.concurrent.ConcurrentLinkedQueue<String>()
    @Volatile private var lastRead: ByteArray? = null
    private var audits = 0
    private val job = scope.launch {
        while (true) {
            var s = queue.receive()
            see(s)
            while (true) { val n = queue.tryReceive().getOrNull() ?: break; see(n); s = n }
            val last = lastRead
            if (last == null || Shot.changed(last, s.gray)) read(s)
        }
    }

    val on: Boolean get() = fields.isNotEmpty()

    /** The plan now: its RECORD line, else the one before (iOS: the latest RECORD line in the plans so far). */
    fun plan(plan: String) { Record.fields(plan).takeIf { it.isNotEmpty() }?.let { fields = it } }

    /** The screen the run looks at this round. */
    fun offer(s: Shot) { if (on) queue.trySend(s) }

    /** The screen now, read at once (each with RECORD). */
    suspend fun now(s: Shot): Recorded { see(s); return read(s) }

    /** The records kept since the last call, for the run's steps and history. */
    fun drain(): List<String> = generateSequence { fresh.poll() }.toList()

    private suspend fun see(s: Shot) {
        val o = ocr ?: return
        runCatching { o.read(s) }.onSuccess { lines -> seen.add(lines.map { it.text }) }
    }

    private suspend fun read(s: Shot): Recorded {
        val f = fields
        if (f.isEmpty()) return Recorded.NONE
        lastRead = s.gray
        val reply = try {
            reader.look(Record.SYSTEM, Record.prompt(f, goal), s.base64)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log("record: the reader did not answer (${e.message?.take(120)})"); return Recorded.NONE
        }
        val line = Record.line(reply, f) ?: return Recorded.NONE
        val r = book.add(line)
        if (r == Recorded.KEPT) { fresh += line; log("record: \"${line.take(60)}\"") }
        return r
    }

    /** Before a done: the planner's check as a reason to go on; null to let the done through. */
    suspend fun audit(goal: String, s: Shot?): String? {
        val records = book.all()
        val model = auditor ?: return null
        if (!on || records.isEmpty() || audits >= RecordAudit.MAX_ROUNDS) return null
        audits++
        val reply = try {
            model.look(RecordAudit.SYSTEM, RecordAudit.prompt(goal, fields, records, seen.all()), s?.base64)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log("record audit: the planner did not answer; the done goes through"); return null
        }
        val found = RecordAudit.problems(reply)
        log("record audit $audits: ${found?.let { "${it.lines().size} problems" } ?: "OK"} (${records.size} records)")
        return found?.let(RecordAudit::reason)
    }

    fun close() { queue.close(); job.cancel(); scope.cancel() }
}
