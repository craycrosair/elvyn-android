package dev.elvyn.companion.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * The palette is Elvyn's own, from the owner's reference art: a jet-black creature with an
 * electric-blue glow down its edges, big crescent eyes, and a dotted halftone around it. The app
 * is drawn the same way: near-black ink, surfaces a step above it with a lit top edge
 * ([rimLight]), and the blue kept for the one thing on a screen that matters.
 *
 * [Brand] is the reference's exact blue. It is too dark to read as text on black, so text, links
 * and icons use the lighter [Accent]; filled buttons use [Brand] with white on it.
 */
object Elvyn {
    // Ink: the page and the mascot's body.
    val Background = Color(0xFF0A0A0E)
    val Ink = Color(0xFF020203)
    val Surface = Color(0xFF131419)
    val SurfaceHigh = Color(0xFF1B1C23)
    val Pressed = Color(0xFF24252E)

    // Light: the mascot's lit rim, as hairlines and highlights.
    val Line = Color(0xFF262833)
    val Rim = Color(0x26FFFFFF)
    val RimFaint = Color(0x08FFFFFF)

    // Type.
    val Text = Color(0xFFEDEDF3)
    val Dim = Color(0xFF9B9DAD)
    val Faint = Color(0xFF656879)

    // The glow.
    val Brand = Color(0xFF1B00FF)
    val Accent = Color(0xFF9A92FF)
    val Sheen = Color(0xFF4A38FF)
    val OnAccent = Color.White
    val AccentWash = Color(0x2E1B00FF)
    val Halftone = Color(0xFF2B1BFF)

    val Warning = Color(0xFFF2C46D)
    val Danger = Color(0xFFFF7A86)
    val Good = Color(0xFF6FE3B8)

    val Mono = FontFamily.Monospace

    /** Corner radii: one family, so every rounded thing looks related. */
    val Corner = 22.dp
    val CornerSmall = 14.dp
}
