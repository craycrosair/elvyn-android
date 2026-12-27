package dev.elvyn.companion.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The app's few icons, drawn as strokes on a 24-unit grid. Drawn rather than taken from an icon
 * font or emoji so they look the same on every phone and match the mascot's weight.
 */
enum class Glyph { REMOTE, FILES, SETTINGS, WIFI, EXIT, LINK, PLUS, LOCK, CHECK, PULSE, BACKUP, CHIP, SHIELD, QR }

@Composable
fun GlyphIcon(glyph: Glyph, color: Color, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    Canvas(modifier.size(size)) { drawGlyph(glyph, color) }
}

fun DrawScope.drawGlyph(glyph: Glyph, color: Color) {
    val u = size.minDimension / 24f
    val line = Stroke(width = 1.9f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun p(x: Float, y: Float) = Offset(x * u, y * u)
    fun seg(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(color, p(x1, y1), p(x2, y2), line.width, StrokeCap.Round)
    fun box(x: Float, y: Float, w: Float, h: Float, r: Float) =
        drawRoundRect(color, p(x, y), Size(w * u, h * u), CornerRadius(r * u), style = line)
    fun path(block: Path.() -> Unit) = drawPath(Path().apply(block), color, style = line)

    when (glyph) {
        Glyph.REMOTE -> {
            // A small keyboard: the Cardputer's own face.
            box(3f, 6f, 18f, 12f, 2.5f)
            for (x in listOf(7f, 10.5f, 14f, 17.5f)) drawCircle(color, 0.95f * u, p(x - 0.5f, 10f))
            seg(8f, 14f, 16f, 14f)
        }
        Glyph.FILES -> path {
            moveTo(3.5f * u, 7f * u); lineTo(3.5f * u, 18f * u)
            corner(3.5f * u, 19.5f * u, 5f * u, 19.5f * u); lineTo(19f * u, 19.5f * u)
            corner(20.5f * u, 19.5f * u, 20.5f * u, 18f * u); lineTo(20.5f * u, 9.5f * u)
            corner(20.5f * u, 8f * u, 19f * u, 8f * u); lineTo(12f * u, 8f * u)
            lineTo(10f * u, 5.5f * u); lineTo(5f * u, 5.5f * u)
            corner(3.5f * u, 5.5f * u, 3.5f * u, 7f * u); close()
        }
        Glyph.SETTINGS -> {
            // Three sliders, each line broken around its knob.
            for ((x, y) in listOf(9f to 7f, 15f to 12f, 7f to 17f)) {
                seg(4f, y, x - 2.4f, y)
                seg(x + 2.4f, y, 20f, y)
                drawCircle(color, 2.4f * u, p(x, y), style = line)
            }
        }
        Glyph.WIFI -> {
            val c = p(12f, 18.5f)
            for (r in listOf(5.5f, 10f, 14.5f)) {
                drawArc(color, 225f, 90f, false, Offset(c.x - r * u, c.y - r * u), Size(2 * r * u, 2 * r * u), style = line)
            }
            drawCircle(color, 1.3f * u, c)
        }
        Glyph.EXIT -> {
            path {
                moveTo(10f * u, 4.5f * u); lineTo(6f * u, 4.5f * u)
                corner(4.5f * u, 4.5f * u, 4.5f * u, 6f * u); lineTo(4.5f * u, 18f * u)
                corner(4.5f * u, 19.5f * u, 6f * u, 19.5f * u); lineTo(10f * u, 19.5f * u)
            }
            seg(10f, 12f, 20f, 12f)
            path { moveTo(16.5f * u, 8.5f * u); lineTo(20f * u, 12f * u); lineTo(16.5f * u, 15.5f * u) }
        }
        Glyph.LINK -> {
            box(3f, 9f, 10f, 6f, 3f)
            box(11f, 9f, 10f, 6f, 3f)
        }
        Glyph.PLUS -> { seg(12f, 5f, 12f, 19f); seg(5f, 12f, 19f, 12f) }
        Glyph.LOCK -> {
            box(5f, 10.5f, 14f, 9.5f, 2.5f)
            path {
                moveTo(8.5f * u, 10.5f * u); lineTo(8.5f * u, 8f * u)
                cubicTo(8.5f * u, 3.5f * u, 15.5f * u, 3.5f * u, 15.5f * u, 8f * u); lineTo(15.5f * u, 10.5f * u)
            }
        }
        Glyph.CHECK -> path { moveTo(5f * u, 12.5f * u); lineTo(10f * u, 17.5f * u); lineTo(19f * u, 7f * u) }
        Glyph.PULSE -> path {
            // A heartbeat line: how the device is doing.
            moveTo(3f * u, 12f * u); lineTo(7.5f * u, 12f * u); lineTo(9.5f * u, 7f * u)
            lineTo(13f * u, 18f * u); lineTo(15f * u, 12f * u); lineTo(21f * u, 12f * u)
        }
        Glyph.BACKUP -> {
            // A box with an arrow going into it.
            path {
                moveTo(4f * u, 11f * u); lineTo(4f * u, 18.5f * u)
                corner(4f * u, 20f * u, 5.5f * u, 20f * u); lineTo(18.5f * u, 20f * u)
                corner(20f * u, 20f * u, 20f * u, 18.5f * u); lineTo(20f * u, 11f * u)
            }
            seg(12f, 3.5f, 12f, 14f)
            path { moveTo(8.5f * u, 10.5f * u); lineTo(12f * u, 14f * u); lineTo(15.5f * u, 10.5f * u) }
        }
        Glyph.CHIP -> {
            // A chip with pins: the firmware it runs.
            box(6.5f, 6.5f, 11f, 11f, 2.2f)
            box(10f, 10f, 4f, 4f, 0.8f)
            for (at in listOf(9.5f, 14.5f)) {
                seg(at, 3f, at, 6.5f); seg(at, 17.5f, at, 21f)
                seg(3f, at, 6.5f, at); seg(17.5f, at, 21f, at)
            }
        }
        Glyph.SHIELD -> {
            // A shield with a tick: tools for testing what you're allowed to test.
            path {
                moveTo(12f * u, 3f * u); lineTo(19.5f * u, 6f * u); lineTo(19.5f * u, 11.5f * u)
                cubicTo(19.5f * u, 16f * u, 16.2f * u, 19.3f * u, 12f * u, 21f * u)
                cubicTo(7.8f * u, 19.3f * u, 4.5f * u, 16f * u, 4.5f * u, 11.5f * u)
                lineTo(4.5f * u, 6f * u); close()
            }
            seg(8.8f, 12f, 11f, 14.2f); seg(11f, 14.2f, 15.4f, 9.6f)
        }
        Glyph.QR -> {
            // Three finder squares and a scatter of modules: the Cardputer's Links icon, in line.
            for ((x, y) in listOf(4f to 4f, 14f to 4f, 4f to 14f)) {
                box(x, y, 6f, 6f, 1.5f)
                drawCircle(color, 0.95f * u, p(x + 3f, y + 3f))
            }
            for ((x, y) in listOf(15f to 15f, 19f to 15f, 17f to 17.5f, 15f to 20f, 19.5f to 20f)) drawCircle(color, 1.05f * u, p(x, y))
        }
    }
}

/** A rounded corner through control point (cx, cy). Cubic, so it builds on every Compose version. */
private fun Path.corner(cx: Float, cy: Float, x: Float, y: Float) = cubicTo(cx, cy, cx, cy, x, y)
