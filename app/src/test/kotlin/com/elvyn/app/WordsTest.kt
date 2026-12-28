package com.elvyn.app

import com.elvyn.core.common.AgentTaskState
import com.elvyn.core.common.DocumentParseStatus
import com.elvyn.core.common.GenerationFinishReason
import com.elvyn.core.common.MemoryStatus
import com.elvyn.core.common.RiskTier
import com.elvyn.core.inference.InferenceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WordsTest {
    init { TestTexts.useEnglish() }

    @Test
    fun `no state is shown by its name in the code`() {
        val shown = InferenceState.entries.map(::engineState) + DocumentParseStatus.entries.map(::documentStatus) +
            MemoryStatus.entries.map(::memoryStatus) + RiskTier.entries.map(::riskWords) + AgentTaskState.entries.map(::taskState) +
            listOf("VERIFYING_HASH", "PARSING_HEADER", "DOWNLOADING", "SOMETHING_NEW").map(::transferPhase)
        shown.forEach { assertFalse(it, "_" in it || it.isBlank()) }
    }

    @Test
    fun `a reply says why it is not whole, and says nothing when it is`() {
        assertNull(endedEarly(null))
        val whole = setOf(GenerationFinishReason.MODEL_END_TOKEN, GenerationFinishReason.STOP_SEQUENCE)
        for (reason in GenerationFinishReason.entries) {
            if (reason in whole) assertNull(endedEarly(reason)) else assertNotNull(reason.name, endedEarly(reason))
        }
        assertEquals("You stopped this reply", endedEarly(GenerationFinishReason.CANCELLED))
    }
}
