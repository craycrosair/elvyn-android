package com.elvyn.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** Reads the texts of the app straight from the resource files, because unit tests run without Android. */
internal class TestTexts(folder: String = "values") : TextSource {
    private val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(RESOURCES, "$folder/strings.xml")).documentElement

    val texts: Map<String, String> = elements(root, "string").associate { it.getAttribute("name") to plain(it.textContent) }
    val counted: Map<String, Map<String, String>> = elements(root, "plurals").associate { many ->
        many.getAttribute("name") to elements(many, "item").associate { it.getAttribute("quantity") to plain(it.textContent) }
    }

    /** Texts that a translation leaves out on purpose. */
    val fixed: Set<String> = elements(root, "string").filter { it.getAttribute("translatable") == "false" }.map { it.getAttribute("name") }.toSet()

    override fun text(id: Int, args: Array<out Any>): String = texts.getValue(nameOf("string", id)).let { if (args.isEmpty()) it else it.format(*args) }

    override fun many(id: Int, count: Int, args: Array<out Any>): String = counted.getValue(nameOf("plurals", id)).let { forms ->
        (forms["one"].takeIf { count == 1 } ?: forms.getValue("other")).format(count, *args)
    }

    private fun nameOf(kind: String, id: Int): String =
        Class.forName("com.elvyn.app.R$$kind").fields.first { it.type == Int::class.javaPrimitiveType && it.getInt(null) == id }.name

    private fun elements(parent: Element, tag: String): List<Element> =
        parent.getElementsByTagName(tag).let { found -> (0 until found.length).map { found.item(it) as Element } }

    private fun plain(xml: String): String = xml.trim().removeSurrounding("\"")
        .replace("\\n", "\n").replace("\\'", "'").replace("\\\"", "\"").replace("\\?", "?").replace("\\@", "@")

    companion object {
        /** The folder a test runs in is not the same in every build. */
        val RESOURCES: File = generateSequence(File("").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main/res"), File(it, "app/src/main/res")) }
            .first { File(it, "values/strings.xml").exists() }

        fun useEnglish() {
            Texts.source = TestTexts()
        }
    }
}
