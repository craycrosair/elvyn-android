package com.elvyn.app

/**
 * Writes numbers, times, prices and units as words, because Coco's own voice reads digits wrongly now and then, and in
 * Hindi nearly always (ADR-050). Only for English and Hindi. Elsewhere the digits stay. Free of Android calls.
 */
object SpokenNumbers {
    private class Words(
        val upTo99: List<String>,
        /** From the largest to the smallest: the size and its name. */
        val sizes: List<Pair<Long, String>>,
        val point: String,
        val minus: String,
        val to: String,
        /** Said after the number that stands beside it. */
        val beside: Map<String, String>,
        /** Said in place of a sign between two things. */
        val signs: Map<Char, String>,
    )

    private val ONES = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen " +
        "eighteen nineteen").split(' ')
    private val TENS = "twenty thirty forty fifty sixty seventy eighty ninety".split(' ')

    private val ENGLISH = Words(
        upTo99 = ONES + TENS.flatMap { ten -> ONES.take(10).mapIndexed { i, one -> if (i == 0) ten else "$ten-$one" } },
        sizes = listOf(1_000_000_000L to "billion", 1_000_000L to "million", 1_000L to "thousand", 100L to "hundred"),
        point = "point", minus = "minus", to = "to",
        beside = mapOf(
            "₹" to "rupees", "$" to "dollars", "€" to "euros", "£" to "pounds", "%" to "percent", "°C" to "degrees Celsius", "°F" to "degrees Fahrenheit",
            "°" to "degrees", "km" to "kilometres", "cm" to "centimetres", "mm" to "millimetres", "kg" to "kilograms", "mg" to "milligrams",
            "ml" to "millilitres", "GB" to "gigabytes", "MB" to "megabytes", "TB" to "terabytes", "km/h" to "kilometres an hour",
        ),
        signs = mapOf('+' to "plus", '=' to "equals", '×' to "times", '*' to "times", '÷' to "divided by", '&' to "and"),
    )

    private val HINDI = Words(
        upTo99 = ("शून्य एक दो तीन चार पाँच छह सात आठ नौ दस ग्यारह बारह तेरह चौदह पंद्रह सोलह सत्रह अठारह उन्नीस " +
            "बीस इक्कीस बाईस तेईस चौबीस पच्चीस छब्बीस सत्ताईस अट्ठाईस उनतीस तीस इकतीस बत्तीस तैंतीस चौंतीस पैंतीस छत्तीस सैंतीस अड़तीस उनतालीस " +
            "चालीस इकतालीस बयालीस तैंतालीस चौवालीस पैंतालीस छियालीस सैंतालीस अड़तालीस उनचास पचास इक्यावन बावन तिरपन चौवन पचपन छप्पन सत्तावन अट्ठावन उनसठ " +
            "साठ इकसठ बासठ तिरसठ चौंसठ पैंसठ छियासठ सड़सठ अड़सठ उनहत्तर सत्तर इकहत्तर बहत्तर तिहत्तर चौहत्तर पचहत्तर छिहत्तर सतहत्तर अठहत्तर उनासी " +
            "अस्सी इक्यासी बयासी तिरासी चौरासी पचासी छियासी सत्तासी अट्ठासी नवासी नब्बे इक्यानवे बानवे तिरानवे चौरानवे पचानवे छियानवे सत्तानवे अट्ठानवे निन्यानवे").split(' '),
        sizes = listOf(1_00_00_000L to "करोड़", 1_00_000L to "लाख", 1_000L to "हज़ार", 100L to "सौ"),
        point = "दशमलव", minus = "माइनस", to = "से",
        beside = mapOf(
            "₹" to "रुपये", "$" to "डॉलर", "€" to "यूरो", "£" to "पाउंड", "%" to "प्रतिशत", "°C" to "डिग्री सेल्सियस", "°F" to "डिग्री फ़ारेनहाइट",
            "°" to "डिग्री", "km" to "किलोमीटर", "cm" to "सेंटीमीटर", "mm" to "मिलीमीटर", "kg" to "किलोग्राम", "mg" to "मिलीग्राम",
            "ml" to "मिलीलीटर", "GB" to "जीबी", "MB" to "एमबी", "TB" to "टीबी", "km/h" to "किलोमीटर प्रति घंटा",
        ),
        signs = mapOf('+' to "जमा", '=' to "बराबर", '×' to "गुणा", '*' to "गुणा", '÷' to "भाग", '&' to "और"),
    )

    private const val NUMBER = "\\d+(?:,\\d{2,3})*(?:\\.\\d+)?"
    private val PRICE = Regex("([₹$€£]) ?($NUMBER)(?![\\d,]*\\d)")
    private val TIME = Regex("(?<![\\d:.])([01]?\\d|2[0-3]):([0-5]\\d)(?![\\d:])")
    private val RANGE = Regex("(?<![\\d.,/-]|\\p{L})($NUMBER) ?- ?($NUMBER)(?![\\d-]|[.,]\\d|/)")
    private val BESIDE = Regex("($NUMBER) ?(km/h|°C|°F|km|cm|mm|kg|mg|ml|GB|MB|TB|%|°)(?!\\p{L})")
    private val SIGN = Regex("(?<=[\\d\\p{L})]) ?([×*÷=+&]) ?(?=[\\d\\p{L}(₹$€£-])")
    private val PHONE = Regex("(?<![\\d.,])\\+?\\d[\\d-]{2,}(?: \\d{4,})+(?![\\d.,]*\\d)")
    private val PLAIN = Regex("(?<!\\d)($NUMBER)(?!\\d)")
    private val BELOW_ZERO = Regex("(?<![\\d\\p{L}.,/-])-(?=\\d)")
    private val VERSION = Regex("(?<![\\d.])\\d+(?:\\.\\d+){2,}(?![\\d.]*\\d)")
    private val ORDINAL = Regex("^(st|nd|rd|th)\\b")

    /** Digits of every script become 0 to 9, which is all that the voice has learned. */
    fun spell(text: String, language: String): String {
        val digits = StringBuilder(text.length)
        for (c in text) digits.append(if (Character.isDigit(c)) '0' + Character.digit(c, 10) else c)
        val words = when (language) { "en" -> ENGLISH; "hi" -> HINDI; else -> return digits.toString() }
        return digits.toString()
            .replace(PHONE) { oneByOne(it.value, words) }
            .replace(VERSION) { v -> v.value.split('.').joinToString(" ${words.point} ") { number(it, words) } }
            .replace(BELOW_ZERO, "${words.minus} ")
            .replace(PRICE) { "${number(it.groupValues[2], words)} ${words.beside.getValue(it.groupValues[1])}" }
            .replace(TIME) { time(it.groupValues[1].toInt(), it.groupValues[2].toInt(), words) }
            .replace(RANGE) { "${it.groupValues[1]} ${words.to} ${it.groupValues[2]}" }
            .replace(BESIDE) { "${number(it.groupValues[1], words)} ${words.beside.getValue(it.groupValues[2])}" }
            .replace(SIGN) { " ${words.signs.getValue(it.groupValues[1].single())} " }
            .let { said ->
                said.replace(PLAIN) {
                    if (words === ENGLISH && ORDINAL.containsMatchIn(said.substring(it.range.last + 1).take(3))) it.value // it knows "1st" and "22nd"
                    else {
                        // "Qwen3" and "4B" are two things each.
                        fun gap(i: Int) = if (said.getOrNull(i)?.isLetter() == true) " " else ""
                        gap(it.range.first - 1) + number(it.groupValues[1], words, mayBeYear = true) + gap(it.range.last + 1)
                    }
                }
            }
    }

    private fun time(hour: Int, minute: Int, words: Words): String = words.upTo99[hour] + when {
        minute == 0 -> if (words === ENGLISH) " o'clock" else ""
        minute < 10 && words === ENGLISH -> " oh ${words.upTo99[minute]}"
        else -> " ${words.upTo99[minute]}"
    }

    private fun number(written: String, words: Words, mayBeYear: Boolean = false): String {
        val whole = written.substringBefore('.').replace(",", "")
        val rest = written.substringAfter('.', "")
        val value = whole.toLongOrNull()
        val said = when {
            value == null || whole.length > 12 || (whole.length > 1 && whole[0] == '0') || (whole.length > 7 && ',' !in written) -> oneByOne(whole, words)
            mayBeYear && words === ENGLISH && rest.isEmpty() && whole == written && (value in 1900L..1999L || value in 2010L..2099L) -> year(value.toInt(), words)
            else -> inWords(value, words)
        }
        return if (rest.isEmpty()) said else "$said ${words.point} ${oneByOne(rest, words)}"
    }

    private fun year(value: Int, words: Words): String =
        words.upTo99[value / 100] + " " + when (val rest = value % 100) { 0 -> "hundred"; in 1..9 -> "oh ${words.upTo99[rest]}"; else -> words.upTo99[rest] }

    private fun oneByOne(digits: String, words: Words): String = digits.filter(Char::isDigit).map { words.upTo99[it - '0'] }.joinToString(" ")

    private fun inWords(value: Long, words: Words): String {
        if (value < 100) return words.upTo99[value.toInt()]
        val (size, name) = words.sizes.first { value >= it.first }
        val rest = value % size
        return inWords(value / size, words) + " " + name + if (rest == 0L) "" else " " + inWords(rest, words)
    }
}
