package com.elvyn.app

import com.elvyn.core.common.NightQuestion

/** What [NightWork] needs from the app. */
interface NightDesk {
    fun questions(): List<NightQuestion>
    fun save(question: NightQuestion)
    fun remove(question: NightQuestion)

    /** False when the phone got hot, is short of memory, or the user came back. */
    fun mayWork(): Boolean
    suspend fun load(modelId: String): Boolean

    /** Parts of the documents that belong to the question: the document's name and the text. */
    fun parts(question: NightQuestion, skip: Int, limit: Int): List<Pair<String, String>>

    /** What [texts] say about the question, in a few lines, or null when the model did not answer. */
    suspend fun note(question: NightQuestion, texts: List<Pair<String, String>>): String?

    /** True once an answer stands in the chat. */
    suspend fun answer(question: NightQuestion): Boolean

    /** Nobody is looking, so this is a notification. */
    fun tell(answered: Boolean)
}

/**
 * Answers the questions that were left for the night (ADR-042). Android lets such work run for minutes at a time, so
 * after every step it is stored how far it got.
 */
class NightWork(private val desk: NightDesk) {
    /** Returns whether something is left for later. Can be cancelled at any time. */
    suspend fun run(): Boolean {
        for (first in desk.questions()) {
            if (!desk.mayWork()) return true
            // Counted before it starts, so that a question which ends the app cannot do so every night.
            var question = first.copy(tries = first.tries + 1)
            if (first.tries >= MOST_TRIES) {
                desk.remove(first)
                desk.tell(answered = false)
                continue
            }
            desk.save(question)
            if (!desk.load(question.modelId)) continue

            while (question.readAll) {
                if (!desk.mayWork()) return true
                val texts = desk.parts(question, question.chunksRead, PARTS_AT_ONCE)
                if (texts.isEmpty()) break
                val note = desk.note(question, texts) ?: break // then it answers from what it has
                // Reading on is progress, not another try.
                question = question.copy(notes = add(question.notes, note), chunksRead = question.chunksRead + texts.size, tries = first.tries)
                if (question.notes.length > MOST_NOTES) {
                    val shorter = desk.note(question, listOf(OWN_NOTES to question.notes))
                    question = question.copy(notes = (shorter ?: question.notes).takeLast(MOST_NOTES))
                }
                desk.save(question)
            }

            if (!desk.mayWork()) return true
            question = question.copy(tries = first.tries + 1)
            desk.save(question)
            if (desk.answer(question)) {
                desk.remove(question)
                desk.tell(answered = true)
            }
        }
        return desk.questions().isNotEmpty()
    }

    private fun add(notes: String, note: String): String =
        if (note.isBlank() || note.trim().trimEnd('.').equals(NOTHING, ignoreCase = true)) notes else "$notes\n$note".trim()

    companion object {
        const val MOST_TRIES = 3

        /** What the model writes when a text says nothing about the question. */
        const val NOTHING = "NOTHING"
        const val OWN_NOTES = "Your own notes so far"

        /** About 1,500 tokens, which also fits the smallest context beside a long answer. */
        const val PARTS_AT_ONCE = 5
        const val MOST_NOTES = 5_000
    }
}
