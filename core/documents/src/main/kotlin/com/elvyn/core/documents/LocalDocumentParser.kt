package com.elvyn.core.documents

import android.content.Context
import com.elvyn.core.common.Clock
import com.elvyn.core.common.DocumentChunk
import com.elvyn.core.common.DocumentParseStatus
import com.elvyn.core.common.DocumentRecord
import com.elvyn.core.common.IdGenerator
import com.elvyn.core.common.SystemClock
import com.elvyn.core.common.UuidIdGenerator
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class ParsedSection(
    val pageNumber: Int?,
    val sectionTitle: String?,
    val text: String,
)

data class DocumentParseResult(
    val record: DocumentRecord,
    val chunks: List<DocumentChunk>,
)

/**
 * Pure-Kotlin chunker preserving page number, section title, and character offsets for citations.
 */
object DocumentChunker {
    fun chunkSections(
        documentId: String,
        projectId: String?,
        sections: List<ParsedSection>,
        maxChunkChars: Int = 1200,
        overlapChars: Int = 150,
    ): List<DocumentChunk> {
        val chunks = mutableListOf<DocumentChunk>()
        var chunkIdx = 0
        var globalOffset = 0
        for (sec in sections) {
            val text = sec.text.trim()
            if (text.isEmpty()) continue
            if (text.length <= maxChunkChars) {
                chunks += DocumentChunk(
                    id = "${documentId}_ch_${chunkIdx}",
                    documentId = documentId,
                    projectId = projectId,
                    chunkIndex = chunkIdx++,
                    pageNumber = sec.pageNumber,
                    sectionTitle = sec.sectionTitle,
                    charOffset = globalOffset,
                    content = text,
                )
                globalOffset += text.length + 1
                continue
            }
            var start = 0
            while (start < text.length) {
                var end = (start + maxChunkChars).coerceAtMost(text.length)
                if (end < text.length) {
                    val breakAt = text.lastIndexOf('\n', end).takeIf { it > start + maxChunkChars / 2 }
                        ?: text.lastIndexOf(' ', end).takeIf { it > start + maxChunkChars / 2 }
                    if (breakAt != null) end = breakAt
                }
                val slice = text.substring(start, end).trim()
                if (slice.isNotEmpty()) {
                    chunks += DocumentChunk(
                        id = "${documentId}_ch_${chunkIdx}",
                        documentId = documentId,
                        projectId = projectId,
                        chunkIndex = chunkIdx++,
                        pageNumber = sec.pageNumber,
                        sectionTitle = sec.sectionTitle,
                        charOffset = globalOffset + start,
                        content = slice,
                    )
                }
                if (end >= text.length) break
                start = (end - overlapChars).coerceAtLeast(start + 1)
            }
            globalOffset += text.length + 1
        }
        return chunks
    }

    /** Heading-aware Markdown section splitter. */
    fun splitMarkdown(text: String): List<ParsedSection> {
        val sections = mutableListOf<ParsedSection>()
        var currentTitle: String? = null
        val buf = StringBuilder()
        for (line in text.lineSequence()) {
            if (line.trimStart().startsWith("#")) {
                if (buf.isNotBlank()) {
                    sections += ParsedSection(null, currentTitle, buf.toString())
                    buf.clear()
                }
                currentTitle = line.trimStart('#', ' ').trim().take(120)
                buf.appendLine(line)
            } else {
                buf.appendLine(line)
            }
        }
        if (buf.isNotBlank()) {
            sections += ParsedSection(null, currentTitle, buf.toString())
        }
        return sections
    }
}

/**
 * Multi-format local document parser with honest status reporting.
 * Never reports an empty, encrypted, scanned, or malformed document as OK.
 */
class LocalDocumentParser(
    private val context: Context? = null,
    private val clock: Clock = SystemClock,
    private val idGenerator: IdGenerator = UuidIdGenerator,
) {
    private val maxDocxXmlBytes = 16 * 1024 * 1024 // zip-bomb guard
    private val maxExtractedChars = 4_000_000 // heap OOM guard

    private val codeExtensions = setOf(
        "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "c", "cpp", "h", "hpp",
        "rs", "go", "sh", "xml", "yaml", "yml", "toml", "sql", "gradle", "ini", "cfg", "log",
    )

    /** The record for a file that was not read because it is over [MAX_FILE_BYTES]. */
    fun tooLarge(displayName: String, mimeType: String, projectId: String?): DocumentParseResult = failed(
        idGenerator.newId("doc"), projectId, displayName, mimeType, displayName.substringAfterLast('.', "").lowercase(),
        0L, "", clock.nowMs(), "size-guard", DocumentParseStatus.TOO_LARGE, "File exceeds 32 MiB local indexing limit.",
    )

    /**
     * Never throws for a bad file. A small file can still be built to nest thousands of objects or to unpack into more
     * than the phone has memory for, and those two errors used to close the app (AUD-012).
     */
    fun parseBytes(
        bytes: ByteArray,
        displayName: String,
        mimeType: String,
        projectId: String?,
    ): DocumentParseResult = try {
        parse(bytes, displayName, mimeType, projectId)
    } catch (_: StackOverflowError) {
        unreadable(bytes, displayName, mimeType, projectId, DocumentParseStatus.MALFORMED, "The file is nested too deeply to read safely.")
    } catch (_: OutOfMemoryError) {
        unreadable(bytes, displayName, mimeType, projectId, DocumentParseStatus.TOO_LARGE, "Reading this file needs more memory than this phone allows.")
    }

    private fun unreadable(
        bytes: ByteArray,
        displayName: String,
        mimeType: String,
        projectId: String?,
        status: DocumentParseStatus,
        message: String,
    ) = failed(
        idGenerator.newId("doc"), projectId, displayName, mimeType, displayName.substringAfterLast('.', "").lowercase(),
        bytes.size.toLong(), sha256Hex(bytes), clock.nowMs(), "memory-guard", status, message,
    )

    private fun parse(
        bytes: ByteArray,
        displayName: String,
        mimeType: String,
        projectId: String?,
    ): DocumentParseResult {
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val docId = idGenerator.newId("doc")
        val sha = sha256Hex(bytes)
        val now = clock.nowMs()

        if (bytes.size > MAX_FILE_BYTES) {
            return failed(docId, projectId, displayName, mimeType, ext, bytes.size.toLong(), sha, now, "size-guard", DocumentParseStatus.TOO_LARGE, "File exceeds 32 MiB local indexing limit.")
        }
        if (bytes.isEmpty()) {
            return failed(docId, projectId, displayName, mimeType, ext, 0L, sha, now, "empty-guard", DocumentParseStatus.EMPTY, "Document is empty (0 bytes).")
        }

        return when {
            ext == "pdf" || mimeType == "application/pdf" -> parsePdf(docId, projectId, displayName, mimeType, ext, bytes, sha, now)
            ext == "docx" || mimeType == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ->
                parseDocx(docId, projectId, displayName, mimeType, ext, bytes, sha, now)
            ext == "md" || ext == "markdown" ->
                buildTextResult(docId, projectId, displayName, mimeType, ext, bytes, sha, now, "markdown", DocumentChunker.splitMarkdown(String(bytes, Charsets.UTF_8)))
            ext == "txt" || ext == "json" || ext == "csv" || ext in codeExtensions || mimeType.startsWith("text/") -> {
                val text = String(bytes, Charsets.UTF_8)
                val parser = if (ext in codeExtensions) "source-$ext" else ext.ifEmpty { "plain-text" }
                buildTextResult(docId, projectId, displayName, mimeType, ext, bytes, sha, now, parser, listOf(ParsedSection(null, displayName, text)))
            }
            else -> failed(docId, projectId, displayName, mimeType, ext, bytes.size.toLong(), sha, now, "unsupported", DocumentParseStatus.UNSUPPORTED_FORMAT, "Unsupported format '.$ext'. Supported: PDF, DOCX, TXT, MD, CSV, JSON, and source code.")
        }
    }

    private fun buildTextResult(
        docId: String,
        projectId: String?,
        displayName: String,
        mimeType: String,
        ext: String,
        bytes: ByteArray,
        sha: String,
        now: Long,
        parserName: String,
        sections: List<ParsedSection>,
    ): DocumentParseResult {
        val chunks = DocumentChunker.chunkSections(docId, projectId, sections)
        if (chunks.isEmpty()) {
            return failed(docId, projectId, displayName, mimeType, ext, bytes.size.toLong(), sha, now, parserName, DocumentParseStatus.EMPTY, "No extractable text content found.")
        }
        val rec = DocumentRecord(
            id = docId,
            projectId = projectId,
            displayName = displayName,
            mimeType = mimeType,
            extension = ext,
            sizeBytes = bytes.size.toLong(),
            sha256 = sha,
            parserName = parserName,
            parseStatus = DocumentParseStatus.OK,
            parseMessage = "Indexed ${chunks.size} chunks.",
            pageCount = 1,
            chunkCount = chunks.size,
            importedAtMs = now,
        )
        return DocumentParseResult(rec, chunks)
    }

    private fun parseDocx(
        docId: String,
        projectId: String?,
        displayName: String,
        mimeType: String,
        ext: String,
        bytes: ByteArray,
        sha: String,
        now: Long,
    ): DocumentParseResult = try {
        var xmlBytes: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entries = 0
            while (true) {
                val entry = zis.nextEntry ?: break
                entries++
                if (entries > 500) throw IllegalStateException("DOCX archive has too many entries (zip-bomb guard).")
                if (entry.name.contains("..") || entry.name.startsWith("/")) {
                    throw IllegalStateException("Unsafe archive entry path detected in DOCX.")
                }
                if (entry.name == "word/document.xml") {
                    xmlBytes = readBounded(zis, maxDocxXmlBytes)
                    break
                }
            }
        }
        val rawXml = xmlBytes ?: return failed(docId, projectId, displayName, mimeType, ext, bytes.size.toLong(), sha, now, "docx-xml", DocumentParseStatus.MALFORMED, "DOCX missing word/document.xml.")
        val extracted = extractDocxParagraphs(ByteArrayInputStream(rawXml))
        buildTextResult(docId, projectId, displayName, mimeType, ext, bytes, sha, now, "docx-xml", listOf(ParsedSection(null, displayName, extracted)))
    } catch (e: Exception) {
        failed(docId, projectId, displayName, mimeType, ext, bytes.size.toLong(), sha, now, "docx-xml", DocumentParseStatus.MALFORMED, "Malformed DOCX: ${e.message}")
    }

    private fun extractDocxParagraphs(xmlStream: InputStream): String {
        val factory = XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = true
            // Disable external entities defensively.
            try { setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) } catch (_: Exception) {}
        }
        val parser = factory.newPullParser()
        parser.setInput(xmlStream, "UTF-8")
        val sb = StringBuilder()
        var inText = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> if (parser.name == "t") inText = true
                XmlPullParser.TEXT -> if (inText) {
                    if (sb.length + parser.text.length > maxExtractedChars) {
                        throw IllegalStateException("Extracted DOCX text exceeded 4M character limit.")
                    }
                    sb.append(parser.text)
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "t") inText = false
                    if (parser.name == "p") sb.appendLine()
                }
            }
            event = parser.next()
        }
        return sb.toString()
    }

    private fun parsePdf(
        docId: String,
        projectId: String?,
        displayName: String,
        mimeType: String,
        ext: String,
        bytes: ByteArray,
        sha: String,
        now: Long,
    ): DocumentParseResult {
        if (context != null) {
            try { PDFBoxResourceLoader.init(context.applicationContext) } catch (_: Exception) {}
        }
        return try {
            PDDocument.load(ByteArrayInputStream(bytes)).use { pdf ->
                // Encrypted but opened without a password: only editing or printing is locked. Its author may still have
                // locked the text, and that is respected.
                if (pdf.isEncrypted && !pdf.currentAccessPermission.canExtractContent()) {
                    return failed(docId, projectId, displayName, mimeType, ext, bytes.size.toLong(), sha, now, "pdfbox-android", DocumentParseStatus.ENCRYPTED, "The author of this PDF does not allow its text to be copied, so it cannot be indexed.")
                }
                val pageCount = pdf.numberOfPages
                val stripper = PDFTextStripper()
                val sections = mutableListOf<ParsedSection>()
                var extractedChars = 0
                var lastPage = pageCount
                for (page in 1..pageCount) {
                    stripper.startPage = page
                    stripper.endPage = page
                    val text = stripper.getText(pdf).trim()
                    if (text.isNotEmpty()) {
                        sections += ParsedSection(pageNumber = page, sectionTitle = "Page $page", text = text)
                    }
                    extractedChars += text.length
                    if (extractedChars > maxExtractedChars) {
                        lastPage = page
                        break
                    }
                }
                if (sections.isEmpty()) {
                    return failed(
                        docId, projectId, displayName, mimeType, ext, bytes.size.toLong(), sha, now, "pdfbox-android",
                        DocumentParseStatus.SCANNED_NO_TEXT,
                        "PDF has $pageCount page(s) with no embedded text layer (likely scanned/image-only). OCR is not bundled.",
                    )
                }
                val chunks = DocumentChunker.chunkSections(docId, projectId, sections)
                val status = if (sections.size < pageCount) DocumentParseStatus.PARTIAL else DocumentParseStatus.OK
                val rec = DocumentRecord(
                    id = docId,
                    projectId = projectId,
                    displayName = displayName,
                    mimeType = mimeType,
                    extension = ext,
                    sizeBytes = bytes.size.toLong(),
                    sha256 = sha,
                    parserName = "pdfbox-android",
                    parseStatus = status,
                    parseMessage = "Indexed ${chunks.size} chunks from ${sections.size}/$pageCount page(s)." +
                        if (lastPage < pageCount) " The text is very long, so indexing stopped after page $lastPage." else "",
                    pageCount = pageCount,
                    chunkCount = chunks.size,
                    importedAtMs = now,
                )
                DocumentParseResult(rec, chunks)
            }
        } catch (_: InvalidPasswordException) {
            failed(docId, projectId, displayName, mimeType, ext, bytes.size.toLong(), sha, now, "pdfbox-android", DocumentParseStatus.ENCRYPTED, "PDF requires a password.")
        } catch (e: Exception) {
            failed(docId, projectId, displayName, mimeType, ext, bytes.size.toLong(), sha, now, "pdfbox-android", DocumentParseStatus.MALFORMED, "PDF parsing failed: ${e.message}")
        }
    }

    companion object {
        const val MAX_FILE_BYTES = 32 * 1024 * 1024
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray {
        val buf = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IllegalStateException("Decompressed document exceeds size cap.")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun failed(
        docId: String,
        projectId: String?,
        displayName: String,
        mimeType: String,
        ext: String,
        size: Long,
        sha: String,
        now: Long,
        parser: String,
        status: DocumentParseStatus,
        msg: String,
    ) = DocumentParseResult(
        DocumentRecord(docId, projectId, displayName, mimeType, ext, size, sha, parser, status, msg, 0, 0, now),
        emptyList(),
    )

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
