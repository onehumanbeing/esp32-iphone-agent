// Runs in and out as .zip, local only (iOS Services/RunShare.swift). Export: one folder per run named by its start
// time (yyyyMMdd-HHmmss, as iOS names runs) holding iOS's steps.jsonl and Android's run.json, the frames and the
// review and the video frames, every text redacted and every frame's top band blacked out. Import: each folder with a run.json (Android)
// or a steps.jsonl (iPhone) becomes a read-only "imported-…" run. Export trace: one run as it is, for a bug report.
package ai.manina.agent.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object RunShare {
    const val ROOT = "Manina-runs"
    /** The run's video frames' folder (RunVideo), carried along as iOS does. */
    private const val VIDEO = ai.manina.agent.service.RunVideo.DIR

    class NoRuns : Exception("no runs in this file")
    class NotArchive : Exception("not a run archive")

    fun folderName(startedAt: Long): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(startedAt))

    /**
     * The picked runs, redacted, as one zip at [out]. [image] blacks out a frame's top band (null: not an image, left out).
     * [debugLog]: the app's log lines, redacted into debug.log beside the runs (iOS does the same).
     */
    fun export(runs: List<SavedRun>, redactor: Redactor, image: (ByteArray) -> ByteArray?, out: File, debugLog: List<String> = emptyList()) {
        val used = mutableSetOf<String>()
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            for (run in runs) {
                var name = folderName(run.startedAt)
                var i = 2
                while (!used.add(name)) name = folderName(run.startedAt) + "-" + i++
                val dir = "$ROOT/$name/"
                zip.text(dir + "steps.jsonl", TraceFormat.jsonl(run, RunReview.load(run).map { it.step }).lines().joinToString("\n") {
                    if (it.isBlank()) it else redactor.json(it)
                })
                File(run.dir, "run.json").takeIf { it.exists() }?.let { zip.text(dir + "run.json", redactor.json(it.readText())) }
                File(run.dir, RunReview.FILE).takeIf { it.exists() }?.let { zip.text(dir + RunReview.FILE, redactor.json(it.readText())) }
                frames(run.dir).forEach { f -> image(f.readBytes())?.let { zip.bytes(dir + f.name, it) } }
                frames(File(run.dir, VIDEO)).forEach { f -> image(f.readBytes())?.let { zip.bytes("$dir$VIDEO/${f.name}", it) } }
            }
            if (debugLog.isNotEmpty()) zip.text("$ROOT/debug.log", debugLog.joinToString("\n") { redactor.text(it) })
        }
    }

    /** One run as it is (screens and typed text included), with [about] (app, Android, phone) beside it. */
    fun trace(run: SavedRun, about: String, out: File) {
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            val dir = "trace/${folderName(run.startedAt)}/"
            zip.text(dir + "steps.jsonl", TraceFormat.jsonl(run, RunReview.load(run).map { it.step }))
            (run.dir.listFiles() ?: emptyArray()).filter { it.isFile && it.name != RunStore.IMPORTED }.sortedBy { it.name }
                .forEach { zip.bytes(dir + it.name, it.readBytes()) }
            frames(File(run.dir, VIDEO)).forEach { zip.bytes("$dir$VIDEO/${it.name}", it.readBytes()) }
            zip.text("trace/about.txt", about)
        }
    }

    /** Unpacks [zip] into [tmp] and moves every run in it into [base] as an imported run. Returns their ids. */
    fun import(zip: File, tmp: File, base: File): List<String> {
        tmp.deleteRecursively()
        tmp.mkdirs()
        try {
            unzip(zip, tmp)
            val ids = tmp.walkTopDown().filter { it.isDirectory && (File(it, "run.json").exists() || File(it, "steps.jsonl").exists()) }
                .toList().mapNotNull { importRun(it, base) }
            if (ids.isEmpty()) throw NoRuns()
            return ids
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun importRun(src: File, base: File): String? {
        val id = "imported-" + src.name
        val dest = File(base, id)
        dest.deleteRecursively()
        dest.mkdirs()
        (src.listFiles() ?: emptyArray()).filter { it.isFile }.forEach { it.copyTo(File(dest, it.name), overwrite = true) }
        frames(File(src, VIDEO)).forEach { it.copyTo(File(dest, "$VIDEO/${it.name}"), overwrite = true) }
        val runJson = File(dest, "run.json")
        val ok = if (runJson.exists()) {
            runCatching { runJson.writeText(JSONObject(runJson.readText()).put("id", id).toString()) }.isSuccess
        } else {
            runCatching { fromJsonl(id, File(dest, "steps.jsonl").readText(), dest) }.isSuccess
        }
        if (!ok) { dest.deleteRecursively(); return null }
        File(dest, RunStore.IMPORTED).writeBytes(ByteArray(0))
        return id
    }

    /** An iPhone run: its steps.jsonl as run.json, each step's frame copied to NN.jpg (the name the review looks for). */
    private fun fromJsonl(id: String, text: String, dir: File) {
        val p = TraceFormat.parse(text)
        p.steps.forEach { (s, frame) ->
            val f = frame?.takeIf { !it.contains('/') }?.let { File(dir, it) }
            if (f != null && f.exists()) f.copyTo(File(dir, "%02d.jpg".format(s.n)), overwrite = true)
        }
        val j = JSONObject().put("id", id).put("goal", p.goal).put("status", p.status).put("message", p.message).put("plan", "")
            .put("started_at", p.startedAt).put("seconds", p.seconds).put("no_board", false).put("answer", p.answer)
            .put("intent", p.intent).put("steps", JSONArray().apply { p.steps.forEach { put(RunStore.stepJson(it.first)) } })
        File(dir, "run.json").writeText(j.toString())
    }

    private fun frames(dir: File) = (dir.listFiles() ?: emptyArray()).filter { it.isFile && it.name.endsWith(".jpg") }.sortedBy { it.name }

    private fun unzip(zip: File, dir: File) {
        var entries = 0
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                entries++
                val name = e.name
                if (name.startsWith("/") || name.split('/', '\\').contains("..")) throw NotArchive()
                val target = File(dir, name)
                if (e.isDirectory) target.mkdirs() else {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { z.copyTo(it) }
                }
            }
        }
        if (entries == 0) throw NotArchive()
    }

    private fun ZipOutputStream.text(name: String, s: String) = bytes(name, s.toByteArray(Charsets.UTF_8))

    private fun ZipOutputStream.bytes(name: String, b: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(b)
        closeEntry()
    }
}
