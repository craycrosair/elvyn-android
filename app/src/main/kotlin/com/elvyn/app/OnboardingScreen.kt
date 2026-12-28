package com.elvyn.app

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.elvyn.core.common.ModelCatalogEntry
import com.elvyn.core.common.ModelFit
import com.elvyn.core.common.PersonaMood
import com.elvyn.core.common.WorkMode
import com.elvyn.core.common.sizeText
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.Glyph
import com.elvyn.core.designsystem.GlyphIcon
import com.elvyn.core.designsystem.Panel
import com.elvyn.core.designsystem.Pill
import com.elvyn.core.designsystem.PrimaryAction
import com.elvyn.core.designsystem.QuietAction
import com.elvyn.core.designsystem.mascot.ElvynMascot
import com.elvyn.core.models.WorkModes

@Composable
fun OnboardingScreen(
    state: ElvynUiState,
    animateMascot: Boolean,
    onImportGguf: (Uri) -> Unit,
    onDownloadCatalog: (ModelCatalogEntry) -> Unit,
    onOpenLibrary: () -> Unit,
    onComplete: () -> Unit,
) {
    var consentEntry by remember { mutableStateOf<ModelCatalogEntry?>(null) }
    val ggufPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            onImportGguf(uri)
            onComplete()
        }
    }

    // The Everyday mode answers with this model, so nobody has to download a second one for their first chat.
    val recommended = remember(state.phoneMemory) { WorkModes.modelFor(WorkMode.EVERYDAY, state.phoneMemory) }
    val starterModels = remember(state.catalog, recommended, state.phoneMemory) {
        state.catalog.filter { entry ->
            entry.id in STARTERS && entry.id != recommended.id &&
                state.fitOf(entry.memoryBytes, entry.recommendedContextLength) !is ModelFit.TooBig
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = Elvyn.Gutter),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ElvynMascot(
                    mood = PersonaMood.CURIOUS,
                    size = 76.dp,
                    animate = animateMascot,
                )
                Text("Meet Coco", style = MaterialTheme.typography.displaySmall, color = Elvyn.Text)
                Text(
                    "Your own AI assistant. It lives on this phone, works without internet and remembers what you ask it to.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
            }
        }

        item(key = "promises") {
            Panel(fill = Elvyn.SurfaceHigh) {
                OnboardingPromiseRow(
                    glyph = Glyph.LOCK,
                    title = "Encrypted on this phone",
                    detail = "Chats, documents and memories are stored encrypted. The key never leaves this phone.",
                )
                OnboardingPromiseRow(
                    glyph = Glyph.CHIP,
                    title = "Answers on this phone",
                    detail = "The AI runs on the phone itself. It works in airplane mode, and nothing you write is sent anywhere.",
                )
                OnboardingPromiseRow(
                    glyph = Glyph.SHIELD,
                    title = "Online only when you say so",
                    detail = "The app connects only for a download that you approve, and only to the site it names.",
                )
            }
        }

        if (state.installedModels.isNotEmpty()) {
            item(key = "already_installed") {
                Panel {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Models on this phone (${state.installedModels.size})", style = MaterialTheme.typography.titleMedium)
                        Pill("READY", color = Elvyn.Good)
                    }
                    Text(
                        "You already have a model, so you can start to chat.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.Dim,
                    )
                    PrimaryAction("Continue to Coco", onClick = onComplete, modifier = Modifier.fillMaxWidth())
                }
            }
        } else {
            item(key = "recommended") {
                Panel(fill = Elvyn.SurfaceHigh) {
                    Text("Recommended for this phone", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "To answer you, Coco needs a model: one file that is downloaded once. ${recommended.displayName} suits this phone, takes ${sizeText(recommended.expectedSizeBytes)} and answers in Everyday mode.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.Dim,
                    )
                    downloadWarning(recommended, state.fitOf(recommended.memoryBytes, recommended.recommendedContextLength))?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Warning)
                    }
                    PrimaryAction("Download ${recommended.displayName}", onClick = { consentEntry = recommended }, modifier = Modifier.fillMaxWidth())
                }
            }
            item(key = "starter_label") {
                Text(
                    "OTHER MODELS TO START WITH",
                    style = MaterialTheme.typography.labelMedium,
                    color = Elvyn.TertiaryReadable,
                )
            }
            items(starterModels, key = { "onb_${it.id}" }) { entry ->
                Panel(onClick = { consentEntry = entry }) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.displayName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Pill(entry.category.label, color = Elvyn.Accent)
                    }
                    Text(
                        "${sizeText(entry.expectedSizeBytes)} • ${entry.license}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Elvyn.Dim,
                    )
                    Text(entry.licenseNote, style = MaterialTheme.typography.bodyMedium, color = Elvyn.TertiaryReadable)
                }
            }
        }

        item(key = "actions") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                if (state.installedModels.isEmpty()) {
                    QuietAction("I have a model file on this phone", onClick = { ggufPicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth())
                    QuietAction("See all models", onClick = { onComplete(); onOpenLibrary() }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "Look around first",
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onComplete)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = Elvyn.Accent,
                    )
                } else {
                    QuietAction("Browse all models in Library", onClick = { onComplete(); onOpenLibrary() }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }

    consentEntry?.let { entry ->
        ModelDownloadDialog(
            entry = entry,
            fit = state.fitOf(entry.memoryBytes, entry.recommendedContextLength),
            onConfirm = {
                onDownloadCatalog(entry)
                consentEntry = null
                onComplete()
                onOpenLibrary()
            },
            onDismiss = { consentEntry = null },
        )
    }
}

private val STARTERS = setOf("gemma4-e2b-q4km", "qwen3-06b-q4km", "llama32-1b-q4km", "dolphin3-llama32-1b-q4km", "qwen35-2b-q4km")

@Composable
private fun OnboardingPromiseRow(glyph: Glyph, title: String, detail: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        GlyphIcon(glyph, Elvyn.Accent, size = 20.dp, modifier = Modifier.padding(top = 2.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Elvyn.Text)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
        }
    }
}
