package com.elvyn.core.designsystem.mascot

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * How near each part of a picture of Coco is, on a grid of [CELLS] by [CELLS] cells with one byte a corner. When the
 * phone tilts, near parts such as the fringe move further than far ones such as the neck. The picture is bent and not
 * cut into layers, so there is never a gap, and a face bends exactly like the head under it.
 */
internal class CocoRelief(private val corners: ByteArray) {
    init {
        require(corners.size == (CELLS + 1) * (CELLS + 1)) { "${corners.size} corners" }
    }

    /** From -1, far, to 1, near. 0 stands still. [x] and [y] go from 0 to 1 over the picture. */
    fun near(x: Float, y: Float): Float {
        val across = (x * CELLS).coerceIn(0f, CELLS.toFloat())
        val down = (y * CELLS).coerceIn(0f, CELLS.toFloat())
        val column = across.toInt().coerceAtMost(CELLS - 1)
        val row = down.toInt().coerceAtMost(CELLS - 1)
        val top = mix(corner(column, row), corner(column + 1, row), across - column)
        val bottom = mix(corner(column, row + 1), corner(column + 1, row + 1), across - column)
        return mix(top, bottom, down - row)
    }

    private fun corner(column: Int, row: Int) = corners[row * (CELLS + 1) + column] / 127f

    private fun mix(a: Float, b: Float, share: Float) = a + (b - a) * share

    companion object {
        const val CELLS = 32

        /** How far the nearest part moves at the end of the tilt, as a part of the longer side of the picture. */
        const val REACH = 0.042f

        /** Nodding looks stronger than turning, so it gets less. */
        const val NOD = 0.75f
    }
}

/** The corners of one picture, or of the part of it that a face covers, moved to where a tilt puts them. */
internal class CocoSheet(
    relief: CocoRelief,
    val across: Int = CocoRelief.CELLS,
    val down: Int = CocoRelief.CELLS,
    left: Float = 0f,
    top: Float = 0f,
    width: Float = 1f,
    height: Float = 1f,
) {
    private val near = FloatArray((across + 1) * (down + 1)) {
        relief.near(left + width * (it % (across + 1)) / across, top + height * (it / (across + 1)) / down)
    }

    /** x and y of every corner, row by row. The array is used again for the next frame. */
    val corners = FloatArray(near.size * 2)

    /** [whole] is the longer side of the whole picture on the screen, also when this sheet is only a part of it. */
    fun place(at: Offset, size: Size, whole: Float, tilt: Offset) {
        val reachX = tilt.x * CocoRelief.REACH * whole
        val reachY = tilt.y * CocoRelief.REACH * CocoRelief.NOD * whole
        for (i in near.indices) {
            corners[2 * i] = at.x + size.width * (i % (across + 1)) / across + reachX * near[i]
            corners[2 * i + 1] = at.y + size.height * (i / (across + 1)) / down + reachY * near[i]
        }
    }
}

/**
 * Turns the pull of the earth into a tilt from -1 to 1 each way. However the phone is held, that is soon the middle, so
 * Coco looks straight ahead in bed as well as at a desk.
 */
internal class TiltSense {
    private var middleX = 0f
    private var middleY = 0f
    private var middleZ = 0f
    private var started = false

    /**
     * [x], [y] and [z] are what the sensor says, with x to the right and y to the top of what is on the screen. [seconds]
     * is the time since the last call.
     */
    fun tilt(x: Float, y: Float, z: Float, seconds: Float): Offset {
        val length = sqrt(x * x + y * y + z * z)
        if (length < 1f) return Offset.Zero // falling, so there is no down
        val gx = x / length
        val gy = y / length
        val gz = z / length
        if (!started) {
            started = true
            middleX = gx
            middleY = gy
            middleZ = gz
        }
        // The near side goes to the edge that is lowered. The product also works with the phone flat on a table.
        val tilt = Offset(soft((middleX - gx) / FULL), soft((gy * middleZ - gz * middleY) / FULL))
        val share = 1f - exp(-seconds.coerceIn(0f, 1f) / SETTLE_SECONDS)
        middleX += (gx - middleX) * share
        middleY += (gy - middleY) * share
        middleZ += (gz - middleZ) * share
        return tilt
    }

    /** Nearly the same for small values, and never more than 1. */
    private fun soft(value: Float) = value / sqrt(1f + value * value)

    companion object {
        /** The sine of about 12 degrees. A turn of the hand by that much shows most of the effect. */
        const val FULL = 0.21f
        const val SETTLE_SECONDS = 5f

        /** The part of the way to [goal] that is done after [seconds]. */
        fun follow(from: Offset, goal: Offset, seconds: Float): Offset = from + (goal - from) * (1f - exp(-seconds / 0.11f))

        fun near(a: Offset, b: Offset, by: Float) = max(abs(a.x - b.x), abs(a.y - b.y)) < by
    }
}
