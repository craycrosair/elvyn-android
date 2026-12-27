package com.elvyn.core.inference

/** Holds only the suffix that could still become a configured stop sequence. */
internal class StopSequenceFilter(stopSequences: List<String>) {
    private val stops = stopSequences.filter(String::isNotEmpty).distinct()
    private val pending = StringBuilder()
    private val maxStopLength = stops.maxOfOrNull(String::length) ?: 0
    var stopped: Boolean = false
        private set

    data class Result(val text: String, val stopped: Boolean)

    fun push(piece: String): Result {
        if (stopped || piece.isEmpty()) return Result("", stopped)
        pending.append(piece)
        val match = stops.mapNotNull { stop ->
            pending.indexOf(stop).takeIf { it >= 0 }
        }.minOrNull()
        if (match != null) {
            val text = pending.substring(0, match)
            pending.setLength(0)
            stopped = true
            return Result(text, true)
        }

        val safeLength = if (maxStopLength == 0) pending.length else (pending.length - maxStopLength + 1).coerceAtLeast(0)
        val text = pending.substring(0, safeLength)
        pending.delete(0, safeLength)
        return Result(text, false)
    }

    fun finish(): String {
        if (stopped) return ""
        return pending.toString().also { pending.setLength(0) }
    }
}
