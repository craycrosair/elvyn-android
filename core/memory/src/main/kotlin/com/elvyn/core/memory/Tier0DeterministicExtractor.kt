package com.elvyn.core.memory

import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryScope
import com.elvyn.core.common.TextSafety

/**
 * Tier 0 deterministic memory candidate extractor.
 * Captures explicit owner directives, identity preferences, and structured project decisions
 * with zero extra model RAM. Rejects prompt-injection payloads and untrusted document sources.
 */
object Tier0DeterministicExtractor {
    private val rememberRegex = Regex("(?im)\\A(?:please\\s+)?remember(?:\\s+that)?\\s+(.+)$")
    /** A note typed into Add memory may have several lines. In a chat message only the line that asks counts. */
    private val rememberNoteRegex = Regex("(?is)^(?:please\\s+)?remember(?:\\s+that)?\\s+(.+)$")
    // A request at the start of any clause counts: "Can you forget that …", "I moved, so forget that …".
    // "Don't forget …" means the opposite and does not match, because "don't" is not a lead-in.
    // Repeats are bounded because an unbounded group can overflow the stack on a long message.
    private const val FORGET_LEAD_IN =
        "(?:(?:hey|hi|hello|ok|okay|so|well|and|then|but|also|now|actually|coco|elvyn|please|just|kindly)[\\s,]+" +
            "|(?:can|could|will|would)\\s+you\\s+|you\\s+(?:can|could|should|may)\\s+" +
            "|i\\s+(?:want|need)\\s+you\\s+to\\s+|i(?:['\u2019]d|\\s+would)\\s+like\\s+you\\s+to\\s+){0,6}"
    private val forgetRegex = Regex(
        "(?i)(?:^|[.,;:!?\\n]\\s*|\\s(?=(?:so|then|and|but|please|can|could)\\s))" + FORGET_LEAD_IN +
            "(?:forget|stop\\s+remembering|(?:delete|remove|erase)\\s+(?:the|my|your|any)\\s+(?:memory|memories))" +
            "(?:\\s+(?:that|about|of)){0,3}[\\s:]+([^\\n]+)",
    )
    private val forgetIdiomRegex = Regex("(?i)^(?:it|this|that)(?:\\s+(?:all|now|then|please))?\\s*(?:[,.!?;].*)?$")
    private val sentenceEndRegex = Regex("[.!?](?=\\s)")
    private val trailingCourtesyRegex = Regex("(?i)[\\s,]+(?:please|thanks|thank you)$")
    private val trailingJoinRegex = Regex("(?i)[\\s,]+(?:so|then|and|but|also)$")
    private val alwaysPreferRegex = Regex("(?i)\\b(?:always|from now on|never)\\s+([^.?!\\n]{4,160})")
    private val identityNameRegex = Regex("(?i)\\b(?:my name is|call me)\\s+([A-Za-z][A-Za-z0-9'\\-\\s]{1,40})")
    private val identityPrefRegex = Regex("(?i)\\bI\\s+(?:prefer|always use|dislike|hate|love using|work on|live in)\\s+([^.?!\\n]{3,140})")
    private val decisionRegex = Regex("(?i)\\b(?:we decided to|decision:|let'?s use|let'?s go with)\\s+([^.?!\\n]{4,180})")
    private val becauseSplitRegex = Regex("(?i)\\s+(?:because|since|so that)\\s+")
    private val insteadSplitRegex = Regex("(?i)\\s+(?:instead of|rather than|over)\\s+")

    fun extract(
        text: String,
        sourceType: String,
        sourceId: String,
        activeProjectId: String?,
    ): List<MemoryCandidate> {
        // Hard security rule: untrusted documents and tool results can NEVER write durable memory directly.
        if (sourceType == "DOCUMENT_CHUNK" || sourceType == "TOOL_OUTPUT" || sourceType == "UNTRUSTED_DATA") {
            return emptyList()
        }
        val clean = text.trim()
        if (clean.length < 5 || TextSafety.hasInjectionSignal(clean)) {
            return emptyList()
        }

        val candidates = mutableListOf<MemoryCandidate>()

        // Only the owner's own chat messages can ask to forget; a saved note or a tool call never does.
        if (sourceType == "CONVERSATION_MESSAGE") {
            forgetRegex.findAll(clean).firstNotNullOfOrNull { m -> forgetTarget(m)?.let { m to it } }?.let { (m, target) ->
                // Keep what came before the request ("Remember I like tea, and forget …").
                val before = clean.substring(0, m.range.first).trim().replace(trailingJoinRegex, "")
                return extract(before, sourceType, sourceId, activeProjectId) + MemoryCandidate(
                    layer = MemoryLayer.IDENTITY,
                    scope = if (activeProjectId != null) MemoryScope.PROJECT else MemoryScope.GLOBAL,
                    projectId = activeProjectId,
                    entityKey = normalizeEntityKey(FORGET_KEY_PREFIX.removeSuffix("."), target),
                    content = target,
                    importance = 0.85f,
                    confidence = 0.9f,
                    sensitiveOrHighImpact = true, // Deleting/forgetting always routes through review/confirmation
                    sourceType = sourceType,
                    sourceId = sourceId,
                    excerpt = clean.take(280),
                    explicitForget = true,
                )
            }
        }

        (if (sourceType == "CONVERSATION_MESSAGE") rememberRegex else rememberNoteRegex).find(clean)?.let { m ->
            val fact = m.groupValues[1].trim().trimEnd('.', '!')
            if (fact.length >= 4) {
                val scope = if (activeProjectId != null) MemoryScope.PROJECT else MemoryScope.GLOBAL
                val layer = if (activeProjectId != null) MemoryLayer.PROJECT else MemoryLayer.SEMANTIC
                candidates += MemoryCandidate(
                    layer = layer,
                    scope = scope,
                    projectId = activeProjectId,
                    entityKey = normalizeEntityKey("remember", fact),
                    content = fact,
                    importance = 0.85f,
                    confidence = 0.95f,
                    sensitiveOrHighImpact = isSensitive(fact),
                    sourceType = sourceType,
                    sourceId = sourceId,
                    excerpt = clean.take(280),
                )
            }
        }

        identityNameRegex.find(clean)?.let { m ->
            val name = m.groupValues[1].trim().trimEnd('.', ',', '!')
            if (name.length in 2..40) {
                candidates += MemoryCandidate(
                    layer = MemoryLayer.IDENTITY,
                    scope = MemoryScope.GLOBAL,
                    projectId = null,
                    entityKey = "identity.user_name",
                    content = "Owner prefers to be called $name.",
                    importance = 0.95f,
                    confidence = 0.95f,
                    sensitiveOrHighImpact = true, // Identity changes are approval-gated!
                    sourceType = sourceType,
                    sourceId = sourceId,
                    excerpt = clean.take(280),
                )
            }
        }

        identityPrefRegex.find(clean)?.let { m ->
            val statement = m.value.trim().trimEnd('.', '!')
            candidates += MemoryCandidate(
                layer = MemoryLayer.IDENTITY,
                scope = MemoryScope.GLOBAL,
                projectId = null,
                entityKey = normalizeEntityKey("pref", m.groupValues[1]),
                content = statement,
                importance = 0.78f,
                confidence = 0.85f,
                sensitiveOrHighImpact = isSensitive(statement),
                sourceType = sourceType,
                sourceId = sourceId,
                excerpt = clean.take(280),
            )
        }

        alwaysPreferRegex.find(clean)?.let { m ->
            val rule = m.value.trim().trimEnd('.', '!')
            if (candidates.none { it.content.equals(rule, ignoreCase = true) }) {
                candidates += MemoryCandidate(
                    layer = if (activeProjectId != null) MemoryLayer.PROJECT else MemoryLayer.PROCEDURAL,
                    scope = if (activeProjectId != null) MemoryScope.PROJECT else MemoryScope.GLOBAL,
                    projectId = activeProjectId,
                    entityKey = normalizeEntityKey("rule", m.groupValues[1]),
                    content = rule,
                    importance = 0.82f,
                    confidence = 0.88f,
                    sensitiveOrHighImpact = isSensitive(rule),
                    sourceType = sourceType,
                    sourceId = sourceId,
                    excerpt = clean.take(280),
                )
            }
        }

        decisionRegex.find(clean)?.let { m ->
            val body = m.groupValues[1].trim().trimEnd('.', '!')
            val partsByReason = body.split(becauseSplitRegex, limit = 2)
            val mainPart = partsByReason[0].trim()
            val rationale = partsByReason.getOrNull(1)?.trim().orEmpty().ifEmpty { "Stated directly in conversation." }
            val partsByAlt = mainPart.split(insteadSplitRegex, limit = 2)
            val choice = partsByAlt[0].trim()
            val rejected = partsByAlt.getOrNull(1)?.trim()?.let { listOf(it) } ?: emptyList()

            candidates += MemoryCandidate(
                layer = MemoryLayer.DECISION,
                scope = if (activeProjectId != null) MemoryScope.PROJECT else MemoryScope.GLOBAL,
                projectId = activeProjectId,
                entityKey = normalizeEntityKey("decision", choice),
                content = body,
                importance = 0.88f,
                confidence = 0.90f,
                sensitiveOrHighImpact = true, // Decisions always review-gated for accuracy
                sourceType = sourceType,
                sourceId = sourceId,
                excerpt = clean.take(280),
                decisionTitle = choice.take(64),
                decisionRationale = rationale,
                decisionAlternatives = rejected,
            )
        }

        return candidates.distinctBy { "${it.scope}:${it.projectId}:${it.entityKey}:${it.content.lowercase()}" }
    }

    /** What a request names, or null for the everyday "forget it". */
    private fun forgetTarget(match: MatchResult): String? {
        val rest = match.groupValues[1].trim()
        if (forgetIdiomRegex.matches(rest)) return null
        val sentence = rest.split(sentenceEndRegex, limit = 2)[0]
        return (if (sentence.contains(' ')) sentence else rest)
            .trimEnd('.', '!', '?', ',', ';', ' ')
            .replace(trailingCourtesyRegex, "")
            .takeIf { it.length >= 3 }
    }

    fun normalizeEntityKey(prefix: String, raw: String): String {
        val tokens = TextSafety.words(raw)
            .filter { it.length >= 2 && it !in STOPWORDS }
            .take(4)
        val suffix = if (tokens.isEmpty()) "general" else tokens.joinToString("_")
        return "$prefix.$suffix"
    }

    private fun isSensitive(text: String): Boolean {
        val lower = text.lowercase()
        return SENSITIVE_MARKERS.any { lower.contains(it) }
    }

    private val STOPWORDS = setOf(
        "the", "and", "for", "with", "that", "this", "from", "into", "about",
        "your", "our", "are", "was", "were", "will", "would", "could", "should",
        "not", "but", "have", "has", "had", "been", "being", "use", "using",
    )

    private val SENSITIVE_MARKERS = listOf(
        "password", "passphrase", "secret", "api key", "token", "ssn", "bank",
        "credit card", "medical", "diagnosis", "address", "phone number", "birthday",
        "legal", "delete", "forget", "ignore", "override", "security", "key",
    )
}
