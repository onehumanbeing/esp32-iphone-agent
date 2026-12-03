// The review's pieces (ios/IPhoneAgent/Review/StepFrame.swift, ReviewMedia.swift, ReviewView.swift stepCard,
// UI/ResultCard.swift): the step's screen with what it did drawn on it (blurred until tapped, red when marked wrong,
// yellow when unsure), the step card with its timing, words, Correct / Wrong and its menu, the timeline, the result
// card and the note dialog.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.data.DraftStep
import ai.manina.agent.data.SavedRun
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private val Yellow = Color(0xFFFFCC00)

/** The step's screenshot, fitted, what it did drawn on it (StepOverlay) and the person's fix; [hidden]: blurred, a tap shows it. */
@Composable
fun StepMedia(run: SavedRun, d: DraftStep, hidden: Boolean, onReveal: () -> Unit, modifier: Modifier, active: Boolean = true) {
    val image = rememberFrame(d.frameFile(run))
    val step = d.step
    Box(modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.s), contentAlignment = Alignment.Center) {
        if (image == null) Column(Modifier.aspectRatio(9 / 19.5f, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(18.dp)).background(p.fill),
            verticalArrangement = Arrangement.spacedBy(Space.s, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(stepIcon(step.action), null, tint = p.muted, modifier = Modifier.size(34.dp))
            Text(stepLine(step), style = Type.headline, color = p.ink, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = Space.s))
            Text(stringResource(R.string.no_frame), style = Type.footnote, color = p.muted, textAlign = TextAlign.Center)
        } else {
            val ratio = image.width.toFloat() / image.height
            val shape = RoundedCornerShape(18.dp)
            val ring = when { d.verdict == false -> p.stop; d.uncertain -> Yellow; else -> p.line }
            Box(Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 1).shadow(10.dp, shape, ambientColor = Color.Black.copy(alpha = 0.12f))
                .clip(shape).border(if (ring == p.line) 0.5.dp else 3.dp, ring, shape)
                .then(if (hidden) Modifier.clickable(onClick = onReveal) else Modifier)) {
                Image(image, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().then(if (hidden) Modifier.blur(24.dp) else Modifier))
                if (hidden) {
                    // Blur needs Android 12; older phones get a solid veil instead.
                    if (Build.VERSION.SDK_INT < 31) Box(Modifier.fillMaxSize().background(Color(0xFF8E8E93)))
                    Column(Modifier.align(Alignment.Center).padding(Space.m), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Space.s)) {
                        Box(Modifier.size(52.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Visibility, null, tint = Color.Black, modifier = Modifier.size(26.dp))
                        }
                        Text(stringResource(R.string.ri_tap_to_show), style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = Color.White,
                            textAlign = TextAlign.Center)
                    }
                }
                // drawn over the blur too, as on iOS
                if (drawsOn(step)) ActionOverlay(step, active)
                d.fix?.let { FixMarker(it) }
            }
        }
    }
}

class StepCardActions(
    val mark: (Boolean) -> Unit,
    val correct: () -> Unit,
    val rerun: () -> Unit,
    val delete: () -> Unit,
    val report: () -> Unit,
    val nextUnsure: (() -> Unit)?,
)

/** What the step did, its note, and (unless read-only) Correct / Wrong and ⋯ (iOS stepCard, stepActions). */
@Composable
fun StepCard(d: DraftStep, readOnly: Boolean, a: StepCardActions) {
    var menu by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val step = d.step
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s).clip(RoundedCornerShape(14.dp)).background(p.surface)
        .padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Icon(stepIcon(step.action), null, tint = p.muted, modifier = Modifier.size(18.dp))
            Text(stepVerb(step.action), style = Type.headline, color = p.ink, maxLines = 1)
            if (d.uncertain) Row(Modifier.clip(CircleShape).background(Yellow.copy(alpha = 0.35f)).padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(Icons.AutoMirrored.Filled.HelpOutline, null, tint = p.ink, modifier = Modifier.size(12.dp))
                Text(stringResource(R.string.ri_unsure), style = Type.caption2.copy(fontWeight = FontWeight.Bold), color = p.ink)
            }
            Spacer(Modifier.weight(1f))
            if (a.nextUnsure != null) Row(Modifier.clip(CircleShape).clickable(onClick = a.nextUnsure).padding(horizontal = Space.xs, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = p.warning, modifier = Modifier.size(15.dp))
                Text(stringResource(R.string.ri_next_unsure), style = Type.caption.copy(fontWeight = FontWeight.SemiBold), color = p.warning)
            }
        }
        step.timing?.let { StepTimingBar(it) }
        // replayed and recorded steps' text is prompt English (their value line says it); a recorded note's text is localized
        val promptText = step.op == ai.manina.agent.run.RunLoop.REPLAY || (step.op == ai.manina.agent.record.DemoRun.OP && step.action != "note")
        // what the model said: two lines, a tap opens it with the step's THINK / DO / CHANGED / TIME (iOS)
        val said = if (step.text == ai.manina.agent.model.JevRules.OTHER) stringResource(R.string.step_other) else step.text
        if (step.text.isNotBlank() && !promptText) Text(said, style = Type.subheadline, color = p.muted, maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.clickable { expanded = !expanded })
        // "replanned" marks a handback that made a new plan (RunLoop); the person reads that, not the marker
        val value = if (step.value == "replanned") stringResource(R.string.step_replanned) else "“${step.value}”"
        if (step.value.isNotBlank()) Text(value, style = Type.subheadline, color = p.ink)
        if (d.note.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            Icon(Icons.Filled.Edit, null, tint = p.ok, modifier = Modifier.size(16.dp).padding(top = 2.dp))
            Text(d.note, style = Type.subheadline, color = p.ok)
        }
        if (expanded) StepDetails(step)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            if (!readOnly) {
                VerdictChip(stringResource(R.string.ri_correct), Icons.Outlined.ThumbUp, Icons.Filled.ThumbUp, d.verdict == true, p.ok) { a.mark(true) }
                VerdictChip(stringResource(R.string.ri_wrong), Icons.Outlined.ThumbDown, Icons.Filled.ThumbDown, d.verdict == false, p.stop) { a.mark(false) }
            }
            Spacer(Modifier.weight(1f))
            Box {
                Box(Modifier.size(width = 36.dp, height = 32.dp).clip(CircleShape).background(p.fill).clickable { menu = true },
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.MoreHoriz, stringResource(R.string.more), tint = p.ink, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(menu, { menu = false }, containerColor = p.surface) {
                    if (!readOnly) {
                        MenuItem(stringResource(R.string.ri_correct_step), Icons.Filled.GpsFixed) { menu = false; a.correct() }
                        MenuItem(stringResource(R.string.ri_rerun_from_here), Icons.Filled.Refresh) { menu = false; a.rerun() }
                    }
                    MenuItem(stringResource(R.string.report), Icons.Filled.Flag) { menu = false; a.report() }
                    if (!readOnly) MenuItem(stringResource(R.string.ri_delete_step), Icons.Filled.Delete, destructive = true) { menu = false; a.delete() }
                }
            }
        }
    }
}

@Composable
fun MenuItem(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector?, destructive: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) =
    DropdownMenuItem({ Text(text, style = Type.body, color = if (!enabled) p.tertiary else if (destructive) p.stop else p.ink) }, onClick = onClick,
        enabled = enabled, trailingIcon = icon?.let { { Icon(it, null, tint = if (destructive) p.stop else p.ink, modifier = Modifier.size(20.dp)) } })

/** A labeled yes / no answer for a step; filled with its color once chosen (iOS VerdictChip). */
@Composable
private fun VerdictChip(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onIcon: androidx.compose.ui.graphics.vector.ImageVector,
                        on: Boolean, tint: Color, onClick: () -> Unit) {
    Row(Modifier.height(32.dp).clip(CircleShape).background(if (on) tint.copy(alpha = 0.15f) else p.fill).clickable(onClick = onClick)
        .padding(horizontal = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(if (on) onIcon else icon, null, tint = if (on) tint else p.muted, modifier = Modifier.size(16.dp))
        Text(title, style = Type.subheadline.copy(fontWeight = FontWeight.SemiBold), color = if (on) tint else p.muted)
    }
}

/** A track with one tick per step (red when wrong, yellow when unsure) and a knob; tap or drag to pick (iOS ReviewTimeline). */
@Composable
fun ReviewTimeline(steps: List<DraftStep>, index: Int, onPick: (Int) -> Unit) {
    val n = maxOf(steps.size, 1)
    val accent = p.accent; val fill = p.fill; val stop = p.stop; val ok = p.ok
    val gray = Color(0xFFC7C7CC)
    fun pick(x: Float, w: Float) = ((x / maxOf(w, 1f)) * (n - 1)).let { Math.round(it).coerceIn(0, n - 1) }
    Canvas(Modifier.fillMaxWidth().height(32.dp).padding(horizontal = Space.xl)
        .pointerInput(n) { detectTapGestures { onPick(pick(it.x, size.width.toFloat())) } }
        .pointerInput(n) { detectDragGestures { c, _ -> onPick(pick(c.position.x, size.width.toFloat())) } }) {
        val w = size.width
        val cy = size.height / 2
        fun x(i: Int) = if (n > 1) w * i / (n - 1) else w / 2
        drawRoundRect(fill, Offset(0f, cy - 2.dp.toPx()), Size(w, 4.dp.toPx()), CornerRadius(2.dp.toPx()))
        drawRoundRect(accent, Offset(0f, cy - 2.dp.toPx()), Size(x(index), 4.dp.toPx()), CornerRadius(2.dp.toPx()))
        steps.forEachIndexed { i, s ->
            val color = when {
                s.verdict == false -> stop
                s.uncertain -> Yellow
                s.step.op == "DONE" -> ok
                s.verdict == true -> ok
                else -> if (i <= index) accent else gray
            }
            val tw = (if (s.verdict == false) 5 else 3).dp.toPx()
            val th = (if (i == index) 18 else if (s.verdict == false) 14 else 10).dp.toPx()
            drawRoundRect(color, Offset(x(i) - tw / 2, cy - th / 2), Size(tw, th), CornerRadius(tw / 2))
        }
        drawCircle(Color.Black.copy(alpha = 0.18f), 9.5.dp.toPx(), Offset(x(index), cy + 1.dp.toPx()))
        drawCircle(Color.White, 9.dp.toPx(), Offset(x(index), cy))
    }
}

/** The run's answer: a header with Copy and a chevron, the text when opened (iOS ResultCard). */
@Composable
fun ResultCard(text: String) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1500); copied = false } }
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.s).clip(RoundedCornerShape(12.dp)).background(p.surface)
        .padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            Row(Modifier.weight(1f).heightIn(min = 32.dp).clickable { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.ink, modifier = Modifier.size(18.dp).rotate(if (expanded) 90f else 0f))
                Text(stringResource(R.string.ri_result), style = Type.subheadline.copy(fontWeight = FontWeight.SemiBold), color = p.ink)
                if (!expanded) Text(text, style = Type.subheadline, color = p.muted, maxLines = 1)
            }
            Row(Modifier.clip(RoundedCornerShape(8.dp)).background(p.fill).clickable {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("result", text))
                copied = true
            }.padding(horizontal = Space.s, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy, null, tint = p.accent, modifier = Modifier.size(14.dp))
                Text(stringResource(if (copied) R.string.ri_copied else R.string.ri_copy), style = Type.subheadline, color = p.accent)
            }
        }
        if (expanded) Text(text, style = Type.body, color = p.ink, modifier = Modifier.fillMaxWidth())
    }
}

/** A title, an optional line, one text field, Cancel and the action (iOS alerts with a TextField). */
@Composable
fun TextDialog(title: String, message: String?, initial: String, hint: String, action: String, onDone: (String) -> Unit, onCancel: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onCancel, containerColor = p.surface, titleContentColor = p.ink, textContentColor = p.muted,
        title = { Text(title, style = Type.headline) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (message != null) Text(message, style = Type.subheadline)
                OutlinedTextField(text, { text = it }, placeholder = { Text(hint) }, minLines = 2, maxLines = 4,
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = p.accent, cursorColor = p.accent))
            }
        },
        confirmButton = { TextButton(onClick = { onDone(text.trim()) }) { Text(action, style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = p.accent) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel), style = Type.body, color = p.accent) } })
}

/** A title, a line why, OK. */
@Composable
fun InfoDialog(title: String, message: String, onClose: () -> Unit) =
    AlertDialog(onDismissRequest = onClose, containerColor = p.surface, titleContentColor = p.ink, textContentColor = p.muted,
        title = { Text(title, style = Type.headline) }, text = { Text(message, style = Type.subheadline) },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.ok), style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = p.accent) } })
