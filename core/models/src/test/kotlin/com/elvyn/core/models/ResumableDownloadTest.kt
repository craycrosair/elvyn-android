package com.elvyn.core.models

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import kotlin.concurrent.thread
import kotlin.random.Random

/** AUD-023, against a small HTTP server on this machine. */
class ResumableDownloadTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val content = Random(7).nextBytes(3_000_000)
    private val ranges = mutableListOf<String?>()
    private lateinit var part: File
    private val marker get() = ResumableDownload.markerOf(part)

    /** What the server does with a request; tests replace it. */
    private var answer: (Exchange) -> Unit = { serve(it, content, "\"v1\"") }

    private class Exchange(val range: String?, private val socket: Socket) {
        fun respond(status: Int, vararg headers: Pair<String, Any?>, body: ByteArray = ByteArray(0)) {
            val head = headers.filter { it.second != null }.joinToString("") { "${it.first}: ${it.second}\r\n" }
            socket.getOutputStream().apply {
                write("HTTP/1.1 $status X\r\n${head}Connection: close\r\n\r\n".toByteArray())
                write(body)
                flush()
            }
        }
    }

    @Before
    fun start() {
        part = File(temp.root, "link-x.part")
        thread(isDaemon = true) {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        val lines = generateSequence(socket.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
                        val range = lines.firstOrNull { it.startsWith("Range:", ignoreCase = true) }?.substringAfter(':')?.trim()
                        ranges += range
                        answer(Exchange(range, socket))
                    }
                } catch (_: java.io.IOException) {
                    // The client went away or the server was closed.
                }
            }
        }
    }

    @After
    fun stop() = server.close()

    /** With [cutAfter] the connection ends in the middle of the file. */
    private fun serve(ex: Exchange, file: ByteArray, etag: String?, cutAfter: Int = file.size) {
        val from = ex.range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        if (from >= file.size) return ex.respond(416, "Content-Range" to "bytes */${file.size}", "Content-Length" to 0)
        ex.respond(
            if (from > 0) 206 else 200,
            "ETag" to etag,
            "Content-Length" to file.size - from,
            "Content-Range" to if (from > 0) "bytes $from-${file.size - 1}/${file.size}" else null,
            body = file.copyOfRange(from, cutAfter),
        )
    }

    private fun fetch(size: Long = 0, digest: Boolean = false, free: Long = Long.MAX_VALUE / 2, max: Long = 1L shl 30, refuse: (File) -> ElvynError? = { null }): ElvynResult<Unit> {
        val download = ResumableDownload(
            part = part,
            open = { url, _, from ->
                ElvynResult.catching {
                    (URL(url).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        if (from > 0) setRequestProperty("Range", "bytes=$from-")
                    }
                }
            },
            freeBytes = { free },
            headroomBytes = 1000,
            maxBytes = max,
            refuse = refuse,
        )
        return runBlocking {
            try {
                download.fetch("http://${server.inetAddress.hostAddress}:${server.localPort}/model.gguf", size, digest) { _, _ -> }
            } catch (e: java.io.IOException) {
                ElvynResult.Err(ElvynError.NetworkError(e.message.orEmpty()))
            }
        }
    }

    @Test
    fun aDownloadThatEndsEarlyIsAnErrorAndContinuesNextTime() {
        answer = { serve(it, content, "\"v1\"", cutAfter = 1_000_000) }
        assertTrue(fetch().isErr)
        assertTrue(part.length() in 1..1_000_000)

        val kept = part.length()
        answer = { serve(it, content, "\"v1\"") }
        assertTrue(fetch().isOk)
        assertArrayEquals(content, part.readBytes())
        assertEquals(listOf(null, "bytes=$kept-"), ranges)
    }

    /** Two halves of different files used to be joined and reported as a finished model. */
    @Test
    fun aFileThatChangedOnTheServerStartsOver() {
        answer = { serve(it, content, "\"v1\"", cutAfter = 1_000_000) }
        fetch()
        val changed = Random(8).nextBytes(2_500_000)
        answer = { serve(it, changed, "\"v2\"") }
        assertTrue(fetch().isOk)
        assertArrayEquals(changed, part.readBytes())
    }

    @Test
    fun withoutProofADownloadStartsOverAndWithADigestItContinues() {
        for ((digest, etag) in listOf(false to null, false to "W/\"weak\"", true to null)) {
            part.delete(); marker.delete(); ranges.clear()
            answer = { serve(it, content, etag, cutAfter = 1_000_000) }
            fetch(digest = digest)
            assertEquals(digest, marker.exists())
            val kept = part.length()
            answer = { serve(it, content, etag) }
            assertTrue(fetch(digest = digest).isOk)
            assertArrayEquals(content, part.readBytes())
            assertEquals("$etag", listOf(null, if (digest) "bytes=$kept-" else null), ranges)
        }
    }

    @Test
    fun aFullPartIsNotDownloadedAgain() {
        part.writeBytes(content); marker.writeText("digest")
        assertTrue(fetch(size = content.size.toLong(), digest = true).isOk)
        assertTrue(ranges.isEmpty())
        assertTrue(fetch(digest = true).isOk) // size unknown: the server says that nothing is missing
        assertArrayEquals(content, part.readBytes())
        assertEquals(1, ranges.size)
    }

    @Test
    fun aFileThatDoesNotFitIsRefusedBeforeItIsWritten() {
        assertTrue(fetch(free = 3_000_500).errorOrNull() is ElvynError.StorageFull)
        assertTrue(fetch(max = 1_000_000).errorOrNull() is ElvynError.Validation)
        assertFalse(part.exists())
        assertTrue(fetch(free = 3_001_000).isOk)
    }

    @Test
    fun redirectsAreFollowedAFewTimesOnly() {
        var hops = 2
        answer = { ex ->
            if (hops-- > 0) ex.respond(302, "Location" to "/next", "Content-Length" to 0) else serve(ex, content, null)
        }
        assertTrue(fetch().isOk)
        hops = Int.MAX_VALUE
        assertTrue(fetch().errorOrNull() is ElvynError.NetworkError)
    }

    @Test
    fun startupDeletesOnlyWhatNothingCanUse() {
        val layout = ElvynStorageLayout(temp.newFolder("files")).apply { ensureDirectories() }
        val link = ElvynStorageLayout.linkPartName("https://example.org/a.gguf", "")
        val otherDigest = ElvynStorageLayout.linkPartName("https://example.org/a.gguf", "abc")
        assertFalse(link == otherDigest)
        val keep = listOf("qwen3-06b-q4km-Qwen3.gguf.part", link, "$link.resume").map { File(layout.downloadsDir, it) }
        val drop = listOf("mdl_1-a.gguf.part", otherDigest).map { File(layout.downloadsDir, it) } +
            listOf("mdl_2-b.gguf.part", "17-bad-header-c.gguf").map { File(layout.quarantineDir, it) }
        val model = File(layout.installedModelsDir, "mdl_3-d.gguf")
        (keep + drop + model).forEach { it.writeText("x") }

        assertEquals(drop.size, layout.removeUnusableTransfers())
        assertTrue((keep + model).all { it.exists() })
        assertTrue(drop.none { it.exists() })
    }

    @Test
    fun aUselessFileIsGivenUpAfterItsBeginning() {
        var looks = 0
        var seen = 0L
        val refused = fetch { looks++; seen = it.length(); ElvynError.UnsupportedArchitecture("bert") }
        assertTrue(refused.errorOrNull() is ElvynError.UnsupportedArchitecture)
        assertEquals(1, looks)
        assertTrue("after $seen bytes", seen in 1_048_576L until 2_000_000L)
        assertFalse(part.exists())
        assertFalse(marker.exists())

        looks = 0
        assertTrue(fetch { looks++; null }.isOk)
        assertEquals("looked once", 1, looks)
        assertArrayEquals(content, part.readBytes())
    }
}
