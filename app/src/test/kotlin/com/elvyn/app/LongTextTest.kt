package com.elvyn.app

import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.ChatRoom
import com.elvyn.core.common.MessageAttachment
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.TextSafety
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LongTextTest {
    init { TestTexts.useEnglish() }

    private val pasted = (1..2_000).joinToString(" ") { "Line $it of the long report is about shelf $it." } + "\n\nWhich shelf holds the key?"

    private fun message(text: String, vararg attachments: MessageAttachment) =
        ChatMessage(id = "q", conversationId = "c", projectId = null, parentMessageId = null, role = MessageRole.USER, content = text, attachments = attachments.toList(), createdAtMs = 1)

    @Test
    fun aQuestionPast4096TokensIsReadAtOnceWhereItFitsAndInPartsWhereNot() {
        val text = "word ".repeat(4_000) // 5,000 tokens
        assertTrue(LongText.isTooLong(text, 4_096, null))
        assertFalse("a phone with room for more reads it at once", LongText.isTooLong(text, 8_192, null))
        assertFalse(LongText.isTooLong("word ".repeat(1_500), 4_096, null))
    }

    @Test
    fun nothingOfALongTextIsLeftOut() {
        for (text in listOf(pasted, "क्या बात है। ".repeat(3_000), "x".repeat(30_000), "\uD83D\uDE00".repeat(9_000))) {
            val parts = LongText.parts(text, 4_096)
            assertTrue(parts.all { TextSafety.estimateTokens(it) <= 4_096 * 3 / 8 })
            assertEquals(text.filterNot(Char::isWhitespace), parts.joinToString("").filterNot(Char::isWhitespace))
            assertFalse("no emoji is cut in two", parts.any { it.first().isLowSurrogate() })
        }
    }

    @Test
    fun aLongMessageIsAnsweredFromTheNotesOfAllItsParts() = runBlocking {
        val asks = mutableListOf<List<PromptTurn>>()
        val shown = mutableListOf<Pair<Int, Int>>()
        val notes = LongText.read(pasted, 4_096, { part, parts -> shown += part to parts }) { ask ->
            asks += ask
            val part = ask.last().content.substringBefore("The question:")
            if ("shelf 1234." in part) "The key: shelf 1234." else Notes.NOTHING
        }!!
        assertEquals(asks.size, shown.last().second)
        assertEquals((1..asks.size).toList(), shown.map { it.first })
        assertTrue("every part is read for what the user asks", asks.all { "Which shelf holds the key?" in it.last().content })
        assertTrue("each one fits beside the notes", asks.all { ask -> ask.sumOf { TextSafety.estimateTokens(it.content) } + 350 < 4_096 - ChatRoom.TEMPLATE })

        val question = message(pasted, notes)
        val prompt = LongText.forPrompt(question, 4_096)
        assertTrue("The key: shelf 1234." in prompt && "Which shelf holds the key?" in prompt)
        assertFalse(LongText.isTooLong(prompt, 4_096, null))
        assertFalse(LongText.isTooLong(LongText.forPrompt(question, 2_048), 2_048, null))
        assertEquals("Too long to read at once, so Coco read it in ${asks.size} parts and answers from its notes.", LongText.note(question))
        assertEquals("later questions see the notes too", prompt, ChatTurnPlanner.history(listOf(question), 4_096).single().content)
    }

    @Test
    fun whatTheModelOverlooksIsFoundByItsWords() = runBlocking {
        // On the emulator a small model wrote "nothing" for every part and then made an answer up.
        val shelves = (1..200).joinToString(" ") { "Shelf $it holds ${if (it == 77) "the golden key" else "old letters"}." }
        for (text in listOf("$shelves What does shelf 77 hold?", "What does shelf 77 hold? $shelves")) {
            val notes = LongText.read(text, 2_048, { _, _ -> }) { Notes.NOTHING }!!
            assertTrue(notes.preview, "Shelf 77 holds the golden key." in notes.preview)
            assertTrue("Shelf 77 holds the golden key." in LongText.forPrompt(message(text, notes), 2_048))
        }
        assertEquals("", LongText.passages("word ".repeat(9_000), 500))
        val nothing = LongText.read("word ".repeat(9_000), 4_096, { _, _ -> }) { Notes.NOTHING }!!
        assertTrue("then it is told to say so", "found nothing in it" in LongText.forPrompt(message("word", nothing), 4_096))
    }

    @Test
    fun aStopEndsTheReadingAndLeavesNoHalfNotes() = runBlocking {
        var asked = 0
        assertNull(LongText.read(pasted, 4_096, { _, _ -> }) { if (++asked == 3) null else "something" })
        assertEquals(3, asked)
    }

    @Test
    fun aTextWithoutEndIsReadUpToAPointAndSaysSo() = runBlocking {
        var asked = 0
        val notes = LongText.read("word ".repeat(200_000), 4_096, { _, _ -> }) { asked++; Notes.NOTHING }!!
        assertEquals(LongText.MOST_PARTS, asked)
        val question = message("word", notes)
        assertTrue(LongText.note(question)!!.startsWith("Very long: Coco read only the first 24 of "))
        assertTrue("Only the first 24 of" in LongText.forPrompt(question, 4_096))
    }

    @Test
    fun longNotesAreShortenedSoThatTheyFit() = runBlocking {
        val notes = LongText.read(pasted, 2_048, { _, _ -> }) { ask -> if (Notes.OWN_NOTES in ask.last().content) "short" else "a fact ".repeat(200) }!!
        assertTrue(TextSafety.estimateTokens(notes.preview) <= 512)
    }

    @Test
    fun anOrdinaryMessageIsSentAsWritten() {
        assertEquals("hello", LongText.forPrompt(message("hello"), 2_048))
        assertNull(LongText.note(message("hello")))
    }
}
