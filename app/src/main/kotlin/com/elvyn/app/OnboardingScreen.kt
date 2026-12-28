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
                Text(say(R.string.meet_coco), style = MaterialTheme.typography.displaySmall, color = Elvyn.Text)
                Text(
                    say(R.string.your_own_ai_assistant_it_lives_on),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
            }
        }

        item(key = "promises") {
            Panel(fill = Elvyn.SurfaceHigh) {
                OnboardingPromiseRow(
                    glyph = Glyph.LOCK,
                    title = say(R.string.encrypted_on_this_phone),
                    detail = say(R.string.chats_documents_and_memories_are_stored_encrypted),
                )
                OnboardingPromiseRow(
                    glyph = Glyph.CHIP,
                    title = say(R.string.answers_on_this_phone),
                    detail = say(R.string.the_ai_runs_on_the_phone_itself),
                )
                OnboardingPromiseRow(
                    glyph = Glyph.SHIELD,
                    title = say(R.string.online_only_when_you_say_so),
                    detail = say(R.string.the_app_connects_only_for_a_download_2),
                )
            }
        }

        if (state.installedModels.isNotEmpty()) {
            item(key = "already_installed") {
                Panel {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(say(R.string.models_on_this_phone_2, state.installedModels.size), style = MaterialTheme.typography.titleMedium)
                        Pill(say(R.string.ready_2), color = Elvyn.Good)
                    }
                    Text(
                        say(R.string.you_already_have_a_model_so_you),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.Dim,
                    )
                    PrimaryAction(say(R.string.continue_to_coco), onClick = onComplete, modifier = Modifier.fillMaxWidth())
                }
            }
        } else {
            item(key = "recommended") {
                Panel(fill = Elvyn.SurfaceHigh) {
                    Text(say(R.string.recommended_for_this_phone), style = MaterialTheme.typography.titleMedium)
                    Text(
                        say(R.string.to_answer_you_coco_needs_a_model, recommended.displayName, sizeText(recommended.expectedSizeBytes)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.Dim,
                    )
                    downloadWarning(recommended, state.fitOf(recommended.memoryBytes, recommended.recommendedContextLength))?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Warning)
                    }
                    PrimaryAction(say(R.string.download, recommended.displayName), onClick = { consentEntry = recommended }, modifier = Modifier.fillMaxWidth())
                }
            }
            item(key = "starter_label") {
                Text(
                    say(R.string.other_models_to_start_with),
                    style = MaterialTheme.typography.labelMedium,
                    color = Elvyn.TertiaryReadable,
                )
            }
            items(starterModels, key = { "onb_${it.id}" }) { entry ->
                Panel(onClick = { consentEntry = entry }) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.displayName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Pill(categoryName(entry.category), color = Elvyn.Accent)
                    }
                    Text(
                        "${sizeText(entry.expectedSizeBytes)} • ${entry.license}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Elvyn.Dim,
                    )
                    Text(modelNote(entry), style = MaterialTheme.typography.bodyMedium, color = Elvyn.TertiaryReadable)
                }
            }
        }

        item(key = "actions") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                if (state.installedModels.isEmpty()) {
                    QuietAction(say(R.string.i_have_a_model_file_on_this), onClick = { ggufPicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth())
                    QuietAction(say(R.string.see_all_models), onClick = { onComplete(); onOpenLibrary() }, modifier = Modifier.fillMaxWidth())
                    Text(
                        say(R.string.look_around_first),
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
                    QuietAction(say(R.string.browse_all_models_in_library), onClick = { onComplete(); onOpenLibrary() }, modifier = Modifier.fillMaxWidth())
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
