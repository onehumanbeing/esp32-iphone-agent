// How Documents is laid out for the user (ios/IPhoneAgent/Services/FilesLayout.swift):
//
//     memory/        Memory   MEMORY.md (the Memory page)
//     Plans/         Plans    saved plans (iOS; kept as a system name so both apps agree)
//     logs/          Logs     debug logs
//     developer/ …   hidden   developer tools and the app's own data, shown with "show developer files"
//     <anything>/             the agent's result folders and the user's own files
//
// Names on disk stay English (the agent and the harness use them); only what the list shows is translated.
package ai.manina.agent.files

import java.io.File

object FilesLayout {
    const val MEMORY = "memory"
    const val LOGS = "logs"
    const val PLANS = "Plans"
    const val DEVELOPER = "developer"
    const val NOTES = "notes.md"

    /** SecureStore flag: the Files tab also lists the internal names below. */

    val internalNames = setOf(
        "traces", "threads", "recordings", "intent-frames", DEVELOPER, "firmware", "demo-recordings",
        "remote-debug-log.json", "Inbox",
    )
    val internalPrefixes = listOf("harness-", "treebench")

    /** Top-level names that are the app's, not the agent's (MemoryFiles.reserved on iOS). */
    private val reserved = (internalNames + setOf(MEMORY, LOGS, DEVELOPER, "memory.md", PLANS)).map { it.lowercase() }.toSet()

    fun isReserved(relative: String): Boolean {
        val first = relative.split("/").firstOrNull { it.isNotEmpty() }?.lowercase() ?: return false
        return first in reserved || internalPrefixes.any { first.startsWith(it) }
    }

    /** Shown in the list? [relative] is from Documents ("memory/MEMORY.md"). Only top-level names are ever hidden. */
    fun isVisible(relative: String, developer: Boolean): Boolean {
        if (developer) return true
        val parts = relative.split("/").filter { it.isNotEmpty() }
        if (parts.size != 1) return true
        val name = parts[0]
        return name !in internalNames && internalPrefixes.none { name.startsWith(it) }
    }

    /** The folders and file the app relies on: no delete, no rename. */
    fun isSystem(relative: String) = relative.lowercase() in setOf("memory", "memory/memory.md", "logs", "plans")

    fun isMemoryFile(relative: String) = relative.lowercase() == "memory/memory.md"

    /** Where a known item sorts in its folder, before everything else. */
    fun rank(relative: String): Int? = listOf(MEMORY, "memory/MEMORY.md", PLANS, LOGS, DEVELOPER).indexOf(relative).takeIf { it >= 0 }

    /** A result folder: a top-level folder of the agent's (not reserved) that has a README or the run's notes. */
    fun isResult(dir: File, relative: String): Boolean =
        dir.isDirectory && !relative.contains('/') && !isReserved(relative) &&
            (File(dir, "README.md").exists() || File(dir, NOTES).exists())

    /** Memory and Logs are always there to open, even before the first `remember`. */
    fun prepare(root: File) {
        File(root, LOGS).mkdirs()
        val memory = File(root, MEMORY).apply { mkdirs() }
        val file = File(memory, "MEMORY.md")
        if (!file.exists()) runCatching { file.createNewFile() }
    }

    /** When anything in the folder last changed: a note appended to notes.md leaves the folder's own date alone. */
    fun lastChange(dir: File): Long = ((dir.listFiles() ?: emptyArray()).filter { !it.name.startsWith(".") }.map { it.lastModified() } +
        dir.lastModified()).max()
}
