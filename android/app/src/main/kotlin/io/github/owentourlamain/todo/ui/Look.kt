package io.github.owentourlamain.todo.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.owentourlamain.todo.storage.Theme

/** The colours on the design canvas, under the same names. */
@Immutable
class Palette(
    val ink: Color,
    val quiet: Color,
    val line: Color,
    val controlLine: Color,
    val paper: Color,
    val panel: Color,
    val accent: Color,
    val onAccent: Color,
    val late: Color,
    val lateFill: Color,
    val onLate: Color,
    val done: Color,
    val onDone: Color,
    val doneFill: Color,
    val onDoneFill: Color,
)

private val Light = Palette(
    ink = Color(0xFF1F1A27),
    quiet = Color(0xFF625B6E),
    line = Color(0xFFE2DDE9),
    controlLine = Color(0xFF8B8397),
    paper = Color(0xFFFFFFFF),
    panel = Color(0xFFF4F1F8),
    accent = Color(0xFF5C2D91),
    onAccent = Color(0xFFFFFFFF),
    late = Color(0xFFB3361D),
    lateFill = Color(0xFFFFB4A3),
    onLate = Color(0xFF4A130A),
    done = Color(0xFF1C7438),
    onDone = Color(0xFFFFFFFF),
    doneFill = Color(0xFFBDE8C6),
    onDoneFill = Color(0xFF0F3B1C),
)

private val Dark = Palette(
    ink = Color(0xFFF3F1F6),
    quiet = Color(0xFFB4AEBD),
    line = Color(0xFF35323D),
    controlLine = Color(0xFF827A8F),
    paper = Color(0xFF151418),
    panel = Color(0xFF211F26),
    accent = Color(0xFFC3A2F7),
    onAccent = Color(0xFF23103D),
    late = Color(0xFFFF9D88),
    lateFill = Color(0xFFFF8F78),
    onLate = Color(0xFF2A1017),
    done = Color(0xFF8ADB9E),
    onDone = Color(0xFF0B2E16),
    doneFill = Color(0xFF1E4A2B),
    onDoneFill = Color(0xFFD8F5DE),
)

private val LocalPalette = staticCompositionLocalOf { Light }

val palette: Palette @Composable get() = LocalPalette.current

val Edge = 16.dp // between the content and the sides of the screen
val Tap = 48.dp // comfortable for a thumb
val Corner = 10.dp

@Composable
fun isDark(theme: Theme) = when (theme) {
    Theme.SAME_AS_PHONE -> isSystemInDarkTheme()
    Theme.LIGHT -> false
    Theme.DARK -> true
}

@Composable
fun Look(dark: Boolean, content: @Composable () -> Unit) {
    val colors = if (dark) Dark else Light
    val scheme = if (dark) darkColorScheme() else lightColorScheme()
    CompositionLocalProvider(LocalPalette provides colors) {
        // For the parts that come from Material: text fields, dialogs and pickers.
        MaterialTheme(
            colorScheme = scheme.copy(
                primary = colors.accent,
                onPrimary = colors.onAccent,
                primaryContainer = colors.accent,
                onPrimaryContainer = colors.onAccent,
                secondaryContainer = colors.accent,
                onSecondaryContainer = colors.onAccent,
                tertiaryContainer = colors.accent,
                onTertiaryContainer = colors.onAccent,
                background = colors.paper,
                onBackground = colors.ink,
                surface = colors.paper,
                onSurface = colors.ink,
                onSurfaceVariant = colors.quiet,
                surfaceContainer = colors.panel,
                surfaceContainerHigh = colors.panel,
                surfaceContainerHighest = colors.line,
                outline = colors.controlLine,
                outlineVariant = colors.line,
                error = colors.late,
            ),
            content = content,
        )
    }
}
