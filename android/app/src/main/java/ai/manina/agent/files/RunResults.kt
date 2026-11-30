// A run's write-up in the Files tab (iOS: the run card's answer and the result folder's README.md, AgentLoop+HandBack).
// A run that ends with an answer, or hands back to the person, gets its own top-level result folder, named for the
// goal with today's date (orders-20261118 on iOS), holding README.md: the goal, the answer (or why it handed back and
// what was done so far) and a manina://run/<id> link to its run. run.json keeps the folder's name for the way back.
package ai.manina.agent.files

import ai.manina.agent.run.RunState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object RunResults {
    /** The person-facing words of the README (the app's language). */
    data class Labels(val handedBack: String, val doneSoFar: String, val openRun: String)

    /** Worth a write-up: a done run's answer, or a hand back ("needs"). */
    fun wanted(s: RunState) = (s.status == "done" && s.answer.isNotBlank()) || s.status == "needs"

    fun readme(s: RunState, l: Labels): String = buildString {
        append("# ").append(s.goal.lineSequence().first().trim()).append("\n\n")
        val rest = s.goal.trim().substringAfter("\n", "").trim()
        if (rest.isNotEmpty()) append(rest).append("\n\n")
        if (s.status == "done") append(s.answer.trim()).append("\n\n")
        else {
            append(l.handedBack.format(s.message)).append("\n\n")
            val done = s.steps.filter { it.n > 0 && it.action.isNotEmpty() }
            if (done.isNotEmpty()) {
                append("## ").append(l.doneSoFar).append("\n\n")
                done.forEach { append("- ").append(listOf(it.action, it.text, it.value).filter { w -> w.isNotEmpty() }.joinToString(" · ")).append('\n') }
                append('\n')
            }
        }
        append("[").append(l.openRun).append("](manina://run/").append(s.id).append(")\n")
    }

    /** The goal's first words as a folder name, with the day: "check-the-weather-20261130". */
    fun folderName(goal: String, now: Long): String {
        val words = goal.lineSequence().first().lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.joinToString("-").take(24).trim('-')
        return words.ifEmpty { "result" } + "-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(now))
    }

    /** Writes the README into a new folder under [root] (never an earlier run's: "-1", "-2" …). Its name, or null. */
    fun write(root: File, s: RunState, l: Labels, now: Long = System.currentTimeMillis()): String? {
        val base = folderName(s.goal, now)
        var name = base
        var n = 1
        while (File(root, name).exists() || FilesLayout.isReserved(name)) name = "$base-${n++}"
        val dir = File(root, name)
        return runCatching {
            dir.mkdirs()
            FileSandbox.writeAtomic(File(dir, "README.md"), readme(s, l).toByteArray())
            name
        }.getOrNull()
    }
}
