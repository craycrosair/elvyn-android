package com.elvyn.core.designsystem.mascot

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.elvyn.core.common.PersonaMood
import kotlinx.coroutines.delay
import kotlin.random.Random

/**
 * Authoritative ELVYN mascot palette and geometry ported from elvyn-design-reference-pack.
 */
data class MascotPalette(
    val ink: Color = Color(0xFF040406),
    val inkLow: Color = Color(0xFF000000),
    val rim: Color = Color(0xFF34344A),
    val gloss: Color = Color(0xFF1A1A5C),
    val eye: Color = Color(0xFFF4F4F8),
    val glow: Color = Color(0xFF1B00FF),
    val sheen: Color = Color(0xFF4A38FF),
)

private object Geo {
    const val V = MascotPath.VIEWPORT
    const val EYE_LX = 30.4f
    const val EYE_LY = 38.6f
    const val EYE_RX = 43.6f
    const val EYE_RY = 32.9f
    const val EYE_R = 6.8f
    const val GLOSS_X = 25f
    const val GLOSS_Y = 20f
    const val GLOSS_W = 9f
    const val GLOSS_H = 5f
    const val COLLAR_X = 35.6f
    const val COLLAR_Y = 47.4f
    const val COLLAR_W = 12f
    const val COLLAR_H = 2.6f
    const val FEET_X = 35f
    const val FEET_Y = 62.4f
}

private val eyeSpecs = listOf(
    Offset(Geo.EYE_LX, Geo.EYE_LY) to Offset(0.42f, -0.91f),
    Offset(Geo.EYE_RX, Geo.EYE_RY) to Offset(-0.9f, -0.43f),
)

@Composable
fun ElvynMascot(
    mood: PersonaMood,
    modifier: Modifier = Modifier,
    size: Dp = 140.dp,
    look: Offset = Offset.Zero,
    hop: Int = 0,
    animate: Boolean = true,
    palette: MascotPalette = MascotPalette(),
) {
    val outline = remember { PathParser().parsePathString(MascotPath.OUTLINE).toPath() }

    val breath = if (animate) {
        val t = rememberInfiniteTransition(label = "breath")
        t.animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(2200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "b",
        ).value
    } else {
        0f
    }

    var blink by remember { mutableStateOf(false) }
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        while (true) {
            delay(Random.nextLong(2400, 5600))
            blink = true
            delay(120)
            blink = false
            if (Random.nextInt(5) == 0) {
                delay(140)
                blink = true
                delay(110)
                blink = false
            }
        }
    }

    var wander by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        while (true) {
            delay(Random.nextLong(1800, 4200))
            wander = if (Random.nextInt(3) == 0) {
                Offset.Zero
            } else {
                Offset(Random.nextFloat() * 1.6f - 0.8f, Random.nextFloat() * 0.8f - 0.3f)
            }
        }
    }
    val gaze by animateOffsetAsState(
        if (look != Offset.Zero) look else wander,
        spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow),
        label = "gaze",
    )

    val jump = remember { Animatable(0f) }
    LaunchedEffect(hop) {
        if (hop == 0 || !animate) return@LaunchedEffect
        jump.animateTo(1f, tween(130, easing = FastOutSlowInEasing))
        jump.animateTo(0f, spring(dampingRatio = 0.32f, stiffness = 380f))
    }

    Canvas(
        modifier
            .size(size)
            .semantics { contentDescription = "Elvyn, ${moodWord(mood)}" },
    ) {
        val s = this.size.minDimension / Geo.V
        withTransform({
            translate((this@Canvas.size.width - Geo.V * s) / 2f, (this@Canvas.size.height - Geo.V * s) / 2f)
            scale(s, s, pivot = Offset.Zero)
        }) {
            drawElvyn(outline, mood, blink && animate, gaze, breath, jump.value, palette)
        }
    }
}

private fun moodWord(mood: PersonaMood) = when (mood) {
    PersonaMood.CONTENT -> "saved and ready"
    PersonaMood.CURIOUS -> "retrieving context"
    PersonaMood.SLEEPY -> "model unloaded"
    PersonaMood.FOCUSED -> "generating locally"
    PersonaMood.WORRIED -> "needs attention"
    PersonaMood.IDLE -> "calm and offline"
}

fun DrawScope.drawElvyn(
    outline: Path,
    mood: PersonaMood,
    blink: Boolean,
    gaze: Offset,
    breath: Float,
    jump: Float,
    p: MascotPalette,
) {
    val feet = Offset(Geo.FEET_X, Geo.FEET_Y)
    val shadowW = 15f * (1f - 0.25f * jump)
    drawOval(
        Brush.radialGradient(
            listOf(Color(0xFF8E8BA6).copy(alpha = 0.34f - 0.14f * jump), Color.Transparent),
            center = Offset(feet.x, feet.y + 0.4f),
            radius = shadowW / 2f,
        ),
        topLeft = Offset(feet.x - shadowW / 2f, feet.y - 2f),
        size = Size(shadowW, 4.8f),
    )

    val lift = -5f * jump
    val stretch = 1f + 0.06f * jump + 0.018f * breath
    val squeeze = 1f - 0.03f * jump - 0.008f * breath
    withTransform({
        translate(0f, lift)
        rotate(gaze.x * 3f, pivot = feet)
        scale(squeeze, stretch, pivot = feet)
    }) {
        translate(0.75f, 0.45f) { drawPath(outline, p.glow) }
        translate(0.4f, 0.2f) { drawPath(outline, p.sheen) }
        translate(-0.3f, -0.45f) { drawPath(outline, p.rim) }
        drawPath(outline, Brush.verticalGradient(listOf(p.ink, p.inkLow), startY = 0f, endY = Geo.V))

        clipPath(outline) {
            val gx = Geo.GLOSS_X - gaze.x * 1.2f
            val gy = Geo.GLOSS_Y - gaze.y * 0.8f
            drawOval(
                Brush.radialGradient(listOf(p.gloss, p.gloss.copy(alpha = 0f)), center = Offset(gx, gy), radius = Geo.GLOSS_W * 0.6f),
                topLeft = Offset(gx - Geo.GLOSS_W * 0.6f, gy - Geo.GLOSS_H * 0.6f),
                size = Size(Geo.GLOSS_W * 1.2f, Geo.GLOSS_H * 1.2f),
            )
            drawRect(
                Brush.linearGradient(
                    listOf(Color.Transparent, p.glow.copy(alpha = 0.16f)),
                    start = Offset(Geo.V * 0.5f, Geo.V * 0.4f),
                    end = Offset(Geo.V, Geo.V * 0.95f),
                ),
            )
            drawRoundRect(
                Brush.horizontalGradient(listOf(p.glow, p.sheen), startX = Geo.COLLAR_X - Geo.COLLAR_W / 2f, endX = Geo.COLLAR_X + Geo.COLLAR_W / 2f),
                topLeft = Offset(Geo.COLLAR_X - Geo.COLLAR_W / 2f, Geo.COLLAR_Y),
                size = Size(Geo.COLLAR_W, Geo.COLLAR_H),
                cornerRadius = CornerRadius(Geo.COLLAR_H / 2f),
            )
        }

        eyes(mood, blink, gaze, p)
        if (mood == PersonaMood.WORRIED && !blink) sweat(p)
        if (mood == PersonaMood.SLEEPY) snore(p, breath)
    }
}

private fun circle(c: Offset, r: Float) = Path().apply { addOval(Rect(c, r)) }

private fun crescentPath(c: Offset, r: Float, toward: Offset, cut: Float, inner: Float = 0.97f) =
    Path().apply { op(circle(c, r), circle(c + toward * (r * cut), r * inner), PathOperation.Difference) }

private fun DrawScope.eyes(mood: PersonaMood, blink: Boolean, gaze: Offset, p: MascotPalette) {
    val r = Geo.EYE_R
    val shift = Offset(gaze.x * r * 0.18f, gaze.y * r * 0.14f)
    for ((centre, open) in eyeSpecs) {
        val c = centre + shift
        if (blink) {
            drawPath(crescentPath(c, r, Offset(0f, -1f), 0.55f, 1.02f), p.eye)
            continue
        }
        when (mood) {
            PersonaMood.CONTENT, PersonaMood.IDLE -> {
                val cut = if (mood == PersonaMood.CONTENT) 0.3f else 0.22f
                drawPath(crescentPath(c, r * 0.98f, open, cut - 0.06f), p.glow.copy(alpha = 0.6f))
                drawPath(crescentPath(c, r, open, cut), p.eye)
            }
            PersonaMood.CURIOUS, PersonaMood.WORRIED -> {
                val er = if (mood == PersonaMood.WORRIED) r * 0.84f else r
                drawCircle(p.eye, radius = er, center = c)
                val pupil = er * (if (mood == PersonaMood.WORRIED) 0.5f else 0.7f)
                val pc = c + Offset(gaze.x * (er - pupil) * 0.8f, gaze.y * (er - pupil) * 0.8f + er * 0.06f)
                drawCircle(p.inkLow, radius = pupil, center = pc)
                drawCircle(p.glow.copy(alpha = 0.7f), radius = pupil * 0.35f, center = pc + Offset(pupil * 0.25f, pupil * 0.3f))
                drawCircle(Color.White, radius = er * 0.16f, center = pc + Offset(-pupil * 0.4f, -pupil * 0.4f))
            }
            PersonaMood.SLEEPY -> drawPath(crescentPath(c, r, Offset(0f, -1f), 0.42f), p.eye)
            PersonaMood.FOCUSED -> {
                val bowl = Path().apply {
                    op(circle(c, r * 0.95f), Path().apply { addRect(Rect(c.x - r, c.y - r, c.x + r, c.y - r * 0.1f)) }, PathOperation.Difference)
                }
                val lidded = Path().apply { op(bowl, circle(c + Offset(0f, -r * 0.2f), r * 0.68f), PathOperation.Difference) }
                drawPath(lidded, p.eye)
            }
        }
    }
}

private fun DrawScope.sweat(p: MascotPalette) {
    val x = 52f
    val y = 22f
    val drop = Path().apply {
        moveTo(x, y - 3.2f)
        cubicTo(x + 0.6f, y - 1.6f, x + 1.9f, y - 0.4f, x + 1.9f, y + 0.9f)
        cubicTo(x + 1.9f, y + 2.1f, x + 1f, y + 2.8f, x, y + 2.8f)
        cubicTo(x - 1f, y + 2.8f, x - 1.9f, y + 2.1f, x - 1.9f, y + 0.9f)
        cubicTo(x - 1.9f, y - 0.4f, x - 0.6f, y - 1.6f, x, y - 3.2f)
        close()
    }
    drawPath(drop, Brush.verticalGradient(listOf(Color.White, p.sheen), startY = y - 3.2f, endY = y + 2.8f))
}

private fun DrawScope.snore(p: MascotPalette, breath: Float) {
    val a = 0.3f + 0.6f * breath
    val x = 54f
    val y = 14f - 2.5f * breath
    val z = Path().apply {
        moveTo(x, y); lineTo(x + 3f, y); lineTo(x, y + 3f); lineTo(x + 3f, y + 3f)
    }
    drawPath(z, p.sheen.copy(alpha = a), style = Stroke(width = 0.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
