package ai.manina.agent.ui

import ai.manina.agent.R
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * Mouse calibration (only for phones that take the board as a mouse; the pen needs none): the board homes its
 * pointer to the top-left corner, moves a known number of units and clicks. The click lands on this screen; where
 * it landed (in screen pixels) gives pixels per unit.
 */
@Composable
fun CalibrationScreen(vm: AppViewModel) {
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    LaunchedEffect(Unit) { vm.calibrate() }
    Box(
        Modifier.fillMaxSize().background(p.grouped)
            .onGloballyPositioned { coords = it }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        val pt = e.changes.firstOrNull { it.pressed } ?: continue
                        // On the screen: localToWindow already counts this view's place in its window, so adding the
                        // view's place on the screen counted it twice. Where the app sits below the status bar (not
                        // edge to edge), every click read one status bar too low and taps landed that much off.
                        val onScreen = coords?.localToScreen(pt.position) ?: Offset.Zero
                        vm.onCalibrationClick(onScreen.x, onScreen.y)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.l)) {
            PageHeader(if (vm.calibrating) Mood.Acting else if (vm.notice != null) Mood.Failure else Mood.Idle,
                stringResource(R.string.calibrate), stringResource(R.string.calibrate_help))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                TintedButton(stringResource(R.string.retry), Icons.Filled.Refresh, vm::calibrate, Modifier.weight(1f), enabled = !vm.calibrating)
                TintedButton(stringResource(R.string.cancel), Icons.Filled.Close, vm::pop, Modifier.weight(1f))
            }
            vm.notice?.let { Notice(it) }
        }
    }
}
