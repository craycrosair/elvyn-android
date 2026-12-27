package com.elvyn.core.memory

import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryScope

/** Only a request to forget has this key, so it needs no column of its own (AUD-002). */
const val FORGET_KEY_PREFIX = "forget."

val MemoryRecord.isForgetRequest: Boolean get() = entityKey.startsWith(FORGET_KEY_PREFIX)

data class ForgetMatch(val memory: MemoryRecord, val identicalWording: Boolean)

/**
 * Lists the memories a "Forget …" request may mean. It only suggests: the owner ticks and confirms.
 * Close wording can be about someone else ("my sister lives in Kochi"), so only identical wording
 * may be ticked in advance.
 */
object ForgetMatcher {
    private const val MIN_SHARED_WORDS = 0.5

    fun find(request: MemoryRecord, memories: List<MemoryRecord>): List<ForgetMatch> {
        val wanted = meaningfulWords(request.content)
        val exact = normalize(request.content)
        return memories
            .filter { !it.isForgetRequest && inReach(request, it) }
            .mapNotNull { memory ->
                val identical = normalize(memory.content) == exact
                val shared = if (wanted.isEmpty()) {
                    0.0
                } else {
                    // The key names facts the text does not, such as identity.user_name.
                    val held = meaningfulWords(memory.content + " " + memory.entityKey.substringAfter('.'))
                    wanted.count { it in held }.toDouble() / wanted.size
                }
                if (identical || shared >= MIN_SHARED_WORDS) ForgetMatch(memory, identical) to shared else null
            }
            .sortedWith(
                compareByDescending<Pair<ForgetMatch, Double>> { it.first.identicalWording }
                    .thenByDescending { it.second }
                    .thenByDescending { it.first.memory.updatedAtMs },
            )
            .map { it.first }
    }

    /** A request reaches Global memories and those of the project it was made in, never another project. */
    fun inReach(request: MemoryRecord, memory: MemoryRecord): Boolean =
        memory.scope == MemoryScope.GLOBAL ||
            (request.scope == MemoryScope.PROJECT && memory.projectId == request.projectId)

    fun normalize(text: String): String = words(text).joinToString(" ")

    private fun words(text: String) = WORD.findAll(text.lowercase()).map { it.value }

    private fun meaningfulWords(text: String): Set<String> =
        words(text).filter { it.length >= 2 && it !in FILLER }.map(::stem).toSet()

    private fun stem(word: String): String {
        val suffix = SUFFIXES.firstOrNull { word.length - it.length >= 3 && word.endsWith(it) } ?: return word
        return word.dropLast(suffix.length)
    }

    private val WORD = Regex("[\\p{L}\\p{N}]+")
    private val SUFFIXES = listOf("ences", "ence", "ing", "ed", "es", "s", "e")
    private val FILLER = setOf(
        "the", "an", "in", "on", "at", "to", "is", "are", "was", "were", "be", "been", "am", "of", "my", "me", "mine",
        "you", "your", "that", "this", "it", "its", "and", "or", "for", "with", "about", "from", "so", "any", "as",
        "what", "where", "when", "who", "how", "which", "do", "does", "did", "have", "has", "had", "ve", "ll", "re",
        "all", "every", "everything", "anything", "something", "know", "said", "say", "told", "tell", "let", "up",
        "please", "thanks", "remember", "memory", "memories", "saved", "fact",
    )
}
