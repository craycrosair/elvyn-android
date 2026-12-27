package com.elvyn.core.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneLimitsTest {
    private val gib = 1024L * 1024L * 1024L
    private val everyday = 2_740_000_000L

    private fun check(file: Long, context: Int, total: Long, available: Long, freed: Long = 0) =
        ModelFit.check(file, context, PhoneMemory(total, available), freed)

    @Test
    fun aModeModelGetsItsFastCopyOnTheTargetPhone() {
        assertEquals(ModelFit.Copy, check(everyday, 4096, 11 * gib, 4 * gib))
        assertEquals(ModelFit.Copy, check(5 * gib, 4096, 11 * gib, 5 * gib))
        assertEquals(ModelFit.FileOnly, check(5 * gib, 4096, 11 * gib, 4 * gib))
    }

    @Test
    fun aFullPhoneLoadsWithoutTheCopy() {
        assertEquals(ModelFit.FileOnly, check(everyday, 4096, 8 * gib, gib))
        assertEquals("what the last model leaves counts", ModelFit.Copy, check(everyday, 4096, 8 * gib, gib, freed = everyday))
    }

    @Test
    fun aModelThatCannotWorkHereIsRefusedWithTheNumbers() {
        val refused = check(9 * gib, 4096, 12 * gib, 2 * gib) as ModelFit.TooBig
        assertTrue(refused.reason, refused.reason.startsWith("This model needs about 9.6 GB of memory, and this phone can give it about 7.8 GB."))
        assertTrue(check(everyday, 32768, 4 * gib, gib) is ModelFit.TooBig)
    }

    @Test
    fun nothingIsRefusedWithoutKnowingTheNumbers() {
        assertEquals(ModelFit.Copy, check(0, 4096, gib, 0))
        assertEquals(ModelFit.Copy, check(everyday, 4096, 0, 0))
    }

    @Test
    fun theSpeedReportComparesWithBefore() {
        val text = SpeedReport.text(
            modelName = "Qwen3.5 4B",
            engine = "llama.cpp",
            cores = "8, 2 of them fast, 3000 MHz",
            speeds = listOf(
                CoreSpeed("before", 10.0, 2.2),
                CoreSpeed("2 fast", 12.04, 6.0),
                CoreSpeed("4 any", 20.0, 5.0),
                CoreSpeed("before, again", 9.0, 1.8),
            ),
            heatBefore = 0,
            heatAfter = 3,
            version = "1.0",
        )
        assertTrue(text, "- 2 fast: 12.0 / 6.0" in text)
        assertTrue(text, "Heat: none before, severe after" in text)
        assertTrue(text, text.endsWith("Writing is 3.00 times as fast as before with 2 fast."))
        val stopped = SpeedReport.text("m", "e", "c", listOf(CoreSpeed("2 fast", 1.0, 1.0)), 0, 0, "1.0")
        assertFalse(stopped, "times as fast" in stopped)
        assertEquals("unknown", PhoneHeat.label(42))
    }
}
