package com.elvyn.core.models

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.ExtraFile
import com.elvyn.core.common.PictureParts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PictureInstallerTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun part(id: String, size: Long) = ExtraFile(id, "maker/$id", "https://example.com/$id", size, "0")
    private val parts = PictureParts(part("words", 30), part("letters", 10), part("painter", 50), part("checker", 10))
    private val into by lazy { PictureFiles(File(temporary.root, "words.gguf"), File(temporary.root, "painter.gguf")) }
    private val downloads by lazy { temporary.newFolder("downloads") }
    private val fetched = mutableListOf<String>()

    private fun installer(free: Long = Long.MAX_VALUE, lost: String? = null, prepare: PicturePreparer = PicturePreparer { words, letters, painter, checker, to ->
        assertEquals(listOf(30L, 10L, 50L, 10L), listOf(words, letters, painter, checker).map { it.length() })
        to.words.writeText("w")
        to.painter.writeText("p")
        null
    }) = PictureInstaller(
        folder = downloads,
        into = into,
        freeBytes = { free },
        headroomBytes = 0L,
        fetch = { file, part, onBytes ->
            fetched += file.id
            if (file.id == lost) ElvynResult.Err(ElvynError.NetworkError("lost")) else {
                part.writeBytes(ByteArray(file.expectedSizeBytes.toInt()))
                onBytes(file.expectedSizeBytes)
                ElvynResult.Ok(Unit)
            }
        },
        prepare = prepare,
    )

    @Test
    fun `all parts are counted together and are gone afterwards`() = runBlocking {
        val seen = mutableListOf<TransferProgress>()
        assertTrue(installer().install(parts) { seen += it }.isOk)
        assertTrue(into.isReady)
        assertEquals(emptyList<String>(), downloads.list()!!.toList())
        assertEquals(listOf(30L, 40L, 50L, 100L, 100L), seen.map { it.bytesTransferred })
        assertTrue(seen.all { it.totalBytes == 100L })
        assertEquals("PREPARING", seen.last().phase)
    }

    @Test
    fun `what was downloaded stays when the connection is lost`() = runBlocking {
        assertFalse(installer(lost = "painter").install(parts) {}.isOk)
        assertFalse(into.isReady)
        assertEquals(setOf("words.part", "letters.part", "checker.part"), downloads.list()!!.toSet())
    }

    @Test
    fun `files that cannot be prepared leave nothing half done`() = runBlocking {
        val result = installer { _, _, _, _, to -> to.words.writeText("half"); "damaged" }.install(parts) {}
        assertTrue((result as ElvynResult.Err).error.message.contains("damaged"))
        assertFalse(into.words.exists() || into.painter.exists())
    }

    @Test
    fun `a full phone is noticed before anything is downloaded`() = runBlocking {
        val result = installer(free = 380_000_099).install(parts) {}
        assertTrue((result as ElvynResult.Err).error is ElvynError.StorageFull)
        assertTrue(fetched.isEmpty())
        assertTrue(installer(free = 380_000_100).install(parts) {}.isOk)
    }

    @Test
    fun `removing also takes the parts of an unfinished download`() = runBlocking {
        installer(lost = "painter").install(parts) {}
        installer().discard(parts)
        assertEquals(0, downloads.list()!!.size)
    }

    @Test
    fun `a cancel at the last moment installs nothing and keeps the download`() = runBlocking {
        val installer = installer { _, _, _, _, to -> to.words.writeText("w"); to.painter.writeText("p"); throw CancellationException() }
        assertTrue(runCatching { installer.install(parts) {} }.exceptionOrNull() is CancellationException)
        assertFalse(into.isReady)
        assertEquals(4, downloads.list()!!.size)
    }
}
