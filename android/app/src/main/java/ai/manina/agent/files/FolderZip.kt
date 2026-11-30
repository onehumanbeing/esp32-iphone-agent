// A folder packed as one .zip to share (ios/IPhoneAgent/Services/FolderZip.swift), so a result leaves the phone whole:
// README.md and its images together. Written to <cacheDir>/exports, which the FileProvider serves.
package ai.manina.agent.files

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object FolderZip {
    fun exportsDir(cacheDir: File) = File(cacheDir, "exports").apply { mkdirs() }

    /** <out>/<folder name>.zip with the folder at its top, or null when it could not be made. */
    fun make(folder: File, out: File): File? = runCatching {
        out.mkdirs()
        val dest = File(out, (folder.name.ifEmpty { "Files" }) + ".zip")
        ZipOutputStream(dest.outputStream().buffered()).use { zip ->
            folder.walkTopDown().filter { it != folder && !it.name.startsWith(".") }.forEach { f ->
                val name = folder.name + "/" + f.relativeTo(folder).invariantSeparatorsPath + if (f.isDirectory) "/" else ""
                zip.putNextEntry(ZipEntry(name).apply { time = f.lastModified() })
                if (f.isFile) f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        dest
    }.getOrNull()
}

/** The Files tab's search (ResultsSection.swift FileSearch): names, and the text of notes and tables, two levels deep. */
object FileSearch {
    data class Hit(val relative: String, val isDirectory: Boolean, val line: String?)

    /** Only for reading a file's text; a larger file is matched by name. */
    private const val TEXT_BYTES = 2_000_000

    fun run(query: String, root: File, developer: Boolean): List<Hit> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        fun matches(s: String) = s.lowercase().let { l -> words.all { it in l } }
        return walk(root, developer).mapNotNull { (relative, file) ->
            val name = file.name
            when {
                matches(name) -> Hit(relative, file.isDirectory, null)
                file.isFile && name.substringAfterLast('.', "").lowercase() in setOf("md", "markdown", "csv", "txt") ->
                    textLine(file, words)?.let { Hit(relative, false, it) }
                else -> null
            }
        }
    }

    private fun walk(root: File, developer: Boolean): List<Pair<String, File>> {
        val out = mutableListOf<Pair<String, File>>()
        for (top in visible(root)) {
            if (!FilesLayout.isVisible(top.name, developer)) continue
            out += top.name to top
            if (top.isDirectory) visible(top).forEach { out += "${top.name}/${it.name}" to it }
        }
        return out
    }

    private fun visible(dir: File) = (dir.listFiles() ?: emptyArray()).filter { !it.name.startsWith(".") }.sortedBy { it.name }

    /** The line with every word, else the first line with any of them. */
    private fun textLine(f: File, words: List<String>): String? {
        if (f.length() > TEXT_BYTES) return null
        val text = runCatching { f.readText() }.getOrNull() ?: return null
        if (!words.all { it in text.lowercase() }) return null
        val lines = text.lines()
        val line = lines.firstOrNull { l -> words.all { it in l.lowercase() } } ?: lines.firstOrNull { l -> words.any { it in l.lowercase() } } ?: ""
        return line.trim().take(120)
    }
}
