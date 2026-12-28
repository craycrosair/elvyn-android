package com.elvyn.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelFitTest {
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
    fun aModelOfferedForAPhoneIsNeverRefusedByItsLoader() {
        for (total in 2L..16L) for (file in listOf(400L, 800L, 1300L, 2100L, 2700L, 4800L)) for (free in 0L..total) {
            val bytes = file * 1_000_000
            val offered = ModelFit.onThisPhone(bytes, 4096, PhoneMemory(total * gib, 0)) !is ModelFit.TooBig
            val loads = check(bytes, 4096, total * gib, free * gib) !is ModelFit.TooBig
            assertTrue("$file MB with $free of $total GB free", !offered || loads)
        }
    }

    @Test
    fun theEverydayModelIsTooBigForAPhoneWithFourGigabytes() {
        val small = PhoneMemory(total = 3_800L * 1024 * 1024, available = 0)
        assertTrue(ModelFit.onThisPhone(everyday, 4096, small) is ModelFit.TooBig)
        assertEquals(ModelFit.Copy, ModelFit.onThisPhone(everyday, 4096, PhoneMemory(11 * gib, 0)))
    }

    @Test
    fun androidsOwnLimitForOneAppKeepsTheCopyAway() {
        val total = 7_500L * 1024 * 1024
        assertNull(PhoneMemory.appLimit(total, sdk = 36))
        assertEquals(5 * gib, PhoneMemory.appLimit(total, sdk = 37))
        assertEquals(2 * gib, PhoneMemory.appLimit(3_800L * 1024 * 1024, sdk = 37))
        assertNull("no limit is known for a phone this small", PhoneMemory.appLimit(2 * gib, sdk = 37))

        val file = 4_300_000_000L
        val free = 7_000L * 1024 * 1024
        assertEquals(ModelFit.Copy, ModelFit.check(file, 4096, PhoneMemory(total, free)))
        assertEquals(ModelFit.FileOnly, ModelFit.check(file, 4096, PhoneMemory(total, free, PhoneMemory.appLimit(total, 37))))
    }
}
