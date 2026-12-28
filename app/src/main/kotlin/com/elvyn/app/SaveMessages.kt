package com.elvyn.app

import com.elvyn.core.memory.MemoryImportOutcome
import com.elvyn.core.memory.ProcessOutcome

/** Tells what a save really did. "Saved 0 memory" looked like success while nothing was stored. */
internal object SaveMessages {
    fun manualMemory(out: ProcessOutcome): String {
        val saved = out.receipts.size
        return when {
            saved > 0 && out.pendingReviewCount > 0 ->
                sayMany(R.plurals.memories_saved, saved) + " " + sayMany(R.plurals.memories_need_your_yes, out.pendingReviewCount)
            saved > 0 -> sayMany(R.plurals.memories_saved, saved)
            out.failed > 0 -> say(R.string.the_memory_could_not_be_stored_try)
            out.skippedDuplicates > 0 -> say(R.string.you_already_have_this_memory_so_nothing)
            else -> say(R.string.nothing_was_saved_the_text_is_too)
        }
    }

    fun memoryImport(out: MemoryImportOutcome): String = buildList {
        add(sayMany(R.plurals.memories_imported, out.imported))
        if (out.alreadyHere > 0) add(say(R.string.already_here_in_the_same_or_a, out.alreadyHere))
        if (out.withoutProject > 0) add(say(R.string.left_out_their_project_is_not_on, out.withoutProject))
        if (out.unsafe > 0) add(say(R.string.left_out_they_read_like_instructions_to, out.unsafe))
        if (out.failed > 0) add(say(R.string.could_not_be_stored, out.failed))
    }.joinToString(" ")
}
