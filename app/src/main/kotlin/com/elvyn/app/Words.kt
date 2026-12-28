package com.elvyn.app

import com.elvyn.core.common.AgentTaskState
import com.elvyn.core.common.Conversation
import com.elvyn.core.common.DocumentParseStatus
import com.elvyn.core.common.GenerationFinishReason
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryStatus
import com.elvyn.core.common.ModelCatalogEntry
import com.elvyn.core.common.ModelCategory
import com.elvyn.core.common.PerformanceProfile
import com.elvyn.core.common.RiskTier
import com.elvyn.core.common.WorkMode
import com.elvyn.core.inference.InferenceState

/** What the screens say for states that the code names in capitals. Technical names stay in the Details of a card. */
internal fun engineState(state: InferenceState): String = when (state) {
    InferenceState.UNLOADED -> say(R.string.no_model_loaded_2)
    InferenceState.LOADING, InferenceState.RESTORING -> say(R.string.loading)
    InferenceState.READY_RESIDENT, InferenceState.BACKGROUND_RESIDENT -> say(R.string.ready_2)
    InferenceState.PREFILLING -> say(R.string.reading)
    InferenceState.GENERATING -> say(R.string.writing)
    InferenceState.UNLOADING -> say(R.string.closing)
    InferenceState.EVICTED_BY_SYSTEM -> say(R.string.closed_by_android_2)
    InferenceState.ERROR -> say(R.string.stopped_with_an_error)
}

internal fun documentStatus(status: DocumentParseStatus): String = when (status) {
    DocumentParseStatus.OK -> say(R.string.read)
    DocumentParseStatus.PARTIAL -> say(R.string.partly_read)
    DocumentParseStatus.ENCRYPTED -> say(R.string.locked)
    DocumentParseStatus.SCANNED_NO_TEXT -> say(R.string.only_pictures)
    DocumentParseStatus.MALFORMED -> say(R.string.damaged)
    DocumentParseStatus.UNSUPPORTED_FORMAT -> say(R.string.not_supported)
    DocumentParseStatus.EMPTY -> say(R.string.empty)
    DocumentParseStatus.TOO_LARGE -> say(R.string.too_large)
}

internal fun layerWords(layer: MemoryLayer): String = when (layer) {
    MemoryLayer.IDENTITY -> say(R.string.about_you)
    MemoryLayer.SEMANTIC -> say(R.string.facts)
    MemoryLayer.EPISODIC -> say(R.string.what_happened)
    MemoryLayer.PROJECT -> say(R.string.project_2)
    MemoryLayer.PROCEDURAL -> say(R.string.how_to_do_things)
    MemoryLayer.DECISION -> say(R.string.decisions)
    MemoryLayer.WORKING -> say(R.string.for_now)
}

internal fun memoryStatus(status: MemoryStatus): String = when (status) {
    MemoryStatus.CANDIDATE, MemoryStatus.PENDING_REVIEW -> say(R.string.waits_for_your_yes)
    MemoryStatus.COMMITTED -> say(R.string.saved)
    MemoryStatus.SUPERSEDED -> say(R.string.replaced_by_a_newer_one)
    MemoryStatus.EXPIRED -> say(R.string.expired)
    MemoryStatus.REJECTED -> say(R.string.not_saved)
    MemoryStatus.DELETED -> say(R.string.deleted)
}

internal fun riskWords(tier: RiskTier): String = when (tier) {
    RiskTier.READ_ONLY_LOCAL -> say(R.string.only_reads)
    RiskTier.REVERSIBLE_LOCAL_WRITE -> say(R.string.can_be_undone)
    RiskTier.DESTRUCTIVE_LOCAL_WRITE -> say(R.string.deletes_asks_first)
    RiskTier.EXTERNAL_SYSTEM -> say(R.string.leaves_the_app_asks_first)
}

internal fun taskState(state: AgentTaskState): String = when (state) {
    AgentTaskState.PENDING, AgentTaskState.PLANNING -> say(R.string.waiting)
    AgentTaskState.AWAITING_APPROVAL -> say(R.string.waits_for_your_yes_2)
    AgentTaskState.EXECUTING -> say(R.string.running)
    AgentTaskState.PAUSED -> say(R.string.paused_2)
    AgentTaskState.COMPLETED -> say(R.string.done_2)
    AgentTaskState.FAILED -> say(R.string.failed)
    AgentTaskState.CANCELLED -> say(R.string.cancelled)
}

internal fun transferPhase(phase: String): String = when (phase) {
    "VERIFYING_HASH", "PARSING_HEADER" -> say(R.string.checking)
    "PREPARING" -> say(R.string.preparing)
    else -> phase.replace('_', ' ')
}

/** Shown under a reply that is not whole. Null when the model came to its own end. */
internal fun endedEarly(reason: GenerationFinishReason?): String? = when (reason) {
    null, GenerationFinishReason.MODEL_END_TOKEN, GenerationFinishReason.STOP_SEQUENCE -> null
    GenerationFinishReason.MAX_OUTPUT_TOKENS -> say(R.string.reached_its_longest_length)
    GenerationFinishReason.CONTEXT_LIMIT -> say(R.string.stopped_because_the_chat_is_full)
    GenerationFinishReason.CANCELLED -> say(R.string.you_stopped_this_reply)
    GenerationFinishReason.TIMEOUT -> say(R.string.stopped_because_it_took_too_long)
    GenerationFinishReason.TOO_HOT -> say(R.string.stopped_because_the_phone_was_too_hot)
    GenerationFinishReason.REPEATING -> say(R.string.stopped_because_it_began_to_repeat_itself)
    GenerationFinishReason.NATIVE_ERROR -> say(R.string.stopped_by_an_error)
}

internal fun modeName(mode: WorkMode): String = say(
    when (mode) {
        WorkMode.EVERYDAY -> R.string.mode_everyday
        WorkMode.CODING -> R.string.mode_coding
        WorkMode.PENTEST -> R.string.mode_pentest
    },
)

internal fun modeSummary(mode: WorkMode): String = say(
    when (mode) {
        WorkMode.EVERYDAY -> R.string.mode_everyday_summary
        WorkMode.CODING -> R.string.mode_coding_summary
        WorkMode.PENTEST -> R.string.mode_pentest_summary
    },
)

internal fun profileName(profile: PerformanceProfile): String = say(
    when (profile) {
        PerformanceProfile.PERFORMANCE -> R.string.profile_performance
        PerformanceProfile.BALANCED -> R.string.profile_balanced
        PerformanceProfile.EFFICIENCY -> R.string.profile_efficiency
    },
)

internal fun profileSummary(profile: PerformanceProfile): String = say(
    when (profile) {
        PerformanceProfile.PERFORMANCE -> R.string.profile_performance_summary
        PerformanceProfile.BALANCED -> R.string.profile_balanced_summary
        PerformanceProfile.EFFICIENCY -> R.string.profile_efficiency_summary
    },
)

internal fun categoryName(category: ModelCategory): String = say(
    when (category) {
        ModelCategory.EVERYDAY -> R.string.category_everyday
        ModelCategory.LIGHTWEIGHT -> R.string.category_lightweight
        ModelCategory.CODING -> R.string.category_coding
        ModelCategory.LESS_RESTRICTIVE -> R.string.category_less_restrictive
        ModelCategory.REASONING -> R.string.category_reasoning
    },
)

/** What a model of the list is good for. A model without a text here shows the one of the list. */
internal fun modelNote(entry: ModelCatalogEntry): String = when (entry.id) {
    "qwen3-06b-q4km" -> R.string.note_qwen3_06b_q4km
    "qwen35-2b-q4km" -> R.string.note_qwen35_2b_q4km
    "qwen3-17b-q4km" -> R.string.note_qwen3_17b_q4km
    "llama32-1b-q4km" -> R.string.note_llama32_1b_q4km
    "gemma3-1b-q4km" -> R.string.note_gemma3_1b_q4km
    "qwen25-coder-15b-q4km" -> R.string.note_qwen25_coder_15b_q4km
    "dolphin3-llama32-1b-q4km" -> R.string.note_dolphin3_llama32_1b_q4km
    "dolphin3-llama32-3b-q4km" -> R.string.note_dolphin3_llama32_3b_q4km
    "qwen3-17b-abliterated-q4km" -> R.string.note_qwen3_17b_abliterated_q4km
    "smollm3-3b-q4km" -> R.string.note_smollm3_3b_q4km
    "qwen35-2b-q80" -> R.string.note_qwen35_2b_q80
    "qwen35-4b-q4km" -> R.string.note_qwen35_4b_q4km
    "granite41-3b-q4km" -> R.string.note_granite41_3b_q4km
    "qwen35-4b-uncensored-q4km" -> R.string.note_qwen35_4b_uncensored_q4km
    "ling3-tiny-q4km" -> R.string.note_ling3_tiny_q4km
    "ling3-tiny-uncensored-q4km" -> R.string.note_ling3_tiny_uncensored_q4km
    "gemma4-e2b-q4km" -> R.string.note_gemma4_e2b_q4km
    "bonsai2-2b-q20" -> R.string.note_bonsai2_2b_q20
    else -> null
}?.let { say(it) } ?: entry.licenseNote

/** Stored with a chat until its first message gives it a title. The app looks for these words, so they stay in English. */
internal const val NEW_CONVERSATION_TITLE = "New conversation"

internal fun chatTitle(chat: Conversation): String =
    if (chat.title == NEW_CONVERSATION_TITLE) say(R.string.new_conversation) else chat.title
