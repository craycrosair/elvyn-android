package com.elvyn.core.agent

import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.TextSafety
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatWindowTest {
    private fun chat(messages: Int, words: Int) = List(messages) { PromptTurn(if (it % 2 == 0) "user" else "assistant", "m$it " + "word ".repeat(words)) }
    private fun size(turns: List<PromptTurn>) = turns.sumOf { TextSafety.estimateTokens(it.content) }

    @Test
    fun aLongChatLosesItsOlderHalfNowAndThenInsteadOfALittleEveryTime() {
        for (context in listOf(2_048, 4_096, 8_192, 16_384)) {
            val all = chat(400, 60)
            val starts = (0..400 step 2).map { ChatWindow.of(all.take(it), context) }
            assertTrue("the kept part always fits", starts.all { size(it.kept) <= minOf(context * 5 / 8, 4_096) })
            assertTrue("and begins with the user", starts.all { it.kept.firstOrNull()?.role != "assistant" })
            val moves = starts.zipWithNext().count { (a, b) -> a.first != b.first }
            // Every move makes the model read all that is left again.
            assertTrue("$moves moves in 200 turns with $context", moves in 1..(400 * 85 / (minOf(context / 4, 2_048) - 200)))
            for ((a, b) in starts.zipWithNext()) assertTrue("a move leaves room for more", a.first == b.first || size(b.kept) <= context * 3 / 8 + 100)
            assertTrue("a cut is announced", starts.zipWithNext().all { (a, b) -> a.first == b.first || a.nearlyFull })
        }
    }

    @Test
    fun shortMessagesAreNotForgottenAfterFifteen() {
        assertEquals("60 short messages fit", 0, ChatWindow.of(chat(60, 5), 4_096).first)
    }

    @Test
    fun aVeryLongMessageLosesItsMiddleAndNotItsChat() {
        val answer = "Beginning. " + "word ".repeat(9_000) + "The end."
        val kept = ChatWindow.of(chat(2, 5) + PromptTurn("user", "write a lot") + PromptTurn("assistant", answer), 4_096).kept
        assertEquals(4, kept.size)
        assertEquals("so a summary is worth it", 1, ChatWindow.of(chat(2, 5) + PromptTurn("user", "write a lot") + PromptTurn("assistant", answer), 4_096).cuts)
        assertTrue(kept.last().content.startsWith("Beginning.") && kept.last().content.endsWith("The end."))
        assertTrue(TextSafety.estimateTokens(kept.last().content) <= 768)
    }

    @Test
    fun aPastedTextStaysWholeForTheNextQuestions() {
        val pasted = PromptTurn("user", "word ".repeat(6_000)) // 7,500 tokens
        val all = chat(4, 50) + pasted + PromptTurn("assistant", "It is about words.") + chat(4, 50)
        val window = ChatWindow.of(all, 16_384)
        assertEquals(0, window.cuts)
        assertTrue(pasted in window.kept)
        assertFalse("there is room for more questions about it", window.nearlyFull)
        assertEquals("not for ever", 1, ChatWindow.of(all + chat(30, 100), 16_384).cuts)
        assertEquals("a long reply does not slow down the chat after it", 1, ChatWindow.of(chat(1, 5) + pasted.copy(role = "assistant"), 16_384).cuts)
    }

    @Test
    fun aQuestionThatNeedsTheRoomStillSeesTheLastAnswer() {
        val window = ChatWindow.of(chat(10, 100), 4_096)
        assertEquals(10, window.fitting(5_000).size)
        val some = window.fitting(400)
        assertTrue(some.size in 2..8 && size(some) <= 400 && some.first().role == "user")
        val two = window.fitting(150)
        assertEquals(listOf("user", "assistant"), two.map { it.role })
        assertTrue(two.first().content.startsWith("m8 ") && size(two) <= 150)
        assertEquals(emptyList<PromptTurn>(), window.fitting(0))
    }

    @Test
    fun aSummaryStandsInForWhatIsGoneAndStaysUntilTheNextCut() {
        val ids = List(12) { "m$it" }
        val one = ChatSummaries.add(null, ChatSummary("first half", cuts = 0, through = "m4"))
        assertNull("nothing is gone yet", ChatSummaries.pick(one, 0, ids))
        assertEquals("first half", ChatSummaries.pick(one, 1, ids))
        assertTrue(ChatSummaries.covers(one, 0, ids))
        assertFalse(ChatSummaries.covers(one, 1, ids))

        val two = ChatSummaries.add(one, ChatSummary("both", cuts = 1, through = "m9"))
        assertEquals("written early, used after the next cut", "first half", ChatSummaries.pick(two, 1, ids))
        assertEquals("both", ChatSummaries.pick(two, 2, ids))
        assertEquals("another branch without m9 never heard of it", "first half", ChatSummaries.pick(two, 2, ids.take(9)))
        assertNull("a copy of the chat has other ids", ChatSummaries.pick(two, 2, List(12) { "x$it" }))
        assertNull("what cannot be read does not count", ChatSummaries.pick("not json", 2, ids))
    }

    @Test
    fun onlyAChatThatLostMessagesShowsItsSummary() {
        fun system(messages: Int) = ContextAssembler.assemble(
            userMessage = "next", projectName = null, projectInstructions = null, memoryHits = emptyList(), memoryBlockFenced = "",
            docCitations = emptyList(), activeSkills = emptyList(), rollingSummary = { "The user likes tea. ($it cuts)" }, recentMessages = chat(messages, 100),
        ).turns.first().content
        assertFalse("tea" in system(4))
        assertTrue(Regex("likes tea. \\(\\d+ cuts\\)").containsMatchIn(system(60)))
    }
}
