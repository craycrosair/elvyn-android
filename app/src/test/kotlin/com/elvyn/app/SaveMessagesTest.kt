package com.elvyn.app

import com.elvyn.core.common.PersistenceReceipt
import com.elvyn.core.memory.MemoryImportOutcome
import com.elvyn.core.memory.ProcessOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveMessagesTest {
    init { TestTexts.useEnglish() }

    private val receipt = PersistenceReceipt("MEMORY", "m", 1, "COMMITTED", 1L)

    @Test
    fun nothingSavedNeverReadsLikeSuccess() {
        for (out in listOf(
            ProcessOutcome(emptyList(), 0, 0, 0),
            ProcessOutcome(emptyList(), 1, 0, 0),
            ProcessOutcome(emptyList(), 0, 0, 0, failed = 1),
        )) {
            val message = SaveMessages.manualMemory(out)
            assertTrue(message, !message.startsWith("Saved") && !message.startsWith("Stored"))
        }
        assertEquals("Saved 1 memory.", SaveMessages.manualMemory(ProcessOutcome(listOf(receipt), 0, 0, 0)))
        assertTrue(SaveMessages.manualMemory(ProcessOutcome(listOf(receipt), 0, 1, 0)).contains("needs your yes"))
    }

    @Test
    fun anImportNamesEverythingItLeftOut() {
        assertEquals("Imported 2 memories.", SaveMessages.memoryImport(MemoryImportOutcome(imported = 2)))
        val all = SaveMessages.memoryImport(MemoryImportOutcome(1, alreadyHere = 3, unsafe = 4, withoutProject = 5, failed = 6))
        for (count in 3..6) assertTrue(all, all.contains("$count "))
    }
}
