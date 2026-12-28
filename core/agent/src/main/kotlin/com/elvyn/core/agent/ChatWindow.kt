package com.elvyn.core.agent

import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.TextSafety
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * How much of a chat the model still sees word by word.
 *
 * Whenever the first message changes, the model reads everything after it again. So the chat grows until it is [full] and
 * then loses its older half at once, instead of a little with every message. It is worked out from the beginning of the
 * chat every time: the result for a chat with one more message is the same as before unless that message filled it.
 */
class ChatWindow private constructor(
    /** Index of the first message that is kept. */
    val first: Int,
    /** What is kept. Very long messages may have lost their middle. */
    val kept: List<PromptTurn>,
    /** How often the chat was full so far, and lost its older half or the middle of long messages. */
    val cuts: Int,
    private val size: Int,
    private val full: Int,
) {
    /** Whether the next messages will bring another cut. */
    val nearlyFull: Boolean get() = size * 5 >= full * 4

    /** For one question that leaves less room than usual, [budget] in tokens. The newest question and reply stay, however short. */
    fun fitting(budget: Int): List<PromptTurn> {
        var from = 0
        var left = size
        while (from < kept.size && left > budget) left -= tokens(kept[from++])
        while (from < kept.size && !kept[from].isQuestion) from++
        if (from < kept.size || kept.isEmpty()) return kept.drop(from)
        val last = kept.drop(kept.indexOfLast { it.isQuestion }.coerceAtLeast(0))
        val each = budget / last.size.coerceAtLeast(1) - 8 // the role costs a few
        return if (each < LEAST_WORTH_KEEPING) emptyList() else last.map { it.shortened(each) }
    }

    companion object {
        private const val LEAST_WORTH_KEEPING = 60
        private const val USUALLY_FULL = 4_096

        fun of(chat: List<PromptTurn>, context: Int): ChatWindow {
            // Every word that the model still sees slows down each one it writes: with 12,000 tokens it writes at less than
            // half the speed that it has with 3,000 (ADR-049). So a chat does not fill a big context just because it could.
            val most = context * 5 / 8
            val low = minOf(context * 3 / 8, 2_048)
            val longest = low / 2
            val kept = ArrayDeque<PromptTurn>()
            var first = 0
            var size = 0
            var cuts = 0
            val usual = minOf(most, USUALLY_FULL)
            var full = usual
            for ((i, turn) in chat.withIndex()) {
                kept += turn
                size += tokens(turn)
                full = usual
                if (size <= usual) continue
                // A long text that the user pasted is what the next questions are about. It stays whole while there is room.
                full = minOf(most, USUALLY_FULL + kept.sumOf { if (it.isQuestion) (tokens(it) - longest).coerceAtLeast(0) else 0 })
                if (size <= full) continue
                cuts++
                for (j in kept.indices) kept[j] = kept[j].shortened(longest)
                size = kept.sumOf(::tokens)
                while (first < i && size > low) {
                    size -= tokens(kept.removeFirst())
                    first++
                }
                // Models expect a chat to begin with the user.
                while (first < i && !kept.first().isQuestion) {
                    size -= tokens(kept.removeFirst())
                    first++
                }
                full = usual
            }
            return ChatWindow(first, kept.toList(), cuts, size, full)
        }

        private val PromptTurn.isQuestion: Boolean get() = role.equals("user", ignoreCase = true)

        private fun PromptTurn.shortened(tokens: Int): PromptTurn =
            if (tokens(this) - photos.size * ContextAssembler.PHOTO_TOKENS <= tokens) this else copy(content = TextSafety.shortened(content, tokens - 20))

        private fun tokens(turn: PromptTurn): Int =
            TextSafety.estimateTokens("${turn.role}: ${turn.content}") + turn.photos.size * ContextAssembler.PHOTO_TOKENS
    }
}

/**
 * What the model wrote about a chat shortly before it was full, for when its older half is gone.
 *
 * [cuts] is how often the chat had been full before, [through] the newest question the model saw when it wrote this.
 */
@Serializable
data class ChatSummary(val text: String, val cuts: Int, val through: String)

/** Stored as text in `Conversation.rollingSummary`, which no earlier version wrote. */
object ChatSummaries {
    /** In characters. */
    const val LONGEST = 1_600

    /** One can be waiting for the next cut while the one before it is still in use, and a branch may go back further. */
    private const val KEPT = 4
    private val json = Json { ignoreUnknownKeys = true }

    fun add(stored: String?, summary: ChatSummary): String =
        json.encodeToString((read(stored).filterNot { it.cuts == summary.cuts } + summary.copy(text = summary.text.trim().take(LONGEST))).takeLast(KEPT))

    /** Whether the summary for the next cut is there already. */
    fun covers(stored: String?, cuts: Int, ids: List<String>): Boolean = read(stored).any { it.cuts == cuts && it.through in ids }

    /**
     * The summary for a chat with the messages [ids] that has been cut so often. It stays the same until the next cut,
     * because a change would make the model read the whole chat again. One that was written in another branch says
     * things that never happened in this one, so it does not count.
     */
    fun pick(stored: String?, cuts: Int, ids: List<String>): String? =
        read(stored).lastOrNull { it.cuts < cuts && it.through in ids }?.text

    private fun read(stored: String?): List<ChatSummary> = if (stored.isNullOrBlank()) emptyList() else try {
        json.decodeFromString(stored)
    } catch (_: SerializationException) {
        emptyList()
    }

    /** What the model is asked after a reply, while the whole chat is still in its memory. */
    const val ASK = "Note from the app, not from the user: this chat is getting long, and its older messages will soon be left out. " +
        "Write down what you need to go on without them, in at most 150 words and in the language of the chat: what the user wants, " +
        "what was decided, names, numbers and facts, and what is still open. Write only these notes."
}
