package com.elvyn.core.inference

/** What the phone has, in bytes, from Android's ActivityManager. */
data class PhoneMemory(val total: Long, val available: Long)

/**
 * How a model can be loaded without Android having to close ELVYN.
 *
 * The engine copies the weights into a faster layout, and that copy cannot leave memory again. The file itself can:
 * Android drops parts of it when memory is short and reads them back, which is slow but does not close the app.
 */
internal sealed interface ModelFit {
    data object Copy : ModelFit
    data object FileOnly : ModelFit
    data class TooBig(val reason: String) : ModelFit

    companion object {
        private const val MIB = 1024L * 1024L

        /** The app, the engine's work space, and the start of the chat's own memory. Measured at 250 to 400 MiB. */
        private const val BASE = 450 * MIB
        private const val PER_1024_TOKENS = 40 * MIB

        /** A model that fills more of the phone's memory than this would be read from storage all the time. */
        private const val MOST_OF_PHONE = 0.65

        /** [freed] is what unloading the current model gives back. */
        fun check(fileBytes: Long, contextLength: Int, memory: PhoneMemory, freed: Long = 0): ModelFit {
            if (fileBytes <= 0 || memory.total <= 0) return Copy
            val needed = fileBytes + BASE + contextLength / 1024 * PER_1024_TOKENS
            val available = (memory.available + freed).coerceAtMost(memory.total)
            // Android closes other apps to make room, but only an eighth of what they use is counted on: a phone that
            // has to clear more than that for one app gets slow and closes it as soon as it is left.
            if (needed <= available + (memory.total - available) / 8) return Copy
            val most = (memory.total * MOST_OF_PHONE).toLong()
            if (needed <= most) return FileOnly
            return TooBig(
                "This model needs about ${gib(needed)} GB of memory, and this phone can give it about ${gib(most)} GB. " +
                    "Pick a smaller model or a shorter context.",
            )
        }

        private fun gib(bytes: Long): String = "%.1f".format(java.util.Locale.US, bytes / (1024.0 * MIB))
    }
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
