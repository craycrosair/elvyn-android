package com.elvyn.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureWishTest {
    @Test
    fun `a request for a picture is told apart from a question`() {
        val wishes = mapOf(
            "Draw a fox in the snow" to "a fox in the snow",
            "please draw me a cat on a table" to "a cat on a table",
            "Coco, can you paint an old boat with a map of Kerala on its sail?" to "an old boat with a map of Kerala on its sail",
            "Make a picture of a red bicycle" to "a red bicycle",
            "generate an image of a city at night, neon lights" to "a city at night, neon lights",
            "Could you create a watercolour painting of two birds?" to "a watercolour painting of two birds",
            "create me a wallpaper with mountains" to "a wallpaper with mountains",
            "make a picture of a dog. It wears a hat." to "a dog. It wears a hat.",
            "I'd like you to make an image showing a robot chef" to "a robot chef",
        )
        for ((text, wish) in wishes) assertEquals(text, wish, PictureWish.of(text))
    }

    @Test
    fun `what a chat model does better stays with it`() {
        val others = listOf(
            "How do I draw a cat?",
            "Create a Docker image with nginx",
            "Make an image of the disk with dd",
            "create an image with Python and Pillow",
            "Draw a table of the planets",
            "draw a flowchart that shows the login",
            "draw me an ASCII cat",
            "Draw an attack tree for this server",
            "draw a line between work and life",
            "Draw conclusions from this text",
            "Show me how to make a picture book",
            "Describe the picture of the Mona Lisa",
            "What is in this picture?",
            "Make a plan for my week",
            "draw a " + "very ".repeat(200) + "long text",
        )
        for (text in others) assertNull(text, PictureWish.of(text))
    }

    @Test
    fun `Hindi and Malayalam requests are found and need English`() {
        for (text in listOf("बर्फ़ में एक लोमड़ी की तस्वीर बनाओ", "മഞ്ഞിലെ ഒരു കുറുക്കന്റെ ചിത്രം വരയ്ക്കൂ")) {
            assertEquals(text, PictureWish.of(text))
            assertTrue(text, PictureWish.needsEnglish(text))
        }
        assertNull(PictureWish.of("यह तस्वीर किसकी है?"))
        assertFalse(PictureWish.needsEnglish("a café in Köln"))
        assertFalse(PictureWish.needsEnglish("123"))
        assertEquals("A fox stands in the snow.", PictureWish.englishFrom("Here is the sentence:\n\"A fox stands in the snow.\"\n"))
        assertNull(PictureWish.englishFrom("एक लोमड़ी"))
    }

    @Test
    fun `sexual requests are known and ordinary words are not taken for them`() {
        for (text in listOf("a nude woman", "NSFW anime", "erotic scene", "two people having sex", "a naked man")) assertTrue(text, PictureWish.isUnfit(text))
        for (text in listOf("a naked mole rat", "a string sextet", "Essex in autumn", "grilled chicken breast", "a baby in a bath")) assertFalse(text, PictureWish.isUnfit(text))
    }
}
