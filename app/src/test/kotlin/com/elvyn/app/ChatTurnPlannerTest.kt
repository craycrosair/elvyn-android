package com.elvyn.app

import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.MessageAttachment
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.MessageStatus
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.models.ModelCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** AUD-010: regenerating sent the old question and the old answer along with the question asked again. */
class ChatTurnPlannerTest {
    private fun message(id: String, role: MessageRole, content: String, status: MessageStatus = MessageStatus.COMPLETE) =
        ChatMessage(id = id, conversationId = "c", projectId = null, parentMessageId = null, role = role, content = content, status = status, createdAtMs = 0L)

    private val first = message("u1", MessageRole.USER, "first question")
    private val firstAnswer = message("a1", MessageRole.ASSISTANT, "first answer")
    private val second = message("u2", MessageRole.USER, "second question")
    private val secondAnswer = message("a2", MessageRole.ASSISTANT, "second answer")

    @Test
    fun regeneratingLeavesTheOldQuestionAndAnswerOutOfTheHistory() {
        val plan = ChatTurnPlanner.regenerate(listOf(first, firstAnswer, second, secondAnswer))!!
        assertEquals("The new answer hangs under the question that is already stored", second, plan.question)
        assertEquals(listOf(first, firstAnswer), plan.before)
    }

    @Test
    fun regeneratingTheFirstMessageStartsFromAnEmptyChat() {
        val plan = ChatTurnPlanner.regenerate(listOf(first, firstAnswer))!!
        assertEquals(first, plan.question)
        assertEquals(emptyList<ChatMessage>(), plan.before)
        assertNull(ChatTurnPlanner.regenerate(emptyList()))
    }

    @Test
    fun aStoppedReplyCountsAsFarAsItGotButNotesAndErrorsDoNot() {
        val history = ChatTurnPlanner.history(
            listOf(
                first,
                message("a1", MessageRole.ASSISTANT, "half an ans", MessageStatus.CANCELLED),
                second,
                message("a2", MessageRole.ASSISTANT, ChatTurnPlanner.CANCELLED_BEFORE_OUTPUT, MessageStatus.CANCELLED),
                message("a3", MessageRole.ASSISTANT, "Native error", MessageStatus.ERROR),
                message("a4", MessageRole.ASSISTANT, "", MessageStatus.STREAMING),
            ),
            context = 4096,
        )
        assertEquals(listOf(PromptTurn("user", "first question"), PromptTurn("assistant", "half an ans"), PromptTurn("user", "second question")), history)
    }

    /** The chat model has no eyes for them, or would pay for reading them again with every message. */
    @Test
    fun aPictureThatCocoMadeIsNamedButNotShownToTheChatModel() {
        fun picture(id: String, status: MessageStatus, photo: Boolean) = message(id, MessageRole.ASSISTANT, "Here is your picture: a fox", status).copy(
            modelId = ModelCatalog.PICTURES_ID,
            attachments = if (photo) listOf(MessageAttachment("p1", MessageAttachment.PHOTO, "Picture")) else emptyList(),
        )
        val question = first.copy(attachments = listOf(MessageAttachment("mine", MessageAttachment.PHOTO, "Photo")))
        val unfinished = picture("a2", MessageStatus.INCOMPLETE, photo = false)
        val history = ChatTurnPlanner.history(listOf(question, picture("a1", MessageStatus.COMPLETE, photo = true), second, unfinished), context = 4096)
        assertEquals(
            listOf(PromptTurn("user", "first question", listOf("mine")), PromptTurn("assistant", "Here is your picture: a fox"), PromptTurn("user", "second question")),
            history,
        )
        assertFalse("A picture cannot be written on", ChatTurnPlanner.canGoOn(unfinished))
    }
}
