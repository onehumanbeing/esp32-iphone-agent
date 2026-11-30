// Send to Developer (ios/IPhoneAgent/UI/SendIntentView.swift): builds the anonymized .intent file (data/IntentShare.kt),
// then opens a mail to intents@manina.ai with it attached, through the share sheet's mail apps. Screens, only when the
// person includes them, are blurred here first: top band black, every text line ML Kit finds pixelated, 480 wide.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.data.IntentShare
import ai.manina.agent.data.SavedIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.resume

/** The Send to Developer page's rows, inside the Export sheet. */
@Composable
fun ColumnScope.SendIntentContent(vm: AppViewModel, intent: SavedIntent) {
    val context = LocalContext.current
    var screenshots by remember { mutableStateOf(false) }
    var file by remember { mutableStateOf<File?>(null) }
    val hasScreens = intent.recorded.any { it.frame != null }
    LaunchedEffect(screenshots) {
        file = null
        file = runCatching { vm.developerIntentFile(intent, screenshots) }.getOrNull()
    }
    Section(footer = stringResource(R.string.sd_screens_footer)) {
        ListRow(first = true) {
            Text(stringResource(R.string.sd_screens), style = Type.body, color = if (hasScreens) p.ink else p.tertiary, modifier = Modifier.weight(1f))
            Switch(screenshots, { screenshots = it }, enabled = hasScreens,
                colors = SwitchDefaults.colors(checkedTrackColor = p.ok, checkedThumbColor = Color.White, checkedBorderColor = p.ok))
        }
    }
    Section {
        ListRow(first = true) {
            Icon(Icons.Filled.PanTool, null, tint = p.accent, modifier = Modifier.size(20.dp))
            Text(stringResource(R.string.sd_promise), style = Type.subheadline, color = p.ink, modifier = Modifier.weight(1f))
        }
    }
    val subject = stringResource(R.string.sd_subject, intent.name)
    val body = stringResource(R.string.sd_body) + if (screenshots) "\n\n" + IntentShare.REVIEW_NOTE else ""
    Section(footer = stringResource(R.string.sd_send_to, IntentShare.ADDRESS)) {
        val ready = file
        if (ready == null) ListRow(first = true) {
            CircularProgressIndicator(Modifier.size(18.dp), color = p.muted, strokeWidth = 2.dp)
            Text(stringResource(R.string.sd_preparing), style = Type.body, color = p.muted)
        } else ListRow({ mail(context, ready, subject, body) }, first = true) {
            Icon(Icons.Filled.Email, null, tint = p.accent, modifier = Modifier.size(20.dp))
            Text(stringResource(R.string.sd_write_mail), style = Type.body, color = p.accent)
        }
    }
}

/** A mail to intents@manina.ai with the file attached; the person sees it before it goes. */
private fun mail(context: Context, file: File, subject: String, body: String) {
    val uri = runCatching { FileProvider.getUriForFile(context, context.packageName + ".files", file) }.getOrNull() ?: return
    val send = Intent(Intent.ACTION_SEND).setType("message/rfc822")
        .putExtra(Intent.EXTRA_EMAIL, arrayOf(IntentShare.ADDRESS)).putExtra(Intent.EXTRA_SUBJECT, subject)
        .putExtra(Intent.EXTRA_TEXT, body).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(file.name, uri)
    runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** A screen for the developer (iOS IntentShare.blur): top band black, text pixelated, IntentShare.WIDTH wide; null if not an image. */
suspend fun blurForDeveloper(jpeg: ByteArray): ByteArray? {
    val banded = blackBand(jpeg) ?: return null
    val src = BitmapFactory.decodeByteArray(banded, 0, banded.size) ?: return null
    val boxes = textBoxes(src)
    val scale = minOf(1f, IntentShare.WIDTH.toFloat() / src.width)
    val out = Bitmap.createScaledBitmap(src, maxOf(1, (src.width * scale).toInt()), maxOf(1, (src.height * scale).toInt()), true)
        .copy(Bitmap.Config.ARGB_8888, true)
    val canvas = Canvas(out)
    for (b in boxes) {
        val r = Rect((b.left * scale).toInt() - 3, (b.top * scale).toInt() - 3, (b.right * scale).toInt() + 3, (b.bottom * scale).toInt() + 3)
        if (!r.intersect(0, 0, out.width, out.height) || r.width() < 1 || r.height() < 1) continue
        pixelate(out, r, canvas)
    }
    return ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 60, it) }.toByteArray()
}

/** The boxes of every line of text ML Kit finds (bundled, on the phone); none when it fails. */
private suspend fun textBoxes(bmp: Bitmap): List<Rect> {
    val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    return try {
        suspendCancellableCoroutine { cont ->
            recognizer.process(InputImage.fromBitmap(bmp, 0))
                .addOnSuccessListener { t -> cont.resume(t.textBlocks.flatMap { it.lines }.mapNotNull { it.boundingBox }) }
                .addOnFailureListener { cont.resume(emptyList()) }
        }
    } finally {
        recognizer.close()
    }
}

/** The rect drawn from ~8 px blocks: squeezed small, then stretched back without smoothing. */
private fun pixelate(bmp: Bitmap, r: Rect, canvas: Canvas) {
    val cell = 8
    val part = Bitmap.createBitmap(bmp, r.left, r.top, r.width(), r.height())
    val tiny = Bitmap.createScaledBitmap(part, maxOf(1, r.width() / cell), maxOf(1, r.height() / cell), true)
    canvas.drawBitmap(tiny, null, r, Paint().apply { isFilterBitmap = false })
}
