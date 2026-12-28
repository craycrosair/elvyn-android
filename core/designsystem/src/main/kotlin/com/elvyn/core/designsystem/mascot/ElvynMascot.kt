package com.elvyn.core.designsystem.mascot

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.elvyn.core.common.PersonaMood
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.R
import kotlin.random.Random
import kotlinx.coroutines.delay

private val DiscTop = Color(0xFF2E286E)
private val DiscBottom = Color(0xFF181634)
private val DiscEdge = Color(0xFF4A4296)

/**
 * Coco's head on a round plate, with the hair standing out over it. It shows [mood], breathes, blinks, moves the mouth
 * while a reply is read out, and leans towards the speaker while the microphone is on. Without [animate] it is a still
 * picture. A large head turns as the phone tilts, unless [tilt] is off. [look] turns it a little too, and every new value of [hop] is one jump. [description] is what a screen
 * reader says; without one the picture is only decoration.
 */
@Composable
fun ElvynMascot(
    mood: PersonaMood,
    modifier: Modifier = Modifier,
    size: Dp = 140.dp,
    look: Offset = Offset.Zero,
    hop: Int = 0,
    animate: Boolean = true,
    tilt: Boolean = animate,
    description: String? = null,
) {
    val zoom = if (size < 48.dp) 1.075f else 0.96f // a small head may fill its plate
    val headPx = with(LocalDensity.current) { size.toPx() } * zoom
    val faceShare = CocoMotion.FACE_WIDTH / CocoMotion.HEAD

    var from by remember { mutableStateOf(mood) }
    var to by remember { mutableStateOf(mood) }
    val change = remember { Animatable(1f) }
    LaunchedEffect(mood, animate) {
        if (mood != to) {
            change.snapTo(if (animate) 0f else 1f)
            from = to
            to = mood
        }
        if (animate) change.animateTo(1f, tween(240)) else change.snapTo(1f)
    }

    val head = rememberPicture(R.drawable.coco_head, headPx)
    val shut = rememberPicture(R.drawable.coco_face_shut, headPx, faceShare)
    val oldFace = CocoMotion.faceOf(from)?.let { rememberPicture(it, headPx, faceShare) }
    val newFace = CocoMotion.faceOf(to)?.let { rememberPicture(it, headPx, faceShare) }

    val turns = animate && tilt && size >= 96.dp // in a small head nobody would see it
    val turned = rememberCocoTilt(turns)
    val relief = rememberRelief(R.raw.coco_depth_head)
    val headSheet = remember(relief) { CocoSheet(relief) }
    val faceSheet = remember(relief) {
        CocoSheet(
            relief,
            across = 14,
            down = 10,
            left = CocoMotion.FACE_X / CocoMotion.HEAD,
            top = CocoMotion.FACE_Y / CocoMotion.HEAD,
            width = CocoMotion.FACE_WIDTH / CocoMotion.HEAD,
            height = CocoMotion.FACE_HEIGHT / CocoMotion.HEAD,
        )
    }

    val sway = rememberSwing(animate, 2200, "sway")
    val float = rememberSwing(animate, 1550, "float")
    val lean = animateFloatAsState(
        if (mood == PersonaMood.LISTENING) 6f else 0f,
        if (animate) spring(stiffness = Spring.StiffnessLow) else snap(),
        label = "lean",
    )
    val turn = animateFloatAsState(look.x * 4f, if (animate) spring(stiffness = Spring.StiffnessLow) else snap(), label = "turn")
    val ring = if (animate && mood == PersonaMood.LISTENING) {
        rememberInfiniteTransition("ring").animateFloat(0f, 1f, infiniteRepeatable(tween(1300, easing = LinearEasing)), "ring")
    } else {
        null
    }

    val lids = remember { Animatable(0f) }
    val mayBlink by rememberUpdatedState(CocoMotion.blinks(mood))
    LaunchedEffect(animate) {
        lids.snapTo(0f)
        while (animate) {
            delay(Random.nextLong(2400, 5600))
            repeat(if (Random.nextInt(5) == 0) 2 else 1) {
                if (mayBlink) {
                    lids.animateTo(1f, tween(70))
                    delay(40)
                }
                lids.animateTo(0f, tween(90))
            }
        }
    }

    // 1 is the open mouth of the picture. The reader's voice is not measured, so this only shows that Coco is speaking.
    val mouth = remember { Animatable(1f) }
    LaunchedEffect(mood, animate) {
        mouth.snapTo(1f)
        while (animate && mood == PersonaMood.SPEAKING) {
            mouth.animateTo(Random.nextFloat() * 0.35f, tween(Random.nextInt(70, 130)))
            mouth.animateTo(0.75f + Random.nextFloat() * 0.25f, tween(Random.nextInt(70, 150)))
            if (Random.nextInt(9) == 0) delay(180)
        }
    }

    val jump = remember { Animatable(0f) }
    LaunchedEffect(hop) {
        if (hop == 0 || !animate) return@LaunchedEffect
        jump.animateTo(1f, tween(130, easing = FastOutSlowInEasing))
        jump.animateTo(0f, spring(dampingRatio = 0.32f, stiffness = 380f))
    }

    val visible = remember { Path() }
    Canvas(
        modifier
            .size(size)
            .then(if (description == null) Modifier else Modifier.semantics { contentDescription = description })
            .turnsWithFinger(turned, turns),
    ) {
        val s = this.size.minDimension
        val radius = s * 0.43f
        val middle = Offset(this.size.width / 2f, s * 0.99f - radius)
        val plate = Rect(middle, radius)
        val line = (s * 0.012f).coerceAtLeast(0.75f * density)

        if (mood == PersonaMood.LISTENING) {
            val grown = ring?.value ?: 0.35f
            drawCircle(Elvyn.Accent.copy(alpha = 0.75f * (1f - grown)), radius * (1.02f + 0.16f * grown), middle, style = Stroke(line))
        }
        drawCircle(Brush.verticalGradient(listOf(DiscTop, DiscBottom), plate.top, plate.bottom), radius, middle)
        drawCircle(DiscEdge, radius, middle, style = Stroke(line))

        // The plate cuts Coco off below. Above its middle nothing is cut, so the hair stands out.
        visible.rewind()
        visible.addRect(Rect(-s * 0.3f, -s * 0.4f, this.size.width + s * 0.3f, middle.y))
        visible.addOval(plate)
        clipPath(visible) {
            val headSize = s * zoom
            val left = (this.size.width - headSize) / 2f + s * 0.02f
            val top = (s - headSize).coerceAtLeast(0f)
            val angle = 1.4f * (sway.value * 2f - 1f) * (if (animate) 1f else 0f) + lean.value + turn.value
            withTransform({
                translate(0f, -s * (0.008f * float.value + 0.06f * jump.value))
                rotate(angle, pivot = Offset(left + headSize / 2f, top + headSize * 0.86f))
            }) {
                val k = headSize / CocoMotion.HEAD
                val faceAt = Offset(left + CocoMotion.FACE_X * k, top + CocoMotion.FACE_Y * k)
                val faceSize = Size(CocoMotion.FACE_WIDTH * k, CocoMotion.FACE_HEIGHT * k)
                val p = change.value
                if (turns) {
                    headSheet.place(Offset(left, top), Size(headSize, headSize), headSize, turned.now)
                    faceSheet.place(faceAt, faceSize, headSize, turned.now)
                    bent(head, headSheet)
                } else {
                    picture(head, Offset(left, top), Size(headSize, headSize))
                }
                fun face(image: ImageBitmap, alpha: Float) = if (turns) bent(image, faceSheet, alpha) else picture(image, faceAt, faceSize, alpha)
                if (p < 1f && oldFace != null) face(oldFace, CocoMotion.oldFace(p, toCalm = newFace == null))
                if (newFace != null) face(newFace, CocoMotion.newFace(p) * mouth.value)
                face(shut, lids.value)
            }
        }
        // A cut along a path has hard steps. The edge of the plate lies over them.
        drawArc(DiscEdge, 0f, 180f, false, plate.topLeft, plate.size, style = Stroke(line))
    }
}
