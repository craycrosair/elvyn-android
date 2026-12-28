package com.elvyn.core.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageLayoutTest {
    @get:Rule
    val temp = TemporaryFolder()

    /** The app was called ELVYN until 2026-12-28. Models that were downloaded then must still be found. */
    @Test
    fun theFolderKeepsItsOldName() =
        assertEquals("elvyn/models/installed", ElvynStorageLayout(File("files")).installedModelsDir.relativeTo(File("files")).invariantSeparatorsPath)

    @Test
    fun createsStructuredLayoutAndMigratesLegacyModelsWithoutLoss() {
        val filesRoot = temp.newFolder("files")
        val cacheRoot = temp.newFolder("cache")
        val legacyModels = File(filesRoot, "models").apply { mkdirs() }
        val legacyQuarantine = File(filesRoot, "models_quarantine").apply { mkdirs() }
        val oldModel = File(legacyModels, "qwen3.gguf").apply { writeText("MODEL_BYTES") }
        val oldPart = File(legacyQuarantine, "llama.gguf.part").apply { writeText("PART_BYTES") }

        val layout = ElvynStorageLayout(filesRoot, cacheRoot)
        val moved = layout.migrateLegacyDirectories()

        assertTrue(layout.installedModelsDir.isDirectory)
        assertTrue(layout.downloadsDir.isDirectory)
        assertTrue(layout.quarantineDir.isDirectory)
        assertTrue(layout.configurationDir.isDirectory)
        assertTrue(layout.memoryDir.isDirectory)
        assertTrue(layout.documentsDir.isDirectory)
        assertTrue(layout.logsDir.isDirectory)
        assertTrue(layout.temporaryDir.isDirectory)
        assertTrue(layout.backupsDir.isDirectory)

        val migratedModelPath = moved[oldModel.absolutePath]!!
        assertEquals("MODEL_BYTES", File(migratedModelPath).readText())
        assertTrue(migratedModelPath.startsWith(layout.installedModelsDir.canonicalPath))
        assertEquals("PART_BYTES", File(moved[oldPart.absolutePath]!!).readText())
        assertFalse(oldModel.exists())
    }

    @Test
    fun ownedRootCheckBlocksTraversalAndWipeLeavesExternalFilesUntouched() {
        val filesRoot = temp.newFolder("files")
        val cacheRoot = temp.newFolder("cache")
        val externalUserDir = temp.newFolder("external_user")
        val userOriginal = File(externalUserDir, "my-notes.gguf").apply { writeText("KEEP_ME") }

        val layout = ElvynStorageLayout(filesRoot, cacheRoot).apply { ensureDirectories() }
        val ownedModel = File(layout.installedModelsDir, "m1.gguf").apply { writeText("DELETE_ME") }
        val ownedCache = File(cacheRoot, "tmp.bin").apply { writeText("CACHE") }

        assertTrue(layout.isInsideOwnedModelRoots(ownedModel.absolutePath))
        assertFalse(layout.isInsideOwnedModelRoots(userOriginal.absolutePath))
        assertFalse(layout.isInsideOwnedModelRoots(File(layout.installedModelsDir, "../../../external_user/my-notes.gguf").absolutePath))

        val usage = layout.usageByCategory()
        assertEquals("DELETE_ME".length.toLong(), usage["models/installed"])
        assertEquals("CACHE".length.toLong(), usage["cache"])

        val report = layout.wipeAllOwnedStorage()
        assertTrue(report.clean)
        assertFalse(ownedModel.exists())
        assertFalse(ownedCache.exists())
        assertTrue(userOriginal.exists())
        assertEquals("KEEP_ME", userOriginal.readText())
    }

    @Test
    fun contentRangeHeaderParserExtractsTotalSafely() {
        assertEquals(4096L, ElvynStorageLayout.parseContentRangeTotal("bytes 1024-2047/4096"))
        assertNull(ElvynStorageLayout.parseContentRangeTotal("bytes 0-10/*"))
        assertNull(ElvynStorageLayout.parseContentRangeTotal(null))
        assertNull(ElvynStorageLayout.parseContentRangeTotal("invalid"))
    }

    @Test
    fun disposableFullProfileWipeRemovesEveryOwnedCategoryWhilePreservingUserOriginals() {
        val filesRoot = temp.newFolder("files_profile")
        val cacheRoot = temp.newFolder("cache_profile")
        val userDocs = temp.newFolder("user_originals")
        val externalGguf = File(userDocs, "original-model.gguf").apply { writeText("USER_OWNED_GGUF") }
        val externalPdf = File(userDocs, "original.pdf").apply { writeText("USER_OWNED_PDF") }

        val layout = ElvynStorageLayout(filesRoot, cacheRoot).apply { ensureDirectories() }
        // Populate every ELVYN-owned directory in a disposable test profile.
        val populated = listOf(
            File(layout.installedModelsDir, "qwen3.gguf"),
            File(layout.downloadsDir, "partial.gguf.part"),
            File(layout.quarantineDir, "bad-header.gguf"),
            File(layout.databaseMetadataDir, "meta.json"),
            File(layout.configurationDir, "prefs.json"),
            File(layout.memoryDir, "export.elvx"),
            File(layout.documentsDir, "cached-note.txt"),
            File(layout.cacheDir, "thumb.bin"),
            File(layout.savedChatsDir, "chat.bin"),
            File(layout.logsDir, "diag.log"),
            File(layout.temporaryDir, "scratch.tmp"),
            File(layout.backupsDir, "backup.elvx"),
            File(cacheRoot, "webview_or_tmp.cache"),
        )
        populated.forEach { it.writeText("OWNED_${it.name}") }

        val usage = layout.usageByCategory()
        assertTrue(usage.values.all { it > 0L })

        val report = layout.wipeAllOwnedStorage()
        assertTrue("Expected clean wipe, remaining=${report.remainingPaths}", report.clean)
        assertTrue(report.deletedFileCount >= populated.size)
        populated.forEach { assertFalse("Owned file survived wipe: ${it.path}", it.exists()) }
        assertTrue(externalGguf.exists())
        assertEquals("USER_OWNED_GGUF", externalGguf.readText())
        assertTrue(externalPdf.exists())
        assertEquals("USER_OWNED_PDF", externalPdf.readText())
    }
}
