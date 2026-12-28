package com.elvyn.app

import com.elvyn.core.common.PersonaMood
import com.elvyn.core.inference.InferenceState

/**
 * What Coco's face shows. The person comes first: a microphone that is on, or a voice that reads, matters more than what
 * the model does. [answerStarted] is true once the first words of a reply are on screen.
 */
internal fun cocoMood(state: ElvynUiState, answerStarted: Boolean): PersonaMood = when {
    state.hearing != null -> PersonaMood.LISTENING
    state.spokenMessageId != null -> PersonaMood.SPEAKING
    state.picture != null -> PersonaMood.FOCUSED
    state.inferenceState == InferenceState.ERROR -> PersonaMood.SORRY
    state.inferenceState == InferenceState.PREFILLING || state.reading != null -> PersonaMood.THINKING
    state.inferenceState == InferenceState.GENERATING -> if (answerStarted) PersonaMood.FOCUSED else PersonaMood.THINKING
    state.inferenceState == InferenceState.LOADING || state.inferenceState == InferenceState.RESTORING -> PersonaMood.CURIOUS
    state.errorBanner != null -> PersonaMood.WORRIED
    state.readingDocument != null -> PersonaMood.FOCUSED
    state.mood != PersonaMood.IDLE -> state.mood
    state.inferenceState == InferenceState.UNLOADED || state.inferenceState == InferenceState.EVICTED_BY_SYSTEM -> PersonaMood.SLEEPY
    else -> PersonaMood.IDLE
}

/** What a screen reader says for Coco's face. */
internal fun moodWords(mood: PersonaMood): String = say(
    when (mood) {
        PersonaMood.IDLE -> R.string.coco_is_calm
        PersonaMood.CONTENT -> R.string.coco_is_content
        PersonaMood.CURIOUS -> R.string.coco_is_getting_ready
        PersonaMood.SLEEPY -> R.string.coco_is_asleep
        PersonaMood.FOCUSED -> R.string.coco_is_at_work
        PersonaMood.WORRIED -> R.string.coco_needs_your_attention
        PersonaMood.THINKING -> R.string.coco_is_thinking
        PersonaMood.SPEAKING -> R.string.coco_is_reading_aloud
        PersonaMood.LISTENING -> R.string.coco_is_listening
        PersonaMood.HAPPY -> R.string.coco_is_happy
        PersonaMood.SORRY -> R.string.coco_is_sorry
    },
)

internal enum class EmptyChatLook { ASLEEP, MODEL_ARRIVED, AWAKE }

/** How Coco waits in a chat without messages: asleep without a model, and with a thumb up when one has just arrived. */
internal fun cocoInEmptyChat(state: ElvynUiState): EmptyChatLook = when {
    state.mood == PersonaMood.HAPPY -> EmptyChatLook.MODEL_ARRIVED
    state.inferenceState == InferenceState.UNLOADED || state.inferenceState == InferenceState.EVICTED_BY_SYSTEM -> EmptyChatLook.ASLEEP
    else -> EmptyChatLook.AWAKE
}
