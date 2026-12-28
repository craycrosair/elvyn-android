package com.elvyn.core.common

/**
 * How much text a model holds at once, and how that room is shared between the chat, a question and its reply. All sizes
 * are tokens. The numbers are the app's own choice unless the user set one; see [GenerationSettings.ownContextLength].
 */
object ChatRoom {
    /** The engine takes no more. */
    const val LARGEST = 32_768

    /** What a reply writes without being asked again, when the user set no limit. About 12 pages. */
    const val LONGEST_REPLY = 8_192

    /** Less than this is only loaded when the user or the model asks for it. */
    const val SMALLEST = 2_048

    private val SIZES = listOf(16_384, 8_192, 4_096, SMALLEST)
    private const val ENOUGH = 4_096

    /** The chat's own memory may take one part in this many of the phone's. */
    private const val SHARE_OF_PHONE = 16

    /**
     * The size to load a model with. [weights] and [freed] are as in [ModelFit.check], [trained] is what the model was made
     * for. More than [ENOUGH] is taken only where the phone has room to spare: a bigger chat must never cost the fast copy
     * of the weights. When nothing fits, the answer is [ENOUGH], and [ModelFit.check] says why the model is refused.
     */
    fun automatic(weights: Long, trained: Int?, profile: PerformanceProfile, memory: PhoneMemory, freed: Long = 0): Int {
        val most = minOf(profile.maxAutoContext, trained?.takeIf { it > 0 } ?: ENOUGH)
        val sizes = SIZES.filter { it <= most }.ifEmpty { return most.coerceAtLeast(512) }
        if (memory.total <= 0) return sizes.first { it <= ENOUGH }
        return sizes.firstOrNull {
            val counted = ModelFit.chatMemory(it)
            // Fastest keeps the chat unpacked, which takes twice the memory. Some models take half as much again.
            val size = if (profile.quantizeKvCache) counted else counted * 2
            it > ENOUGH && size <= memory.total / SHARE_OF_PHONE && ModelFit.check(weights + size * 3 / 2 - counted, it, memory, freed) == ModelFit.Copy
        } ?: sizes.filter { it <= ENOUGH }.let { small ->
            small.firstOrNull { ModelFit.check(weights, it, memory, freed) !is ModelFit.TooBig } ?: small.first()
        }
    }

    /** What stays free for the reply when a prompt is put together. A reply that needs more goes on in a new prompt. */
    fun forReply(context: Int, own: Int?): Int = minOf(own ?: Int.MAX_VALUE, context / 4, 2_048)

    /** The longest question that is read at once. The rest is for the reply, the rules, the project and pinned memories. */
    fun forQuestion(context: Int, own: Int?): Int = context - forReply(context, own) - TEMPLATE - minOf(900, context / 5)

    /** The marks that a model's template puts around every message. */
    const val TEMPLATE = 128
}
