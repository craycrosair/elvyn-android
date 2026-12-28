package com.elvyn.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.Panel
import com.elvyn.core.designsystem.ScreenTitle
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

/** The licences of the open-source parts ask for their notices to come with the app (AUD-019). */
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val entries by produceState(emptyList<LicenseEntry>()) { value = Licenses.load(context) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = Elvyn.Gutter),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "title") {
            ScreenTitle(
                title = "Open-source licences",
                subtitle = "What Coco Pocket AI is built with. Tap a name to read its licence. Models have their own, shown before each download.",
                onBack = onBack,
            )
        }
        items(entries, key = { it.name }) { entry ->
            Panel(onClick = { open = if (open == entry.name) null else entry.name }) {
                Text(entry.name, style = MaterialTheme.typography.titleMedium, color = Elvyn.Text)
                Text(entry.summary, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                if (open == entry.name) {
                    SelectionContainer {
                        Text(
                            entry.text,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Elvyn.Mono, fontSize = 11.sp, lineHeight = 15.sp),
                            color = Elvyn.Dim,
                        )
                    }
                }
            }
        }
    }
}
