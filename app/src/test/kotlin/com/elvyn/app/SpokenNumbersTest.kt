package com.elvyn.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenNumbersTest {
    private fun check(language: String, vararg pairs: Pair<String, String>) {
        for ((written, said) in pairs) assertEquals(said, SpokenNumbers.spell(written, language).replace(Regex(" +"), " "))
    }

    @Test
    fun english() = check(
        "en",
        "The train leaves at 10:30 AM and costs ₹1,250, which is 3.5% less." to
            "The train leaves at ten thirty AM and costs one thousand two hundred fifty rupees, which is three point five percent less.",
        "At 9:05 or 9:00." to "At nine oh five or nine o'clock.",
        "It is 2 km away, 5-6 minutes." to "It is two kilometres away, five to six minutes.",
        "Call 98450 12345 or 9845012345." to "Call nine eight four five zero one two three four five or nine eight four five zero one two three four five.",
        "In 2026, 1999 and 2005" to "In twenty twenty-six, nineteen ninety-nine and two thousand five",
        "3 * 4 = 12, and -5°C" to "three times four equals twelve, and minus five degrees Celsius",
        "the 1st and 22nd" to "the 1st and 22nd",
        "Qwen3 has 4B, version 2.0.4" to "Qwen three has four B, version two point zero point four",
        "12,34,567 people" to "one million two hundred thirty-four thousand five hundred sixty-seven people",
        "$5 & €10.50" to "five dollars and ten point five zero euros",
        "No numbers here." to "No numbers here.",
    )

    @Test
    fun hindi() = check(
        "hi",
        "कल 9:30 बजे मीटिंग है और टिकट ₹450 का है।" to "कल नौ तीस बजे मीटिंग है और टिकट चार सौ पचास रुपये का है।",
        "१२,३४,५६७ लोग, 50%" to "बारह लाख चौंतीस हज़ार पाँच सौ सड़सठ लोग, पचास प्रतिशत",
        "2.5 km" to "दो दशमलव पाँच किलोमीटर",
        "10:00 बजे" to "दस बजे",
        "99 और 100" to "निन्यानवे और एक सौ",
    )

    @Test
    fun otherLanguagesKeepDigitsThatTheVoiceKnows() {
        check("ar", "الساعة ١٠:٣٠" to "الساعة 10:30")
        check("de", "3,5 % am 28.12.2026" to "3,5 % am 28.12.2026")
    }

    @Test
    fun nothingOddMakesItFail() {
        for (text in listOf("", "99999999999999999999", "0", "007", "1,,2", "-", "1:2:3", "₹", "%", "1.2.3.4", "28/12/2026", "2026-12-28", "٪", "³"))
            for (language in listOf("en", "hi")) SpokenNumbers.spell(text, language)
    }
}
