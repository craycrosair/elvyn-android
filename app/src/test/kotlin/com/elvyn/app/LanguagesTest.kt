package com.elvyn.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A wrong placeholder in a translation would close the app at the moment the text is shown (T-071). */
class LanguagesTest {
    private val english = TestTexts()
    private val folders = TestTexts.RESOURCES.listFiles { it: File -> it.name.startsWith("values-") && File(it, "strings.xml").exists() }!!.map { it.name }

    @Test
    fun `every language has every text and the same places for names and numbers`() {
        assertTrue("$folders", folders.isNotEmpty())
        for (folder in folders) {
            val other = TestTexts(folder)
            assertEquals("$folder: texts", english.texts.keys - english.fixed, other.texts.keys)
            assertEquals("$folder: texts with numbers", english.counted.keys, other.counted.keys)
            for ((name, text) in other.texts) {
                assertTrue("$folder/$name is empty", text.isNotBlank())
                assertEquals("$folder/$name", places(english.texts.getValue(name)), places(text))
            }
            for ((name, forms) in other.counted) {
                val all = places(english.counted.getValue(name).getValue("other"))
                assertEquals("$folder/$name", all, places(forms.getValue("other")))
                for ((form, text) in forms) assertTrue("$folder/$name/$form", all.containsAll(places(text)))
            }
        }
    }

    @Test
    fun `the phone offers exactly the languages that are there`() {
        val offered = Regex("""android:name="([^"]+)"""").findAll(File(TestTexts.RESOURCES, "xml/locales_config.xml").readText()).map { it.groupValues[1] }.toSet()
        assertEquals(folders.map { it.removePrefix("values-") }.toSet() + "en", offered)
    }

    @Test
    fun `texts can be filled in`() {
        for (source in folders.map(::TestTexts) + english) {
            for (text in source.texts.values) if ("%" in text && places(text).isNotEmpty()) text.format("a", "b", "c", "d")
            for (forms in source.counted.values) forms.values.forEach { it.format(2, "b") }
        }
    }

    private fun places(text: String): Set<String> = Regex("""%\d+\${'$'}s""").findAll(text).map { it.value }.toSet()
}
