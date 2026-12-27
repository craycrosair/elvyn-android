package com.elvyn.core.models

import android.content.Context
import android.net.Uri
import android.os.StatFs
import com.elvyn.core.common.Clock
import com.elvyn.core.common.DownloadConsentToken
import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.IdGenerator
import com.elvyn.core.common.InstalledModel
import com.elvyn.core.common.ModelCatalogEntry
import com.elvyn.core.common.ModelVerificationState
import com.elvyn.core.common.SystemClock
import com.elvyn.core.common.UuidIdGenerator
import com.elvyn.core.security.OfflineNetworkGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

data class TransferProgress(
    val bytesTransferred: Long,
    val totalBytes: Long,
    val phase: String, // COPYING, DOWNLOADING, VERIFYING_HASH, PARSING_HEADER
)

/**
 * Manages app-private GGUF storage, SAF import, and consent-gated resumable HTTPS downloads.
 * Model bytes NEVER enter the APK or SQLite database.
 */
class ModelStorageManager(
    private val context: Context,
    private val networkGate: OfflineNetworkGate,
    private val clock: Clock = SystemClock,
    private val idGenerator: IdGenerator = UuidIdGenerator,
) {
    val storageLayout = ElvynStorageLayout(context.filesDir, context.cacheDir).apply { ensureDirectories() }
    private val modelsDir: File get() = storageLayout.installedModelsDir.apply { mkdirs() }
    private val downloadsDir: File get() = storageLayout.downloadsDir.apply { mkdirs() }
    private val quarantineDir: File get() = storageLayout.quarantineDir.apply { mkdirs() }
    private val safetyHeadroomBytes: Long = 256L * 1024L * 1024L // 256 MiB margin
    private val maxDownloadBytes: Long = 10L * 1024L * 1024L * 1024L // 10 GiB hard ceiling

    fun migrateLegacyStorage(): Map<String, String> = storageLayout.migrateLegacyDirectories()

    fun storageUsageByDirectory(): Map<String, Long> = storageLayout.usageByCategory()

    fun wipeAllOwnedStorage(): StorageWipeReport = storageLayout.wipeAllOwnedStorage()

    fun availableStorageBytes(): Long = try {
        val stat = StatFs(context.filesDir.absolutePath)
        stat.availableBytes
    } catch (_: Exception) {
        0L
    }

    fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', '_')
        val safe = if (base.isEmpty()) "imported_model.gguf" else base
        return if (safe.lowercase().endsWith(".gguf")) safe else "$safe.gguf"
    }

    /**
     * Imports a user-selected local .gguf file through Android Storage Access Framework,
     * streaming SHA-256 and validating the GGUF header before moving into models/.
     */
    suspend fun importFromSafUri(
        uri: Uri,
        displayName: String,
        expectedSha256: String? = null,
        onProgress: (TransferProgress) -> Unit = {},
    ): ElvynResult<InstalledModel> = withContext(Dispatchers.IO) {
        val safeName = sanitizeFileName(displayName)
        val modelId = idGenerator.newId("mdl")
        val tempFile = File(quarantineDir, "$modelId-$safeName.part")
        val finalFile = File(modelsDir, "$modelId-$safeName")

        try {
            val resolver = context.contentResolver
            val reportedSize = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
            if (reportedSize > 0L) {
                val avail = availableStorageBytes()
                if (avail < reportedSize + safetyHeadroomBytes) {
                    return@withContext ElvynResult.Err(ElvynError.StorageFull(reportedSize + safetyHeadroomBytes, avail))
                }
            }

            val digest = MessageDigest.getInstance("SHA-256")
            var totalRead = 0L
            val input = resolver.openInputStream(uri)
                ?: return@withContext ElvynResult.Err(ElvynError.Validation("Unable to open selected document stream."))
            val buf = ByteArray(1024 * 256)
            var lastProgressMs = 0L
            var lastReportedBytes = 0L
            input.use { src ->
                FileOutputStream(tempFile).use { dst ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = src.read(buf)
                        if (n < 0) break
                        dst.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        totalRead += n
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastProgressMs >= 100L || totalRead - lastReportedBytes >= 1024L * 1024L) {
                            lastProgressMs = nowMs
                            lastReportedBytes = totalRead
                            onProgress(TransferProgress(totalRead, reportedSize.coerceAtLeast(totalRead), "COPYING"))
                        }
                    }
                }
            }
            onProgress(TransferProgress(totalRead, reportedSize.coerceAtLeast(totalRead), "COPYING"))

            val shaHex = digest.digest().toHex()
            onProgress(TransferProgress(totalRead, totalRead, "PARSING_HEADER"))
            val metaRes = GgufMetadataParser.parse(tempFile)
            if (metaRes is ElvynResult.Err) {
                tempFile.delete()
                return@withContext metaRes
            }
            val meta = (metaRes as ElvynResult.Ok).value
            if (!GgufMetadataParser.isArchitectureSupported(meta.architecture)) {
                tempFile.delete()
                return@withContext ElvynResult.Err(ElvynError.UnsupportedArchitecture(meta.architecture))
            }

            val verification = when {
                expectedSha256.isNullOrBlank() -> ModelVerificationState.NOT_VERIFIED to "GGUF header valid; no trusted expected SHA-256 supplied. Run load smoke test to verify."
                shaHex.equals(expectedSha256.trim(), ignoreCase = true) -> ModelVerificationState.VERIFIED_HASH to "GGUF header valid and SHA-256 matched expected digest. Load model to verify native runtime."
                else -> {
                    tempFile.delete()
                    return@withContext ElvynResult.Err(ElvynError.CorruptModel("SHA-256 mismatch: expected ${expectedSha256.take(12)}..., got ${shaHex.take(12)}..."))
                }
            }

            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }

            ElvynResult.Ok(
                InstalledModel(
                    id = modelId,
                    catalogId = null,
                    displayName = meta.name?.takeIf { it.isNotBlank() } ?: safeName.removeSuffix(".gguf"),
                    publisher = "Local import (SAF)",
                    sourceLabel = displayName,
                    filePath = finalFile.absolutePath,
                    fileSizeBytes = finalFile.length(),
                    sha256 = shaHex,
                    expectedSha256 = expectedSha256?.trim()?.lowercase(),
                    license = meta.license ?: "Check original model card",
                    verificationState = verification.first,
                    verificationNote = verification.second,
                    metadata = meta,
                    installedAtMs = clock.nowMs(),
                ),
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            tempFile.delete()
            throw e
        } catch (e: Exception) {
            tempFile.delete()
            ElvynResult.Err(ElvynError.Unknown("Model import failed: ${e.message}", e))
        }
    }

    /**
     * Explicit user-initiated resumable HTTPS download gated by OfflineNetworkGate + DownloadConsentToken.
     */
    suspend fun downloadCatalogModel(
        entry: ModelCatalogEntry,
        consentToken: DownloadConsentToken,
        onProgress: (TransferProgress) -> Unit = {},
    ): ElvynResult<InstalledModel> = executeHttpsDownload(
        modelId = entry.id,
        catalogId = entry.id,
        displayName = entry.displayName,
        publisher = entry.publisher,
        sourceLabel = entry.sourceRepo,
        license = entry.license,
        downloadUrl = entry.downloadUrl,
        filename = entry.filename,
        expectedSizeBytes = entry.expectedSizeBytes,
        expectedSha256 = entry.expectedSha256,
        consentToken = consentToken,
        onProgress = onProgress,
    )

    /**
     * Explicit user-initiated download of a custom HTTPS GGUF URL (for example a Hugging Face resolve URL).
     */
    suspend fun downloadCustomUrlModel(
        rawUrl: String,
        displayName: String? = null,
        expectedSha256: String? = null,
        consentToken: DownloadConsentToken,
        onProgress: (TransferProgress) -> Unit = {},
    ): ElvynResult<InstalledModel> {
        val normalizedUrl = normalizeModelDownloadUrl(rawUrl)
        val parsed = try {
            URL(normalizedUrl)
        } catch (e: Exception) {
            return ElvynResult.Err(ElvynError.Validation("Invalid model URL: ${e.message}", "url"))
        }
        val rawFile = parsed.path.substringAfterLast('/').takeIf { it.isNotBlank() } ?: "custom_model.gguf"
        val safeFilename = sanitizeFileName(rawFile)
        val modelId = idGenerator.newId("mdl")
        val cleanName = displayName?.trim()?.takeIf { it.isNotBlank() }
            ?: safeFilename.removeSuffix(".gguf").removeSuffix(".GGUF")
        return executeHttpsDownload(
            modelId = modelId,
            catalogId = null,
            displayName = cleanName,
            publisher = "Custom HTTPS (${parsed.host})",
            sourceLabel = normalizedUrl,
            license = "Check original model card",
            downloadUrl = normalizedUrl,
            filename = safeFilename,
            expectedSizeBytes = 0L,
            expectedSha256 = expectedSha256?.trim()?.lowercase()?.takeIf { it.isNotBlank() },
            consentToken = consentToken,
            onProgress = onProgress,
        )
    }

    fun normalizeModelDownloadUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val parsed = try {
            URL(trimmed)
        } catch (_: Exception) {
            return trimmed
        }
        if (parsed.host.equals("huggingface.co", ignoreCase = true) && parsed.path.contains("/blob/")) {
            val cleanPath = parsed.path.replaceFirst("/blob/", "/resolve/")
            return URL(parsed.protocol, parsed.host, parsed.port, cleanPath).toString()
        }
        return trimmed
    }

    private suspend fun executeHttpsDownload(
        modelId: String,
        catalogId: String?,
        displayName: String,
        publisher: String,
        sourceLabel: String,
        license: String,
        downloadUrl: String,
        filename: String,
        expectedSizeBytes: Long,
        expectedSha256: String?,
        consentToken: DownloadConsentToken,
        onProgress: (TransferProgress) -> Unit,
    ): ElvynResult<InstalledModel> = withContext(Dispatchers.IO) {
        val avail = availableStorageBytes()
        if (expectedSizeBytes > 0L && avail < expectedSizeBytes + safetyHeadroomBytes) {
            return@withContext ElvynResult.Err(
                ElvynError.StorageFull(expectedSizeBytes + safetyHeadroomBytes, avail),
            )
        }

        val safeName = sanitizeFileName(filename)
        val partFile = File(downloadsDir, "$modelId-$safeName.part")
        val finalFile = File(modelsDir, "$modelId-$safeName")
        var existingBytes = if (partFile.exists()) partFile.length() else 0L

        // Handle interrupted post-download verification cleanly without triggering HTTP 416.
        if (expectedSizeBytes > 0L && existingBytes > expectedSizeBytes) {
            partFile.delete()
            existingBytes = 0L
        }
        val skipNetworkFetch = expectedSizeBytes > 0L && existingBytes == expectedSizeBytes

        var conn: HttpURLConnection? = null
        try {
            if (!skipNetworkFetch) {
                var currentUrl = downloadUrl
                val origHost = URL(downloadUrl).host
                var hops = 0
                var restartedOn416 = false
                while (hops < 5) {
                    coroutineContext.ensureActive()
                    val res = if (hops == 0) {
                        networkGate.openHttpsGet(currentUrl, consentToken, rangeStartBytes = existingBytes)
                    } else {
                        networkGate.openRedirectHttpsGet(origHost, currentUrl, consentToken, rangeStartBytes = existingBytes)
                    }
                    if (res is ElvynResult.Err) return@withContext res
                    conn = (res as ElvynResult.Ok).value
                    val code = conn.responseCode
                    if (code in listOf(301, 302, 303, 307, 308)) {
                        val loc = conn.getHeaderField("Location")
                            ?: return@withContext ElvynResult.Err(ElvynError.NetworkError("Redirect missing Location header", code))
                        conn.disconnect()
                        currentUrl = URL(URL(currentUrl), loc).toString()
                        hops++
                        continue
                    }
                    if (code == 416 && existingBytes > 0L && !restartedOn416) {
                        conn.disconnect()
                        partFile.delete()
                        existingBytes = 0L
                        restartedOn416 = true
                        currentUrl = downloadUrl
                        hops = 0
                        continue
                    }
                    if (code != 200 && code != 206) {
                        return@withContext ElvynResult.Err(ElvynError.NetworkError("Server returned HTTP $code", code))
                    }
                    val append = (code == 206 && existingBytes > 0L)
                    var written = if (append) existingBytes else 0L
                    val contentRangeTotal = if (code == 206) ElvynStorageLayout.parseContentRangeTotal(conn.getHeaderField("Content-Range")) else null
                    val total = when {
                        expectedSizeBytes > 0L -> expectedSizeBytes
                        contentRangeTotal != null -> contentRangeTotal
                        conn.contentLengthLong > 0L -> (conn.contentLengthLong + written).coerceAtLeast(written)
                        else -> written
                    }

                    RandomAccessFile(partFile, "rw").use { raf ->
                        if (append) raf.seek(existingBytes) else raf.setLength(0L)
                        conn.inputStream.use { src ->
                            val buf = ByteArray(1024 * 256)
                            var lastProgressMs = 0L
                            var lastReportedBytes = written
                            onProgress(TransferProgress(written, total, "DOWNLOADING"))
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = src.read(buf)
                                if (n < 0) break
                                raf.write(buf, 0, n)
                                written += n
                                if (written > maxDownloadBytes) {
                                    return@withContext ElvynResult.Err(ElvynError.Validation("Download exceeded maximum allowed size limit (10 GiB)."))
                                }
                                val nowMs = System.currentTimeMillis()
                                if (nowMs - lastProgressMs >= 120L || written - lastReportedBytes >= 1024L * 1024L) {
                                    lastProgressMs = nowMs
                                    lastReportedBytes = written
                                    onProgress(TransferProgress(written, total, "DOWNLOADING"))
                                }
                            }
                            onProgress(TransferProgress(written, total, "DOWNLOADING"))
                        }
                    }
                    break
                }
                if (hops >= 5) {
                    return@withContext ElvynResult.Err(ElvynError.NetworkError("Too many HTTP redirects."))
                }
            }

            val totalBytes = partFile.length()
            onProgress(TransferProgress(0L, totalBytes, "VERIFYING_HASH"))
            val actualSha = computeSha256(partFile) { hashed ->
                onProgress(TransferProgress(hashed, totalBytes, "VERIFYING_HASH"))
            }
            if (!expectedSha256.isNullOrBlank() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
                partFile.delete()
                return@withContext ElvynResult.Err(
                    ElvynError.CorruptModel("Downloaded file failed SHA-256 verification (expected ${expectedSha256.take(12)}..., got ${actualSha.take(12)}...)."),
                )
            }

            onProgress(TransferProgress(totalBytes, totalBytes, "PARSING_HEADER"))
            val metaRes = GgufMetadataParser.parse(partFile)
            if (metaRes is ElvynResult.Err) {
                moveToQuarantine(partFile, "bad-header-$safeName")
                return@withContext metaRes
            }
            val meta = (metaRes as ElvynResult.Ok).value
            if (!GgufMetadataParser.isArchitectureSupported(meta.architecture)) {
                partFile.delete()
                return@withContext ElvynResult.Err(ElvynError.UnsupportedArchitecture(meta.architecture))
            }

            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }

            val resolvedName = if (catalogId != null) {
                displayName
            } else {
                meta.name?.takeIf { it.isNotBlank() } ?: displayName
            }
            val (verificationState, verificationNote) = if (!expectedSha256.isNullOrBlank()) {
                ModelVerificationState.VERIFIED_HASH to "Downloaded with user consent. SHA-256 verified against upstream digest; load model to complete native check."
            } else {
                ModelVerificationState.NOT_VERIFIED to "Downloaded with user consent and parsed GGUF header; no trusted SHA-256 digest provided. Load model to verify execution."
            }

            ElvynResult.Ok(
                InstalledModel(
                    id = modelId,
                    catalogId = catalogId,
                    displayName = resolvedName,
                    publisher = publisher,
                    sourceLabel = sourceLabel,
                    filePath = finalFile.absolutePath,
                    fileSizeBytes = finalFile.length(),
                    sha256 = actualSha,
                    expectedSha256 = expectedSha256,
                    license = license,
                    verificationState = verificationState,
                    verificationNote = verificationNote,
                    metadata = meta,
                    installedAtMs = clock.nowMs(),
                ),
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Keep .part file so user can resume later!
            throw e
        } catch (e: Exception) {
            ElvynResult.Err(ElvynError.NetworkError("Download failed: ${e.message}", cause = e))
        } finally {
            conn?.disconnect()
        }
    }

    fun deleteModelFile(filePath: String): Boolean {
        if (!storageLayout.isInsideOwnedModelRoots(filePath)) return false
        val target = File(filePath).canonicalFile
        return if (target.exists()) target.delete() else true
    }

    suspend fun computeSha256(
        file: File,
        onHashed: (Long) -> Unit = {},
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        var lastReportMs = 0L
        FileInputStream(file).use { fis ->
            val buf = ByteArray(1024 * 256)
            while (true) {
                coroutineContext.ensureActive()
                val n = fis.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
                total += n
                val now = System.currentTimeMillis()
                if (now - lastReportMs >= 120L) {
                    lastReportMs = now
                    onHashed(total)
                }
            }
        }
        onHashed(total)
        return digest.digest().toHex()
    }

    private fun moveToQuarantine(file: File, label: String) {
        try {
            val target = File(quarantineDir, "${System.currentTimeMillis()}-$label")
            if (!file.renameTo(target)) {
                file.delete()
            }
        } catch (_: Exception) {
            file.delete()
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
