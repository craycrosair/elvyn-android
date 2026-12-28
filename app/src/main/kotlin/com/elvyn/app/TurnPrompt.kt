package com.elvyn.app

import com.elvyn.core.agent.AssembledContext
import com.elvyn.core.agent.BuiltInSkills
import com.elvyn.core.agent.ChatSummaries
import com.elvyn.core.agent.ChatSummary
import com.elvyn.core.agent.ContextAssembler
import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.ChatRoom
import com.elvyn.core.common.DocumentCitation
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.MessageAttachment
import com.elvyn.core.common.PerformanceProfile
import com.elvyn.core.common.PersonaMood
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.TextSafety
import com.elvyn.core.inference.GenerationEvent
import com.elvyn.core.inference.LoadedModelRuntimeInfo
import com.elvyn.core.models.ModelCatalog
import com.elvyn.core.models.WorkModes

/**
 * What the model is given for one question: the chat so far and what the app found for it, inside the project's borders.
 * It also knows how a reply goes on that outgrows the model's memory.
 *
 * [nightNotes] are what the model wrote down from all documents. They stand in for the few parts that are looked up otherwise.
 */
class TurnPrompt(
    private val c: ElvynContainer,
    turn: RegeneratePlan,
    model: LoadedModelRuntimeInfo,
    private val appNote: String = "",
    nightNotes: String = "",
) : ReplyPlan {
    private val question = turn.question
    private val project = question.projectId?.let { c.repository.getProject(it) }
    private val chat = c.repository.getConversation(question.conversationId)
    private val context = model.contextLength
    private val stored = chat?.generationSettings ?: GenerationSettings()
    private val text = LongText.forPrompt(question, context)

    val settings: GenerationSettings = (stored.ownReplyLength ?: ChatRoom.LONGEST_REPLY).let { most ->
        WorkModes.withReplyTime(stored).let { it.copy(maxNewTokens = most, timeoutMillis = maxOf(it.timeoutMillis, most * SLOWEST_TOKEN_MILLIS)) }
    }

    // The whole chat goes in; ContextAssembler decides how much of it fits.
    private val before = ChatTurnPlanner.shown(turn.before)
    private val history = ChatTurnPlanner.history(before, context)
    private val ids = before.map { it.id } + question.id
    private var summaries = chat?.rollingSummary

    private val sees = Sight.of(
        c.repository.listInstalledModels().find { it.id == model.modelId }?.catalogId?.let(ModelCatalog::findById),
        c.installedPhotoReaders(),
    ) is Sight.Ready

    private val skills = BuiltInSkills.selectRelevant(text)
    private val pinnedBlock: String
    private val memoryBlock: String
    private val documents: List<DocumentCitation>

    init {
        val query = question.content.take(LONGEST_QUERY)
        val (pinned, relevant) = c.memoryEngine.retrieveForContext(query = query, projectId = question.projectId, tokenBudget = 550).first
            .partition { it.matchedBy == "PINNED_IDENTITY" }
        pinnedBlock = pinned.joinToString("\n", transform = c.memoryEngine::renderForPrompt)
        // The user's own words come first. What the app found gets the room that they leave.
        var room = ChatRoom.forQuestion(context, stored.ownReplyLength) - TextSafety.estimateTokens(text)
        fun fits(found: String) = (TextSafety.estimateTokens(found) + 40 <= room).also { if (it) room -= TextSafety.estimateTokens(found) + 40 }
        memoryBlock = relevant.map(c.memoryEngine::renderForPrompt).takeWhile(::fits).joinToString("\n")
        val found = if (nightNotes.isBlank()) c.findDocumentChunks(query, question.projectId, limit = 4)
        else listOf(DocumentCitation(documentId = "", documentName = "Notes from all documents", chunkId = "notes", pageNumber = null, sectionTitle = null, excerpt = TextSafety.firstTokens(nightNotes, room - 40), score = 1.0))
        documents = found.takeWhile { fits(it.excerpt) }
    }

    private val assembled = assemble(text, question.photoIds, history, withFinds = true)

    val turns: List<PromptTurn> = assembled.turns
    val citations: List<DocumentCitation> = assembled.usedCitations.filter { it.documentId.isNotEmpty() }

    private fun assemble(message: String, photos: List<String>, before: List<PromptTurn>, withFinds: Boolean, context: Int = this.context): AssembledContext =
        ContextAssembler.assemble(
            userMessage = message,
            projectName = project?.name,
            projectInstructions = project?.instructions,
            memoryHits = emptyList(),
            memoryBlockFenced = if (withFinds) memoryBlock else "",
            docCitations = if (withFinds) documents else emptyList(),
            activeSkills = if (withFinds) skills else emptyList(),
            rollingSummary = { cuts -> ChatSummaries.pick(summaries, cuts, ids) },
            recentMessages = before,
            contextLimitTokens = context,
            reservedOutputTokens = ChatRoom.forReply(context, stored.ownReplyLength),
            systemOverride = settings.systemPromptOverride,
            mood = PersonaMood.FOCUSED,
            modeInstructions = settings.workMode?.let(WorkModes::instructions),
            pinnedMemoryBlock = pinnedBlock,
            photos = photos,
            appNote = if (withFinds) appNote else "",
        ).let { if (sees) it else it.copy(turns = it.turns.withoutPhotos()) }

    private fun answered(reply: String) = history + PromptTurn("user", text, question.photoIds) + PromptTurn("assistant", reply)

    override fun goOn(written: String, full: Boolean): List<PromptTurn> = when {
        written.isBlank() -> turns
        !full && assembled.estimatedPromptTokens + TextSafety.estimateTokens(written) + ChatRoom.forReply(context, null) <= context ->
            turns + PromptTurn("assistant", written)
        else -> assemble(TextSafety.shortened(text, context / 8) + "\n\n$GOES_ON", question.photoIds, emptyList(), withFinds = false).turns +
            PromptTurn("assistant", TextSafety.lastTokens(written, context / 4))
    }

    override fun smaller(tokens: Int): List<PromptTurn> {
        val size = (context.toLong() * context / tokens.coerceAtLeast(context) * 9 / 10).toInt()
        return assemble(TextSafety.shortened(text, ChatRoom.forQuestion(size, stored.ownReplyLength)), question.photoIds, history, withFinds = false, context = size).turns
    }

    // The Efficiency profile saves battery, so it only works when there is something to answer.
    override fun next(reply: String): List<PromptTurn>? =
        if (settings.performanceProfile == PerformanceProfile.EFFICIENCY) null else assemble("?", emptyList(), answered(reply), withFinds = false).turns

    override fun summaryAsk(reply: String): List<PromptTurn>? {
        val now = assembled.window
        val then = assemble("?", emptyList(), answered(reply), withFinds = false).window
        if (!then.nearlyFull && then.cuts == now.cuts) return null
        if (ChatSummaries.covers(summaries, now.cuts, ids)) return null
        return turns + PromptTurn("assistant", TextSafety.shortened(reply, context * 3 / 16)) + PromptTurn("user", ChatSummaries.ASK)
    }

    override fun keepSummary(text: String) {
        if (text.isBlank()) return
        val added = ChatSummaries.add(summaries, ChatSummary(text, cuts = assembled.window.cuts, through = question.id))
        summaries = added
        c.repository.setRollingSummary(question.conversationId, added)
    }

    private companion object {
        /** Five words of a reply in a second, or fewer: a reply that is slower than this has hung. */
        const val SLOWEST_TOKEN_MILLIS = 220L

        /** In characters. A pasted text is no search. */
        const val LONGEST_QUERY = 2_000

        const val GOES_ON = "(Note from the app: you have already written the first part of your answer, and only its end is shown here. " +
            "Go on exactly where it stops. Do not begin again and do not mention this note.)"
    }
}

/** Asks the loaded model for notes. Null when it was stopped or failed. */
suspend fun ElvynContainer.takeNotes(ask: List<PromptTurn>, settings: GenerationSettings): String? {
    var answer: String? = null
    inferenceCoordinator.generateStreamMessages(
        turns = ask,
        settings = WorkModes.withReplyTime(settings).copy(maxNewTokens = 350, enableThinking = false, temperature = 0.2f),
        quiet = true,
    ).collect { if (it is GenerationEvent.Completed) answer = it.fullText }
    return answer
}

/** Returns [question] as it can be answered, after reading it in parts when that is needed. Null when that was stopped or failed. */
suspend fun ElvynContainer.readIfTooLong(
    question: ChatMessage,
    model: LoadedModelRuntimeInfo,
    wanted: () -> Boolean,
    onPart: (part: Int, parts: Int) -> Unit = { _, _ -> },
): ChatMessage? {
    val settings = repository.getConversation(question.conversationId)?.generationSettings ?: GenerationSettings()
    if (question.attachments.any { it.kind == MessageAttachment.NOTES } || !LongText.isTooLong(question.content, model.contextLength, settings.ownReplyLength)) return question
    val notes = LongText.read(question.content, model.contextLength, onPart) { ask -> if (wanted()) takeNotes(ask, settings) else null }
    if (notes == null || !wanted()) return null
    return question.copy(attachments = question.attachments + notes).also { repository.insertMessage(it, updateActiveLeaf = false) }
}
