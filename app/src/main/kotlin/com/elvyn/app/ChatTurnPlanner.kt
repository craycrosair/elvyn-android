package com.elvyn.app

import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.GenerationFinishReason
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.MessageStatus
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.models.ModelCatalog

/** The question to answer again, and the chat as it was before that question. */
data class RegeneratePlan(val question: ChatMessage, val before: List<ChatMessage>)

/** Whether Coco made a picture here instead of writing a reply, or tried to. */
internal val ChatMessage.isPicture: Boolean get() = modelId == ModelCatalog.PICTURES_ID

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

    /** What the model is shown of the chat so far, for a model that holds [context] tokens. A picture that Coco made is only named: a model sees the photos of the user. */
    fun history(branch: List<ChatMessage>, context: Int): List<PromptTurn> = shown(branch).map { PromptTurn(it.role.name.lowercase(), LongText.forPrompt(it, context), if (it.role == MessageRole.USER) it.photoIds else emptyList()) }

    /** A stopped reply counts as far as it got, so "go on" can work. */
    fun shown(branch: List<ChatMessage>): List<ChatMessage> = branch.filter {
        !(it.isPicture && it.photoIds.isEmpty()) && (it.content.isNotBlank() || it.photoIds.isNotEmpty()) && when (it.status) {
            MessageStatus.COMPLETE, MessageStatus.INCOMPLETE -> true
            MessageStatus.CANCELLED -> it.content != CANCELLED_BEFORE_OUTPUT
            MessageStatus.STREAMING, MessageStatus.ERROR -> false
        }
    }

    /** Whether the Continue button makes sense: the reply ended early and has a text to go on from. */
    fun canGoOn(reply: ChatMessage): Boolean = !reply.isPicture && reply.role == MessageRole.ASSISTANT && shown(listOf(reply)).isNotEmpty() &&
        reply.status != MessageStatus.COMPLETE && reply.generationDiagnostics?.finishReason != GenerationFinishReason.REPEATING
}
