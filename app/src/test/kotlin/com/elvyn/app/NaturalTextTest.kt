package com.elvyn.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class NaturalTextTest {
    @Test
    fun theLettersAndThePhoneDecideOnTheLanguage() {
        assertEquals("en", NaturalText.language("Good morning", Locale.forLanguageTag("en-IN")))
        assertEquals("en", NaturalText.language("Good morning", Locale.forLanguageTag("ml-IN")))
        assertEquals("de", NaturalText.language("Guten Morgen", Locale.GERMANY))
        assertEquals("id", NaturalText.language("Selamat pagi", Locale.forLanguageTag("id-ID")))
        assertEquals("hi", NaturalText.language("नमस्ते, कैसे हैं?", Locale.US))
        assertEquals("uk", NaturalText.language("Доброго ранку", Locale.forLanguageTag("uk-UA")))
        assertEquals("ru", NaturalText.language("Доброе утро", Locale.US))
        assertEquals("ja", NaturalText.language("おはようございます", Locale.US))
        for (unknown in listOf("സുപ്രഭാതം", "காலை வணக்கம்", "早上好")) assertNull(unknown, NaturalText.language(unknown, Locale.US))
    }

    @Test
    fun aTextCannotGiveOrdersToTheVoice() {
        val said = NaturalText.prepare("Use <laugh> here </en><hi> and {this}")
        assertTrue(said, said.none { it in "<>{}" })
    }

    @Test
    fun signsWithoutSoundAreLeftOut() {
        assertEquals("Well done!", NaturalText.prepare("Well done! 🎉👍🏽"))
        assertEquals("\"It's 5-6 km\" said Ana.", NaturalText.prepare("“It’s 5–6 km” said Ana"))
        assertEquals("mail me at home.", NaturalText.prepare("mail  me@home"))
        assertEquals("Yes, please.", NaturalText.prepare("Yes , please"))
        assertEquals("", NaturalText.prepare("🎉 --- ***"))
        assertEquals("accents come apart as the voice was taught", "cafe\u0301.", NaturalText.prepare("café"))
    }

    @Test
    fun theFirstPieceIsShortAndNothingIsLost() {
        val pieces = NaturalText.pieces("Good morning, how are you today? I am well. It is sunny. Shall we go for a walk?\nThings to take\nwater\na hat", "en")
        assertEquals(listOf("Good morning, how are you today?", "I am well. It is sunny. Shall we go for a walk? Things to take. water. a hat."), pieces)
        assertEquals("a very short start takes the next sentence along", listOf("Hi! I am Coco. How are you?"), NaturalText.pieces("Hi! I am Coco. How are you?", "en"))
        assertEquals(emptyList<String>(), NaturalText.pieces("\n🎉\n", "en"))
        val long = (1..200).joinToString(" ") { "word$it" }
        val parts = NaturalText.pieces(long, "fr")
        assertTrue(parts.size > 3 && parts.all { it.length <= 230 })
        for (i in 1..200) assertTrue("word$i", parts.any { Regex("\\bword$i\\b").containsMatchIn(it) })
        assertEquals(listOf("यह ठीक है और बहुत अच्छा भी है।.", "आप कैसे हैं?"), NaturalText.pieces("यह ठीक है और बहुत अच्छा भी है। आप कैसे हैं?", "hi").map { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFC) })
    }
}
