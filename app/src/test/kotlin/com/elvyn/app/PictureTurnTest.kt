package com.elvyn.app

import com.elvyn.core.inference.PhotoPixels
import com.elvyn.core.inference.PictureResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureTurnTest {
    init { TestTexts.useEnglish() }

    private val asked = mutableListOf<String>()
    private val translated = mutableListOf<String>()
    private val done = PictureResult.Done(PhotoPixels(ByteArray(3), 1, 1))

    private fun turn(wish: String, result: PictureResult = done, english: String? = null, goOn: Boolean = true) = runBlocking {
        pictureOf(wish, { _, _ -> goOn }, { translated += it; english }, { asked += it; result }, { byteArrayOf(7) })
    }

    @Test
    fun `an English wish goes to the picture model as it is`() {
        val made = turn("a fox")
        assertArrayEquals(byteArrayOf(7), made.jpeg)
        assertEquals("Here is your picture: a fox", made.text)
        assertEquals(listOf("a fox"), asked)
        assertTrue(translated.isEmpty())
    }

    @Test
    fun `a wish in another script is translated, and the reply names both`() {
        assertEquals("Here is your picture: एक लोमड़ी\n\nCoco understood: a fox", turn("एक लोमड़ी", english = "a fox").text)
        assertEquals(listOf("a fox"), asked)
        assertTrue(turn("एक लोमड़ी", english = null).text.contains("only English"))
        assertEquals("Without a translation nothing is made", 1, asked.size)
    }

    @Test
    fun `a sexual wish is not made, in any language`() {
        assertNull(turn("a nude man").jpeg)
        assertNull(turn("एक आदमी", english = "a naked man").jpeg)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `every other end says what happened and what can be done`() {
        val said = listOf(PictureResult.TooHot, PictureResult.NotFitting, PictureResult.NoMemory, PictureResult.Failed("file missing")).map { turn("a fox", it) }
        assertTrue(said.all { it.jpeg == null && !it.stopped && it.text.isNotBlank() })
        assertEquals(4, said.map { it.text }.toSet().size)
        assertTrue(said.last().text.contains("file missing"))
        assertTrue(turn("a fox", PictureResult.Stopped).stopped)
    }

    @Test
    fun `a stop before the picture begins makes none`() {
        assertTrue(turn("a fox", goOn = false).stopped)
        assertTrue(turn("एक लोमड़ी", english = null, goOn = false).stopped)
        assertTrue(asked.isEmpty())
    }
}
