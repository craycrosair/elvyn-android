package com.elvyn.core.designsystem.mascot

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CocoReliefTest {
    private val folder = generateSequence(File("").absoluteFile) { it.parentFile }
        .flatMap { sequenceOf(File(it, "src/main/res/raw"), File(it, "core/designsystem/src/main/res/raw")) }
        .first { File(it, "coco_depth_head").exists() }
    private val shapes = mapOf("head" to 1f, "waving" to 331f / 640f, "reading" to 383f / 640f, "asleep" to 473f / 640f, "thumbs" to 289f / 640f)
    private val ends = listOf(Offset(-1f, -1f), Offset(-1f, 0f), Offset(-1f, 1f), Offset(0f, -1f), Offset(0f, 1f), Offset(1f, -1f), Offset(1f, 0f), Offset(1f, 1f))

    private fun relief(name: String) = CocoRelief(File(folder, "coco_depth_$name").readBytes())

    @Test
    fun `without a tilt every picture is as it was drawn`() {
        for ((name, width) in shapes) {
            val sheet = CocoSheet(relief(name)).apply { place(Offset(3f, 5f), Size(500f * width, 500f), 500f, Offset.Zero) }
            for (row in 0..sheet.down) for (column in 0..sheet.across) {
                val at = 2 * (row * (sheet.across + 1) + column)
                assertEquals(name, 3f + 500f * width * column / sheet.across, sheet.corners[at], 0.001f)
                assertEquals(name, 5f + 500f * row / sheet.down, sheet.corners[at + 1], 0.001f)
            }
        }
    }

    @Test
    fun `at no end of the tilt does a picture fold over itself or tear`() {
        for ((name, width) in shapes) for (end in ends) {
            val sheet = CocoSheet(relief(name)).apply { place(Offset.Zero, Size(500f * width, 500f), 500f, end) }
            fun x(column: Int, row: Int) = sheet.corners[2 * (row * (sheet.across + 1) + column)]
            fun y(column: Int, row: Int) = sheet.corners[2 * (row * (sheet.across + 1) + column) + 1]
            for (row in 0..sheet.down) for (column in 0..sheet.across) {
                if (column > 0) assertTrue("$name $end at $column, $row", x(column, row) > x(column - 1, row))
                if (row > 0) assertTrue("$name $end at $column, $row", y(column, row) > y(column, row - 1))
            }
        }
    }

    @Test
    fun `Coco stands still at the bottom and the fringe moves the most`() {
        for (name in shapes.keys) for (step in 0..10) assertEquals(name, 0f, relief(name).near(step / 10f, 1f), 0.01f)
        val head = relief("head")
        val fringe = head.near(0.46f, 0.36f)
        val mouth = head.near(0.51f, 0.72f)
        val hoodie = head.near(0.5f, 0.95f)
        assertTrue("fringe $fringe, mouth $mouth, hoodie $hoodie", fringe > mouth && mouth > hoodie)
    }

    @Test
    fun `a mood stays on its place in the face at every end of the tilt`() {
        val head = CocoSheet(relief("head"))
        val part = CocoSheet(
            relief("head"), 14, 10,
            CocoMotion.FACE_X / CocoMotion.HEAD, CocoMotion.FACE_Y / CocoMotion.HEAD,
            CocoMotion.FACE_WIDTH / CocoMotion.HEAD, CocoMotion.FACE_HEIGHT / CocoMotion.HEAD,
        )
        for (end in ends) {
            head.place(Offset.Zero, Size(CocoMotion.HEAD, CocoMotion.HEAD), CocoMotion.HEAD, end)
            part.place(Offset(CocoMotion.FACE_X, CocoMotion.FACE_Y), Size(CocoMotion.FACE_WIDTH, CocoMotion.FACE_HEIGHT), CocoMotion.HEAD, end)
            for (row in 0..part.down) for (column in 0..part.across) {
                val x = CocoMotion.FACE_X + CocoMotion.FACE_WIDTH * column / part.across
                val y = CocoMotion.FACE_Y + CocoMotion.FACE_HEIGHT * row / part.down
                val at = 2 * (row * (part.across + 1) + column)
                // Where the head's own grid puts the same point.
                val cell = CocoMotion.HEAD / CocoRelief.CELLS
                val c = (x / cell).toInt().coerceAtMost(CocoRelief.CELLS - 1)
                val r = (y / cell).toInt().coerceAtMost(CocoRelief.CELLS - 1)
                for (axis in 0..1) {
                    fun corner(column: Int, row: Int) = head.corners[2 * (row * (CocoRelief.CELLS + 1) + column) + axis]
                    val u = x / cell - c
                    val v = y / cell - r
                    val there = (corner(c, r) * (1 - u) + corner(c + 1, r) * u) * (1 - v) + (corner(c, r + 1) * (1 - u) + corner(c + 1, r + 1) * u) * v
                    assertTrue("$end: ${abs(there - part.corners[at + axis])}", abs(there - part.corners[at + axis]) < 0.1f)
                }
            }
        }
    }

    @Test
    fun `the way a phone is held is the middle`() {
        for ((x, y, z) in listOf(Triple(0f, 9.81f, 0f), Triple(0f, 0f, 9.81f), Triple(0f, 6.9f, 6.9f), Triple(9.81f, 0f, 0f))) {
            val sense = TiltSense()
            repeat(20) { assertEquals(Offset.Zero, sense.tilt(x, y, z, 0.05f)) }
        }
    }

    @Test
    fun `the near side goes to the edge that is lowered`() {
        fun after(x: Float, y: Float, z: Float) = TiltSense().run { tilt(0f, 6.9f, 6.9f, 0f); tilt(x, y, z, 0.05f) }
        val right = after(-3f, 6.6f, 6.6f)
        val left = after(3f, 6.6f, 6.6f)
        assertTrue("$right", right.x > 0.6f && abs(right.y) < 0.05f)
        assertEquals(-right.x, left.x, 0.001f)
        assertTrue("the top edge goes down", after(0f, 4f, 8.9f).y < -0.5f)
        assertTrue("the top edge comes up", after(0f, 8.9f, 4f).y > 0.5f)
    }

    @Test
    fun `a tilt is never more than its end, and a new way to hold the phone becomes the middle`() {
        val sense = TiltSense()
        sense.tilt(0f, 9.81f, 0f, 0f)
        for (x in -100..100) assertTrue(abs(TiltSense().run { tilt(0f, 9.81f, 0f, 0f); tilt(x.toFloat(), 3f, 0f, 0f) }.x) <= 1f)
        var last = Offset.Zero
        repeat(20 * 30) { last = sense.tilt(-4f, 8.9f, 0f, 0.05f) }
        assertTrue("$last", TiltSense.near(last, Offset.Zero, 0.02f))
        assertEquals("a falling phone has no down", Offset.Zero, sense.tilt(0f, 0.1f, 0f, 0.05f))
    }

    @Test
    fun `the head follows smoothly and arrives`() {
        var now = Offset.Zero
        val goal = Offset(1f, -1f)
        var before = 0f
        repeat(120) {
            now = TiltSense.follow(now, goal, 1f / 60f)
            assertTrue(now.x in before..1f && now.x - before < 0.15f)
            before = now.x
        }
        assertTrue(TiltSense.near(now, goal, 0.002f))
    }
}
