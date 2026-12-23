package com.hackpuntes.fridagate.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

// ─────────────────────────────────────────────────────────────────────────────
// Hackpuntes palette, the same one as in the rest of our apps: GitHub-like blue-gray
// surfaces and a single teal accent (#00E5BE in dark, #00B894 in light).
//
// No screen uses a literal color: they all come from here, through MaterialTheme.colorScheme
// or, for what Material has no role for, through FridagateTheme.colors.
// ─────────────────────────────────────────────────────────────────────────────

/**
 * One theme, light or dark.
 *
 * The accent comes in three shades because #00B894 is too light to be read as text on
 * white. In the dark theme the three of them are the same color.
 *
 * @property accent        Fills: buttons and switches, always with [onAccent] on top
 * @property accentText    Small text and icons
 * @property accentDisplay Large text, such as the title of the app
 * @property accentSoft    Background of highlighted containers
 * @property danger        Text of an error or of something that is off
 * @property dangerFill    Fill of a destructive button, with [onDanger] on top
 * @property field         Border of text fields and switches, which needs more contrast than a card
 */
@Immutable
class FridagateColors(
    val background: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val border: Color,
    val field: Color,
    val text: Color,
    val textMuted: Color,
    val accent: Color,
    val accentText: Color,
    val accentDisplay: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val danger: Color,
    val dangerFill: Color,
    val dangerSoft: Color,
    val onDanger: Color,
    val warning: Color,
    val warningSoft: Color
) {
    /** Text of a state: the accent when it is on, red when it is off */
    fun status(active: Boolean): Color = if (active) accentText else danger
}

val DarkColors = FridagateColors(
    background    = Color(0xFF0D1117),
    surface       = Color(0xFF161B22),
    surfaceRaised = Color(0xFF21262D),
    border        = Color(0xFF30363D),
    field         = Color(0xFF6A737D),
    text          = Color(0xFFE6EDF3),
    textMuted     = Color(0xFF8B98A5),
    accent        = Color(0xFF00E5BE),
    accentText    = Color(0xFF00E5BE),
    accentDisplay = Color(0xFF00E5BE),
    accentSoft    = Color(0xFF133335),
    onAccent      = Color(0xFF04231B),
    danger        = Color(0xFFFF7B72),
    dangerFill    = Color(0xFFF85149),
    dangerSoft    = Color(0xFF362327),
    onDanger      = Color(0xFF0D1117),
    warning       = Color(0xFFE3B341),
    warningSoft   = Color(0xFF2D281A)
)

val LightColors = FridagateColors(
    background    = Color(0xFFF6F8FA),
    surface       = Color(0xFFFFFFFF),
    surfaceRaised = Color(0xFFEAEEF2),
    border        = Color(0xFFD0D7DE),
    field         = Color(0xFF7D8590),
    text          = Color(0xFF1F2328),
    textMuted     = Color(0xFF57606A),
    accent        = Color(0xFF00B894),
    accentText    = Color(0xFF006B55),
    accentDisplay = Color(0xFF008A6F),
    accentSoft    = Color(0xFFE8FAF7),
    onAccent      = Color(0xFF04231B),
    danger        = Color(0xFFC5202B),
    dangerFill    = Color(0xFFCF222E),
    dangerSoft    = Color(0xFFFAE9EA),
    onDanger      = Color(0xFFFFFFFF),
    warning       = Color(0xFF8A5D00),
    warningSoft   = Color(0xFFF5EAD0)
)

/** The log and the script viewer are a terminal, dark in both themes */
object TerminalColors {
    val background = Color(0xFF0D1117)
    val log        = Color(0xFF00E5BE)
    val code       = Color(0xFFADBAC7)
    val hint       = Color(0xFF7D8A97)
}
