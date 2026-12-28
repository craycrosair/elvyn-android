package com.elvyn.core.inference

/**
 * Notices a model that writes the same words over and over, which small ones do now and then and never stop by
 * themselves. Only an exact repetition counts, for longer than any table or line of dashes needs.
 */
internal class RepeatGuard {
    private val text = StringBuilder()
    private var checked = 0

    /** How much of the text is worth keeping: up to the end of the first copy. Null while nothing repeats. */
    var keep: Int? = null
        private set

    /** Returns true once the text repeats itself. */
    fun push(piece: String): Boolean {
        text.append(piece)
        if (keep == null && text.length - checked >= CHECK_EVERY) {
            checked = text.length
            keep = (1..LONGEST_COPY).firstNotNullOfOrNull(::firstCopyEnd)
        }
        return keep != null
    }

    /** Whether the end of the text is made of copies of [copy] characters. */
    private fun firstCopyEnd(copy: Int): Int? {
        val least = text.length - maxOf(LEAST, copy * LEAST_COPIES) + copy
        if (least < copy) return null
        var i = text.length - 1
        while (i >= copy && text[i] == text[i - copy]) i--
        return if (i < least) i + 1 else null
    }

    private companion object {
        const val CHECK_EVERY = 160
        const val LEAST = 1_000
        const val LEAST_COPIES = 4
        const val LONGEST_COPY = 800
    }
}
