package com.elvyn.app

import java.text.Normalizer
import java.util.Locale

/** Gets a text ready for Coco's own voice, which reads letters and knows 31 languages (ADR-050). Free of Android calls. */
object NaturalText {
    private val CYRILLIC = setOf("ru", "uk", "bg")
    private val LATIN = setOf(
        "en", "es", "fr", "de", "it", "pt", "nl", "pl", "cs", "sk", "sl", "hr", "da", "sv", "fi", "et", "lv", "lt", "hu", "ro", "tr", "id", "vi",
    )
    private val LANGUAGES = LATIN + CYRILLIC + setOf("hi", "ar", "el", "ko", "ja")

    /** Longer pieces take longer until the first word, shorter ones sound chopped. */
    private const val LONGEST = 220
    private const val SHORTEST = 24

    /** The language in which the voice should read [text], or null when it does not know it. */
    fun language(text: String, phone: Locale = Locale.getDefault()): String? {
        val here = if (phone.language == "in") "id" else phone.language // Java's old code for Indonesian
        return when (val letters = SpokenText.language(text)) {
            null -> if (here in LATIN) here else "en"
            "ru" -> if (here in CYRILLIC) here else "ru"
            else -> letters.takeIf { it in LANGUAGES }
        }
    }

    /**
     * What is said in one go. The first piece is a single sentence, so that the voice starts soon, and the others take
     * as many as fit. Every line ends like a sentence, or a heading would run into the text below it.
     */
    fun pieces(text: String, language: String): List<String> {
        val sentences = text.lines().flatMap(SpokenText::sentences).map { SpokenNumbers.spell(it, language) }
            .flatMap { SpokenText.pieces(it, LONGEST) }.map(::prepare).filter { it.isNotEmpty() }
        val pieces = ArrayList<StringBuilder>()
        for (sentence in sentences) {
            val last = pieces.lastOrNull()
            val room = if (pieces.size == 1) SHORTEST else LONGEST
            if (last != null && last.length < room && last.length + sentence.length < LONGEST) last.append(' ').append(sentence)
            else pieces += StringBuilder(sentence)
        }
        return pieces.map { it.toString() }
    }

    /** As the voice was taught: letters apart from their accents, no pictures and no signs that it has no sound for. */
    internal fun prepare(text: String): String {
        val plain = StringBuilder()
        val apart = Normalizer.normalize(text, Normalizer.Form.NFKD)
        var i = 0
        while (i < apart.length) {
            val c = apart.codePointAt(i)
            i += Character.charCount(c)
            when {
                isPicture(c) -> Unit
                c == 0x2010 || c == 0x2011 || c == 0x2013 || c == 0x2014 || c == 0x2212 -> plain.append('-')
                c == 0x201C || c == 0x201D || c == 0x201E || c == 0xAB || c == 0xBB -> plain.append('"')
                c == 0x2018 || c == 0x2019 || c == 0xB4 || c == '`'.code -> plain.append('\'')
                // < and > would act as marks of the model, which switch the language or make it laugh.
                c < 128 && c.toChar() in "_[]|/#<>{}\\~^" || c == 0x2192 || c == 0x2190 || c == 0x2022 -> plain.append(' ')
                Character.isWhitespace(c) || Character.isSpaceChar(c) -> plain.append(' ')
                Character.getType(c) == Character.CONTROL.toInt() || Character.getType(c) == Character.FORMAT.toInt() && c != 0x200C && c != 0x200D -> Unit
                else -> plain.appendCodePoint(c)
            }
        }
        val said = plain.toString()
            .replace("@", " at ")
            .replace(Regex(" +"), " ")
            .replace(Regex(" (?=[,.!?;:'])"), "")
            .replace(Regex("([\"'])\\1+"), "$1")
            .trim()
        if (said.none(Character::isLetterOrDigit)) return ""
        return if (said.last() in ENDS) said else "$said."
    }

    private fun isPicture(c: Int): Boolean =
        c in 0x1F000..0x1FAFF || c in 0x2600..0x27BF || c in 0xFE00..0xFE0F || c == 0x20E3 || c == 0xA9 || c == 0xAE

    private const val ENDS = ".!?;:,'\")…。」』】〉》›"
}
