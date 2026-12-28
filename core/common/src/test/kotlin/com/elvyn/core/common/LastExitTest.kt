package com.elvyn.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LastExitTest {
    @Test
    fun androidsMemoryLimitIsRecognisedInBothOfItsForms() {
        assertEquals(LastExit.APP_MEMORY_LIMIT, LastExit.of(17, null, importance = 400))
        assertEquals(LastExit.APP_MEMORY_LIMIT, LastExit.of(13, "MemoryLimiter:AnonSwap limit", importance = 400))
        assertEquals(LastExit.ORDINARY, LastExit.of(13, "something else", importance = 100))
    }

    @Test
    fun aBackgroundAppThatIsClosedForMemoryIsNotTheModelsFault() {
        assertEquals(LastExit.OUT_OF_MEMORY_IN_USE, LastExit.of(3, null, importance = 100))
        assertEquals("a reply in the background", LastExit.OUT_OF_MEMORY_IN_USE, LastExit.of(3, null, importance = 125))
        assertEquals(LastExit.ORDINARY, LastExit.of(3, null, importance = 400))
        assertFalse(LastExit.ORDINARY.blamesTheModel)
    }

    @Test
    fun theUserIsToldWhatHappensNext() {
        assertTrue("needs less memory" in LastExit.explain(LastExit.APP_MEMORY_LIMIT, "Ling", copied = true))
        assertTrue("smaller model" in LastExit.explain(LastExit.OUT_OF_MEMORY_IN_USE, "Ling", copied = false))
        assertFalse("smaller model" in LastExit.explain(LastExit.ORDINARY, "Ling", copied = false))
    }
}
