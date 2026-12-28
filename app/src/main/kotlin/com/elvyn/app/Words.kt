package com.elvyn.app

import com.elvyn.core.common.AgentTaskState
import com.elvyn.core.common.DocumentParseStatus
import com.elvyn.core.common.GenerationFinishReason
import com.elvyn.core.inference.InferenceState
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryStatus
import com.elvyn.core.common.RiskTier

/** What the screens say for states that the code names in capitals. Technical names stay in the Details of a card. */
internal fun engineState(state: InferenceState): String = when (state) {
    InferenceState.UNLOADED -> "NO MODEL LOADED"
    InferenceState.LOADING, InferenceState.RESTORING -> "LOADING"
    InferenceState.READY_RESIDENT, InferenceState.BACKGROUND_RESIDENT -> "READY"
    InferenceState.PREFILLING -> "READING"
    InferenceState.GENERATING -> "WRITING"
    InferenceState.UNLOADING -> "CLOSING"
    InferenceState.EVICTED_BY_SYSTEM -> "CLOSED BY ANDROID"
    InferenceState.ERROR -> "STOPPED WITH AN ERROR"
}

internal fun documentStatus(status: DocumentParseStatus): String = when (status) {
    DocumentParseStatus.OK -> "READ"
    DocumentParseStatus.PARTIAL -> "PARTLY READ"
    DocumentParseStatus.ENCRYPTED -> "LOCKED"
    DocumentParseStatus.SCANNED_NO_TEXT -> "ONLY PICTURES"
    DocumentParseStatus.MALFORMED -> "DAMAGED"
    DocumentParseStatus.UNSUPPORTED_FORMAT -> "NOT SUPPORTED"
    DocumentParseStatus.EMPTY -> "EMPTY"
    DocumentParseStatus.TOO_LARGE -> "TOO LARGE"
}

internal fun layerWords(layer: MemoryLayer): String = when (layer) {
    MemoryLayer.IDENTITY -> "About you"
    MemoryLayer.SEMANTIC -> "Facts"
    MemoryLayer.EPISODIC -> "What happened"
    MemoryLayer.PROJECT -> "Project"
    MemoryLayer.PROCEDURAL -> "How to do things"
    MemoryLayer.DECISION -> "Decisions"
    MemoryLayer.WORKING -> "For now"
}

internal fun memoryStatus(status: MemoryStatus): String = when (status) {
    MemoryStatus.CANDIDATE, MemoryStatus.PENDING_REVIEW -> "waits for your yes"
    MemoryStatus.COMMITTED -> "saved"
    MemoryStatus.SUPERSEDED -> "replaced by a newer one"
    MemoryStatus.EXPIRED -> "expired"
    MemoryStatus.REJECTED -> "not saved"
    MemoryStatus.DELETED -> "deleted"
}

internal fun riskWords(tier: RiskTier): String = when (tier) {
    RiskTier.READ_ONLY_LOCAL -> "ONLY READS"
    RiskTier.REVERSIBLE_LOCAL_WRITE -> "CAN BE UNDONE"
    RiskTier.DESTRUCTIVE_LOCAL_WRITE -> "DELETES, ASKS FIRST"
    RiskTier.EXTERNAL_SYSTEM -> "LEAVES THE APP, ASKS FIRST"
}

internal fun taskState(state: AgentTaskState): String = when (state) {
    AgentTaskState.PENDING, AgentTaskState.PLANNING -> "WAITING"
    AgentTaskState.AWAITING_APPROVAL -> "WAITS FOR YOUR YES"
    AgentTaskState.EXECUTING -> "RUNNING"
    AgentTaskState.PAUSED -> "PAUSED"
    AgentTaskState.COMPLETED -> "DONE"
    AgentTaskState.FAILED -> "FAILED"
    AgentTaskState.CANCELLED -> "CANCELLED"
}

internal fun transferPhase(phase: String): String = when (phase) {
    "VERIFYING_HASH", "PARSING_HEADER" -> "CHECKING"
    else -> phase.replace('_', ' ')
}

/** Shown under a reply that is not whole. Null when the model came to its own end. */
internal fun endedEarly(reason: GenerationFinishReason?): String? = when (reason) {
    null, GenerationFinishReason.MODEL_END_TOKEN, GenerationFinishReason.STOP_SEQUENCE -> null
    GenerationFinishReason.MAX_OUTPUT_TOKENS -> "Reached its longest length"
    GenerationFinishReason.CONTEXT_LIMIT -> "Stopped because the chat is full"
    GenerationFinishReason.CANCELLED -> "You stopped this reply"
    GenerationFinishReason.TIMEOUT -> "Stopped because it took too long"
    GenerationFinishReason.TOO_HOT -> "Stopped because the phone was too hot"
    GenerationFinishReason.NATIVE_ERROR -> "Stopped by an error"
}
