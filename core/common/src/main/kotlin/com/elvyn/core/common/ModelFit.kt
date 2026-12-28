package com.elvyn.core.common

import java.util.Locale

/**
 * What the phone has, in bytes, from Android's ActivityManager.
 *
 * [appLimit] is the most that Android lets one app hold while it is on screen, or null when Android sets no such limit.
 * Only memory that cannot be read again from a file counts towards it.
 */
data class PhoneMemory(val total: Long, val available: Long, val appLimit: Long? = null) {
    companion object {
        private const val MIB = 1024L * 1024L
        private const val GIB = 1024L * MIB

        /**
         * Android 17 limits each app by the size of the phone's memory. The numbers are the platform defaults for an app
         * on screen (source.android.com, "Memory Limiter", read on 2026-12-28). Android has no call that tells them, and
         * a maker may leave the limiter out, so this can be stricter than the phone.
         */
        fun appLimit(total: Long, sdk: Int): Long? {
            if (sdk < ANDROID_17) return null
            return when (total / MIB) {
                in 3200L until 4800L -> 2 * GIB
                in 4800L until 6800L -> 4 * GIB
                in 6800L until 9216L -> 5 * GIB
                in 9216L until 14336L -> 8 * GIB
                in 14336L until 18432L -> 10 * GIB
                else -> null
            }
        }

        private const val ANDROID_17 = 37
    }
}

/**
 * How a model can be loaded without Android having to close ELVYN.
 *
 * The engine copies the weights into a faster layout, and that copy cannot leave memory again. The file itself can:
 * Android drops parts of it when memory is short and reads them back, which is slow but does not close the app.
 *
 * The loader, the Library, the introduction and the work modes all ask here, so none of them can offer a model that
 * another one refuses (BUG-055).
 */
sealed interface ModelFit {
    data object Copy : ModelFit
    data object FileOnly : ModelFit
    data class TooBig(val reason: String) : ModelFit

    companion object {
        private const val MIB = 1024L * 1024L

        /** The app, the engine's work space, and the start of the chat's own memory. Measured at 250 to 400 MiB. */
        private const val BASE = 450 * MIB

        /** Measured on an ARM server: Gemma 4 E2B takes 11 MiB, Ling 7, Qwen3.5 4B 21, Granite 4.1 3B 43 and Qwen3 1.7B 60. [BASE] has room for the difference. */
        private const val PER_1024_TOKENS = 40 * MIB

        /** A model that fills more of the phone's memory than this would be read from storage all the time. */
        private const val MOST_OF_PHONE = 0.65

        /** What a phone usually has free when nothing else is open, for models that are not being loaded right now. */
        private const val USUALLY_FREE = 0.4

        /** Android slows an app down from 90 percent of its limit on. */
        private const val MOST_OF_LIMIT = 0.9

        /**
         * An estimate of what a model and a chat of [contextLength] tokens take, in bytes. [weights] is the size of the file
         * without the part that is only read from storage (`GgufMetadata.fromStorageBytes`).
         */
        fun needed(weights: Long, contextLength: Int): Long = weights + besidesWeights(contextLength)

        private fun besidesWeights(contextLength: Int): Long = BASE + chatMemory(contextLength)

        /** What the engine sets aside for a chat of this size. */
        internal fun chatMemory(contextLength: Int): Long = contextLength / 1024 * PER_1024_TOKENS

        /** Whether the model can be loaded right now. [freed] is what unloading the current model gives back. */
        fun check(weights: Long, contextLength: Int, memory: PhoneMemory, freed: Long = 0): ModelFit {
            if (weights <= 0 || memory.total <= 0) return Copy
            val needed = needed(weights, contextLength)
            val available = (memory.available + freed).coerceAtMost(memory.total)
            // Android closes other apps to make room, but only an eighth of what they use is counted on: a phone that
            // has to clear more than that for one app gets slow and closes it as soon as it is left.
            val withinLimit = memory.appLimit == null || needed <= memory.appLimit * MOST_OF_LIMIT
            if (withinLimit && needed <= available + (memory.total - available) / 8) return Copy
            val most = (memory.total * MOST_OF_PHONE).toLong()
            if (needed <= most) return FileOnly
            return TooBig(
                "This model needs about ${gib(needed)} GB of memory, and this phone can give it about ${gib(most)} GB. " +
                    if (contextLength > 4096) "Pick a smaller model, or a smaller memory of the chat in Settings." else "Pick a smaller model.",
            )
        }

        /**
         * Whether the model suits this phone at all, whatever is open at the moment. A model that is not [TooBig] here is
         * never refused by [check]. The other way round, a phone that happens to be nearly empty can load a little more.
         */
        fun onThisPhone(weights: Long, contextLength: Int, memory: PhoneMemory): ModelFit =
            check(weights, contextLength, memory.copy(available = (memory.total * USUALLY_FREE).toLong()))

        private fun gib(bytes: Long): String = "%.1f".format(Locale.US, bytes / (1024.0 * MIB))
    }
}
