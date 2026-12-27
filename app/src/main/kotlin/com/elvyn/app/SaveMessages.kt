package com.elvyn.app

import com.elvyn.core.memory.MemoryImportOutcome
import com.elvyn.core.memory.ProcessOutcome

/** Tells what a save really did. "Saved 0 memory" looked like success while nothing was stored. */
internal object SaveMessages {
    fun manualMemory(out: ProcessOutcome): String {
        val saved = out.receipts.size
        return when {
            saved > 0 && out.pendingReviewCount > 0 ->
                "Stored ${memories(saved)}. ${out.pendingReviewCount} of them need your approval below."
            saved > 0 -> "Saved ${memories(saved)}."
            out.failed > 0 -> "The memory could not be stored. Try again."
            out.skippedDuplicates > 0 -> "You already have this memory, so nothing new was saved."
            else -> "Nothing was saved. The text is too short or reads like an instruction to the model."
        }
    }

    fun memoryImport(out: MemoryImportOutcome): String = buildList {
        add("Imported ${memories(out.imported)}.")
        if (out.alreadyHere > 0) add("${out.alreadyHere} already here in the same or a newer version.")
        if (out.withoutProject > 0) add("${out.withoutProject} left out: their project is not on this phone.")
        if (out.unsafe > 0) add("${out.unsafe} left out: they read like instructions to the model.")
        if (out.failed > 0) add("${out.failed} could not be stored.")
    }.joinToString(" ")

    private fun memories(count: Int) = if (count == 1) "1 memory" else "$count memories"
}
