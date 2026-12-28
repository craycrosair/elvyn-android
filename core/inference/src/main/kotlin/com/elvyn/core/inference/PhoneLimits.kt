package com.elvyn.core.inference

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
        appendLine("Coco Pocket AI speed check, version $version")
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
