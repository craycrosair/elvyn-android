package com.elvyn.core.common

import kotlinx.serialization.Serializable

// --- Projects ---

@Serializable
data class Project(
    val id: String,
    val name: String,
    val description: String,
    val instructions: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val archived: Boolean = false,
)

// --- Conversations & Messages ---

@Serializable
enum class MessageRole { SYSTEM, USER, ASSISTANT, TOOL }

@Serializable
enum class MessageStatus { COMPLETE, INCOMPLETE, STREAMING, CANCELLED, ERROR }

@Serializable
enum class GenerationFinishReason {
    MODEL_END_TOKEN, MAX_OUTPUT_TOKENS, CONTEXT_LIMIT, STOP_SEQUENCE, CANCELLED, TIMEOUT, TOO_HOT, NATIVE_ERROR,

    /** The model wrote the same words over and over. */
    REPEATING,
}

@Serializable
data class GenerationDiagnostics(
    val requestedOutputBudget: Int,
    val effectiveOutputBudget: Int,
    val promptTokenCount: Int,
    val availableContext: Int,
    val actualGeneratedTokenCount: Int,
    val finishReason: GenerationFinishReason,
    val budgetReductionReason: String? = null,
)

@Serializable
data class TokenStats(
    val promptTokens: Int = 0,
    val decodeTokens: Int = 0,
    val loadTimeMs: Long = 0,
    val ttftMs: Long = 0,
    val promptEvalMs: Long = 0,
    val decodeMs: Long = 0,
    val peakRssMb: Long = 0,
    val prefixReusedTokens: Int = 0,
) {
    val promptTokPerSec: Double get() = if (promptEvalMs > 0) (promptTokens - prefixReusedTokens).coerceAtLeast(0) * 1000.0 / promptEvalMs else 0.0
    val decodeTokPerSec: Double get() = if (decodeMs > 0) decodeTokens * 1000.0 / decodeMs else 0.0

    /** For a reply that was written in several goes. The first one is when the user saw the first word. */
    operator fun plus(next: TokenStats): TokenStats = if (this == TokenStats()) next else TokenStats(
        promptTokens = promptTokens + next.promptTokens,
        decodeTokens = decodeTokens + next.decodeTokens,
        loadTimeMs = maxOf(loadTimeMs, next.loadTimeMs),
        ttftMs = ttftMs,
        promptEvalMs = promptEvalMs + next.promptEvalMs,
        decodeMs = decodeMs + next.decodeMs,
        peakRssMb = maxOf(peakRssMb, next.peakRssMb),
        prefixReusedTokens = prefixReusedTokens + next.prefixReusedTokens,
    )
}

@Serializable
enum class PerformanceProfile(
    val label: String,
    val summary: String,
    val defaultThreadsCap: Int,
    val batchSize: Int,
    val ubatchSize: Int,
    val quantizeKvCache: Boolean,
    /** The most that `ChatRoom` picks by itself, in tokens. */
    val maxAutoContext: Int,
) {
    PERFORMANCE(
        label = "Fastest",
        summary = "Uses every core and more memory. Fastest, and warms the phone most.",
        defaultThreadsCap = 8,
        batchSize = 512,
        ubatchSize = 256,
        quantizeKvCache = false,
        maxAutoContext = 16384,
    ),
    BALANCED(
        label = "Balanced",
        summary = "Fast, without warming the phone too much.",
        defaultThreadsCap = 6,
        batchSize = 256,
        ubatchSize = 128,
        quantizeKvCache = true,
        maxAutoContext = 16384,
    ),
    EFFICIENCY(
        label = "Save battery",
        summary = "Slower, for a phone that is low on battery or memory.",
        defaultThreadsCap = 2,
        batchSize = 128,
        ubatchSize = 64,
        quantizeKvCache = true,
        maxAutoContext = 4096,
    ),
}

@Serializable
data class PromptTurn(
    val role: String,
    val content: String,
    /** Ids of the photos that stand before the text. */
    val photos: List<String> = emptyList(),
)

@Serializable
data class ModelResidencyRecord(
    val modelId: String? = null,
    val displayName: String? = null,
    val filePath: String? = null,
    val pid: Int = 0,
    val processInstanceId: String = "",
    val contextLength: Int = 4096,
    val threads: Int = 4,
    val performanceProfile: PerformanceProfile = PerformanceProfile.BALANCED,
    val cleanUnload: Boolean = true,
    /** Whether the weights were copied into the faster layout, which cannot leave memory; see [ModelFit]. */
    val copiedWeights: Boolean = false,
    val lastTransitionMs: Long = 0L,
    val lastReason: String = "",
)

@Serializable
data class HardwareTopologySnapshot(
    val abi: String = "unknown",
    val totalCores: Int = 1,
    val perfCores: Int = 0,
    val efficiencyCores: Int = 0,
    val maxFreqKhz: Long = 0L,
    val minFreqKhz: Long = 0L,
    val recommendedThreads: Int = 4,
    val kleidiAiEnabled: Boolean = false,
    val vulkanAvailable: Boolean = false,
    val npuAvailable: Boolean = false,
    val sharedSystemMemory: Boolean = true,
    val acceleratorNote: String = "CPU backend active; Vulkan disabled until benchmarked on target hardware; no third-party NPU LLM SDK active.",
)

@Serializable
data class RuntimeMemorySnapshot(
    val vmRssMb: Long = 0L,
    val vmHwmMb: Long = 0L,
    val nativeHeapAllocatedMb: Long = 0L,
    val javaHeapUsedMb: Long = 0L,
    val totalPssMb: Long = 0L,
    val systemTotalRamMb: Long = 0L,
    val systemAvailRamMb: Long = 0L,
    val lowMemory: Boolean = false,
    val lastTrimLevel: Int? = null,
    val lastTrimLabel: String? = null,
    val lastTrimAtMs: Long? = null,
)

/** The kind of work a chat is for. Each one has its own model and instructions; see `WorkModes` in `:core:models`. */
@Serializable
enum class WorkMode(val label: String, val summary: String) {
    EVERYDAY("Everyday", "Questions, writing and planning"),
    CODING("Coding", "Writing, explaining and fixing code"),
    PENTEST("Pentest", "Authorised security testing, labs and CTFs; uncensored model"),
}

// What earlier versions filled in by themselves. They also stored it when the user had only changed something else.
// Not in a companion object: a private one hides the serializer from modules without the compiler plugin.
private const val OLD_CONTEXT = 4096
private const val OLD_SAVE_BATTERY = 2048
private const val OLD_REPLY = 1024

@Serializable
data class GenerationSettings(
    val temperature: Float = 0.6f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val repeatPenalty: Float = 1.1f,
    val maxNewTokens: Int = 1024,
    val contextLength: Int = 4096,
    /** The most threads that may work at once. The engine measures how many of them are worth it. */
    val threads: Int = PerformanceProfile.BALANCED.defaultThreadsCap,
    val seed: Int = -1,
    val enableThinking: Boolean = false,
    val systemPromptOverride: String? = null,
    val stopSequences: List<String> = emptyList(),
    val timeoutMillis: Long = 120_000L,
    val performanceProfile: PerformanceProfile = PerformanceProfile.BALANCED,
    val enablePrefixCache: Boolean = true,
    /** Set per chat, never in the saved defaults. Null means the chat uses whichever model is loaded. */
    val workMode: WorkMode? = null,
    /** Whether the user typed [contextLength] or [maxNewTokens]. Versions before 2026-12-28 stored them without saying. */
    val choseContext: Boolean = false,
    val choseReplyLength: Boolean = false,
) {
    /** The size the user wants for the chat, or null when the app picks it with [ChatRoom]. */
    val ownContextLength: Int?
        get() = contextLength.takeIf { choseContext || (it != OLD_CONTEXT && !(it == OLD_SAVE_BATTERY && performanceProfile == PerformanceProfile.EFFICIENCY)) }

    /** The longest reply the user wants, or null when a reply may use the room there is. */
    val ownReplyLength: Int? get() = maxNewTokens.takeIf { choseReplyLength || it != OLD_REPLY }

    /** Null means automatic. The numbers stay valid ones, so that nothing can load a model with a size of 0. */
    fun withLimits(context: Int?, reply: Int?): GenerationSettings = copy(
        contextLength = (context ?: OLD_CONTEXT).coerceIn(512, ChatRoom.LARGEST),
        choseContext = context != null,
        maxNewTokens = (reply ?: OLD_REPLY).coerceIn(32, ChatRoom.LARGEST),
        choseReplyLength = reply != null,
    )
}

@Serializable
data class MessageAttachment(
    val id: String,
    val kind: String,
    val displayName: String,
    val documentId: String? = null,
    val preview: String = "",
) {
    companion object {
        const val PHOTO = "PHOTO"

        /**
         * What the model wrote down while it read a message that was too long to read at once ([preview]). [displayName]
         * holds how many parts it read and how many there are, as in "24/40".
         */
        const val NOTES = "NOTES"
    }
}

@Serializable
data class ChatMessage(
    val id: String,
    val conversationId: String,
    val projectId: String?,
    val parentMessageId: String?,
    val role: MessageRole,
    val content: String,
    val thinkingContent: String? = null,
    val modelId: String? = null,
    val status: MessageStatus = MessageStatus.COMPLETE,
    val tokenStats: TokenStats? = null,
    val generationDiagnostics: GenerationDiagnostics? = null,
    val attachments: List<MessageAttachment> = emptyList(),
    val citations: List<DocumentCitation> = emptyList(),
    val memoryReceipts: List<PersistenceReceipt> = emptyList(),
    val createdAtMs: Long,
) {
    val photoIds: List<String> get() = attachments.filter { it.kind == MessageAttachment.PHOTO }.map { it.id }
}

/**
 * A question that is answered while the phone charges and nobody uses it. With [readAll] the model first reads every
 * document of the project and keeps [notes]; [chunksRead] says how far it got, so that the next night goes on there.
 */
data class NightQuestion(
    val messageId: String,
    val modelId: String,
    val readAll: Boolean,
    val notes: String = "",
    val chunksRead: Int = 0,
    val tries: Int = 0,
)

/** A message found by search. [projectName] is null when its chat belongs to no project. */
data class MessageHit(val message: ChatMessage, val projectName: String?)

@Serializable
data class Conversation(
    val id: String,
    val projectId: String?,
    val title: String,
    val modelId: String?,
    val generationSettings: GenerationSettings = GenerationSettings(),
    val activeLeafMessageId: String? = null,
    val rollingSummary: String? = null,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val archived: Boolean = false,
)

// --- Eight-Layer Persistent Memory ---

/**
 * Layers 1..7 are record layers; Layer 8 (temporal metadata) is attached to every MemoryRecord
 * via observedAtMs, validFromMs, validUntilMs, supersededAtMs, supersededById.
 */
@Serializable
enum class MemoryLayer(val layerNumber: Int, val label: String) {
    IDENTITY(1, "Identity"),
    SEMANTIC(2, "Semantic"),
    EPISODIC(3, "Episodic"),
    PROJECT(4, "Project"),
    PROCEDURAL(5, "Procedural"),
    DECISION(6, "Decision"),
    WORKING(7, "Working"),
}

@Serializable
enum class MemoryScope { GLOBAL, PROJECT }

@Serializable
enum class MemoryStatus {
    CANDIDATE,
    PENDING_REVIEW,
    COMMITTED,
    SUPERSEDED,
    EXPIRED,
    REJECTED,
    DELETED,
}

@Serializable
enum class MemoryRelationType {
    SUPERSEDES,
    CONTRADICTS,
    SUPPORTS,
    RELATED_TO,
    DERIVED_FROM,
}

@Serializable
data class MemoryRecord(
    val id: String,
    val layer: MemoryLayer,
    val scope: MemoryScope,
    val projectId: String?,
    val entityKey: String,
    val content: String,
    val status: MemoryStatus,
    val importance: Float,
    val confidence: Float,
    val pinned: Boolean = false,
    val revision: Int = 1,
    // Layer 8: temporal metadata
    val observedAtMs: Long,
    val validFromMs: Long,
    val validUntilMs: Long? = null,
    val supersededAtMs: Long? = null,
    val supersededById: String? = null,
    val updatedAtMs: Long,
    val sources: List<MemorySource> = emptyList(),
)

@Serializable
data class MemorySource(
    val id: String,
    val memoryId: String,
    val sourceType: String, // CONVERSATION_MESSAGE, DOCUMENT_CHUNK, USER_DIRECT, TOOL_RECEIPT
    val sourceId: String,
    val excerpt: String,
    val createdAtMs: Long,
)

@Serializable
data class MemoryRevision(
    val id: String,
    val memoryId: String,
    val revision: Int,
    val content: String,
    val status: MemoryStatus,
    val reason: String,
    val createdAtMs: Long,
)

@Serializable
data class MemoryRelation(
    val id: String,
    val fromMemoryId: String,
    val toMemoryId: String,
    val relationType: MemoryRelationType,
    val note: String = "",
    val createdAtMs: Long,
)

@Serializable
data class MemoryRetrievalHit(
    val memory: MemoryRecord,
    val score: Double,
    val matchedBy: String, // FTS5, PINNED_IDENTITY, HYBRID_RRF
)

@Serializable
data class DecisionRecord(
    val id: String,
    val memoryId: String,
    val projectId: String?,
    val title: String,
    val choice: String,
    val rationale: String,
    val alternatives: List<String> = emptyList(),
    val rejectedOptions: List<String> = emptyList(),
    val openQuestions: List<String> = emptyList(),
    val status: String = "ACTIVE", // ACTIVE, SUPERSEDED, REVERTED
    val supersededById: String? = null,
    val decidedAtMs: Long,
)

@Serializable
enum class ExtractionStatus { QUEUED, PROCESSING, DONE, SKIPPED, FAILED }

@Serializable
data class MemoryExtractionTask(
    val id: String,
    val conversationId: String,
    val messageId: String,
    val projectId: String?,
    val status: ExtractionStatus,
    val attempts: Int = 0,
    val lastError: String? = null,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

// --- Documents ---

@Serializable
enum class DocumentParseStatus {
    OK,
    PARTIAL,
    ENCRYPTED,
    SCANNED_NO_TEXT,
    MALFORMED,
    UNSUPPORTED_FORMAT,
    EMPTY,
    TOO_LARGE,
}

@Serializable
data class DocumentRecord(
    val id: String,
    val projectId: String?,
    val displayName: String,
    val mimeType: String,
    val extension: String,
    val sizeBytes: Long,
    val sha256: String,
    val parserName: String,
    val parseStatus: DocumentParseStatus,
    val parseMessage: String,
    val pageCount: Int,
    val chunkCount: Int,
    val importedAtMs: Long,
)

@Serializable
data class DocumentChunk(
    val id: String,
    val documentId: String,
    val projectId: String?,
    val chunkIndex: Int,
    val pageNumber: Int?,
    val sectionTitle: String?,
    val charOffset: Int,
    val content: String,
)

@Serializable
data class DocumentCitation(
    val documentId: String,
    val documentName: String,
    val chunkId: String,
    val pageNumber: Int?,
    val sectionTitle: String?,
    val excerpt: String,
    val score: Double = 0.0,
)

// --- Models ---

@Serializable
enum class ModelVerificationState {
    NOT_VERIFIED,
    VALIDATING,
    VERIFIED_HASH,
    VERIFIED_HASH_AND_LOAD,
    VERIFIED_LOAD_ONLY,
    DIGEST_MISMATCH,
    UNSUPPORTED_ARCHITECTURE,
    CORRUPT,
    QUARANTINED,
}

@Serializable
enum class ModelCategory(val label: String) {
    EVERYDAY("Everyday"),
    LIGHTWEIGHT("Small"),
    CODING("Coding"),
    LESS_RESTRICTIVE("Fewer refusals"),
    REASONING("Reasoning"),
}

@Serializable
data class GgufMetadata(
    val version: Int,
    val tensorCount: Long,
    val kvCount: Long,
    val architecture: String,
    val name: String? = null,
    val parameterCountLabel: String? = null,
    val quantization: String? = null,
    val fileTypeCode: Int? = null,
    val contextLength: Int? = null,
    val embeddingLength: Int? = null,
    val blockCount: Int? = null,
    val headCount: Int? = null,
    val tokenizerModel: String? = null,
    val chatTemplate: String? = null,
    val license: String? = null,
    /** The part of the file that the engine reads from storage word by word, so it does not have to fit in memory. */
    val fromStorageBytes: Long = 0L,
)

/**
 * A file that is downloaded for one ability and is not a chat model itself: the photo reader ("mmproj") that some models
 * need to see, or the small model for search by meaning. Models can share one, so [id] names the file and not the model.
 */
@Serializable
data class ExtraFile(
    val id: String,
    val sourceRepo: String,
    val downloadUrl: String,
    val expectedSizeBytes: Long,
    val expectedSha256: String,
)

/** What is downloaded to make pictures. The phone turns the four files into two of its own (ADR-051). */
data class PictureParts(val words: ExtraFile, val letters: ExtraFile, val painter: ExtraFile, val checker: ExtraFile) {
    val files: List<ExtraFile> get() = listOf(words, letters, checker, painter)
    val totalBytes: Long get() = files.sumOf { it.expectedSizeBytes }
}

@Serializable
data class ModelCatalogEntry(
    val id: String,
    val displayName: String,
    val publisher: String,
    val sourceRepo: String,
    val filename: String,
    val downloadUrl: String,
    val expectedSizeBytes: Long,
    val expectedSha256: String?,
    val architecture: String,
    val parameterCount: String,
    val quantization: String,
    val nativeContextLength: Int,
    val recommendedContextLength: Int,
    val license: String,
    val licenseNote: String,
    val roleLabel: String, // CANDIDATE_PRIMARY, CANDIDATE_BASELINE, LIGHTWEIGHT_STARTER, CODING_SPECIALIST, LESS_RESTRICTIVE, OPTIONAL_EXPERIMENT, FAST_LARGE, SMALL_PHONE
    val supportsThinkingTags: Boolean = false,
    val category: ModelCategory = ModelCategory.EVERYDAY,
    val verificationNote: String = "Upstream Hugging Face LFS SHA-256 catalog digest verified; load test required on device.",
    /** Null when the model cannot see, or not with this version of ELVYN. */
    val photoReader: ExtraFile? = null,
    /** See [GgufMetadata.fromStorageBytes]. The model check compares it with the real file. */
    val fromStorageBytes: Long = 0L,
) {
    /** What has to fit in memory. */
    val memoryBytes: Long get() = expectedSizeBytes - fromStorageBytes
}

@Serializable
data class InstalledModel(
    val id: String,
    val catalogId: String?,
    val displayName: String,
    val publisher: String,
    val sourceLabel: String,
    val filePath: String,
    val fileSizeBytes: Long,
    val sha256: String?,
    val expectedSha256: String?,
    val license: String,
    val verificationState: ModelVerificationState,
    val verificationNote: String,
    val metadata: GgufMetadata?,
    val installedAtMs: Long,
    val lastUsedAtMs: Long? = null,
    val isActive: Boolean = false,
) {
    /** What has to fit in memory. */
    val memoryBytes: Long get() = fileSizeBytes - (metadata?.fromStorageBytes ?: 0L).coerceIn(0L, fileSizeBytes)
}

// --- Agent, Tools & Skills ---

@Serializable
enum class RiskTier(val level: Int, val requiresExplicitApprovalByDefault: Boolean) {
    READ_ONLY_LOCAL(0, false),
    REVERSIBLE_LOCAL_WRITE(1, false),
    DESTRUCTIVE_LOCAL_WRITE(2, true),
    EXTERNAL_SYSTEM(3, true),
}

@Serializable
data class ToolParameterSpec(
    val name: String,
    val type: String, // string, integer, number, boolean
    val required: Boolean,
    val description: String,
    val enumValues: List<String> = emptyList(),
    val minNumber: Double? = null,
    val maxNumber: Double? = null,
    val maxLength: Int = 4096,
)

@Serializable
data class ToolDefinition(
    val name: String,
    val description: String,
    val riskTier: RiskTier,
    val parameters: List<ToolParameterSpec>,
    val supportsUndo: Boolean = false,
)

@Serializable
data class ToolCallRequest(
    val callId: String,
    val taskId: String?,
    val idempotencyKey: String,
    val toolName: String,
    val argumentsJson: String,
    val projectId: String?,
    val origin: String = "MODEL_PROPOSAL", // MODEL_PROPOSAL, USER_EXPLICIT, UNTRUSTED_DATA
)

@Serializable
data class ActionReceipt(
    val id: String,
    val idempotencyKey: String,
    val toolName: String,
    val riskTier: RiskTier,
    val summary: String,
    val resultJson: String,
    val undoPayloadJson: String? = null,
    val executedAtMs: Long,
)

@Serializable
enum class ApprovalStatus { PENDING, APPROVED, REJECTED, EXPIRED }

@Serializable
data class ApprovalRequest(
    val id: String,
    val taskId: String?,
    val toolName: String,
    val riskTier: RiskTier,
    val summary: String,
    val argumentsJson: String,
    val idempotencyKey: String,
    val status: ApprovalStatus,
    val createdAtMs: Long,
    val decidedAtMs: Long? = null,
    /** The project the request was made in. An approval runs there, whatever is open when the owner approves. */
    val projectId: String? = null,
)

@Serializable
enum class AgentTaskState {
    PENDING,
    PLANNING,
    AWAITING_APPROVAL,
    EXECUTING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

@Serializable
data class AgentStep(
    val id: String,
    val taskId: String,
    val stepIndex: Int,
    val title: String,
    val toolName: String?,
    val idempotencyKey: String,
    val status: String, // PENDING, AWAITING_APPROVAL, DONE, FAILED, SKIPPED
    val outputSummary: String? = null,
    val receiptId: String? = null,
    val updatedAtMs: Long,
)

@Serializable
data class AgentTask(
    val id: String,
    val projectId: String?,
    val conversationId: String?,
    val goal: String,
    val state: AgentTaskState,
    val currentStepIndex: Int,
    val errorMessage: String? = null,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

@Serializable
data class SkillManifest(
    val id: String,
    val name: String,
    val summary: String,
    val triggerKeywords: List<String>,
    val version: Int,
    val enabled: Boolean = true,
)

@Serializable
data class SkillDetail(
    val manifest: SkillManifest,
    val instructions: String,
    val allowedTools: List<String>,
)

// --- Persona / Mood (AI-domain mechanics; no Cardputer companion copy) ---

@Serializable
enum class PersonaMood(val aiStatusLabel: String) {
    IDLE("Ready offline"),
    CONTENT("Saved on this phone"),
    CURIOUS("Looking things up"),
    SLEEPY("No model loaded"),
    FOCUSED("Writing"),
    WORRIED("Needs attention"),
    THINKING("Thinking"),
    SPEAKING("Reading aloud"),
    LISTENING("Listening"),
    HAPPY("Ready"),
    SORRY("Something went wrong"),
}

// --- Audit ---

@Serializable
data class AuditEvent(
    val id: String,
    val category: String,
    val action: String,
    val severity: String, // INFO, WARN, SECURITY
    val detail: String,
    val createdAtMs: Long,
)
