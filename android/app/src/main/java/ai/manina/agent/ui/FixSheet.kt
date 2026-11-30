// Correct a step (ios/IPhoneAgent/Review/ReviewSheets.swift FixSheet): tap where it should have tapped on its
// screenshot (a green target marks it, 0-1000 of the screen), or write what should have happened. Saved in the run's
// review.json; Save as Intent turns it into a checklist line and Optimize reads it. Nothing is uploaded.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.data.DraftStep
import ai.manina.agent.data.SavedRun
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** [onSave] gets the point (or null) and the note, trimmed. */
@Composable
fun FixSheet(run: SavedRun, d: DraftStep, onSave: (Pair<Int, Int>?, String) -> Unit, onCancel: () -> Unit) {
    var point by remember(d) { mutableStateOf(d.fix) }
    var note by remember(d) { mutableStateOf(d.note) }
    val image = rememberFrame(d.frameFile(run))
    Sheet(stepLine(d.step), onCancel, confirm = stringResource(R.string.save), onConfirm = { onSave(point, note.trim()) }) {
        if (image != null) Section(footer = stringResource(R.string.rv_fix_footer)) {
            Box(Modifier.fillMaxWidth().padding(Space.m), contentAlignment = Alignment.Center) {
                Box(Modifier.heightIn(max = 420.dp).aspectRatio(image.width.toFloat() / image.height, matchHeightConstraintsFirst = true)
                    .clip(RoundedCornerShape(12.dp))
                    .pointerInput(Unit) {
                        detectTapGestures { o ->
                            point = Math.round(o.x / size.width * 1000) to Math.round(o.y / size.height * 1000)
                        }
                    }) {
                    Image(image, null, contentScale = ContentScale.Fit, modifier = Modifier.matchParentSize())
                    if (drawsOn(d.step)) ActionOverlay(d.step, active = true)
                    point?.let { FixMarker(it) }
                }
            }
        }
        Section(stringResource(R.string.rv_note)) { Field(note, { note = it }, stringResource(R.string.ri_note_hint), minHeight = 64) }
        if (point != null) Section { ActionRow(stringResource(R.string.rv_clear_point), first = true, destructive = true) { point = null } }
    }
}
