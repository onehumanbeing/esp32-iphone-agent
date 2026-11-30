// Runs and intents in and out of the app: .intent files (IntentArchive) and run archives (RunShare), shared through
// the share sheet (FileProvider, ${applicationId}.files) and picked with the system file picker. Nothing is uploaded.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.BuildConfig
import ai.manina.agent.R
import ai.manina.agent.api.Credentials
import ai.manina.agent.data.IntentArchive
import ai.manina.agent.data.IntentShare
import ai.manina.agent.data.Redactor
import ai.manina.agent.data.RunShare
import ai.manina.agent.data.SavedIntent
import ai.manina.agent.data.SavedRun
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

private val AppViewModel.app get() = getApplication<App>()

/** A fresh folder in the cache for files handed to the share sheet. */
private fun shareDir(context: Context, name: String) = File(context.cacheDir, "share/$name").apply { deleteRecursively(); mkdirs() }

/** The share sheet for [file]; the receiving app may read it once. */
fun shareFile(context: Context, file: File, mime: String) {
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** A picked or opened file's name, for titles and the extension check. */
fun displayName(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: ""

private fun read(context: Context, uri: Uri): ByteArray =
    context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("can't open the file")

fun intentProblem(context: Context, e: Throwable): String = when ((e as? IntentArchive.Failure)?.problem) {
    IntentArchive.Problem.TooLarge -> context.getString(R.string.ri_file_too_large)
    IntentArchive.Problem.NotIntent -> context.getString(R.string.ri_not_intent_file)
    IntentArchive.Problem.Newer -> context.getString(R.string.ri_needs_newer)
    null -> e.message ?: e.toString()
}

// Intents

/** Agent › My intents › Import…: adds what isn't saved yet and says how many (iOS importIntents). */
fun AppViewModel.importIntents(uri: Uri) = viewModelScope.launch {
    val ctx = app
    try {
        val items = withContext(Dispatchers.IO) { IntentArchive.decode(read(ctx, uri)) }
        val (added, skipped) = IntentArchive.newIntents(items, intents) { app.intents.folder(it) }
        added.reversed().forEach { app.intents.upsert(it) } // each goes to the top: keep the file's order
        reloadIntents()
        tab = Tab.Agent
        when {
            added.isEmpty() -> notice = ctx.getString(R.string.ri_no_new_intents, skipped)
            skipped == 0 -> success(ctx.getString(R.string.ri_imported_intents, added.size))
            else -> success(ctx.getString(R.string.ri_imported_skipped, added.size, skipped))
        }
    } catch (e: Exception) {
        notice = intentProblem(ctx, e)
    }
}

/** A .intent file opened from another app: its page, where the person picks what to add (iOS IntentFilePage). */
fun AppViewModel.openIntentFile(uri: Uri) = viewModelScope.launch {
    val ctx = app
    val name = displayName(ctx, uri).substringBeforeLast('.').ifEmpty { ctx.getString(R.string.ri_intents) }
    try {
        val items = withContext(Dispatchers.IO) { IntentArchive.decode(read(ctx, uri)) }
        tab = Tab.Agent
        push(Route.IntentFile(name, items))
    } catch (e: Exception) {
        notice = intentProblem(ctx, e)
    }
}

/** The intents picked on a file's page, in the file's order, at the top. */
fun AppViewModel.addIntents(items: List<IntentArchive.Item>) {
    items.map { IntentArchive.intent(it) { id -> app.intents.folder(id) } }.reversed().forEach { app.intents.upsert(it) }
    reloadIntents()
    success(app.getString(R.string.ri_imported_intents, items.size))
}

/** A .intent file of [list] in the cache, ready for the share sheet. */
fun AppViewModel.intentFile(list: List<SavedIntent>, screenshots: Boolean): File {
    val items = list.map { IntentArchive.item(it, screenshots) { id, f -> app.intents.frame(id, f) } }
    val f = File(shareDir(app, "intent"), IntentArchive.fileName(items, app.getString(R.string.ri_intents)))
    f.writeText(IntentArchive.encode(items))
    return f
}

/** Send to Developer: [item] made anonymous (IntentShare), its screens blurred when included, as a .intent file. */
suspend fun AppViewModel.developerIntentFile(item: SavedIntent, screenshots: Boolean): File = withContext(Dispatchers.IO) {
    val base = IntentShare.redact(IntentArchive.item(item, screenshots) { id, f -> app.intents.frame(id, f) }, redactor())
    val blurred = base.copy(steps = base.steps?.map { s ->
        s.copy(frame = s.frame?.let(ai.manina.agent.data.B64::decode)?.let { blurForDeveloper(it) }?.let(ai.manina.agent.data.B64::encode))
    })
    val f = File(shareDir(app, "send"), IntentArchive.fileName(listOf(blurred), app.getString(R.string.ri_intents)))
    f.writeText(IntentArchive.encode(listOf(blurred), note = if (screenshots) IntentShare.REVIEW_NOTE else null))
    f
}

/** The runs a saved intent started on this phone, newest first. */
fun AppViewModel.intentRuns(id: String): List<SavedRun> = runs.filter { it.intent == id && !it.imported }

// Runs

/** Review shows each screen blurred until tapped (iOS Settings › Blur screens in reviews, on by default). */
var AppViewModel.blurScreens: Boolean
    get() = app.settings.blurReviews
    set(v) { app.settings.blurReviews = v }

/** Runs › Import: a shared .zip becomes read-only runs. Returns how many, or throws. */
suspend fun AppViewModel.importRuns(uri: Uri): Int = withContext(Dispatchers.IO) {
    val zip = File(app.cacheDir, "import.zip")
    try {
        zip.writeBytes(read(app, uri))
        RunShare.import(zip, File(app.cacheDir, "import"), app.runs.base).size
    } finally {
        zip.delete()
    }
}.also { reloadRuns() }

/** The picked runs (Settings › Privacy › Export run data), redacted, with the app's log, as one zip for the share sheet. */
suspend fun AppViewModel.exportRuns(list: List<SavedRun>): File = withContext(Dispatchers.IO) {
    val out = File(shareDir(app, "runs"), RunShare.ROOT + ".zip")
    RunShare.export(list, redactor(), ::blackBand, out, ai.manina.agent.service.DebugLog.lines())
    out
}

/** One run as it is (Review › Export trace). */
suspend fun AppViewModel.exportTrace(run: SavedRun): File = withContext(Dispatchers.IO) {
    val out = File(shareDir(app, "trace"), "trace.zip")
    RunShare.trace(run, "app ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\nAndroid ${Build.VERSION.RELEASE}\nmodel ${Build.MANUFACTURER} ${Build.MODEL}\n", out)
    out
}

/** Everything that identifies this setup. */
private fun AppViewModel.redactor(): Redactor {
    val c = app.auth.credentials()
    val secrets = listOfNotNull(
        (c as? Credentials.Key)?.key, (c as? Credentials.Account)?.refreshToken, (c as? Credentials.Account)?.email,
        (c as? Credentials.Account)?.firebaseKey, boardAddress, boardName,
    )
    return Redactor(secrets)
}

/** A screenshot with its top band (status bar, notifications) blacked out; null if it isn't an image. */
fun blackBand(jpeg: ByteArray): ByteArray? {
    val src = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
    val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
    Canvas(bmp).drawRect(0f, 0f, bmp.width.toFloat(), (bmp.height * Redactor.BAND).toFloat(), Paint().apply { color = Color.BLACK })
    return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
}

/** Wrong on a run (iOS runVerdict): the plan kept from it goes, and an intent that learned its steps from it goes back. */
fun AppViewModel.runWrong(runId: String) {
    if (demo) return // a demo run taught nothing
    ai.manina.agent.service.AfterRun.wrong(app, runId)
    reloadIntents()
}
