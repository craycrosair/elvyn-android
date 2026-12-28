package com.elvyn.app

import com.elvyn.core.agent.BuiltInSkills
import com.elvyn.core.agent.ContextAssembler
import com.elvyn.core.common.DocumentCitation
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.PerformanceProfile
import com.elvyn.core.common.PersonaMood
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.inference.LoadedModelRuntimeInfo
import com.elvyn.core.models.ModelCatalog
import com.elvyn.core.models.WorkModes

/** What the model is given for one question: the chat so far and what the app found for it, inside the project's borders. */
class TurnPrompt private constructor(
    val turns: List<PromptTurn>,
    val settings: GenerationSettings,
    val citations: List<DocumentCitation>,
    /** The prompt of a next message whose text is still open, for a head start. Null when that is not worth the battery. */
    val nextTurns: ((reply: String) -> List<PromptTurn>)?,
) {
    companion object {
        /** [notes] are what the model wrote down from all documents. They stand in for the few parts that are looked up otherwise. */
        fun of(c: ElvynContainer, turn: RegeneratePlan, model: LoadedModelRuntimeInfo, appNote: String = "", notes: String = ""): TurnPrompt {
            val question = turn.question
            val text = question.content
            val project = question.projectId?.let { c.repository.getProject(it) }
            val chat = c.repository.getConversation(question.conversationId)
            val (memories, _) = c.memoryEngine.retrieveForContext(query = text, projectId = question.projectId, tokenBudget = 550)
            val documents = if (notes.isBlank()) c.findDocumentChunks(text, question.projectId, limit = 4)
            else listOf(DocumentCitation(documentId = "", documentName = "Notes from all documents", chunkId = "notes", pageNumber = null, sectionTitle = null, excerpt = notes, score = 1.0))
            val skills = BuiltInSkills.selectRelevant(text)
            val settings = WorkModes.withReplyTime(chat?.generationSettings ?: GenerationSettings())
            val (pinned, relevant) = memories.partition { it.matchedBy == "PINNED_IDENTITY" }
            // The whole chat goes in; ContextAssembler decides how much of it fits.
            val history = ChatTurnPlanner.history(turn.before)
            val entry = c.repository.listInstalledModels().find { it.id == model.modelId }?.catalogId?.let(ModelCatalog::findById)
            val sees = Sight.of(entry, c.installedPhotoReaders()) is Sight.Ready

            fun assemble(message: String, photos: List<String>, before: List<PromptTurn>, withFinds: Boolean) = ContextAssembler.assemble(
                userMessage = message,
                projectName = project?.name,
                projectInstructions = project?.instructions,
                memoryHits = if (withFinds) memories else emptyList(),
                memoryBlockFenced = if (withFinds) relevant.joinToString("\n", transform = c.memoryEngine::renderForPrompt) else "",
                docCitations = if (withFinds) documents else emptyList(),
                activeSkills = if (withFinds) skills else emptyList(),
                rollingSummary = chat?.rollingSummary,
                recentMessages = before,
                contextLimitTokens = model.contextLength,
                reservedOutputTokens = settings.maxNewTokens,
                systemOverride = settings.systemPromptOverride,
                mood = PersonaMood.FOCUSED,
                modeInstructions = settings.workMode?.let(WorkModes::instructions),
                pinnedMemoryBlock = pinned.joinToString("\n", transform = c.memoryEngine::renderForPrompt),
                photos = photos,
                appNote = if (withFinds) appNote else "",
            ).let { if (sees) it else it.copy(turns = it.turns.withoutPhotos()) }

            val assembled = assemble(text, question.photoIds, history, withFinds = true)
            return TurnPrompt(
                turns = assembled.turns,
                settings = settings,
                citations = assembled.usedCitations.filter { it.documentId.isNotEmpty() },
                // The Efficiency profile saves battery, so it only works when there is something to answer.
                nextTurns = if (settings.performanceProfile == PerformanceProfile.EFFICIENCY) null else { reply ->
                    assemble("?", emptyList(), history + PromptTurn("user", text, question.photoIds) + PromptTurn("assistant", reply), withFinds = false).turns
                },
            )
        }
    }
}
