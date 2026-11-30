// This app's files (ios/IPhoneAgent/Services/AgentFiles.swift): <filesDir>/Documents, the Files tab's top level.
// It holds memory/MEMORY.md, logs/ and the agent's result folders. The app's own data (runs/, intents) stays outside
// it, in filesDir, so nothing here can break Runs. Every path the Files tab uses goes through FileSandbox.
package ai.manina.agent.files

import java.io.File

object AgentFiles {
    /** <filesDir>/Documents. Set once by [init] (App.onCreate). */
    lateinit var root: File
        private set

    /** Results are folders at the top level (iOS since 2026-11-17: under memory/results nobody found them). */
    val resultsDir: File get() = root
    val memoryFile: File get() = File(root, "memory/MEMORY.md")
    val logsDir: File get() = File(root, FilesLayout.LOGS)

    fun init(filesDir: File) {
        root = File(filesDir, "Documents").apply { mkdirs() }
        FilesLayout.prepare(root)
    }

    /** A result folder for the agent to write into, made on demand; a reserved or unsafe name gets null. */
    fun resultFolder(name: String): File? {
        val clean = FileSandbox.cleanName(name) ?: return null
        if (FilesLayout.isReserved(clean)) return null
        return FileSandbox(root).resolve(clean)?.apply { mkdirs() }
    }

    fun sandbox() = FileSandbox(root)
}
