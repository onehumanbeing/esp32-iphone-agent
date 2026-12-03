// Pieces the Agent tab, the Runs tab and the review share: outcome labels, screenshot thumbnails, step titles.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.run.Step
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Swipe
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

enum class Outcome { Running, Done, Failed, Stopped }

fun outcome(status: String) = when (status) {
    "running" -> Outcome.Running
    "done" -> Outcome.Done
    "stopped" -> Outcome.Stopped
    else -> Outcome.Failed
}

@Composable
fun OutcomeLabel(o: Outcome) {
    val (icon, text, color) = when (o) {
        Outcome.Running -> Triple(Icons.Outlined.Circle, R.string.outcome_running, p.accent)
        Outcome.Done -> Triple(Icons.Filled.CheckCircle, R.string.outcome_done, p.ok)
        Outcome.Failed -> Triple(Icons.Filled.Cancel, R.string.outcome_failed, p.stop)
        Outcome.Stopped -> Triple(Icons.Filled.StopCircle, R.string.outcome_stopped, p.muted)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(icon, null, tint = color, modifier = Modifier.size(17.dp))
        Text(stringResource(text), style = Type.subheadline, color = color)
    }
}

/** Decodes a frame off the main thread; [maxSide] keeps thumbnails small. */
@Composable
fun rememberFrame(file: File?, maxSide: Int = 0): ImageBitmap? {
    val bmp by produceState<ImageBitmap?>(null, file?.path, file?.lastModified()) {
        value = withContext(Dispatchers.IO) { file?.takeIf { it.exists() }?.let { decode(it, maxSide) }?.asImageBitmap() }
    }
    return bmp
}

@Composable
fun rememberFrame(bytes: ByteArray?): ImageBitmap? {
    val bmp by produceState<ImageBitmap?>(null, bytes) {
        value = withContext(Dispatchers.IO) { bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap() }
    }
    return bmp
}

private fun decode(f: File, maxSide: Int): Bitmap? {
    if (maxSide <= 0) return BitmapFactory.decodeFile(f.path)
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(f.path, o)
    var sample = 1
    while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2
    return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
}

/** A screenshot, phone-shaped, with a hairline border (iOS Thumb). */
@Composable
fun Thumb(image: ImageBitmap?, modifier: Modifier) {
    val shape = RoundedCornerShape(8.dp)
    Box(modifier.clip(shape).background(p.fill).border(0.5.dp, p.line, shape), contentAlignment = Alignment.Center) {
        if (image != null) Image(image, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        else Icon(Icons.Filled.PhoneAndroid, null, tint = p.tertiary)
    }
}

fun stepIcon(action: String): ImageVector = when (action) {
    "tap" -> Icons.Filled.TouchApp
    "swipe" -> Icons.Filled.Swipe
    "type" -> Icons.Filled.Keyboard
    "back" -> Icons.AutoMirrored.Filled.ArrowBack
    "home" -> Icons.Filled.Home
    "open" -> Icons.Filled.Apps
    "wait" -> Icons.Filled.HourglassEmpty
    "remember" -> Icons.Filled.BookmarkAdded
    "learn" -> Icons.Filled.Lightbulb
    "each", "collect" -> Icons.AutoMirrored.Filled.List
    "note" -> Icons.AutoMirrored.Filled.HelpOutline
    "key" -> Icons.Filled.Keyboard
    "ai", "read" -> Icons.Filled.AutoAwesome
    "done" -> Icons.Filled.CheckCircle
    "" -> Icons.Filled.PanTool
    else -> Icons.Filled.TouchApp
}

@Composable
fun stepVerb(action: String): String = stringResource(
    when (action) {
        "tap" -> R.string.op_tap
        "swipe" -> R.string.op_swipe
        "type" -> R.string.op_type
        "back" -> R.string.op_back
        "home" -> R.string.op_home
        "open" -> R.string.op_open
        "wait" -> R.string.op_wait
        "each" -> R.string.op_each
        "collect" -> R.string.op_collect
        "done" -> R.string.op_done
        "remember" -> R.string.op_remember
        "learn" -> R.string.op_learn
        "note" -> R.string.op_note
        "key" -> R.string.op_key
        "ai" -> R.string.op_ai
        "read" -> R.string.op_read
        else -> R.string.op_needs
    },
)

/** "Tap · Settings", or the model's step text when there is one. */
@Composable
fun stepLine(s: Step): String {
    // replay and recorded steps' text is prompt English: their value (a label, an app) is what reads; a note's text is the person's
    val what = when {
        s.op == ai.manina.agent.run.RunLoop.REPLAY -> s.value
        s.op == ai.manina.agent.record.DemoRun.OP -> if (s.action == "note") s.text else s.value
        s.text == ai.manina.agent.model.JevRules.OTHER -> stringResource(R.string.step_other)
        else -> s.text.ifBlank { s.value }
    }
    return if (what.isBlank()) stepVerb(s.action) else "${stepVerb(s.action)} · $what"
}

fun relativeTime(ms: Long): String =
    DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

fun duration(seconds: Double): String {
    val s = seconds.toInt()
    return if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"
}
