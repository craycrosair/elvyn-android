package com.elvyn.core.designsystem.mascot

import android.graphics.Paint
import androidx.annotation.RawRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import kotlin.math.roundToInt

private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

@Composable
internal fun rememberRelief(@RawRes id: Int): CocoRelief {
    val resources = LocalContext.current.resources
    return remember(resources, id) { CocoRelief(resources.openRawResource(id).use { it.readBytes() }) }
}

/** Draws [image] with its corners where [sheet] has them. */
internal fun DrawScope.bent(image: ImageBitmap, sheet: CocoSheet, alpha: Float = 1f) {
    if (alpha <= 0f) return
    paint.alpha = (alpha.coerceAtMost(1f) * 255f).roundToInt()
    drawContext.canvas.nativeCanvas.drawBitmapMesh(image.asAndroidBitmap(), sheet.across, sheet.down, sheet.corners, 0, null, 0, paint)
}
