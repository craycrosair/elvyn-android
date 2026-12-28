package com.elvyn.core.common

import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class SizesTest {
    private val before = Locale.getDefault()

    @Before fun english() = Locale.setDefault(Locale.ENGLISH)

    @After fun restore() = Locale.setDefault(before)

    @Test
    fun `sizes read as in the settings of the phone`() {
        assertEquals("2.7 GB", sizeText(2_740_000_000L))
        assertEquals("396 MB", sizeText(396_705_472L))
        assertEquals("1.0 GB", sizeText(1_000_000_000L))
        assertEquals("1 KB", sizeText(12))
        assertEquals("0 KB", sizeText(0))
    }

    @Test
    fun `progress moves in whole megabytes`() {
        assertEquals("5 of 2011 MB", progressText(5_900_000L, 2_011_000_000L))
    }
}
