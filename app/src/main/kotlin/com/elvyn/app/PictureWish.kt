package com.elvyn.app

import com.elvyn.core.common.PromptTurn

/** Finds out whether a message asks for a picture, and what should be on it. */
object PictureWish {
    private const val LONGEST = 600

    private const val ASK = """^\s*(?:(?:hey|hi|ok|okay|now|coco|please|can you|could you|will you|would you|i want you to|i(?: would|'d) like you to|let's)[\s,]+)*"""
    private const val PICTURE = """picture|pic|image|photo|photograph|drawing|painting|illustration|sketch|portrait|wallpaper|artwork|poster|cartoon|watercolou?r"""

    /** "make me a watercolour picture of ...". What stands before the word stays, because it says how the picture should look. */
    private val NAMED = Regex(
        """$ASK(?:make|create|generate|draw|paint|produce|design|render|sketch|show|give)\s+(?:me\s+|us\s+)?((?:(?:a|an|the|some|one|another)\s+)?(?:[\w'-]+\s+){0,3}?(?:$PICTURE)s?\s*(?:of|with|showing|where|in which|that shows|about|:)\s*(.+))$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    /** "draw a cat" */
    private val DRAWN = Regex(
        """$ASK(?:draw|paint|sketch)\s+(?:me\s+|us\s+)?((?:a|an|the|some|one|two|three|four|five|my|our)\s+.+)$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private val PLAIN = Regex("""^(?:(?:a|an|the|some|one|another)\s+)?(?:picture|pic|image)s?\s*(?:of|showing|:)""", RegexOption.IGNORE_CASE)

    /** With one of these an "image" or a drawing is something that a language model does better: a Docker image, or a picture in code. */
    private val FOR_A_COMPUTER = Regex(
        """\b(?:docker\w*|kubernetes|podman|disk|partition|iso|qcow2?|firmware|dd|vm|virtual machine|sd card|usb|""" +
            """python|javascript|typescript|kotlin|bash|html|css|svg|ascii|json|latex|mermaid|uml)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** "draw a table of ..." asks for text. "draw a cat on a table" does not, so only the thing that is drawn counts. */
    private val WRITTEN = Regex(
        """\b(?:diagram|flow ?chart|chart|graph|plot|table|(?:decision|binary|family|attack|syntax|file) tree|schema|architecture|topology|""" +
            """wireframe|mock-?up|timeline|mind ?map|map|circuit|floor ?plan|conclusions?|comparisons?|parallels?|inferences?|distinctions?|lessons?|line|curve)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val THING = Regex("""^.*?(?=\s(?:of|with|on|in|at|for|from|showing|that|which|to|between|by|under|near)\s|[,.;:]|$)""", RegexOption.IGNORE_CASE)

    /** Hindi and Malayalam: a word for a picture, and later one for making it. */
    private val ELSEWHERE = listOf(
        Regex("""(?:चित्र|तस्वीर|तसवीर|फोटो|फ़ोटो|इमेज|पेंटिंग).*(?:बना|खींच|उकेर)"""),
        Regex("""(?:ചിത്രം|ചിത്രമ|പടം|ഫോട്ടോ|ഇമേജ്).*(?:വര|ഉണ്ടാക്ക|നിർമ്മ|സൃഷ്ടി)"""),
    )

    private val UNFIT = Regex(
        """\b(?:nudes?|nudity|naked(?! mole)|nsfw|porn\w*|hentai|erotic\w*|topless|undress\w*|genitals?|penis|vagina|boobs?|sex(?!tant|tet)\w*|fetish\w*|orgasm\w*)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** What the picture should show, or null when [text] does not ask for one. */
    fun of(text: String): String? {
        val asked = text.trim().trimEnd('?', ' ')
        if (asked.length > LONGEST) return null
        if (ELSEWHERE.any { it.containsMatchIn(asked) }) return asked
        if (FOR_A_COMPUTER.containsMatchIn(asked)) return null
        val named = NAMED.find(asked)
        if (named != null) {
            val (whole, what) = named.destructured
            return (if (PLAIN.containsMatchIn(whole)) what else whole).trim().ifEmpty { null }
        }
        val drawn = DRAWN.find(asked)?.groupValues?.get(1)?.trim() ?: return null
        return drawn.takeUnless { WRITTEN.containsMatchIn(THING.find(it)?.value.orEmpty()) }
    }

    /** The picture model reads English. This is true for text that is mostly in another script. */
    fun needsEnglish(text: String): Boolean {
        val letters = text.filter(Char::isLetter)
        return letters.count { Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN } * 5 > letters.length
    }

    fun askForEnglish(text: String): List<PromptTurn> = listOf(
        PromptTurn("system", "You translate descriptions of pictures. Write one plain English sentence that says what the picture shows, and nothing else."),
        PromptTurn("user", text),
    )

    /** The sentence of the model without what models like to put around one. */
    fun englishFrom(reply: String): String? =
        reply.lines().map { it.trim().trim('"', '“', '”', '*') }.firstOrNull { it.isNotBlank() && !it.endsWith(":") }?.takeIf { !needsEnglish(it) }?.take(LONGEST)

    /** Asks for something sexual. The model that looks at the finished picture is the second check and not the only one. */
    fun isUnfit(text: String): Boolean = UNFIT.containsMatchIn(text)
}
