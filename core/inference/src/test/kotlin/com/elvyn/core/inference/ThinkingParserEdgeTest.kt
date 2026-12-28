package com.elvyn.core.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThinkingParserEdgeTest {
    @Test
    fun handlesNestedOrphanUnclosedMultipleAndEmojiStreams() {
        // Nested <think>
        val (ans1, think1) = ThinkingTagParser.split("<think>outer <think>inner</think> still outer</think>Final!")
        assertEquals("Final!", ans1)
        assertEquals("outer inner still outer", think1)

        // Orphan closing tag
        val (ans2, think2) = ThinkingTagParser.split("Hello</think> world")
        assertEquals("Hello world", ans2)
        assertNull(think2)

        // Unclosed interrupted stream (Stop pressed mid-thinking)
        val (ans3, think3) = ThinkingTagParser.split("<think>halfway thought")
        assertEquals("", ans3)
        assertEquals("halfway thought", think3)

        // Multiple blocks + 4-byte emoji
        val (ans4, think4) = ThinkingTagParser.split("<think>a</think>Hi 🚀 <think>b</think>there")
        assertEquals("Hi 🚀 there", ans4)
        assertEquals("ab", think4)

        // Single-character streaming split
        val splitter = ThinkingStreamSplitter()
        val raw = "<think>ok</think>Done!"
        val streamed = buildList {
            for (ch in raw) addAll(splitter.push(ch.toString()))
            addAll(splitter.flush())
        }
        val thinkOut = streamed.filter { it.isThinking }.joinToString("") { it.text }
        val ansOut = streamed.filterNot { it.isThinking }.joinToString("") { it.text }
        assertEquals("ok", thinkOut)
        assertEquals("Done!", ansOut)
        assertTrue(ansOut.isNotEmpty())
    }

    @Test
    fun understandsHowGemmaMarksItsThinking() {
        val raw = "<|channel>thought\nThe user asks for 2 < 3.<channel|>Yes, 2 < 3."
        assertEquals("Yes, 2 < 3." to "The user asks for 2 < 3.", ThinkingTagParser.split(raw))
        assertEquals("nothing thought", "Yes." to null, ThinkingTagParser.split("<|channel>thought\n<channel|>Yes."))

        val splitter = ThinkingStreamSplitter()
        val shown = raw.flatMap { splitter.push(it.toString()) } + splitter.flush()
        assertEquals("Yes, 2 < 3.", shown.filterNot { it.isThinking }.joinToString("") { it.text })
    }
}
