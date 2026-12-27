package com.elvyn.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {
    @Test
    fun parsesHeadingsBulletsCodeBlocksAndTables() {
        val sample = """
            # Title
            Hello `world` with **bold**.
            - Item one
            - Item two

            ```kotlin
            val x = 42
            ```

            | A | B |
            | --- | --- |
            | 1 | 2 |
        """.trimIndent()
        val blocks = MarkdownBlockParser.parse(sample)
        assertTrue(blocks.any { it is MdBlock.Heading && it.level == 1 && it.text == "Title" })
        assertTrue(blocks.any { it is MdBlock.Bullet && it.text == "Item one" })
        assertTrue(blocks.any { it is MdBlock.CodeBlock && it.language == "kotlin" && it.code == "val x = 42" })
        val table = blocks.filterIsInstance<MdBlock.Table>().single()
        assertEquals(listOf("A", "B"), table.headers)
        assertEquals(listOf(listOf("1", "2")), table.rows)
    }

    @Test
    fun handlesUnclosedCodeFenceSafely() {
        val blocks = MarkdownBlockParser.parse("```python\nprint('hi')")
        val code = blocks.single() as MdBlock.CodeBlock
        assertEquals("python", code.language)
        assertEquals("print('hi')", code.code)
    }

    @Test
    fun parsesNumberedListsBlockquotesRulesAndMathBlocks() {
        val sample = """
            > Offline encrypted note
            ---
            1. First step
            2. Second step

            $$
            E = mc^2
            $$
        """.trimIndent()
        val blocks = MarkdownBlockParser.parse(sample)
        assertTrue(blocks.any { it is MdBlock.Blockquote && it.text == "Offline encrypted note" })
        assertTrue(blocks.any { it is MdBlock.HorizontalRule })
        assertTrue(blocks.any { it is MdBlock.Numbered && it.number == "1" && it.text == "First step" })
        assertTrue(blocks.any { it is MdBlock.Numbered && it.number == "2" && it.text == "Second step" })
        assertTrue(blocks.any { it is MdBlock.MathBlock && it.expression == "E = mc^2" })
    }

    @Test
    fun incrementalStreamingParserKeepsOpenCodeBlocksAndMatchesFinalOutput() {
        val inc = IncrementalMarkdownState()
        val step1 = "First paragraph.\n\n```kotlin\nfun hi() {\n"
        val step2 = "$step1\n    return\n}\n```\n\nDone."
        val b1 = inc.update(step1)
        assertEquals(2, b1.size)
        assertTrue(b1[0] is MdBlock.Paragraph)
        assertTrue(b1[1] is MdBlock.CodeBlock)

        val b2 = inc.update(step2)
        val full = MarkdownBlockParser.parse(step2)
        assertEquals(full.size, b2.size)
        assertEquals((full[1] as MdBlock.CodeBlock).code, (b2[1] as MdBlock.CodeBlock).code)
        assertEquals("Done.", (b2[2] as MdBlock.Paragraph).text)
    }

    @Test
    fun syntaxHighlighterStylesKeywordsStringsCommentsAndSkipsOversizedBlocks() {
        val styled = SyntaxHighlighter.highlight(
            code = "// greeting\nval msg = \"hello\"\nval count = 42",
            language = "kotlin",
        )
        assertTrue("Expected span styles on Kotlin snippet", styled.spanStyles.size >= 4)

        val huge = "x".repeat(25_000)
        val unstyled = SyntaxHighlighter.highlight(huge, "kotlin")
        assertTrue(unstyled.spanStyles.isEmpty())
    }

    /** AUD-028: the same text again used to lose everything after the last blank line. */
    @Test
    fun theSameTextTwiceGivesTheSameBlocks() {
        val live = IncrementalMarkdownState()
        val text = "First paragraph.\n\nSecond one is still being written"
        val first = live.update(text)
        assertEquals(2, first.size)
        assertEquals(first, live.update(text))
        assertEquals(MarkdownBlockParser.parse("$text."), live.update("$text."))
    }
}
