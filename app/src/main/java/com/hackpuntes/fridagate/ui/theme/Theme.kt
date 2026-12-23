package com.hackpuntes.fridagate.ui.theme

import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Maps the palette to the Material3 roles, so every Material component picks it up:
 *
 *  primary / secondary → text buttons, focused fields, the selected tab. It is the shade of the
 *                       accent that can be read as text, so filled buttons and switches don't
 *                       use it: they take [accentButtonColors] and [accentSwitchColors]
 *  *Container         → highlighted containers and the pill of the selected tab
 *  background         → the screen, the top bar included
 *  surface            → cards, menus and the bottom bar
 *  surfaceContainer*  → what Material3 really paints cards (Highest), menus and the bottom
 *                       bar (plain) and dialogs (High) with. They don't derive from surface:
 *                       left out, everything above comes out in Material's default grey
 *  onSurfaceVariant   → muted text (subtitles, placeholders)
 *  outline            → border of text fields. outlineVariant: dividers, cards, outlined buttons
 */
private fun FridagateColors.toColorScheme(base: ColorScheme) = base.copy(
    primary              = accentText,
    onPrimary            = surface,
    primaryContainer     = accentSoft,
    onPrimaryContainer   = accentText,

    secondary            = accentText,
    onSecondary          = surface,
    secondaryContainer   = accentSoft,
    onSecondaryContainer = accentText,

    tertiary             = accentText,
    onTertiary           = surface,
    tertiaryContainer    = accentSoft,
    onTertiaryContainer  = accentText,

    background           = background,
    onBackground         = text,

    surface              = surface,
    onSurface            = text,
    surfaceVariant       = surfaceRaised,
    onSurfaceVariant     = textMuted,
    surfaceTint          = surface,
    surfaceBright        = surface,
    surfaceDim           = background,
    surfaceContainerLowest  = surface,
    surfaceContainerLow     = surface,
    surfaceContainer        = surface,
    surfaceContainerHigh    = surface,
    surfaceContainerHighest = surface,

    error                = danger,
    onError              = onDanger,
    errorContainer       = dangerSoft,
    onErrorContainer     = danger,

    outline              = field,
    outlineVariant       = border
)

private val DarkColorScheme  = DarkColors.toColorScheme(darkColorScheme())
private val LightColorScheme = LightColors.toColorScheme(lightColorScheme())

private val LocalFridagateColors = staticCompositionLocalOf { DarkColors }

/** The colors of the current theme that Material has no role for: `FridagateTheme.colors.warning` */
object FridagateTheme {
    val colors: FridagateColors
        @Composable @ReadOnlyComposable get() = LocalFridagateColors.current
}

/** Dark by default. The button in the top bar switches between the two and it is remembered. */
@Composable
fun FridagateTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalFridagateColors provides if (darkTheme) DarkColors else LightColors) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
            typography = Typography,
            content = content
        )
    }
}

/** Main buttons: the accent as a fill, with dark text on it in both themes */
@Composable
fun accentButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = FridagateTheme.colors.accent,
    contentColor   = FridagateTheme.colors.onAccent
)

/** Buttons that stop or turn something off */
@Composable
fun dangerButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = FridagateTheme.colors.dangerFill,
    contentColor   = FridagateTheme.colors.onDanger
)

@Composable
fun accentSwitchColors(): SwitchColors = SwitchDefaults.colors(
    checkedTrackColor   = FridagateTheme.colors.accent,
    checkedThumbColor   = FridagateTheme.colors.onAccent,
    uncheckedTrackColor = FridagateTheme.colors.surfaceRaised
)
