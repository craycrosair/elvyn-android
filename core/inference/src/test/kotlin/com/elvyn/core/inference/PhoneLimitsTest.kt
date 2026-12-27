package com.elvyn.core.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneLimitsTest {
    private val gib = 1024L * 1024L * 1024L
    private val everyday = 2_740_000_000L

    @Test
    fun aModeModelFitsOnTheTargetPhoneAndAHugeOneDoesNot() {
        val phone = PhoneMemory(total = 11 * gib, available = 4 * gib)
        assertNull(ModelFit.problem(everyday, 4096, phone))
        val refused = ModelFit.problem(9 * gib, 4096, phone)
        assertTrue(refused, refused!!.startsWith("This model needs about 9.6 GB of memory and about 5.8 GB is free."))
    }

    @Test
    fun aFullPhoneAndALongContextCount() {
        val full = PhoneMemory(total = 8 * gib, available = gib)
        assertNotNull(ModelFit.problem(everyday, 4096, full))
        val tight = PhoneMemory(total = 6 * gib, available = 5 * gib / 2)
        assertNull(ModelFit.problem(everyday, 2048, tight))
        assertNotNull(ModelFit.problem(everyday, 32768, tight))
    }

    @Test
    fun theModelThatMakesRoomCounts() {
        val phone = PhoneMemory(total = 8 * gib, available = gib)
        assertNull(ModelFit.problem(everyday, 4096, phone, freed = everyday))
    }

    @Test
    fun nothingIsRefusedWithoutKnowingTheNumbers() {
        assertNull(ModelFit.problem(0, 4096, PhoneMemory(gib, 0)))
        assertNull(ModelFit.problem(everyday, 4096, PhoneMemory(0, 0)))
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
