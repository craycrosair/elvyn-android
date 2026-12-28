package com.elvyn.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareAndLockTest {
    @Test
    fun theLockComesAtTheStartAndAfterAMinuteAwayOnly() {
        var now = 1_000_000L
        val lock = AppLock { now }
        assertTrue("the start of the app", lock.isDue())
        lock.left()
        now += 30_000
        assertFalse("the photo picker was open", lock.isDue())
        lock.left()
        now += AppLock.GRACE_MS + 1
        assertTrue(lock.isDue())
        lock.left()
        assertFalse(lock.isDue())
    }

    @Test
    fun sharedWordsKeepWhatWasTypedAndLeaveRoomForAQuestion() {
        assertEquals("A page\nhttps://example.org\n\n", SharedInput.addTo("", (SharedInput.words("A page", " https://example.org ") as SharedInput.Words).text))
        assertEquals("Explain this:\n\nsome words\n\n", SharedInput.addTo("Explain this: ", "some words"))
        assertEquals(SharedInput.Words("A page https://example.org"), SharedInput.words("A page", "A page https://example.org"))
        assertEquals(SharedInput.Words("only a title"), SharedInput.words("only a title", null))
        assertNull(SharedInput.words(" ", ""))
        assertEquals(SharedInput.MOST_CHARS, (SharedInput.words(null, "x".repeat(300_000)) as SharedInput.Words).text.length)
    }

    @Test
    fun anotherAppCannotMakeElvynReadItsOwnFiles() {
        val own = "com.elvyn.app"
        assertTrue(SharedInput.isForeign("content", "com.android.providers.media", own))
        assertFalse(SharedInput.isForeign("content", "com.elvyn.app.camera", own))
        assertFalse(SharedInput.isForeign("content", "0@com.elvyn.app.camera", own))
        assertFalse(SharedInput.isForeign("file", "", own))
        assertFalse(SharedInput.isForeign("file", "/data/data/com.elvyn.app/databases/x", own))
        assertFalse(SharedInput.isForeign(null, null, own))
    }
}
