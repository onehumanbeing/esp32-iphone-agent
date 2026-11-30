// Demo mode's marks in the UI (iOS: HomeView's "Demo data is on" row, OnboardingPages' DemoOffer): the banner with
// Leave demo on Home and Runs, and the way in for someone without a board.
package ai.manina.agent.ui

import ai.manina.agent.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.TheaterComedy
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Says the app is in demo mode, with Leave demo; shown while [AppViewModel.demo] is on. */
@Composable
fun DemoBanner(vm: AppViewModel) {
    if (!vm.demo) return
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.xs).clip(RoundedCornerShape(12.dp))
        .background(SettingsColors.Purple.copy(alpha = 0.12f)).padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Icon(Icons.Filled.TheaterComedy, null, tint = SettingsColors.Purple, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.demo_mode), style = Type.subheadline.copy(fontWeight = FontWeight.SemiBold), color = p.ink,
                modifier = Modifier.weight(1f))
            Text(stringResource(R.string.demo_leave), style = Type.subheadline.copy(fontWeight = FontWeight.SemiBold), color = p.accent,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = vm::leaveDemo).padding(horizontal = Space.xs, vertical = 2.dp))
        }
        Text(stringResource(R.string.demo_banner), style = Type.footnote, color = p.muted)
    }
}

/** "No board yet? Try the demo": the way in for someone without a board (a reviewer, a first look). */
@Composable
fun DemoOffer(vm: AppViewModel) = Row(
    Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = vm::enterDemo).padding(horizontal = Space.xs, vertical = Space.xs),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
) {
    Icon(Icons.Filled.TheaterComedy, null, tint = p.accent, modifier = Modifier.size(16.dp))
    Text(stringResource(R.string.demo_try), style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.accent)
}
