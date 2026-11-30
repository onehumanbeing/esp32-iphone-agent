// The app's text debug log for About › Logs and Diagnostics: the app's own lines from logcat (an app reads only its
// own), redacted the way iOS redacts an export (Services/DebugLog.swift, RunShare): keys, tokens and typed text out.
// Exported as a zip with the board's log and status, shared through the FileProvider.
package ai.manina.agent.service

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import androidx.core.content.FileProvider
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object DebugLog {
    private val TYPED = Regex("""(board: type ).*?( -> |$)""")
    private val KEY = Regex("""hsk_(live|test)_[A-Za-z0-9_-]+""")
    private val BEARER = Regex("""(?i)(bearer\s+)[A-Za-z0-9._~+/=-]+""")
    private val TOKEN = Regex("""(?i)((refresh_token|id_token|api_key|token|key)=)[^&\s]+""")

    /** One line with the Manina key, bearer tokens, `token=` pairs and the text sent to `type` hidden. */
    fun redact(line: String): String = line
        .replace(TYPED, "$1‹typed›$2")
        .replace(KEY, "hsk_‹redacted›")
        .replace(BEARER, "$1‹redacted›")
        .replace(TOKEN, "$1‹redacted›")

    /** This process's log lines, oldest first, redacted. */
    fun lines(): List<String> {
        val cmd = mutableListOf("logcat", "-d", "-v", "threadtime")
        if (Build.VERSION.SDK_INT >= 24) cmd += listOf("--pid", Process.myPid().toString())
        return runCatching {
            val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
            p.inputStream.bufferedReader().readLines().also { p.waitFor() }
        }.getOrElse { listOf("logcat: ${it.message}") }.map(::redact)
    }

    /** A zip in the cache with debug.log and, when given, the board's log and status. */
    fun zip(context: Context, extra: Map<String, String>): File {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val out = File(dir, "manina-logs.zip")
        ZipOutputStream(out.outputStream()).use { z ->
            (mapOf("debug.log" to lines().joinToString("\n")) + extra).forEach { (name, text) ->
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
        return out
    }

    /** Opens the share sheet for a file in filesDir or cacheDir (res/xml/file_paths.xml). */
    fun share(context: Context, file: File, mime: String) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, file.name))
    }
}
