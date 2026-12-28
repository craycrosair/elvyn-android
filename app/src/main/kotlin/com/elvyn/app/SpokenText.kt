package com.elvyn.app

/** Turns a reply into what a voice should say. Free of Android calls. */
object SpokenText {
    private val FENCE = Regex("(?s)(```|~~~).*?(\\1|$)")
    private val IMAGE_OR_LINK = Regex("!?\\[([^\\]]*)]\\([^)]*\\)")
    private val ADDRESS = Regex("https?://\\S+")
    private val LINE_MARKS = Regex("(?m)^\\s*(#{1,6}\\s+|>\\s?|[-*+]\\s+)")
    private val RULE_OR_TABLE_LINE = Regex("(?m)^[\\s|:*_-]{3,}$")
    private val EMPHASIS = Regex("\\*\\*|__|~~|`|(?<![^\\s(])[*_](?=\\S)|(?<=\\S)[*_](?!\\w)")

    /** Without the marks of Markdown. Code is not read out, because nobody can follow it by ear. */
    fun plain(markdown: String): String = markdown
        .replace(FENCE, "\n")
        .replace(IMAGE_OR_LINK, "$1")
        .replace(ADDRESS, "")
        .replace(RULE_OR_TABLE_LINE, "")
        .replace(LINE_MARKS, "")
        .replace(EMPHASIS, "")
        .replace('|', ' ')
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex(" ?\\n[ \\n]*"), "\n")
        .trim()

    /**
     * Where the last finished sentence of a growing reply ends, or 0. An open code block is not finished, and a point
     * counts only when something follows it: "3." may still become "3.5".
     */
    fun finishedLength(text: String): Int {
        var end = 0
        var fenced = false
        var lineStart = 0
        while (lineStart < text.length) {
            val newline = text.indexOf('\n', lineStart)
            val lineEnd = if (newline < 0) text.length else newline
            val line = text.substring(lineStart, lineEnd)
            val isFence = line.trimStart().let { it.startsWith("```") || it.startsWith("~~~") }
            if (isFence) fenced = !fenced
            if (!fenced) {
                if (newline >= 0) end = newline + 1
                else if (!isFence) for (i in lineStart until lineEnd - 1) if (endsSentence(text, i)) end = i + 1
            }
            lineStart = lineEnd + 1
        }
        return end
    }

    private fun endsSentence(text: String, i: Int): Boolean = when (text[i]) {
        '.', '!', '?', '…' -> text[i + 1].isWhitespace() && (i == 0 || !text[i - 1].isDigit())
        '。', '！', '？', '।', '॥', '؟', '۔' -> true
        else -> false
    }

    /** The sentences of one line, without what stands between them. */
    fun sentences(line: String): List<String> {
        val sentences = mutableListOf<String>()
        var start = 0
        for (i in 0 until line.length - 1) if (endsSentence(line, i)) {
            sentences += line.substring(start, i + 1).trim()
            start = i + 1
        }
        sentences += line.substring(start).trim()
        return sentences.filter { it.isNotEmpty() }
    }

    /** Pieces that a voice accepts, cut at the ends of sentences, lines or words where there are any. */
    fun pieces(text: String, longest: Int): List<String> {
        val pieces = mutableListOf<String>()
        var rest = text.trim()
        while (rest.length > longest) {
            val window = rest.substring(0, longest)
            val cut = listOf(
                window.indices.lastOrNull { it + 1 < rest.length && endsSentence(rest, it) } ?: -1,
                window.lastIndexOf('\n'),
                window.lastIndexOf(' '),
            ).firstOrNull { it > longest / 4 }?.plus(1) ?: if (window.last().isHighSurrogate()) longest - 1 else longest
            pieces += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) pieces += rest
        return pieces
    }

    /**
     * The language of a text by its letters, as a code, or null for Latin letters, where the phone's language is as good
     * a guess as any. Indian languages that share letters get the most spoken one.
     */
    fun language(text: String): String? {
        val counts = HashMap<String?, Int>()
        for (c in text) {
            val language = when (Character.UnicodeScript.of(c.code)) {
                Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED -> continue // digits and points
                Character.UnicodeScript.DEVANAGARI -> "hi"
                Character.UnicodeScript.MALAYALAM -> "ml"
                Character.UnicodeScript.TAMIL -> "ta"
                Character.UnicodeScript.TELUGU -> "te"
                Character.UnicodeScript.KANNADA -> "kn"
                Character.UnicodeScript.BENGALI -> "bn"
                Character.UnicodeScript.GUJARATI -> "gu"
                Character.UnicodeScript.GURMUKHI -> "pa"
                Character.UnicodeScript.ARABIC -> "ar"
                Character.UnicodeScript.HEBREW -> "he"
                Character.UnicodeScript.CYRILLIC -> "ru"
                Character.UnicodeScript.GREEK -> "el"
                Character.UnicodeScript.THAI -> "th"
                Character.UnicodeScript.HANGUL -> "ko"
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> "ja"
                Character.UnicodeScript.HAN -> "zh"
                else -> null
            }
            counts[language] = (counts[language] ?: 0) + 1
        }
        // Japanese is written with Chinese characters too, but never without its own.
        if ("ja" in counts) counts["ja"] = counts.getValue("ja") + (counts.remove("zh") ?: 0)
        return counts.maxByOrNull { it.value }?.key
    }
}

/** Hands out the sentences of a reply once each, while it is still being written. */
class SentenceFeed(known: String = "") {
    private var spoken = known.length

    /** What is new and complete in [reply], as plain text. The rest comes with [ended]. */
    fun next(reply: String, ended: Boolean): String {
        val end = if (ended) reply.length else SpokenText.finishedLength(reply)
        if (end <= spoken) return ""
        val part = reply.substring(spoken, end)
        spoken = end
        return SpokenText.plain(part)
    }
}
