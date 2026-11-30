// The iOS app's look on Android: system grouped backgrounds, the amber accent (the eyes' glow), 8 pt spacing.
// Values follow ios/IPhoneAgent/UI/Theme.swift and the iOS semantic colors.
package ai.manina.agent.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

@Immutable
data class Palette(
    val ink: Color,
    val muted: Color,
    val tertiary: Color,
    val accent: Color,
    val stop: Color = Color(0xFFFF3B30),
    val warning: Color = Color(0xFFFF9500),
    val ok: Color = Color(0xFF34C759),
    val surface: Color,
    val grouped: Color,
    val line: Color,
    val fill: Color,
    val bar: Color,
)

private val Light = Palette(
    ink = Color.Black, muted = Color(0x993C3C43), tertiary = Color(0x4D3C3C43), accent = Color(0xFFB8660A),
    surface = Color.White, grouped = Color(0xFFF2F2F7), line = Color(0x4A3C3C43), fill = Color(0x1F767680),
    bar = Color(0xF2F9F9F9),
)
private val Dark = Palette(
    ink = Color.White, muted = Color(0x99EBEBF5), tertiary = Color(0x4DEBEBF5), accent = Color(0xFFC7741A),
    surface = Color(0xFF1C1C1E), grouped = Color.Black, line = Color(0x99545458), fill = Color(0x3D767680),
    bar = Color(0xF21C1C1E),
)

val LocalPalette = staticCompositionLocalOf { Light }

/** iOS text styles (Dynamic Type "Large"). */
object Type {
    val largeTitle = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, lineHeight = 41.sp)
    val title2 = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp)
    val headline = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp)
    val body = TextStyle(fontSize = 17.sp, lineHeight = 22.sp)
    val callout = TextStyle(fontSize = 16.sp, lineHeight = 21.sp)
    val subheadline = TextStyle(fontSize = 15.sp, lineHeight = 20.sp)
    val footnote = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val caption = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
    val caption2 = TextStyle(fontSize = 11.sp, lineHeight = 13.sp)
}

@Composable
fun ManinaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val p = if (dark) Dark else Light
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.accent, onPrimary = Color.White, background = p.grouped, onBackground = p.ink,
        surface = p.surface, onSurface = p.ink, surfaceVariant = p.fill, onSurfaceVariant = p.muted, outline = p.line,
        secondaryContainer = p.fill, onSecondaryContainer = p.ink, error = p.stop,
        surfaceContainerHigh = p.surface, surfaceContainer = p.surface,
    )
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(colorScheme = scheme, typography = Typography(bodyLarge = Type.body), content = content)
    }
}
