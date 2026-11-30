// The review's Video view (ios/IPhoneAgent/Review/ReviewMedia.swift RunVideoView, VideoScrubber, and ReviewView's
// "View" picker): the run's low-fps video (RunVideo, debug builds), continuous in real time, the frame at the clock
// with the step running then as a caption, and a scrubber in seconds. No step screenshots, no drawings.
package ai.manina.agent.ui

import ai.manina.agent.R
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Steps / Video, as iOS's segmented picker. */
@Composable
fun ViewPicker(video: Boolean, onPick: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.xl).padding(bottom = Space.xs).height(32.dp).clip(RoundedCornerShape(9.dp))
        .background(p.fill).padding(2.dp)) {
        listOf(false to R.string.rv_steps, true to R.string.rv_video).forEach { (v, label) ->
            Box(Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(7.dp)).background(if (v == video) p.surface else Color.Transparent)
                .clickable { onPick(v) }, contentAlignment = Alignment.Center) {
                Text(stringResource(label), style = Type.footnote.copy(fontWeight = if (v == video) FontWeight.SemiBold else FontWeight.Normal), color = p.ink)
            }
        }
    }
}

/** The frame at [time] (seconds since 1970), the step then as [caption]. */
@Composable
fun RunVideoView(frames: List<Pair<File, Double>>, time: Double, caption: String?, modifier: Modifier) {
    val file = (frames.lastOrNull { it.second <= time } ?: frames.firstOrNull())?.first
    var image by remember { mutableStateOf<ImageBitmap?>(null) } // the last frame stays up while the next decodes
    LaunchedEffect(file) {
        image = withContext(Dispatchers.IO) { file?.let { BitmapFactory.decodeFile(it.path) }?.asImageBitmap() } ?: image
    }
    Box(modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s), contentAlignment = Alignment.Center) {
        val img = image
        if (img == null) Text(stringResource(R.string.rv_no_video), style = Type.body, color = p.muted)
        else Box(Modifier.aspectRatio(img.width.toFloat() / img.height, matchHeightConstraintsFirst = img.width < img.height).clip(RoundedCornerShape(18.dp))) {
            Image(img, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            if (caption != null) Text(caption, style = Type.caption.copy(fontWeight = FontWeight.SemiBold), color = Color.White, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp)
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 10.dp, vertical = 5.dp))
        }
    }
}

/** The video's scrubber in seconds: elapsed and total under it. */
@Composable
fun VideoScrubber(start: Double, end: Double, time: Double, onSeek: (Double) -> Unit) {
    val span = maxOf(end - start, 0.1)
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl)) {
        Slider(((time - start).coerceIn(0.0, span) / span).toFloat(), { onSeek(start + it * span) },
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = p.accent, inactiveTrackColor = p.fill))
        Row {
            Text(clock(time - start), style = Type.caption, color = p.muted)
            Spacer(Modifier.weight(1f))
            Text(clock(end - start), style = Type.caption, color = p.muted)
        }
    }
}

fun clock(s: Double): String {
    val n = maxOf(0, s.toInt())
    return "%d:%02d".format(n / 60, n % 60)
}
