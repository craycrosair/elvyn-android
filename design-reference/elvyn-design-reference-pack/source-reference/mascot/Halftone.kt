package dev.elvyn.companion.ui.mascot

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.pow

/** One patch of dots: a centre and radius as fractions of the area, and its colour. */
private data class Blob(val x: Float, val y: Float, val r: Float, val blue: Boolean)

/**
 * The patches around Elvyn in the reference art: blue and grey dither drifting out from behind
 * it, thick near the middle of each patch and thinning at its edge.
 */
private val referenceBlobs = listOf(
    Blob(0.30f, 0.18f, 0.16f, blue = true),
    Blob(0.42f, 0.10f, 0.12f, blue = false),
    Blob(0.14f, 0.48f, 0.15f, blue = false),
    Blob(0.80f, 0.30f, 0.12f, blue = true),
    Blob(0.86f, 0.58f, 0.16f, blue = true),
    Blob(0.72f, 0.72f, 0.12f, blue = false),
    Blob(0.20f, 0.80f, 0.14f, blue = true),
)

/** A stable 0..1 value for a dot, so the pattern never shimmers between frames. */
private fun hash(i: Int, j: Int, seed: Int): Float {
    var h = i * 374761393 + j * 668265263 + seed * 982451653
    h = (h xor (h ushr 13)) * 1274126177
    h = h xor (h ushr 16)
    return (h and 0xFFFF) / 65535f
}

/**
 * Elvyn's dotted halftone, drawn behind it as in the reference. Static and cheap: a grid of small
 * squares, kept only inside the patches. [strength] fades the whole texture.
 */
@Composable
fun Halftone(
    modifier: Modifier = Modifier,
    blue: Color = Color(0xFF2B1BFF),
    grey: Color = Color(0xFF3A3B4A),
    seed: Int = 7,
    strength: Float = 1f,
) {
    Canvas(modifier) {
        val step = 6.dp.toPx()
        val dot = 1.6.dp.toPx()
        val cols = (size.width / step).toInt() + 1
        val rows = (size.height / step).toInt() + 1
        val scale = minOf(size.width, size.height)
        for (j in 0 until rows) {
            for (i in 0 until cols) {
                val x = i * step + (if (j % 2 == 0) 0f else step / 2f)
                val y = j * step
                var best = 1f
                var isBlue = false
                for (b in referenceBlobs) {
                    val d = hypot(x - b.x * size.width, y - b.y * size.height) / (b.r * scale)
                    if (d < best) {
                        best = d
                        isBlue = b.blue
                    }
                }
                if (best >= 1f) continue
                val density = (1f - best).pow(0.7f)
                if (hash(i, j, seed) > density) continue
                drawRect(
                    (if (isBlue) blue else grey).copy(alpha = strength * (0.35f + 0.5f * density)),
                    topLeft = Offset(x - dot / 2f, y - dot / 2f),
                    size = androidx.compose.ui.geometry.Size(dot, dot),
                )
            }
        }
    }
}
