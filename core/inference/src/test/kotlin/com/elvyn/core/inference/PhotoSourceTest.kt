package com.elvyn.core.inference

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PhotoSourceTest {
    private val read = mutableListOf<String>()
    private var status = 0
    private val native = object : NativePhotos {
        override fun knows(photoId: String) = photoId in read
        override fun read(photoId: String, reader: File, pixels: PhotoPixels): Int = status.also { if (it == 0) read += photoId }
        override fun lastError() = "The photo reader does not fit this model."
    }
    private val source = object : PhotoSource {
        override fun pixels(photoId: String) = if (photoId == "gone") null else PhotoPixels(ByteArray(3), 1, 1)
        override fun readerFor(modelId: String): ElvynResult<File> =
            if (modelId == "sees") ElvynResult.Ok(File("reader")) else ElvynResult.Err(ElvynError.NotFound("Photo reader", modelId))
    }

    private fun run(vararg ids: String, model: String = "sees", stopped: () -> Boolean = { false }) = readPhotos(ids.toList(), model, source, native, stopped)

    @Test
    fun everyPhotoIsReadOnce() {
        assertNull(run("a", "b", "a"))
        assertNull("the next message needs nothing new", run("a", "b", "c"))
        assertEquals(listOf("a", "b", "c"), read)
    }

    @Test
    fun aPromptWithoutPhotosNeedsNoReader() {
        assertNull(run(model = "blind"))
        assertNull(readPhotos(emptyList(), "blind", null, native) { false })
    }

    @Test
    fun whatCannotBeReadIsAnErrorAndNotAReplyWithoutThePhoto() {
        assertTrue(run("a", model = "blind") is ElvynError.NotFound)
        assertTrue(run("gone") is ElvynError.NotFound)
        assertTrue(readPhotos(listOf("a"), "sees", null, native) { false } is ElvynError.Validation)
        status = 6
        assertEquals("The photo reader does not fit this model.", run("a")?.message)
    }

    @Test
    fun stopEndsBetweenTwoPhotosAndKeepsWhatWasRead() {
        assertTrue(run("a", "b", stopped = { read.isNotEmpty() }) is ElvynError.Cancelled)
        assertEquals(listOf("a"), read)
    }
}
