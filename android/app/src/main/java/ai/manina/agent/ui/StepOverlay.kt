// What a step did, drawn on its screenshot (ios/IPhoneAgent/Review/StepFrame.swift ActionOverlay, Bubble, FixMarker):
// a tap pulses red rings under a pressing 👆, a swipe draws its path in from a ring to an arrowhead with a 👆 sliding
// along it, typed text, Home, Back and Wait show as a bubble near the bottom, and the person's fix is a green target.
// Marks are red on any accent: they must stand out on any screenshot. Coordinates are 0-1000 of the screen.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.board.Coords
import ai.manina.agent.run.Step
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sin

private val Ink = Color.Red

/** Whether a step gets a drawing or a bubble at all (iOS: moves and notes). */
fun drawsOn(step: Step): Boolean = step.action in setOf("tap", "swipe", "type", "key", "home", "back", "wait", "note")

/** The step's action over its screenshot; [active]: this step is the one on show, so it draws itself in again. */
@Composable
fun ActionOverlay(step: Step, active: Boolean) {
    val t = remember { Animatable(0f) }
    LaunchedEffect(active, step) {
        if (!active) return@LaunchedEffect
        t.snapTo(0f)
        t.animateTo(1f, tween(600, delayMillis = 100, easing = FastOutSlowInEasing))
    }
    val loop = rememberInfiniteTransition(label = "overlay")
    val time by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart), label = "ripple")
    val slide by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "slide")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        fun at(x: Number, y: Number) = Offset(x.toFloat() / 1000f * w, y.toFloat() / 1000f * h)
        when (step.action) {
            "tap" -> if (step.x != null && step.y != null) Ripple(at(step.x, step.y), t.value, time)
            "swipe" -> Coords.swipePath(step.value)?.let { f ->
                Trail(listOf(at(f[0] * 1000, f[1] * 1000), at(f[2] * 1000, f[3] * 1000)), t.value, slide)
            }
        }
        bubble(step)?.let { (icon, text) ->
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = Space.xl, start = Space.l, end = Space.l).alpha(t.value)
                .background(Color.Black.copy(alpha = 0.75f), CircleShape).padding(horizontal = Space.l, vertical = Space.s),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(18.dp))
                Text(text, style = Type.callout.copy(fontWeight = FontWeight.SemiBold), color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Typed text, keys and navigation (iOS StepFrame.bubble). */
@Composable
private fun bubble(s: Step): Pair<androidx.compose.ui.graphics.vector.ImageVector, String>? = when (s.action) {
    "type" -> Icons.Filled.Keyboard to s.value
    "key" -> Icons.Filled.KeyboardCommandKey to s.value
    "home" -> Icons.Filled.Home to stringResource(R.string.rv_home)
    "back" -> Icons.AutoMirrored.Filled.ArrowBack to stringResource(R.string.rv_back)
    "wait" -> Icons.Filled.HourglassEmpty to stringResource(R.string.rv_wait)
    "note" -> Icons.AutoMirrored.Filled.Chat to s.text
    else -> null
}

/** Three rings pulsing out from a solid red ring, and a 👆 that keeps pressing the spot. */
@Composable
private fun Ripple(c: Offset, t: Float, time: Float) {
    Canvas(Modifier.fillMaxSize()) {
        val r = 15.dp.toPx()
        for (i in 0 until 3) { // staggered pulses, one every 0.4 s
            val p = (time + i / 3f) % 1f
            drawCircle(Ink.copy(alpha = (1 - p) * t), r * (1 + 1.4f * p), c, style = Stroke(3.dp.toPx()))
        }
        drawCircle(Color.Black.copy(alpha = 0.2f), r + 4.dp.toPx(), c, style = Stroke(2.dp.toPx()))
        drawCircle(Color.White, r, c, style = Stroke(7.dp.toPx()))
        drawCircle(Ink, r, c, style = Stroke(4.dp.toPx()))
        drawCircle(Ink, 4.dp.toPx(), c)
    }
    val press = max(0f, sin(time * 2 * Math.PI).toFloat())
    Hand(c, press, alpha = minOf(1f, 2 * t))
}

/** The path drawn in (red on a white edge), a ring where the finger starts, an arrowhead where it ends, a sliding 👆. */
@Composable
private fun Trail(points: List<Offset>, t: Float, slide: Float) {
    val path = remember(points) { Path().apply { moveTo(points[0].x, points[0].y); points.drop(1).forEach { lineTo(it.x, it.y) } } }
    val measure = remember(path) { PathMeasure().apply { setPath(path, false) } }
    val part = remember(path, t) { Path().also { measure.getSegment(0f, measure.length * t, it, true) } }
    val last = points.last()
    val prev = points[points.size - 2]
    Canvas(Modifier.fillMaxSize()) {
        drawPath(part, Color.White, style = Stroke(10.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(part, Ink, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(Color.White, 9.dp.toPx(), points[0])
        drawCircle(Ink, 9.dp.toPx(), points[0], style = Stroke(4.dp.toPx()))
        // arrowhead pointing along the last segment
        val a = atan2(last.y - prev.y, last.x - prev.x)
        val len = 18.dp.toPx()
        val head = Path().apply {
            moveTo(last.x + len * 0.6f * kotlin.math.cos(a), last.y + len * 0.6f * sin(a))
            lineTo(last.x + len * 0.5f * kotlin.math.cos(a + 2.3f), last.y + len * 0.5f * sin(a + 2.3f))
            lineTo(last.x + len * 0.5f * kotlin.math.cos(a - 2.3f), last.y + len * 0.5f * sin(a - 2.3f))
            close()
        }
        drawPath(head, Ink.copy(alpha = t))
    }
    val pos = measure.getPosition(measure.length * minOf(t, slide))
    Hand(pos, 0f, alpha = t)
}

/** 👆 with its fingertip at [tip]; [press] 0-1 nudges it in and shrinks it a little, like tapping. */
@Composable
private fun Hand(tip: Offset, press: Float, alpha: Float) {
    val d = LocalDensity.current
    val size: Dp = 40.dp
    with(d) {
        Text("👆", fontSize = 34.sp, modifier = Modifier.size(size)
            .offset((tip.x.toDp() - size / 2 + 4.dp), (tip.y.toDp() + 4.dp - 4.dp * press))
            .scale(1 - 0.08f * press).alpha(alpha))
    }
}

/** Where the person says the tap should have gone (iOS FixMarker). */
@Composable
fun FixMarker(point: Pair<Int, Int>) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val d = LocalDensity.current
        val size = 34.dp
        with(d) {
            Icon(Icons.Filled.GpsFixed, null, tint = p.ok, modifier = Modifier
                .offset((point.first / 1000f * constraints.maxWidth).toDp() - size / 2, (point.second / 1000f * constraints.maxHeight).toDp() - size / 2)
                .size(size))
        }
    }
}
