package com.elvyn.core.models

import com.elvyn.core.common.ModelCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
    @Test
    fun catalogEntriesHaveUniqueIdsValidHashesAndSupportedArchitectures() {
        val entries = ModelCatalog.entries
        assertTrue(entries.size >= 10)
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
        assertEquals(entries.size, entries.map { it.filename }.toSet().size)

        val shaRegex = Regex("^[0-9a-f]{64}$")
        for (entry in entries) {
            assertTrue("Missing license for ${entry.id}", entry.license.isNotBlank())
            assertTrue("Unsupported arch ${entry.architecture} for ${entry.id}", GgufMetadataParser.isArchitectureSupported(entry.architecture))
            assertTrue("Invalid expected size for ${entry.id}", entry.expectedSizeBytes > 100_000_000L)
            assertTrue("Impossible size in memory for ${entry.id}", entry.memoryBytes in 100_000_000L..entry.expectedSizeBytes)
            assertTrue("Invalid SHA-256 for ${entry.id}", entry.expectedSha256 != null && shaRegex.matches(entry.expectedSha256!!))
            assertTrue("Invalid download URL for ${entry.id}", entry.downloadUrl.startsWith("https://huggingface.co/"))
        }
    }

    @Test
    fun catalogCoversAllExpectedCategories() {
        val presentCategories = ModelCatalog.entries.map { it.category }.toSet()
        for (cat in ModelCategory.entries) {
            assertTrue("Missing catalog category $cat", cat in presentCategories)
        }
    }
}
