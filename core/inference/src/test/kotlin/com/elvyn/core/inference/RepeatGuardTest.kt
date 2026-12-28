package com.elvyn.core.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RepeatGuardTest {
    private fun guard(text: String, piece: Int = 7) = RepeatGuard().also { g -> text.chunked(piece).any(g::push) }

    @Test
    fun wordsThatRepeatForEverAreNoticedAndCutToOneCopy() {
        val good = "Here is the list you asked for.\n"
        for (loop in listOf("and so on, ", "I am sorry. ", "x", "The same paragraph, again and again, with quite a few words in it. ".repeat(6) + "\n")) {
            val text = good + loop.repeat(4_000 / loop.length + 5)
            val keep = guard(text).keep
            assertNotNull(loop, keep)
            assertEquals((good + loop).trim(), text.take(keep!!).trim())
        }
    }

    @Test
    fun ordinaryTextsAreLeftAlone() {
        val table = (1..300).joinToString("\n") { "| $it | ${it * it} | ok |" }
        val code = (1..200).joinToString("\n") { "    values[$it] = 0;" }
        for (text in listOf(table, code, "-".repeat(400) + "\n" + "word ".repeat(100), "ha ".repeat(200))) assertNull(guard(text).keep)
    }
}
