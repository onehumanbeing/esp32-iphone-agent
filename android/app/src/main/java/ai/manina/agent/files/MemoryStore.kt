// Long-term memory as plain Markdown (ios/IPhoneAgent/Services/MemoryStore.swift), the same MEMORY.md the iOS app and
// the CLI's `esp32agent memory export/import` use:
//
//     <!-- 2026-11-02 10:12:03 [a1b2c3d4] -->
//     #preference [[bilibili]] Favorites are under Me › Favorites.
//
// Only the user's own words and lessons from finished runs are kept; passwords, codes and card numbers never are.
// recall() picks the entries most like a task (character bigrams, no embeddings) for the planner; a run writes
// with RunMemory (`remember` / `learn`, own model only).
package ai.manina.agent.files

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class MemoryEntry(val id: String, val date: Long, val kind: Kind, val topic: String, val text: String) {
    enum class Kind(val raw: String) { Preference("preference"), Fact("fact"), App("app") }
}

class MemoryStore(val file: File) {
    var entries: List<MemoryEntry> = read()
        private set

    /** Read the file again after it was edited outside this store (the Files tab's editor). */
    @Synchronized fun reload() { entries = read() }

    /** Adds an entry unless it is empty, sensitive or already known. The entry kept, if any. */
    @Synchronized fun add(raw: String, kind: MemoryEntry.Kind, topic: String = ""): MemoryEntry? {
        val text = raw.trim().replace("\n", " ")
        if (text.isEmpty() || text.length > MAX_LINE || sensitive(text)) return null
        if (entries.any { it.text.lowercase() == text.lowercase() }) return null
        val e = MemoryEntry(UUID.randomUUID().toString().take(8), System.currentTimeMillis(), kind, topicSlug(topic), text)
        entries = entries + e
        save()
        return e
    }

    @Synchronized fun update(id: String, raw: String) {
        if (sensitive(raw) || entries.none { it.id == id }) return
        entries = entries.map { if (it.id == id) it.copy(text = raw.trim()) else it }
        save()
    }

    @Synchronized fun remove(id: String) {
        entries = entries.filter { it.id != id }
        save()
    }

    /** Another copy of MEMORY.md folded in. (added, updated). */
    @Synchronized fun merge(text: String): Pair<Int, Int> {
        val (out, added, updated) = merged(entries, parse(text))
        if (added + updated > 0) { entries = out; save() }
        return added to updated
    }

    /** The file to share; written first so an empty memory still exports a file. */
    @Synchronized fun exportFile(): File { save(); return file }

    /** The entries most related to a task, best first. Preferences always count a little: they apply broadly. */
    fun recall(query: String, limit: Int = 5): List<MemoryEntry> {
        val q = bigrams(query)
        return entries.map { e ->
            var score = similarity(q, bigrams(e.text + " " + e.topic))
            if (e.topic.isNotEmpty() && query.lowercase().contains(e.topic.replace("-", " "))) score += 0.5
            if (e.kind == MemoryEntry.Kind.Preference) score += 0.02
            e to score
        }.filter { it.second > 0.05 }.sortedByDescending { it.second }.take(limit).map { it.first }
    }

    private fun read(): List<MemoryEntry> = parse(runCatching { file.readText() }.getOrDefault(""))

    private fun save() {
        file.parentFile?.mkdirs()
        runCatching { FileSandbox.writeAtomic(file, render(entries).toByteArray()) }
    }

    companion object {
        /** iOS keeps one remembered line to 300 characters: a memory is a line, not a document. */
        const val MAX_LINE = 300

        private fun stamp() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        private val header = Regex("""<!-- (.+) \[([0-9a-z]+)\] -->""")

        fun render(entries: List<MemoryEntry>): String {
            val f = stamp()
            return entries.joinToString("\n\n") { e ->
                "<!-- ${f.format(Date(e.date))} [${e.id}] -->\n#${e.kind.raw} " + (if (e.topic.isEmpty()) "" else "[[${e.topic}]] ") + e.text
            } + if (entries.isEmpty()) "" else "\n"
        }

        fun parse(text: String): List<MemoryEntry> {
            val f = stamp()
            val out = mutableListOf<MemoryEntry>()
            var head: Pair<Long, String>? = null
            for (raw in text.lines()) {
                val line = raw.trim()
                if (line.startsWith("<!--")) {
                    val m = header.find(line)
                    if (m != null) {
                        val date = runCatching { f.parse(m.groupValues[1].trim())!!.time }.getOrDefault(System.currentTimeMillis())
                        head = date to m.groupValues[2]
                        continue
                    }
                }
                val (date, id) = head ?: continue
                if (!line.startsWith("#")) continue
                var rest = line.drop(1)
                val kindWord = rest.takeWhile { !it.isWhitespace() }
                rest = rest.drop(kindWord.length).trimStart()
                var topic = ""
                val end = rest.indexOf("]]")
                if (rest.startsWith("[[") && end >= 0) {
                    topic = rest.substring(2, end)
                    rest = rest.substring(end + 2).trimStart()
                }
                val kind = MemoryEntry.Kind.entries.firstOrNull { it.raw == kindWord } ?: MemoryEntry.Kind.Fact
                out += MemoryEntry(id, date, kind, topic, rest)
                head = null
            }
            return out
        }

        /** Same id or same words keeps the newer one; the rest are added; sensitive lines never are. */
        fun merged(mine: List<MemoryEntry>, theirs: List<MemoryEntry>): Triple<List<MemoryEntry>, Int, Int> {
            val out = mine.toMutableList()
            var added = 0
            var updated = 0
            for (e in theirs) {
                if (e.text.isEmpty() || sensitive(e.text)) continue
                val key = e.text.lowercase()
                val i = out.indexOfFirst { it.id == e.id || it.text.lowercase() == key }
                if (i >= 0) {
                    if (e.date <= out[i].date) continue
                    out[i] = e.copy(id = out[i].id)
                    updated++
                } else {
                    out += e
                    added++
                }
            }
            return Triple(out, added, updated)
        }

        private val sensitiveWords = listOf("password", "passcode", "密码", "验证码", "verification code", "cvv", "身份证", "银行卡", "card number", "pin ")
        private val longNumber = Regex("""\d[\d -]{5,}\d""")

        /** Never kept: passwords, one-time codes, card / ID / long account numbers. */
        fun sensitive(text: String): Boolean {
            val lower = text.lowercase()
            return sensitiveWords.any { it in lower } || longNumber.containsMatchIn(text)
        }

        fun topicSlug(s: String): String =
            s.lowercase().trim().split(Regex("[^\\p{L}\\p{N}-]+")).filter { it.isNotEmpty() }.joinToString("-")

        fun bigrams(s: String): Set<String> {
            val chars = s.lowercase().filter { !it.isWhitespace() && !isPunctuation(it) }
            if (chars.length <= 1) return chars.map { it.toString() }.toSet()
            return (0 until chars.length - 1).map { chars.substring(it, it + 2) }.toSet()
        }

        fun similarity(a: Set<String>, b: Set<String>): Double =
            if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / minOf(a.size, b.size)

        /** For the model's system prompt (iOS promptSection). */
        fun promptSection(recalled: List<MemoryEntry>): String =
            if (recalled.isEmpty()) "" else "What you remember (from the user and earlier runs):\n" +
                recalled.joinToString("\n") { "- " + (if (it.topic.isEmpty()) "" else "[${it.topic}] ") + it.text }

        private fun isPunctuation(c: Char) = when (Character.getType(c).toByte()) {
            Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
            Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION -> true
            else -> false
        }
    }
}
