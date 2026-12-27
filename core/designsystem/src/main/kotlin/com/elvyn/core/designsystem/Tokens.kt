package com.elvyn.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * Authoritative ELVYN design tokens ported from elvyn-design-reference-pack
 * (craycrosair/elvyn-os, branch feature/elvyn-companion, commit a34fedd).
 *
 * Dark-only ink palette: near-black ink, rim-lit surfaces (no shadows),
 * electric blue #1B00FF for filled primary actions with white text ONLY (8.43:1),
 * and lighter #9A92FF for readable blue text/links/icons (7.46:1 on Background).
 *
 * Accessibility adjustment (documented in docs/DECISIONS.md ADR-009):
 * Original Faint (#656879) measures 3.58:1 on Background / 3.34:1 on Surface / 3.08:1 on SurfaceHigh
 * (below WCAG AA 4.5:1 for small text). Keep Faint for decorative borders/disabled chrome only,
 * and use TertiaryReadable (#84889B: 5.62 / 5.23 / 4.83) for section labels, footnotes, and captions.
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
    val TertiaryReadable = Color(0xFF84889B) // WCAG AA >= 4.83:1 across Background/Surface/SurfaceHigh

    // The glow.
    val Brand = Color(0xFF1B00FF)
    val Accent = Color(0xFF9A92FF)
    val Sheen = Color(0xFF4A38FF)
    val OnAccent = Color.White
    val AccentWash = Color(0x2E1B00FF)
    val Halftone = Color(0xFF2B1BFF)
    val HalftoneGrey = Color(0xFF3A3B4A)

    val Warning = Color(0xFFF2C46D)
    val Danger = Color(0xFFFF7A86)
    val Good = Color(0xFF6FE3B8)

    val Mono = FontFamily.Monospace

    /** Corner radii: one family, so every rounded thing looks related. */
    val Corner = 22.dp
    val CornerSmall = 14.dp
    val Gutter = 18.dp
}
