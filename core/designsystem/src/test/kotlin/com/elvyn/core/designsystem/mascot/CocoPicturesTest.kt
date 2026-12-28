package com.elvyn.core.designsystem.mascot

import com.elvyn.core.common.PersonaMood
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CocoPicturesTest {
    private val folder = generateSequence(File("").absoluteFile) { it.parentFile }
        .flatMap { sequenceOf(File(it, "src/main/res/drawable-nodpi"), File(it, "core/designsystem/src/main/res/drawable-nodpi")) }
        .first { File(it, "coco_head.webp").exists() }
    private val pictures = folder.listFiles()!!.filter { it.extension == "webp" }.associateBy { it.nameWithoutExtension }

    /** The parts of a WebP file, by their four letters. */
    private fun parts(file: File): Map<String, ByteBuffer> {
        val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val found = mutableMapOf<String, ByteBuffer>()
        var at = 12
        while (at + 8 <= bytes.limit()) {
            val name = String(ByteArray(4) { bytes.get(at + it) }, Charsets.US_ASCII)
            val length = bytes.getInt(at + 4)
            found[name] = ByteBuffer.wrap(bytes.array().copyOfRange(at + 8, at + 8 + length)).order(ByteOrder.LITTLE_ENDIAN)
            at += 8 + length + (length and 1)
        }
        return found
    }

    private fun size(name: String): Pair<Int, Int> {
        val head = parts(pictures.getValue(name)).getValue("VP8X")
        fun three(at: Int) = (0..2).sumOf { (head.get(at + it).toInt() and 0xFF) shl (8 * it) }
        return three(4) + 1 to three(7) + 1
    }

    @Test
    fun `every mood but the calm one has a face of its own`() {
        assertNull(CocoMotion.faceOf(PersonaMood.IDLE))
        val faces = (PersonaMood.entries - PersonaMood.IDLE).map { assertNotNull(it.name, CocoMotion.faceOf(it)); CocoMotion.faceOf(it) }
        assertEquals(faces.size, faces.toSet().size)
    }

    @Test
    fun `the faces fit the place that the head has for them`() {
        assertEquals(CocoMotion.HEAD.toInt() to CocoMotion.HEAD.toInt(), size("coco_head"))
        val faces = pictures.keys.filter { it.startsWith("coco_face_") }
        assertEquals("one for each mood but the calm one, and the closed eyes", PersonaMood.entries.size, faces.size)
        for (face in faces) assertEquals(face, CocoMotion.FACE_WIDTH.toInt() to CocoMotion.FACE_HEIGHT.toInt(), size(face))
    }

    @Test
    fun `the poses are drawn in their own proportions`() {
        val files = mapOf(CocoPose.WAVING to "coco_waving", CocoPose.READING to "coco_reading", CocoPose.ASLEEP to "coco_asleep", CocoPose.THUMBS_UP to "coco_thumbs")
        for (pose in CocoPose.entries) {
            val (width, height) = size(files.getValue(pose))
            assertEquals(pose.name, width.toFloat() / height, pose.width, 0.0001f)
        }
    }

    @Test
    fun `the pictures carry nothing about where they come from`() {
        for ((name, file) in pictures) assertEquals(name, emptySet<String>(), parts(file).keys - setOf("VP8X", "ALPH", "VP8 "))
    }

    @Test
    fun `the pictures stay small`() {
        val sum = pictures.values.sumOf { it.length() }
        assertTrue("$sum bytes", sum < 400_000)
    }

    @Test
    fun `a mood changes without a gap`() {
        assertEquals(1f, CocoMotion.oldFace(0f, toCalm = false), 0f)
        assertEquals(0f, CocoMotion.newFace(0f), 0f)
        assertEquals(0f, CocoMotion.oldFace(1f, toCalm = false), 0f)
        assertEquals(1f, CocoMotion.newFace(1f), 0f)
        assertEquals(0f, CocoMotion.oldFace(1f, toCalm = true), 0f)
        for (step in 0..20) {
            val p = step / 20f
            assertTrue("one of the two covers the calm face at $p", CocoMotion.oldFace(p, toCalm = false) == 1f || CocoMotion.newFace(p) == 1f)
        }
    }

    @Test
    fun `small places read a small picture that is still large enough`() {
        assertEquals(1, CocoMotion.sampleSize(576, 532))
        assertEquals(4, CocoMotion.sampleSize(576, 116))
        assertEquals(1, CocoMotion.sampleSize(576, 0))
        for (wanted in 1..700) assertTrue(576 / CocoMotion.sampleSize(576, wanted) >= minOf(wanted, 576))
    }
}
