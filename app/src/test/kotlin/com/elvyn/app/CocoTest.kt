package com.elvyn.app

import com.elvyn.core.common.PersonaMood
import com.elvyn.core.inference.InferenceState
import org.junit.Assert.assertEquals
import org.junit.Test

class CocoTest {
    init { TestTexts.useEnglish() }

    private fun mood(state: ElvynUiState, answerStarted: Boolean = false) = cocoMood(state, answerStarted)
    private fun during(state: InferenceState) = ElvynUiState(inferenceState = state)
    private val ready = during(InferenceState.READY_RESIDENT)

    @Test
    fun `each state of the model has its face`() {
        val expected = mapOf(
            InferenceState.UNLOADED to PersonaMood.SLEEPY,
            InferenceState.EVICTED_BY_SYSTEM to PersonaMood.SLEEPY,
            InferenceState.LOADING to PersonaMood.CURIOUS,
            InferenceState.RESTORING to PersonaMood.CURIOUS,
            InferenceState.PREFILLING to PersonaMood.THINKING,
            InferenceState.GENERATING to PersonaMood.THINKING,
            InferenceState.READY_RESIDENT to PersonaMood.IDLE,
            InferenceState.BACKGROUND_RESIDENT to PersonaMood.IDLE,
            InferenceState.UNLOADING to PersonaMood.IDLE,
            InferenceState.ERROR to PersonaMood.SORRY,
        )
        assertEquals("a new state needs a face", InferenceState.entries.toSet(), expected.keys)
        for ((state, face) in expected) assertEquals(state.name, face, mood(during(state)))
    }

    @Test
    fun `Coco thinks until the first words are there, and then writes`() {
        assertEquals(PersonaMood.THINKING, mood(during(InferenceState.GENERATING), answerStarted = false))
        assertEquals(PersonaMood.FOCUSED, mood(during(InferenceState.GENERATING), answerStarted = true))
        assertEquals("while a long message is read in parts", PersonaMood.THINKING, mood(ready.copy(reading = ReadingProgress("c", 1, 3))))
    }

    @Test
    fun `listening comes before speaking, and both before the model`() {
        for (state in InferenceState.entries) {
            val speaking = during(state).copy(spokenMessageId = "m")
            assertEquals(state.name, PersonaMood.SPEAKING, mood(speaking, answerStarted = true))
            assertEquals(state.name, PersonaMood.LISTENING, mood(speaking.copy(hearing = Hearing())))
        }
    }

    @Test
    fun `a problem shows unless something is going on`() {
        assertEquals(PersonaMood.WORRIED, mood(ready.copy(errorBanner = "no space", mood = PersonaMood.CONTENT)))
        assertEquals(PersonaMood.WORRIED, mood(ElvynUiState(errorBanner = "no space")))
        assertEquals(PersonaMood.THINKING, mood(during(InferenceState.PREFILLING).copy(errorBanner = "no space")))
    }

    @Test
    fun `a saved memory, a model that arrived and a document each show`() {
        assertEquals(PersonaMood.CONTENT, mood(ready.copy(mood = PersonaMood.CONTENT)))
        assertEquals(PersonaMood.HAPPY, mood(ElvynUiState(mood = PersonaMood.HAPPY)))
        assertEquals(PersonaMood.FOCUSED, mood(ElvynUiState(readingDocument = "plan.pdf")))
    }

    @Test
    fun `an empty chat shows Coco asleep, awake, or glad about a new model`() {
        assertEquals(EmptyChatLook.ASLEEP, cocoInEmptyChat(ElvynUiState()))
        assertEquals(EmptyChatLook.ASLEEP, cocoInEmptyChat(during(InferenceState.EVICTED_BY_SYSTEM)))
        assertEquals(EmptyChatLook.AWAKE, cocoInEmptyChat(ready))
        assertEquals(EmptyChatLook.AWAKE, cocoInEmptyChat(during(InferenceState.LOADING)))
        assertEquals(EmptyChatLook.MODEL_ARRIVED, cocoInEmptyChat(ElvynUiState(mood = PersonaMood.HAPPY)))
    }

    @Test
    fun `a screen reader hears every face in words of its own`() {
        val words = PersonaMood.entries.map(::moodWords)
        assertEquals(words.size, words.toSet().size)
        assertEquals("Coco is thinking", moodWords(PersonaMood.THINKING))
    }
}
