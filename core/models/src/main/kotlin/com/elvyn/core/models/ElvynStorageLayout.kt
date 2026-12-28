package com.elvyn.core.models

import java.io.File

data class StorageWipeReport(
    val deletedFileCount: Int,
    val remainingPaths: List<String>,
) {
    val clean: Boolean get() = remainingPaths.isEmpty()
}

/**
 * Auditable, self-contained application-specific directory layout rooted inside app-private storage:
 *
 * ELVYN/
 * ├── models/
 * │   ├── installed/
 * │   ├── downloads/
 * │   └── quarantine/
 * ├── database/        (Android SQLCipher DB stays under getDatabasePath() for OS compatibility)
 * ├── configuration/
 * ├── memory/
 * ├── documents/
 * ├── cache/
 * ├── saved_chats/
 * ├── logs/
 * ├── temporary/
 * └── backups/
 *
 * No files are ever written to shared external storage without explicit user SAF action.
 */
class ElvynStorageLayout(
    val appFilesRoot: File,
    val appCacheRoot: File? = null,
) {
    /** From when the app was called ELVYN. Under another name it would not find its models. */
    val root: File = File(appFilesRoot, "elvyn")
    val modelsRoot: File = File(root, "models")
    val installedModelsDir: File = File(modelsRoot, "installed")
    val downloadsDir: File = File(modelsRoot, "downloads")
    val quarantineDir: File = File(modelsRoot, "quarantine")
    val databaseMetadataDir: File = File(root, "database")
    val configurationDir: File = File(root, "configuration")
    val memoryDir: File = File(root, "memory")
    val documentsDir: File = File(root, "documents")
    val cacheDir: File = File(root, "cache")

    /** What models have read of chats, encrypted. It can be lost without harm. */
    val savedChatsDir: File = File(root, "saved_chats")
    val logsDir: File = File(root, "logs")
    val temporaryDir: File = File(root, "temporary")
    val backupsDir: File = File(root, "backups")

    // Legacy directories preserved only for non-destructive migration & owned-storage cleanup.
    val legacyModelsDir: File = File(appFilesRoot, "models")
    val legacyQuarantineDir: File = File(appFilesRoot, "models_quarantine")

    fun ensureDirectories() {
        listOf(
            installedModelsDir,
            downloadsDir,
            quarantineDir,
            databaseMetadataDir,
            configurationDir,
            memoryDir,
            documentsDir,
            cacheDir,
            savedChatsDir,
            logsDir,
            temporaryDir,
            backupsDir,
        ).forEach { it.mkdirs() }
    }

    /**
     * Moves any pre-existing models or partial downloads from legacy filesDir/models and
     * filesDir/models_quarantine into the structured elvyn/models/ tree without deleting data.
     * Returns map of old canonical path -> new canonical path for DB reconciliation.
     */
    fun migrateLegacyDirectories(): Map<String, String> {
        ensureDirectories()
        val moved = mutableMapOf<String, String>()
        moveFilesBetween(legacyModelsDir, installedModelsDir, moved)
        moveFilesBetween(legacyQuarantineDir, downloadsDir, moved)
        if (legacyModelsDir.exists() && legacyModelsDir.listFiles().isNullOrEmpty()) legacyModelsDir.delete()
        if (legacyQuarantineDir.exists() && legacyQuarantineDir.listFiles().isNullOrEmpty()) legacyQuarantineDir.delete()
        return moved
    }

    /** See [ModelStorageManager.removeLeftovers]. Parts of catalog downloads stay: their digest makes them safe to continue. */
    fun removeUnusableTransfers(): Int {
        val unfinished = quarantineDir.listFiles().orEmpty().filter { it.isFile }
        val downloads = downloadsDir.listFiles().orEmpty().filter { it.isFile }
        val dead = downloads.filter {
            // Link downloads used to get a new random name every time, so nothing can continue these.
            (it.name.startsWith("mdl_") && it.name.endsWith(".part")) ||
                (it.name.startsWith(LINK_PART_PREFIX) && it.name.endsWith(".part") && !ResumableDownload.markerOf(it).exists())
        }
        return (unfinished + dead).count { it.delete() }
    }

    private fun moveFilesBetween(srcDir: File, dstDir: File, moved: MutableMap<String, String>) {
        if (!srcDir.exists() || !srcDir.isDirectory) return
        val children = srcDir.listFiles() ?: return
        for (src in children) {
            if (!src.isFile) continue
            val oldPath = src.absolutePath
            val dst = File(dstDir, src.name)
            if (dst.exists()) continue
            val ok = src.renameTo(dst) || run {
                try {
                    src.copyTo(dst, overwrite = false)
                    src.delete()
                } catch (_: Exception) {
                    false
                }
            }
            if (ok && dst.exists()) {
                moved[oldPath] = dst.absolutePath
            }
        }
    }

    fun isInsideOwnedModelRoots(filePath: String): Boolean {
        val target = try { File(filePath).canonicalFile } catch (_: Exception) { return false }
        val allowedRoots = listOf(installedModelsDir, downloadsDir, quarantineDir, legacyModelsDir, legacyQuarantineDir)
        return allowedRoots.any { rootDir ->
            val rootPath = try { rootDir.canonicalFile.path } catch (_: Exception) { return@any false }
            target.path.startsWith(rootPath + File.separator)
        }
    }

    /** Computes actual byte totals per ELVYN-owned directory for Diagnostics. */
    fun usageByCategory(): Map<String, Long> = linkedMapOf(
        "models/installed" to dirSizeBytes(installedModelsDir),
        "models/downloads" to dirSizeBytes(downloadsDir),
        "models/quarantine" to dirSizeBytes(quarantineDir),
        "configuration" to dirSizeBytes(configurationDir),
        "memory" to dirSizeBytes(memoryDir),
        "documents" to dirSizeBytes(documentsDir),
        "cache" to dirSizeBytes(cacheDir) + (appCacheRoot?.let { dirSizeBytes(it) } ?: 0L),
        "saved_chats" to dirSizeBytes(savedChatsDir),
        "logs" to dirSizeBytes(logsDir),
        "temporary" to dirSizeBytes(temporaryDir),
        "backups" to dirSizeBytes(backupsDir),
    )

    /**
     * Deletes ONLY files strictly contained inside ELVYN-owned app-private directories.
     * Never targets external shared storage or user-owned original files.
     */
    fun wipeAllOwnedStorage(): StorageWipeReport {
        var deletedCount = 0
        val remaining = mutableListOf<String>()

        fun wipeDir(dir: File, removeRoot: Boolean) {
            if (!dir.exists()) return
            val canonicalRoot = try { dir.canonicalFile } catch (_: Exception) { return }
            val stack = ArrayDeque<File>()
            stack.add(canonicalRoot)
            val ordered = mutableListOf<File>()
            while (stack.isNotEmpty()) {
                val cur = stack.removeLast()
                ordered += cur
                val kids = cur.listFiles() ?: continue
                for (k in kids) {
                    val ck = try { k.canonicalFile } catch (_: Exception) { continue }
                    if (!ck.path.startsWith(canonicalRoot.path + File.separator)) continue
                    stack.add(ck)
                }
            }
            for (f in ordered.asReversed()) {
                if (f == canonicalRoot && !removeRoot) continue
                if (f.exists()) {
                    if (f.delete()) deletedCount++ else remaining += f.absolutePath
                }
            }
        }

        wipeDir(root, removeRoot = true)
        wipeDir(legacyModelsDir, removeRoot = true)
        wipeDir(legacyQuarantineDir, removeRoot = true)
        if (appCacheRoot != null) {
            wipeDir(appCacheRoot, removeRoot = false)
        }

        return StorageWipeReport(deletedFileCount = deletedCount, remainingPaths = remaining)
    }

    private fun dirSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile) total += f.length()
        }
        return total
    }

    companion object {
        private const val LINK_PART_PREFIX = "link-"

        /** The same link gets the same name, so its download can continue. A link with another digest is another download. */
        fun linkPartName(url: String, digest: String): String {
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest("$url $digest".toByteArray())
            return LINK_PART_PREFIX + hash.take(12).joinToString("") { "%02x".format(it) } + ".part"
        }

        /**
         * Parses an HTTP Content-Range header (e.g. "bytes 1024-2047/4096") to recover exact total size.
         */
        fun parseContentRangeTotal(headerValue: String?): Long? {
            if (headerValue.isNullOrBlank()) return null
            val slash = headerValue.lastIndexOf('/')
            if (slash < 0 || slash + 1 >= headerValue.length) return null
            val totalStr = headerValue.substring(slash + 1).trim()
            if (totalStr == "*") return null
            return totalStr.toLongOrNull()?.takeIf { it > 0L }
        }
    }
}
