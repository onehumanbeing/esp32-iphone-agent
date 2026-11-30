// The character, drawn like ios/Shared/AgentFace.swift: a rounded black board with a metal bezel, two glowing eyes,
// a USB-C tab. It blinks and looks around while idle, floats while thinking, and its eyes change with the mood.
package ai.manina.agent.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

enum class Mood { Sleeping, Idle, Listening, Thinking, Acting, Success, Failure }

private val Glow = Color(1f, 0.96f, 0.86f)

@Composable
fun AgentFace(mood: Mood, modifier: Modifier = Modifier, animated: Boolean = true) {
    var t by remember { mutableFloatStateOf(0f) }
    if (animated) LaunchedEffect(Unit) {
        val start = withFrameMillis { it }
        while (true) withFrameMillis { t = (it - start) / 1000f }
    }
    // Hop on acting/success, shake on failure (the iOS springs).
    val hop = remember { Animatable(0f) }
    val shake = remember { Animatable(0f) }
    LaunchedEffect(mood) {
        if (!animated) return@LaunchedEffect
        when (mood) {
            Mood.Acting, Mood.Success -> repeat(if (mood == Mood.Success) 2 else 1) {
                hop.animateTo(-14f, spring(0.6f, 900f)); hop.animateTo(0f, spring(0.55f, 400f)); delay(40)
            }
            Mood.Failure -> { shake.animateTo(6f, spring(0.2f, 2500f)); shake.animateTo(0f, spring(0.4f, 300f)) }
            else -> {}
        }
    }
    Canvas(modifier.aspectRatio(1 / 1.12f).graphicsLayer { translationY = hop.value * density; translationX = shake.value * density }) {
        val s = size.width
        val breathe = if (mood == Mood.Idle) 1 + 0.012f * sin(t * 1.6f) else 1f
        val float = if (mood == Mood.Thinking) 3 * density * sin(t * 2.4f) else 0f
        translate(top = float) {
            scale(breathe) { board(s); eyes(s, t, mood); if (mood == Mood.Sleeping) zz(s, t) }
        }
    }
}

private inline fun DrawScope.scale(k: Float, block: DrawScope.() -> Unit) {
    if (k == 1f) return block()
    drawContext.transform.scale(k, k, Offset(size.width / 2, size.width / 2))
    block()
    drawContext.transform.scale(1 / k, 1 / k, Offset(size.width / 2, size.width / 2))
}

private fun DrawScope.board(s: Float) {
    drawRoundRect(
        Brush.linearGradient(listOf(Color(0.86f, 0.86f, 0.86f), Color(0.55f, 0.55f, 0.55f), Color(0.8f, 0.8f, 0.8f)), Offset.Zero, Offset(s, s)),
        size = Size(s, s), cornerRadius = CornerRadius(s * 0.24f),
    )
    val inset = s * 0.045f
    val inner = Size(s - 2 * inset, s - 2 * inset)
    drawRoundRect(Color.Black, Offset(inset, inset), inner, CornerRadius(s * 0.2f))
    drawRoundRect(
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.16f), Color.Transparent), Offset(inset, inset), Offset(s / 2, s / 2)),
        Offset(inset, inset), inner, CornerRadius(s * 0.2f),
    )
    // USB-C tab with three gold pins.
    val tw = s * 0.2f; val th = s * 0.1f; val tx = (s - tw) / 2; val ty = s - s * 0.01f
    drawRoundRect(Color(0.7f, 0.7f, 0.7f), Offset(tx, ty), Size(tw, th), CornerRadius(s * 0.04f))
    drawRect(Color(0.7f, 0.7f, 0.7f), Offset(tx, ty), Size(tw, th / 2))
    val pw = s * 0.022f; val ph = s * 0.05f; val gap = s * 0.025f
    val px = s / 2 - (3 * pw + 2 * gap) / 2
    repeat(3) { drawRoundRect(Color(0.86f, 0.66f, 0.2f), Offset(px + it * (pw + gap), ty + (th - ph) / 2), Size(pw, ph), CornerRadius(pw / 2)) }
}

private fun DrawScope.eyes(s: Float, t: Float, mood: Mood) {
    val w = s * 0.14f; val h = s * 0.25f; val gap = s * 0.37f
    val cx = s / 2; val cy = s / 2 - s * 0.02f
    val left = cx - gap / 2; val right = cx + gap / 2
    val halo = Glow.copy(alpha = 0.25f)
    fun capsule(x: Float, y: Float, ew: Float, eh: Float, c: Color = Glow) {
        drawRoundRect(halo, Offset(x - ew / 2 - s * 0.02f, y - eh / 2 - s * 0.02f), Size(ew + s * 0.04f, eh + s * 0.04f), CornerRadius(ew))
        drawRoundRect(c, Offset(x - ew / 2, y - eh / 2), Size(ew, eh), CornerRadius(ew / 2))
    }
    fun stroke(path: Path, width: Float) = drawPath(path, Glow, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
    fun caret(x: Float, y: Float, cw: Float, ch: Float) = Path().apply {
        moveTo(x - cw / 2, y + ch / 2); lineTo(x, y - ch / 2); lineTo(x + cw / 2, y + ch / 2)
    }
    when (mood) {
        Mood.Sleeping -> listOf(left, right).forEach {
            drawRoundRect(Glow.copy(alpha = 0.55f), Offset(it - w / 2, s / 2 + s * 0.05f), Size(w, s * 0.025f), CornerRadius(s))
        }
        Mood.Success -> listOf(left, right).forEach { stroke(caret(it, cy, w * 1.3f, h * 0.45f), s * 0.05f) }
        Mood.Failure -> {
            val base = s / 2 + s * 0.05f + h * 0.85f / 2
            capsule(left, base - h * 0.85f / 2, w * 1.1f, h * 0.85f)
            capsule(right, base - h * 0.55f / 2, w * 0.8f, h * 0.55f)
        }
        else -> {
            val k = if (mood == Mood.Listening) 1.15f else 1f
            val (gx, gy) = gaze(mood, t)
            listOf(left, right).forEachIndexed { i, x ->
                val tilt = if (mood == Mood.Thinking) (if (i == 0) -1 else 1) * s * 0.02f * sin(t * 2.4f) else 0f
                capsule(x + gx * s * 0.05f, cy + gy * s * 0.04f + tilt, w * k, h * k * blink(mood, t))
            }
        }
    }
}

/** 1 = open; closes briefly every few seconds while idle or listening. */
private fun blink(mood: Mood, t: Float): Float {
    if (mood != Mood.Idle && mood != Mood.Listening) return 1f
    val phase = t % 4.3f
    return if (phase < 0.13f) max(0.08f, abs(phase - 0.065f) / 0.065f) else 1f
}

private fun gaze(mood: Mood, t: Float): Pair<Float, Float> = when (mood) {
    Mood.Listening -> 0f to 0.6f
    Mood.Thinking -> sin(t * 2.4f) to -0.2f
    Mood.Acting -> cos(t * 1.3f) * 0.5f to 0.3f
    Mood.Idle -> { val p = t % 9; (if (p > 6 && p < 7) -0.7f else if (p > 7.4f && p < 8.2f) 0.7f else 0f) to 0f }
    else -> 0f to 0f
}

private fun DrawScope.zz(s: Float, t: Float) {
    val p = (t % 3) / 3
    val x = s / 2 + s * 0.24f + p * s * 0.08f; val y = s / 2 - s * 0.18f - p * s * 0.12f; val z = s * 0.08f
    drawPath(Path().apply { moveTo(x - z / 2, y - z / 2); lineTo(x + z / 2, y - z / 2); lineTo(x - z / 2, y + z / 2); lineTo(x + z / 2, y + z / 2) },
        Glow.copy(alpha = 1 - p), style = Stroke(s * 0.02f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
