package com.elvyn.core.documents

import com.elvyn.core.common.DocumentParseStatus
import com.elvyn.core.common.IdGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentParserTest {
    @Test
    fun parsesMarkdownWithHeadingProvenanceAndChunksOverlap() {
        val parser = LocalDocumentParser()
        val md = """
            # Architecture
            ELVYN runs locally using CPU ARM64 inference and SQLCipher encrypted storage.
            # Security
            All retrieved documents are fenced as untrusted data so prompt injection cannot execute tools.
        """.trimIndent()
        val res = parser.parseBytes(md.toByteArray(), "notes.md", "text/markdown", "proj_1")
        assertEquals(DocumentParseStatus.OK, res.record.parseStatus)
        assertTrue(res.chunks.any { it.sectionTitle == "Architecture" })
        assertTrue(res.chunks.any { it.sectionTitle == "Security" })
    }

    @Test
    fun rejectsEmptyUnsupportedAndMalformedFilesHonestly() {
        val parser = LocalDocumentParser()
        assertEquals(DocumentParseStatus.EMPTY, parser.parseBytes(ByteArray(0), "empty.txt", "text/plain", null).record.parseStatus)
        assertEquals(DocumentParseStatus.UNSUPPORTED_FORMAT, parser.parseBytes(byteArrayOf(1, 2, 3), "bin.xyz", "application/octet-stream", null).record.parseStatus)
        assertEquals(DocumentParseStatus.MALFORMED, parser.parseBytes("not a docx".toByteArray(), "bad.docx", "application/octet-stream", null).record.parseStatus)
    }

    /** AUD-012: both errors come from small files made for it, and both used to close the app. */
    @Test
    fun aFileThatExhaustsTheStackOrTheMemoryIsReportedNotThrown() {
        for ((error, status) in listOf(StackOverflowError() to DocumentParseStatus.MALFORMED, OutOfMemoryError() to DocumentParseStatus.TOO_LARGE)) {
            var thrown = false
            val ids = object : IdGenerator {
                override fun newId(prefix: String): String {
                    if (thrown) return "doc_1"
                    thrown = true
                    throw error
                }
            }
            val res = LocalDocumentParser(idGenerator = ids).parseBytes("text".toByteArray(), "a.txt", "text/plain", null)
            assertEquals(status, res.record.parseStatus)
            assertTrue(res.chunks.isEmpty())
        }
    }
}
