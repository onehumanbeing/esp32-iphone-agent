// A step's time and words in the review (ios/IPhoneAgent/Review/ReviewView.swift StepTimingBar, StepDetails,
// timingSummary): a bar of where the step's time went with its caption, the THINK / DO / CHANGED / TIME rows shown
// when the step's text is tapped open, and the run's median step and shares under the title. The numbers' wording is
// English on iOS too (String(format:)), so it isn't translated here either.
package ai.manina.agent.ui

import ai.manina.agent.data.TraceFormat
import ai.manina.agent.run.Step
import ai.manina.agent.run.StepTiming
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale

/** The step's time as coloured pieces (screen, check, model, actions, other) and a caption in ms. */
@Composable
fun StepTimingBar(timing: StepTiming) {
    val caption = String.format(Locale.US, "Screen %d · check %d · model %d+%d · actions %d · other %d ms",
        timing.frame, timing.check, timing.llm, 0, timing.hid, timing.other)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape)) {
            val total = maxOf(timing.total, 1).toFloat()
            val full = maxWidth
            Row(horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                // iOS: blue, orange, purple (model before its first token), indigo (after), green, gray
                listOf(timing.frame to Color(0xFF007AFF), timing.check to Color(0xFFFF9500), timing.llm to Color(0xFFAF52DE),
                    timing.hid to Color(0xFF34C759), timing.other to Color(0xFF8E8E93)).forEach { (v, c) ->
                    if (v > 0) Box(Modifier.width(maxOf(2.dp, full * (v / total))).height(8.dp).background(c))
                }
            }
        }
        Text(caption, style = Type.caption2, color = p.muted)
    }
}

/** THINK / DO / CHANGED / TIME of one step. */
@Composable
fun StepDetails(step: Step) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        HorizontalDivider(Modifier.padding(vertical = Space.xs), thickness = 0.5.dp, color = p.line)
        if (step.text.isNotEmpty()) DetailRow("THINK", step.text)
        val doing = TraceFormat.action(step).apply { listOf("thought", "n", "op", "confidence", "changed", "timing", "think_s", "act_s", "replay", "calls").forEach { remove(it) } }
        DetailRow("DO", doing.toString())
        step.changed?.let { DetailRow("CHANGED", if (it) "yes" else "no") }
        step.timing?.let { DetailRow("TIME", String.format(Locale.US, "model %.1f s · action %.1f s", it.llm / 1000.0, it.hid / 1000.0)) }
        if (step.calls.isNotEmpty()) DetailRow("CALLS", step.calls.joinToString("\n"))
    }
}

@Composable
private fun DetailRow(key: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.Top) {
        Text(key, style = Type.caption2.copy(fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace), color = p.muted,
            modifier = Modifier.width(58.dp))
        SelectionContainer { Text(value, style = Type.caption.copy(fontFamily = FontFamily.Monospace), color = p.ink) }
    }
}

/** "Median step 2.4 s" and the parts' shares, over the steps that have a timing; null when none has. */
fun timingSummary(steps: List<Step>): Pair<String, String>? {
    val rows = steps.mapNotNull { it.timing }
    if (rows.isEmpty()) return null
    val sorted = rows.map { it.total }.sorted()
    val median = if (sorted.size % 2 == 1) sorted[sorted.size / 2].toDouble() else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
    val sum = rows.reduce(StepTiming::plus)
    fun share(part: Long) = Math.round(part.toDouble() / maxOf(sum.total, 1) * 100).toInt()
    return String.format(Locale.US, "Median step %.1f s", median / 1000) to
        String.format(Locale.US, "model %d%% · screen %d%% · check %d%% · actions %d%% · other %d%%",
            share(sum.llm), share(sum.frame), share(sum.check), share(sum.hid), share(sum.other))
}
