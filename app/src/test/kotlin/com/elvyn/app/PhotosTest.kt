package com.elvyn.app

import com.elvyn.core.common.PromptTurn
import com.elvyn.core.models.ModeModel
import com.elvyn.core.models.ModelCatalog
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotosTest {
    @Test
    fun aPhotoIsMadeSmallerButNeverLargerAndKeepsItsShape() {
        assertEquals(1280 to 960, Photos.fit(4000, 3000))
        assertEquals(960 to 1280, Photos.fit(3000, 4000))
        assertEquals(640 to 480, Photos.fit(640, 480))
        assertEquals("a very long picture keeps one line", 1280 to 1, Photos.fit(20_000, 5))
    }

    @Test
    fun colorsReachTheModelInTheOrderRedGreenBlue() {
        assertArrayEquals(byteArrayOf(1, 2, 3, -1, 0, 127), Photos.toRgb(intArrayOf(0xFF010203.toInt(), 0x00FF007F)))
    }

    @Test
    fun aModelSeesOnlyWithItsReader() {
        val gemma = ModelCatalog.findById("gemma4-e2b-q4km")!!
        val reader = gemma.photoReader!!
        assertEquals(Sight.NeedsReader(gemma, reader), Sight.of(gemma, emptySet()))
        assertEquals(Sight.Ready, Sight.of(gemma, setOf(reader.id)))
        assertEquals(Sight.None, Sight.of(ModelCatalog.findById("granite41-3b-q4km"), setOf(reader.id)))
        assertEquals("a model that the user added", Sight.None, Sight.of(null, setOf(reader.id)))
        assertEquals("the mode's model decides, also before it is on the phone", gemma, Sight.answering(ModeModel.NeedsDownload(gemma), null))
    }

    @Test
    fun aModelThatCannotSeeIsToldSo() {
        val turns = listOf(PromptTurn("user", "What is this?", listOf("p1")), PromptTurn("assistant", "A cat.")).withoutPhotos()
        assertTrue(turns.all { it.photos.isEmpty() })
        assertEquals("(A photo was here. You cannot see it.)\nWhat is this?", turns[0].content)
        assertEquals("A cat.", turns[1].content)
    }

    @Test
    fun everyPhotoReaderHasAnAddressAtAFixedRevisionAndItsOwnId() {
        val readers = ModelCatalog.entries.mapNotNull { it.photoReader }
        assertTrue(readers.isNotEmpty())
        for (r in readers) {
            assertTrue(r.downloadUrl, Regex("https://huggingface\\.co/${Regex.escape(r.sourceRepo)}/resolve/[0-9a-f]{40}/[^/]+\\.gguf").matches(r.downloadUrl))
            assertTrue(r.expectedSha256.matches(Regex("[0-9a-f]{64}")))
        }
        assertEquals("one id is one file", readers.distinct().size, readers.map { it.id }.distinct().size)
    }
}
