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
import com.elvyn.core.common.ExtraFile
import com.elvyn.core.common.SystemClock
import com.elvyn.core.common.UuidIdGenerator
import com.elvyn.core.security.OfflineNetworkGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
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

    /**
     * Deletes files that nothing can use any more: imports the app did not finish, rejected downloads, and parts of
     * link downloads that cannot be continued. Call it at startup, before any transfer runs.
     */
    fun removeLeftovers(): Int = storageLayout.removeUnusableTransfers()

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
            if (reportedSize > 0L && totalRead != reportedSize) {
                tempFile.delete()
                return@withContext ElvynResult.Err(
                    ElvynError.CorruptModel("Only ${totalRead / MIB} of ${reportedSize / MIB} MiB could be read. Check that the file is fully on this phone."),
                )
            }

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

            // A file that a friend passed on, or that was downloaded elsewhere, can be one that the catalog knows.
            val known = ModelCatalog.withDigest(shaHex)
            val verification = when {
                known != null -> ModelVerificationState.VERIFIED_HASH to "This file is exactly the one in the catalog: its SHA-256 matches."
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
                    catalogId = known?.id,
                    displayName = known?.displayName ?: meta.name?.takeIf { it.isNotBlank() } ?: safeName.removeSuffix(".gguf"),
                    publisher = known?.publisher ?: "Local import (SAF)",
                    sourceLabel = known?.sourceRepo ?: displayName,
                    filePath = finalFile.absolutePath,
                    fileSizeBytes = finalFile.length(),
                    sha256 = shaHex,
                    expectedSha256 = known?.expectedSha256 ?: expectedSha256?.trim()?.lowercase(),
                    license = known?.license ?: meta.license ?: "Check original model card",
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

    /** [file] is not a chat model, so the result must not be listed as one. [kind] is what it calls itself inside. */
    suspend fun downloadExtraFile(
        file: ExtraFile,
        kind: String,
        name: String,
        publisher: String,
        license: String,
        consentToken: DownloadConsentToken,
        onProgress: (TransferProgress) -> Unit = {},
    ): ElvynResult<InstalledModel> = executeHttpsDownload(
        modelId = file.id,
        catalogId = null,
        displayName = name,
        publisher = publisher,
        sourceLabel = file.sourceRepo,
        license = license,
        downloadUrl = file.downloadUrl,
        filename = EXTRA_FILE,
        expectedSizeBytes = file.expectedSizeBytes,
        expectedSha256 = file.expectedSha256,
        consentToken = consentToken,
        onProgress = onProgress,
        accepts = { it == kind },
    )

    /** Where [file] is once it was downloaded completely. */
    fun extraFile(file: ExtraFile) = File(modelsDir, "${file.id}-$EXTRA_FILE")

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
            sourceLabel = withoutSecrets(normalizedUrl),
            license = "Check original model card",
            downloadUrl = normalizedUrl,
            filename = safeFilename,
            expectedSizeBytes = 0L,
            expectedSha256 = expectedSha256?.trim()?.lowercase()?.takeIf { it.isNotBlank() },
            consentToken = consentToken,
            onProgress = onProgress,
            partName = ElvynStorageLayout.linkPartName(normalizedUrl, expectedSha256.orEmpty().trim().lowercase()),
        )
    }

    /** The address without sign-in data, query or fragment. Those can hold access tokens, and this is shown and stored. */
    fun withoutSecrets(url: String): String = try {
        val u = URL(url)
        URL(u.protocol, u.host, u.port, u.path).toString()
    } catch (_: Exception) {
        url.substringBefore('?').substringBefore('#')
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
        partName: String = "$modelId-${sanitizeFileName(filename)}.part",
        accepts: (kind: String) -> Boolean = GgufMetadataParser::isArchitectureSupported,
    ): ElvynResult<InstalledModel> = withContext(Dispatchers.IO) {
        val safeName = sanitizeFileName(filename)
        val partFile = File(downloadsDir, partName)
        val finalFile = File(modelsDir, "$modelId-$safeName")
        val origHost = URL(downloadUrl).host
        val download = ResumableDownload(
            part = partFile,
            open = { url, redirected, from ->
                if (redirected) {
                    networkGate.openRedirectHttpsGet(origHost, url, consentToken, rangeStartBytes = from)
                } else {
                    networkGate.openHttpsGet(url, consentToken, rangeStartBytes = from)
                }
            },
            freeBytes = ::availableStorageBytes,
            headroomBytes = safetyHeadroomBytes,
            maxBytes = maxDownloadBytes,
            refuse = { GgufMetadataParser.refuse(it, accepts) },
        )
        try {
            val fetched = download.fetch(downloadUrl, expectedSizeBytes, !expectedSha256.isNullOrBlank()) { written, total ->
                onProgress(TransferProgress(written, total, "DOWNLOADING"))
            }
            if (fetched is ElvynResult.Err) return@withContext fetched

            val totalBytes = partFile.length()
            onProgress(TransferProgress(0L, totalBytes, "VERIFYING_HASH"))
            val actualSha = computeSha256(partFile) { hashed ->
                onProgress(TransferProgress(hashed, totalBytes, "VERIFYING_HASH"))
            }
            if (!expectedSha256.isNullOrBlank() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
                download.discard()
                return@withContext ElvynResult.Err(
                    ElvynError.CorruptModel("Downloaded file failed SHA-256 verification (expected ${expectedSha256.take(12)}..., got ${actualSha.take(12)}...)."),
                )
            }

            onProgress(TransferProgress(totalBytes, totalBytes, "PARSING_HEADER"))
            val metaRes = GgufMetadataParser.parse(partFile)
            if (metaRes is ElvynResult.Err) {
                moveToQuarantine(partFile, "bad-header-$safeName")
                download.discard()
                return@withContext metaRes
            }
            val meta = (metaRes as ElvynResult.Ok).value
            if (!accepts(meta.architecture)) {
                download.discard()
                return@withContext ElvynResult.Err(ElvynError.UnsupportedArchitecture(meta.architecture))
            }

            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
            }
            download.discard()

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

    private companion object {
        const val MIB = 1024L * 1024L
        const val EXTRA_FILE = "extra.gguf"
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
