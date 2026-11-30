// A directory the Files tab may use, and nothing above it (ios/IPhoneAgent/Services/AgentFiles.swift FileSandbox and
// FileSandbox+Manage.swift): `..`, absolute paths and symlinks that point out are refused. The user's own changes
// (new folder, new note, rename, delete) never touch the app's own items (FilesLayout.isSystem).
package ai.manina.agent.files

import java.io.File
import java.io.InputStream

sealed class ManageError {
    data object BadName : ManageError()
    data object Outside : ManageError()
    data object Taken : ManageError()
    data object AppFile : ManageError()
    data class Failed(val reason: String) : ManageError()
}

class FileSandbox(root: File) {
    val root: File = root.canonicalFile

    /** [relative] inside the root, symlinks resolved, or null when it would leave it. "" and "." are the root. */
    fun resolve(relative: String): File? {
        val trimmed = relative.trim()
        if (trimmed.isEmpty() || trimmed == ".") return root
        if (trimmed.contains('\u0000') || trimmed.startsWith("/") || trimmed.startsWith("~")) return null
        val parts = trimmed.split("/")
        if (parts.any { it == ".." || it.isEmpty() }) return null
        val file = runCatching { parts.filter { it != "." }.fold(root) { f, part -> File(f, part) }.canonicalFile }.getOrNull() ?: return null
        return file.takeIf { isInside(it) }
    }

    fun isInside(file: File): Boolean {
        val path = runCatching { file.canonicalPath }.getOrNull() ?: return false
        return path == root.path || path.startsWith(root.path + File.separator)
    }

    /** From the root, "/"-separated ("" for the root itself). */
    fun relative(file: File): String {
        val path = file.canonicalPath
        return if (path == root.path) "" else path.removePrefix(root.path + File.separator).replace(File.separatorChar, '/')
    }

    /** A text file to edit, or null when it is missing, binary or larger than [limit] bytes (it can still be shared). */
    fun textFile(relative: String, limit: Int = EDIT_LIMIT): String? {
        val f = resolve(relative)?.takeIf { it.isFile && it.length() <= limit } ?: return null
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return null
        if (bytes.contains(0)) return null
        return String(bytes, Charsets.UTF_8)
    }

    /** The user saving a text file they opened. Null when saved. */
    fun saveUserText(text: String, relative: String): ManageError? {
        val f = resolve(relative) ?: return ManageError.Outside
        return runCatching { writeAtomic(f, text.toByteArray()) }.exceptionOrNull()?.let { ManageError.Failed(it.message ?: "") }
    }

    /** A file the user picked, copied into [folder] under its own name (" 2" when taken). Null when it landed. */
    fun importFile(input: InputStream, name: String, folder: String = ""): ManageError? {
        val base = name.substringAfterLast('/')
        if (base.isEmpty() || base == "." || base == ".." || base.contains('\u0000')) return ManageError.BadName
        val parent = resolve(folder) ?: return ManageError.Outside
        val dest = resolve(join(folder, uniqueName(parent, base))) ?: return ManageError.Outside
        return runCatching { input.use { i -> dest.outputStream().use { i.copyTo(it) } } }.exceptionOrNull()
            ?.let { dest.delete(); ManageError.Failed(it.message ?: "") }
    }

    /** A new folder in [folder]; the new folder's path. */
    fun makeFolder(folder: String, raw: String): Result<String> {
        val name = cleanName(raw) ?: return fail(ManageError.BadName)
        val parent = resolve(folder) ?: return fail(ManageError.Outside)
        val path = join(folder, uniqueName(parent, name))
        val dir = resolve(path) ?: return fail(ManageError.Outside)
        return if (dir.mkdir()) Result.success(path) else fail(ManageError.Failed(""))
    }

    /** A new Markdown note in [folder], titled with its name. */
    fun makeNote(folder: String, raw: String): Result<String> {
        var name = cleanName(raw) ?: return fail(ManageError.BadName)
        if (!name.lowercase().endsWith(".md")) name += ".md"
        val parent = resolve(folder) ?: return fail(ManageError.Outside)
        val path = join(folder, uniqueName(parent, name))
        val file = resolve(path) ?: return fail(ManageError.Outside)
        return runCatching { file.writeText("# " + name.removeSuffix(".md").removeSuffix(".MD") + "\n"); path }
            .recoverCatching { throw ManageFailure(ManageError.Failed(it.message ?: "")) }
    }

    fun rename(relative: String, raw: String, developer: Boolean): ManageError? {
        if (!canChange(relative, developer)) return ManageError.AppFile
        val name = cleanName(raw) ?: return ManageError.BadName
        val from = resolve(relative) ?: return ManageError.Outside
        val to = resolve(join(relative.substringBeforeLast('/', ""), name)) ?: return ManageError.Outside
        if (to.exists()) return ManageError.Taken
        return if (from.renameTo(to)) null else ManageError.Failed("")
    }

    fun remove(relative: String, developer: Boolean): ManageError? {
        if (!canChange(relative, developer)) return ManageError.AppFile
        val f = resolve(relative)?.takeIf { it != root } ?: return ManageError.Outside
        return if (f.deleteRecursively()) null else ManageError.Failed("")
    }

    companion object {
        /** The editor holds the whole file in a text field: a larger file is shared instead (as on iOS). */
        const val EDIT_LIMIT = 500_000

        val textExtensions = setOf("txt", "md", "markdown", "json", "jsonl", "csv", "log", "text")
        val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "bmp")

        /** A name the user typed, as one path component, or null. */
        fun cleanName(raw: String): String? {
            val name = raw.trim()
            if (name.isEmpty() || name.startsWith(".") || name.contains('/') || name.contains('\u0000') || name.length > 120) return null
            return name
        }

        /** May the user rename or delete this? (The same rule hides those actions in the list.) */
        fun canChange(relative: String, developer: Boolean): Boolean =
            relative.isNotEmpty() && !FilesLayout.isSystem(relative) && (developer || !protected(relative))

        /** A recording's evidence, changed only with developer files shown. */
        fun protected(relative: String): Boolean {
            val parts = relative.split("/")
            if (parts.dropLast(1).contains("video")) return true
            return parts.last() in setOf("review.json", "steps.jsonl", "metrics.json", "keyframes.txt", "pending.txt")
        }

        fun uniqueName(dir: File, name: String): String {
            var candidate = name
            val dot = name.lastIndexOf('.').takeIf { it > 0 }
            val base = dot?.let { name.substring(0, it) } ?: name
            val ext = dot?.let { name.substring(it) } ?: ""
            var n = 2
            while (File(dir, candidate).exists()) candidate = "$base ${n++}$ext"
            return candidate
        }

        fun join(folder: String, name: String) = if (folder.isEmpty() || folder == ".") name else "$folder/$name"

        fun writeAtomic(f: File, bytes: ByteArray) {
            val tmp = File(f.parentFile, ".${f.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) { f.writeBytes(bytes); tmp.delete() }
        }

        private fun <T> fail(e: ManageError): Result<T> = Result.failure(ManageFailure(e))
    }
}

class ManageFailure(val error: ManageError) : Exception()

val Result<*>.manageError: ManageError? get() = (exceptionOrNull() as? ManageFailure)?.error
