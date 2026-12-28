package com.elvyn.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class LicenseEntry(val name: String, val summary: String, val text: String)

/** The list in assets/licenses.txt: "=== name", one line on what it does, an empty line, then the notice. */
internal object Licenses {
    const val ASSET = "licenses.txt"

    fun parse(raw: String): List<LicenseEntry> = raw.split(Regex("(?m)^=== ")).filter { it.isNotBlank() }.map { part ->
        val lines = part.lines()
        LicenseEntry(lines[0].trim(), lines.getOrElse(1) { "" }.trim(), lines.drop(2).joinToString("\n").trim('\n'))
    }

    suspend fun load(context: Context): List<LicenseEntry> = withContext(Dispatchers.IO) {
        parse(context.assets.open(ASSET).bufferedReader().use { it.readText() })
    }
}
