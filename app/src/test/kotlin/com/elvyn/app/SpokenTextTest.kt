package com.elvyn.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenTextTest {
    @Test
    fun marksAndCodeAreNotReadOut() {
        val reply = "# Files\n\n- **ls** lists `files`\n- see [the manual](https://example.org/ls)\n\n```sh\nls -la\n```\nThat is *all*. 3 * 4 = 12, snake_case stays."
        assertEquals("Files\nls lists files\nsee the manual\nThat is all. 3 * 4 = 12, snake_case stays.", SpokenText.plain(reply))
        assertEquals("a table is read cell by cell", "Name Size\na 1", SpokenText.plain("| Name | Size |\n|---|---|\n| a | 1 |").replace(Regex(" ?\\n ?"), "\n"))
        assertEquals("", SpokenText.plain("```\nonly code"))
    }

    @Test
    fun aGrowingReplyIsReadSentenceBySentenceAndNothingTwice() {
        val reply = "It costs 3.5 euros. Is that fine? Yes!\n1. First\n2. Second\n```\ncode. more code.\n```\nThe end"
        for (step in listOf(1, 3, 7, 1000)) {
            val feed = SentenceFeed()
            val spoken = mutableListOf<String>()
            for (length in (step..reply.length step step)) feed.next(reply.substring(0, length), false).let { if (it.isNotEmpty()) spoken += it }
            feed.next(reply, true).let { if (it.isNotEmpty()) spoken += it }
            assertEquals("in steps of $step", "It costs 3.5 euros. Is that fine? Yes! 1. First 2. Second The end", spoken.joinToString(" ").replace('\n', ' '))
            if (step == 1) assertEquals("the first sentence does not wait for the second", "It costs 3.5 euros.", spoken.first())
        }
    }

    @Test
    fun otherLanguagesEndSentencesTheirOwnWay() {
        assertEquals(4, SpokenText.finishedLength("你好吗。好"))
        assertEquals("यह ठीक है।".length, SpokenText.finishedLength("यह ठीक है। और"))
    }

    @Test
    fun aLongTextIsCutWithoutLosingAWord() {
        val text = (1..400).joinToString(" ") { "Word$it is here${if (it % 7 == 0) "." else ""}" }
        val pieces = SpokenText.pieces(text, 200)
        assertTrue(pieces.all { it.length <= 200 && it.isNotBlank() })
        assertEquals(text, pieces.joinToString(" "))
        assertEquals(listOf("aaaa", "aaaa", "aa"), SpokenText.pieces("a".repeat(10), 4))
        assertTrue(SpokenText.pieces("  ", 10).isEmpty())
    }

    @Test
    fun theLettersChooseTheVoice() {
        assertEquals("hi", SpokenText.language("नमस्ते, this is Hindi में लिखा हुआ है"))
        assertEquals("ml", SpokenText.language("കേരളത്തിന്റെ തലസ്ഥാനം തിരുവനന്തപുരം ആണ്."))
        assertEquals("ja", SpokenText.language("東京の天気"))
        assertEquals("zh", SpokenText.language("北京的天气"))
        assertNull(SpokenText.language("Plain English, 100%"))
        assertNull(SpokenText.language("12 + 3"))
    }

    @Test
    fun aReplyThatGoesOnIsNotReadFromTheBeginning() {
        val old = "One sentence. Another one."
        val feed = SentenceFeed(known = old)
        assertEquals("", feed.next(old, ended = false))
        assertEquals("And the rest.", feed.next("$old And the rest.", ended = true).trim())
    }
}
