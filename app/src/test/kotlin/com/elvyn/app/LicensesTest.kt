package com.elvyn.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LicensesTest {
    private val entries = Licenses.parse(File("src/main/assets/${Licenses.ASSET}").readText())

    /** AUD-019. Someone who adds a library has to add its notice here too. */
    @Test
    fun everyPartOfTheAppHasItsNotice() {
        val notices = mapOf(
            "llama.cpp" to "The ggml authors",
            "CrispASR and Supertonic code" to "Supertone Inc.",
            "KleidiAI" to "Arm Limited",
            "Coco's own voice" to "Use Restrictions",
            "JSON for Modern C++" to "Niels Lohmann",
            "cpp-httplib" to "yhirose",
            "MiniT2I" to "MiniT2I-JAX contributors",
            "SQLCipher" to "ZETETIC",
            "PdfBox" to "The Apache Software Foundation",
            "Unicode" to "Unicode, Inc.",
            "Bouncy Castle" to "Legion of the Bouncy Castle",
            "AndroidX" to "Android Open Source Project",
            "Kotlin" to "JetBrains",
            "libc++" to "LLVM",
            "Apache License 2.0" to "TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION",
        )
        assertEquals(notices.size, entries.size)
        for ((name, holder) in notices) {
            val entry = entries.single { it.name.contains(name) }
            assertTrue(name, entry.summary.isNotBlank() && entry.text.contains(holder))
        }
    }

    @Test
    fun embeddedFontAndAdobeNoticesAreThere() {
        val pdf = entries.single { it.name.contains("PdfBox") }.text
        for (notice in listOf("SIL OPEN FONT LICENSE", "Red Hat, Inc.", "Adobe Systems Incorporated")) assertTrue(notice, pdf.contains(notice))
    }
}
