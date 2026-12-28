package com.elvyn.app

import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.MessageStatus
import com.elvyn.core.common.PromptTurn

/** The question to answer again, and the chat as it was before that question. */
data class RegeneratePlan(val question: ChatMessage, val before: List<ChatMessage>)

/** Decides which messages belong to a turn. Free of Android and database code, so it can be tested. */
object ChatTurnPlanner {
    /** Text of a reply that was stopped before its first word. It is a note to the user, not something the model said. */
    const val CANCELLED_BEFORE_OUTPUT = "(cancelled before output)"

    /**
     * The new answer hangs under the same question, next to the old one. The old answer must not be in the prompt,
     * or the model would see its own reply and the question a second time (AUD-010).
     */
    fun regenerate(branch: List<ChatMessage>): RegeneratePlan? {
        val at = branch.indexOfLast { it.role == MessageRole.USER }
        return if (at < 0) null else RegeneratePlan(branch[at], branch.subList(0, at).toList())
    }

    /** What the model is shown of the chat so far. A stopped reply counts as far as it got, so "go on" can work. */
    fun history(branch: List<ChatMessage>): List<PromptTurn> = branch.filter {
        (it.content.isNotBlank() || it.photoIds.isNotEmpty()) && when (it.status) {
            MessageStatus.COMPLETE, MessageStatus.INCOMPLETE -> true
            MessageStatus.CANCELLED -> it.content != CANCELLED_BEFORE_OUTPUT
            MessageStatus.STREAMING, MessageStatus.ERROR -> false
        }
    }.map { PromptTurn(it.role.name.lowercase(), it.content, it.photoIds) }
}
