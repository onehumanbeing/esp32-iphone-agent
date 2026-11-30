// Saved plans, Files › Plans/<name>.md (ios/IPhoneAgent/Services/PlanCache.swift and PlanFile.swift, same file format
// so a plan opens on either platform): a run that finished keeps the plan it started from, and the next run of the same
// intent (or the same goal typed again) starts from it without waiting for the planner. The person may edit a plan;
// an edited plan (its text no longer matches plan-sha) is theirs: kept until the instruction changes or they delete it.
package ai.manina.agent.files

import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** One plan file: a small header the app reads, then the plan as Markdown. Unknown header lines are kept as they are. */
data class PlanFile(
    val intent: String,
    val name: String,
    /** PlanCache.key of the instruction it was made for. */
    val key: String,
    val run: String,
    val saved: Long,
    val sha: String,
    val plan: String,
    val format: Int = FORMAT,
    val extra: List<String> = emptyList(),
) {
    /** The person changed the plan's text since the app wrote it. */
    val edited: Boolean get() = hash(plan) != sha
    /** Written by a newer app: read, never rewritten. */
    val newer: Boolean get() = format > FORMAT

    val text: String get() {
        val head = listOf("format: $format", "intent: $intent", "name: ${name.replace("\n", " ")}", "instruction: $key",
            "from-run: $run", "saved: ${iso().format(Date(saved))}", "plan-sha: $sha") + extra
        return "---\n" + head.joinToString("\n") + "\n---\n\n" + plan.trim() + "\n"
    }

    companion object {
        const val FORMAT = 1
        private val KNOWN = setOf("format", "intent", "name", "instruction", "from-run", "saved", "plan-sha")

        fun hash(text: String) = sha256(text.trim()).take(8).joinToString("") { "%02x".format(it) }

        fun make(intent: String, name: String, key: String, plan: String, run: String, saved: Long) =
            PlanFile(intent, name, key, run, saved, hash(plan), plan.trim())

        fun parse(text: String): PlanFile? {
            val lines = text.split("\n")
            if (lines.firstOrNull()?.trim() != "---") return null
            val end = (1 until lines.size).firstOrNull { lines[it].trim() == "---" } ?: return null
            val fields = mutableMapOf<String, String>()
            val extra = mutableListOf<String>()
            for (line in lines.subList(1, end)) {
                val colon = line.indexOf(':').takeIf { it >= 0 } ?: continue
                val k = line.substring(0, colon).trim()
                if (k in KNOWN) fields[k] = line.substring(colon + 1).trim() else extra += line
            }
            val id = fields["intent"]?.takeIf { runCatching { UUID.fromString(it) }.isSuccess } ?: return null
            val key = fields["instruction"] ?: return null
            val body = lines.drop(end + 1).joinToString("\n").trim()
            val saved = fields["saved"]?.let { runCatching { iso().parse(it)?.time }.getOrNull() } ?: 0L
            return PlanFile(id, fields["name"].orEmpty(), key, fields["from-run"].orEmpty(), saved,
                fields["plan-sha"] ?: hash(body), body, fields["format"]?.toIntOrNull() ?: FORMAT, extra)
        }

        private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))

        /** iOS ISO8601DateFormatter's default: 2026-11-30T08:15:00Z. */
        private fun iso() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

        /** The instruction a plan was made for (iOS PlanCache.key: words + "\n" + kind; Android intents have no kind). */
        fun key(prompt: String): String = sha256(prompt.trim() + "\n").take(16).joinToString("") { "%02x".format(it) }
    }
}

class PlanCache(val folder: File, private val now: () -> Long = System::currentTimeMillis) {
    data class Entry(val file: PlanFile, val path: File)

    /** Every plan the app can read, by intent id (lowercase); of two copies the newer wins. */
    fun entries(): Map<String, Entry> {
        val found = mutableMapOf<String, Entry>()
        for (f in folder.listFiles().orEmpty()) {
            if (f.name.startsWith(".") || !f.name.lowercase().endsWith(".md")) continue
            val p = runCatching { PlanFile.parse(f.readText()) }.getOrNull() ?: continue
            val id = p.intent.lowercase()
            if ((found[id]?.file?.saved ?: Long.MIN_VALUE) > p.saved) continue
            found[id] = Entry(p, f)
        }
        return found
    }

    /** The plan the next run of [id] starts from: made for these words, not empty, and edited or under 7 days old. */
    fun entry(id: String, prompt: String): Entry? = entries()[id.lowercase()]?.takeIf { usable(it.file, prompt) }

    fun usable(p: PlanFile, prompt: String) = p.key == PlanFile.key(prompt) && p.plan.isNotEmpty() && fresh(p)

    /** Edited, or saved in the last 7 days. */
    fun fresh(p: PlanFile) = p.edited || now() - p.saved < MAX_AGE_MS

    /** Keeps [plan] for [id]; an edited plan for the same words, or a newer app's file, isn't ours to replace. */
    fun save(plan: String, id: String, name: String, prompt: String, run: String) {
        if (plan.isBlank()) return
        val old = entries()[id.lowercase()]
        if (old != null && (old.file.newer || (old.file.edited && old.file.key == PlanFile.key(prompt)))) return
        val file = PlanFile.make(id, name, PlanFile.key(prompt), plan, run, now()).copy(extra = old?.file?.extra.orEmpty())
        folder.mkdirs()
        runCatching { FileSandbox.writeAtomic(old?.path ?: freeFile(name, id), file.text.toByteArray()) }
    }

    /** The person's new text for the plan in [path]; false when it can't be read or written. */
    fun update(path: File, plan: String): Boolean {
        val p = runCatching { PlanFile.parse(path.readText()) }.getOrNull()?.takeIf { !it.newer } ?: return false
        return runCatching { FileSandbox.writeAtomic(path, p.copy(plan = plan.trim()).text.toByteArray()) }.isSuccess
    }

    fun forget(id: String) { entries()[id.lowercase()]?.path?.delete() }

    /** A run with the saved plan failed: dropped, unless the person edited it. */
    fun drop(id: String) {
        val e = entries()[id.lowercase()] ?: return
        if (!e.file.edited && !e.file.newer) e.path.delete()
    }

    /** The person said a run was wrong: the plans kept from it go (edited ones stay). */
    fun forgetRun(run: String) = entries().values.filter { it.file.run == run }.forEach { drop(it.file.intent) }

    private fun freeFile(name: String, id: String): File {
        var base = name.replace(Regex("[/\\\\:?*\"<>|\\p{Cntrl}]"), " ").trim().take(60)
        if (base.isEmpty() || base.startsWith(".")) base = "Plan"
        val f = File(folder, "$base.md")
        return if (f.exists()) File(folder, "$base ${id.take(4)}.md") else f
    }

    companion object {
        const val MAX_AGE_MS = 7L * 24 * 3600 * 1000

        /** A file directly in Plans/. */
        fun holds(relative: String): Boolean {
            val parts = relative.split("/")
            return parts.size == 2 && parts[0].equals(FilesLayout.PLANS, ignoreCase = true)
        }

        /** A plan kept for a typed goal (its id made from the words: a name-based UUID), not an intent. */
        fun forGoal(id: String) = runCatching { UUID.fromString(id).version() == 3 }.getOrDefault(false)

        /** A typed goal has no intent: its plans go under an id made from its words, which no intent has. */
        fun goalId(goal: String): String = UUID.nameUUIDFromBytes(("goal\n" + goal.trim()).toByteArray(Charsets.UTF_8)).toString()
    }
}
