package com.elvyn.core.designsystem.mascot

import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import androidx.annotation.RawRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.R
import kotlin.math.roundToInt

/** Coco from head to toe, for screens with room. [width] is for a height of 1. */
enum class CocoPose(@param:DrawableRes internal val picture: Int, @param:RawRes internal val depth: Int, internal val width: Float) {
    WAVING(R.drawable.coco_waving, R.raw.coco_depth_waving, 331f / 640f),
    READING(R.drawable.coco_reading, R.raw.coco_depth_reading, 383f / 640f),
    ASLEEP(R.drawable.coco_asleep, R.raw.coco_depth_asleep, 473f / 640f),
    THUMBS_UP(R.drawable.coco_thumbs, R.raw.coco_depth_thumbs, 289f / 640f),
}

/** Reads a picture about as large as it is shown. [fraction] is the part of [shownPx] that the picture takes. */
@Composable
internal fun rememberPicture(@DrawableRes id: Int, shownPx: Float, fraction: Float = 1f): ImageBitmap {
    val resources = LocalContext.current.resources
    val wanted = (shownPx * fraction).roundToInt()
    return remember(resources, id, wanted) {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
        BitmapFactory.decodeResource(resources, id, options)
        options.inSampleSize = CocoMotion.sampleSize(options.outWidth, wanted)
        options.inJustDecodeBounds = false
        BitmapFactory.decodeResource(resources, id, options).asImageBitmap()
    }
}

/** Goes from 0 to 1 and back for ever, or stays at 0. The value is read only while drawing, so nothing is composed again. */
@Composable
internal fun rememberSwing(moving: Boolean, millis: Int, label: String): State<Float> =
    if (moving) {
        rememberInfiniteTransition(label).animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(millis, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label,
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }

internal fun DrawScope.picture(image: ImageBitmap, at: Offset, size: Size, alpha: Float = 1f) {
    if (alpha <= 0f) return
    drawImage(
        image,
        dstOffset = IntOffset(at.x.roundToInt(), at.y.roundToInt()),
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
        alpha = alpha.coerceAtMost(1f),
    )
}

/**
 * [description] is what a screen reader says. Without one the picture is only decoration. With [tilt] Coco turns a
 * little as the phone does. Leave it out while a reply is written, because the model needs the phone more.
 */
@Composable
fun CocoFigure(
    pose: CocoPose,
    height: Dp,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    tilt: Boolean = animate,
    description: String? = null,
) {
    val image = rememberPicture(pose.picture, with(LocalDensity.current) { height.toPx() }, pose.width)
    val relief = rememberRelief(pose.depth)
    val sheet = remember(relief) { CocoSheet(relief) }
    val turned = rememberCocoTilt(animate && tilt)
    val breath = rememberSwing(animate, 2200, "breath")
    Canvas(
        modifier
            .size(height * pose.width, height)
            .then(if (description == null) Modifier else Modifier.semantics { contentDescription = description })
            .turnsWithFinger(turned, animate && tilt),
    ) {
        val feet = Offset(size.width / 2f, size.height)
        val glow = size.height * 0.62f
        val lean = turned.now
        val behind = center - lean * (size.height * 0.02f) // the light is behind Coco, so it goes the other way
        drawCircle(
            Brush.radialGradient(
                listOf(Elvyn.Brand.copy(alpha = 0.34f), Elvyn.Brand.copy(alpha = 0.10f), Color.Transparent),
                center = behind,
                radius = glow,
            ),
            radius = glow,
            center = behind,
        )
        withTransform({ scale(1f, 1f + 0.012f * breath.value, pivot = feet) }) {
            if (animate) {
                sheet.place(Offset.Zero, size, size.height, lean)
                bent(image, sheet)
            } else {
                picture(image, Offset.Zero, size)
            }
        }
    }
}
