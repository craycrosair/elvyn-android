package com.elvyn.core.inference

/** What the phone has, in bytes, from Android's ActivityManager. */
data class PhoneMemory(val total: Long, val available: Long)

/**
 * Whether a model fits into the phone's memory. Loading one that does not makes Android close ELVYN without a word.
 *
 * On ARM the weights are copied into a faster layout. That copy cannot leave memory again, unlike the file itself.
 */
internal object ModelFit {
    private const val MIB = 1024L * 1024L

    /** The app, the engine's work space, and the start of the chat's own memory. Measured at 250 to 400 MiB. */
    private const val BASE = 450 * MIB
    private const val PER_1024_TOKENS = 40 * MIB

    fun needed(fileBytes: Long, contextLength: Int): Long = fileBytes + BASE + contextLength / 1024 * PER_1024_TOKENS

    /** Android closes other apps to make room, so a quarter of what they use counts as free too. */
    fun room(memory: PhoneMemory): Long = memory.available + (memory.total - memory.available).coerceAtLeast(0) / 4

    /** Why the model must not be loaded, or null when it fits. [freed] is what unloading the current model gives back. */
    fun problem(fileBytes: Long, contextLength: Int, memory: PhoneMemory, freed: Long = 0): String? {
        if (fileBytes <= 0 || memory.total <= 0) return null
        val needed = needed(fileBytes, contextLength)
        val room = room(memory.copy(available = (memory.available + freed).coerceAtMost(memory.total)))
        if (needed <= room) return null
        return "This model needs about ${gib(needed)} GB of memory and about ${gib(room)} GB is free. " +
            "Close other apps and try again, or pick a smaller model or context."
    }

    private fun gib(bytes: Long): String = "%.1f".format(java.util.Locale.US, bytes / (1024.0 * MIB))
}

/** One line of the speed check: tokens per second for reading a prompt and for writing a reply. */
data class CoreSpeed(val name: String, val read: Double, val write: Double)

/** How warm Android says the phone is. The numbers are PowerManager's THERMAL_STATUS_ values. */
object PhoneHeat {
    fun label(status: Int): String = when (status) {
        0 -> "none"
        1 -> "light"
        2 -> "moderate"
        3 -> "severe"
        4 -> "critical"
        5 -> "emergency"
        6 -> "shutdown"
        else -> "unknown"
    }
}

/** The text a user copies to send the result of the speed check. Holds nothing about their chats. */
object SpeedReport {
    fun text(
        modelName: String,
        engine: String,
        cores: String,
        speeds: List<CoreSpeed>,
        heatBefore: Int,
        heatAfter: Int,
        version: String,
    ): String = buildString {
        appendLine("ELVYN speed check, version $version")
        appendLine("Model: $modelName")
        appendLine("Engine: $engine")
        appendLine("Cores: $cores")
        appendLine("Heat: ${PhoneHeat.label(heatBefore)} before, ${PhoneHeat.label(heatAfter)} after")
        appendLine("Tokens per second (reading / writing):")
        for (s in speeds) appendLine("- %s: %.1f / %.1f".format(java.util.Locale.US, s.name, s.read, s.write))
        val old = speeds.filter { it.name.startsWith(BEFORE) && it.write > 0 }
        val best = speeds.filterNot { it.name.startsWith(BEFORE) }.maxByOrNull { it.write }
        if (old.isNotEmpty() && best != null) {
            val before = old.map { it.write }.average()
            append("Writing is %.2f times as fast as before with %s.".format(java.util.Locale.US, best.write / before, best.name))
        }
    }.trim()

    private const val BEFORE = "before"
}
