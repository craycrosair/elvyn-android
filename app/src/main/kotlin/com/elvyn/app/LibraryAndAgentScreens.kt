package com.elvyn.app

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.elvyn.core.common.AgentTaskState
import com.elvyn.core.common.ApprovalRequest
import com.elvyn.core.common.ApprovalStatus
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.InstalledModel
import com.elvyn.core.common.ModelCatalogEntry
import com.elvyn.core.common.ModelCategory
import com.elvyn.core.common.ModelFit
import com.elvyn.core.common.ModelVerificationState
import com.elvyn.core.common.PerformanceProfile
import com.elvyn.core.common.WorkMode
import com.elvyn.core.common.progressText
import com.elvyn.core.common.sizeText
import com.elvyn.core.designsystem.Details
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.Fact
import com.elvyn.core.designsystem.Panel
import com.elvyn.core.designsystem.Pill
import com.elvyn.core.designsystem.PrimaryAction
import com.elvyn.core.designsystem.QuietAction
import com.elvyn.core.designsystem.ScreenTitle
import com.elvyn.core.designsystem.SectionLabel
import com.elvyn.core.inference.InferenceState
import com.elvyn.core.models.ModeModel
import com.elvyn.core.models.WorkModes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    state: ElvynUiState,
    onImportGguf: (Uri) -> Unit,
    onDownloadCatalog: (ModelCatalogEntry) -> Unit,
    onDownloadCustomUrl: (String, String, String) -> Unit,
    onCancelTransfer: () -> Unit,
    onResumeTransfer: () -> Unit,
    onLoadModel: (InstalledModel, GenerationSettings?) -> Unit,
    onUnloadModel: () -> Unit,
    onPassModelOn: (InstalledModel, ModelCatalogEntry) -> Unit,
    onRemoveModel: (InstalledModel) -> Unit,
    onImportDocument: (Uri) -> Unit,
    onDeleteDocument: (String) -> Unit,
    onSetModeModel: (WorkMode, String?) -> Unit,
) {
    var tab by remember { mutableIntStateOf(0) }
    var selectedCategory by remember { mutableStateOf<ModelCategory?>(null) }
    var consentEntry by remember { mutableStateOf<ModelCatalogEntry?>(null) }
    var showCustomUrlDialog by remember { mutableStateOf(false) }
    var customUrl by remember { mutableStateOf("") }
    var customName by remember { mutableStateOf("") }
    var customSha by remember { mutableStateOf("") }
    var configuringModel by remember { mutableStateOf<InstalledModel?>(null) }
    var changingMode by remember { mutableStateOf<WorkMode?>(null) }
    var confirmRemoveModel by remember { mutableStateOf<InstalledModel?>(null) }

    val ggufPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportGguf(uri)
    }
    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportDocument(uri)
    }

    val filteredCatalog = remember(state.catalog, selectedCategory) {
        if (selectedCategory == null) state.catalog else state.catalog.filter { it.category == selectedCategory }
    }
    val installedCatalogIds = remember(state.installedModels) {
        state.installedModels.mapNotNull { it.catalogId }.toSet()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = Elvyn.Gutter),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "title") {
            ScreenTitle(
                title = "Library",
                subtitle = "The models that answer you, and the documents Coco can read. Removing a model never removes your chats or memories.",
            )
        }
        item(key = "tabs") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (tab == 0) {
                    PrimaryAction("Models (${state.installedModels.size})", onClick = { tab = 0 }, modifier = Modifier.weight(1f))
                    QuietAction("Documents (${state.documents.size})", onClick = { tab = 1 }, modifier = Modifier.weight(1f))
                } else {
                    QuietAction("Models (${state.installedModels.size})", onClick = { tab = 0 }, modifier = Modifier.weight(1f))
                    PrimaryAction("Documents (${state.documents.size})", onClick = { tab = 1 }, modifier = Modifier.weight(1f))
                }
            }
        }

        if (state.transfer != null) {
            item(key = "transfer") {
                val transfer = state.transfer
                val p = transfer.progress
                val frac = if (p != null && p.totalBytes > 0) (p.bytesTransferred.toFloat() / p.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                val pct = (frac * 100f).toInt()
                Panel(fill = Elvyn.SurfaceHigh) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(transfer.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (p != null) Pill(if (transfer.phase == ModelTransfer.Phase.RUNNING) "${transferPhase(p.phase)} • $pct%" else "$pct%", color = Elvyn.Accent)
                    }
                    LinearProgressIndicator(
                        progress = { frac },
                        modifier = Modifier.fillMaxWidth(),
                        color = Elvyn.Accent,
                        trackColor = Elvyn.Line,
                    )
                    if (p != null) Fact("So far", progressText(p.bytesTransferred, p.totalBytes))
                    if (transfer.isDownload) {
                        Text("You can leave the app. The download goes on.", style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    }
                    if (transfer.phase == ModelTransfer.Phase.PAUSED) {
                        PrimaryAction("Continue", onClick = onResumeTransfer, modifier = Modifier.fillMaxWidth())
                    }
                    QuietAction(if (transfer.isDownload) "Cancel download" else "Cancel import", onClick = onCancelTransfer, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        if (tab == 0) {
            item(key = "storage") {
                Panel {
                    Fact("Free space on this phone", sizeText(state.availableStorageBytes))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryAction("Open a model file", onClick = { ggufPicker.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f))
                        QuietAction("From a link", onClick = { showCustomUrlDialog = true }, modifier = Modifier.weight(1f))
                    }
                }
            }
            item(key = "sec_modes") { SectionLabel("Modes") }
            items(WorkMode.entries, key = { "mode_${it.name}" }) { mode ->
                val target = state.modelFor(mode)
                Panel {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(mode.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (target is ModeModel.NeedsDownload) Pill("NOT DOWNLOADED", color = Elvyn.Warning)
                    }
                    Text(mode.summary, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    Text(modeModelLine(target), style = MaterialTheme.typography.bodyMedium, color = Elvyn.TertiaryReadable)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (target is ModeModel.NeedsDownload) {
                            PrimaryAction("Download", onClick = { consentEntry = target.entry }, modifier = Modifier.weight(1f))
                        }
                        QuietAction("Change model", onClick = { changingMode = mode }, modifier = Modifier.weight(1f))
                    }
                }
            }
            if (state.installedModels.isNotEmpty()) {
                item(key = "sec_installed") { SectionLabel("On this phone (${state.installedModels.size})") }
                items(state.installedModels, key = { "installed_${it.id}" }) { mdl ->
                    val isLoaded = state.loadedModel?.modelId == mdl.id
                    val (badgeLabel, badgeColor) = verificationLabelAndColor(mdl.verificationState)
                    Panel {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(mdl.displayName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            when {
                                isLoaded && state.inferenceState == InferenceState.BACKGROUND_RESIDENT ->
                                    Pill("LOADED", color = Elvyn.Good)
                                isLoaded ->
                                    Pill("LOADED", color = Elvyn.Good)
                                state.evictedRecord?.modelId == mdl.id ->
                                    Pill("CLOSED BY ANDROID", color = Elvyn.Warning)
                                else ->
                                    Pill(badgeLabel, color = badgeColor)
                            }
                        }
                        Fact("Size", sizeText(mdl.fileSizeBytes))
                        MemoryFact(state, mdl.memoryBytes, state.defaultSettings.contextLength)
                        Details {
                            state.loadedModel?.takeIf { isLoaded }?.let { rt ->
                                Fact("Runtime", "${rt.performanceProfile.label} • KV ${rt.kvCacheType} • batch ${rt.batchSize}/${rt.ubatchSize}", mono = true)
                            }
                            Fact("Arch / Quant", "${mdl.metadata?.architecture ?: "?"} • ${mdl.metadata?.quantization ?: "?"}", mono = true)
                            Fact("Licence", mdl.license)
                            Fact("Check", badgeLabel)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isLoaded) {
                                QuietAction("Unload", onClick = onUnloadModel, modifier = Modifier.weight(1f))
                            } else {
                                PrimaryAction("Load", onClick = { onLoadModel(mdl, null) }, modifier = Modifier.weight(1f))
                            }
                            QuietAction("Adjust", onClick = { configuringModel = mdl })
                            QuietAction("Remove", onClick = { confirmRemoveModel = mdl }, danger = true)
                        }
                        val shareable = remember(mdl) { ModelSharing.entryFor(mdl) }
                        if (shareable != null) {
                            QuietAction("Send to a friend", onClick = { onPassModelOn(mdl, shareable) }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }

            item(key = "sec_catalog") { SectionLabel("More models (${filteredCatalog.size})") }
            item(key = "catalog_categories") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item(key = "cat_all") {
                        FilterChip(
                            selected = selectedCategory == null,
                            onClick = { selectedCategory = null },
                            label = { Text("All (${state.catalog.size})") },
                        )
                    }
                    items(ModelCategory.entries, key = { it.name }) { cat ->
                        val count = state.catalog.count { it.category == cat }
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = if (selectedCategory == cat) null else cat },
                            label = { Text("${cat.label} ($count)") },
                        )
                    }
                }
            }
            items(filteredCatalog, key = { "catalog_${it.id}" }) { entry ->
                val isInstalled = entry.id in installedCatalogIds
                Panel {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.displayName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Pill(entry.category.label, color = if (isInstalled) Elvyn.Good else Elvyn.Accent)
                    }
                    Text(entry.licenseNote, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    Fact("Size", sizeText(entry.expectedSizeBytes))
                    MemoryFact(state, entry.memoryBytes, entry.recommendedContextLength)
                    Details {
                        Fact("Source", entry.sourceRepo, mono = true)
                        Fact("Arch / Params", "${entry.architecture} • ${entry.parameterCount} • ${entry.quantization}", mono = true)
                        Fact("Licence", entry.license)
                        Fact("SHA-256", "${entry.expectedSha256?.take(16)}…", mono = true)
                    }
                    if (isInstalled) {
                        QuietAction("Download again", onClick = { consentEntry = entry }, modifier = Modifier.fillMaxWidth())
                    } else {
                        QuietAction("Download…", onClick = { consentEntry = entry }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        } else {
            item(key = "doc_import") {
                Panel {
                    Fact("Goes into", if (state.activeProjectId != null) "The open project" else "No project")
                    PrimaryAction("Add a document", onClick = { docPicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth())
                }
            }
            item(key = "sec_docs") { SectionLabel("Documents Coco can read (${state.documents.size})") }
            if (state.documents.isEmpty()) {
                item(key = "docs_empty") {
                    Panel {
                        Text("No documents here yet. PDF, Word, text and code files work. A scanned page or a locked PDF has no text to read, and the app tells you so.", style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    }
                }
            }
            items(state.documents, key = { "doc_${it.id}" }) { doc ->
                Panel {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(doc.displayName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Pill(
                            documentStatus(doc.parseStatus),
                            color = if (doc.parseStatus.name in setOf("OK", "PARTIAL")) Elvyn.Good else Elvyn.Warning,
                        )
                    }
                    Text(doc.parseMessage, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    Details { Fact("Parser / Chunks", "${doc.parserName} • ${doc.chunkCount} chunks • ${doc.pageCount}p", mono = true) }
                    QuietAction("Remove", onClick = { onDeleteDocument(doc.id) }, danger = true, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        item(key = "bottom_pad") { Text("", modifier = Modifier.padding(bottom = 8.dp)) }
    }

    consentEntry?.let { e ->
        ModelDownloadDialog(
            entry = e,
            fit = state.fitOf(e.memoryBytes, e.recommendedContextLength),
            onConfirm = { onDownloadCatalog(e); consentEntry = null },
            onDismiss = { consentEntry = null },
        )
    }

    changingMode?.let { mode ->
        ModeModelDialog(
            mode = mode,
            default = WorkModes.modelFor(mode, state.phoneMemory),
            installed = state.installedModels,
            chosenModelId = state.chosenModeModels[mode],
            onChoose = { modelId -> onSetModeModel(mode, modelId); changingMode = null },
            onDismiss = { changingMode = null },
        )
    }

    if (showCustomUrlDialog) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showCustomUrlDialog = false },
            title = { Text("Download from a link", color = Elvyn.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Paste the link of a model file, for example from huggingface.co. The app connects only to that site, and only for this file.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.Dim,
                    )
                    OutlinedTextField(value = customUrl, onValueChange = { customUrl = it }, label = { Text("Link to the file") }, singleLine = true)
                    OutlinedTextField(value = customName, onValueChange = { customName = it }, label = { Text("Name (optional)") }, singleLine = true)
                    OutlinedTextField(value = customSha, onValueChange = { customSha = it }, label = { Text("SHA-256 to check the file with (optional)") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = customUrl.isNotBlank(),
                    onClick = {
                        onDownloadCustomUrl(customUrl, customName, customSha)
                        customUrl = ""; customName = ""; customSha = ""
                        showCustomUrlDialog = false
                    },
                ) { Text("Download", color = Elvyn.Accent) }
            },
            dismissButton = { TextButton(onClick = { showCustomUrlDialog = false }) { Text("Cancel", color = Elvyn.Dim) } },
        )
    }

    if (configuringModel != null) {
        ModelConfigSheet(
            model = configuringModel!!,
            defaults = state.defaultSettings,
            onDismiss = { configuringModel = null },
            onLoadWithSettings = { custom ->
                onLoadModel(configuringModel!!, custom)
                configuringModel = null
            },
        )
    }

    if (confirmRemoveModel != null) {
        val target = confirmRemoveModel!!
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { confirmRemoveModel = null },
            title = { Text("Remove ${target.displayName}?", color = Elvyn.Text) },
            text = { Text("This deletes the model file from this phone. Your chats, projects and memories stay.", color = Elvyn.Dim) },
            confirmButton = {
                TextButton(onClick = { onRemoveModel(target); confirmRemoveModel = null }) { Text("Remove", color = Elvyn.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmRemoveModel = null }) { Text("Keep", color = Elvyn.Dim) } },
        )
    }
}

/** What a model needs and whether this phone can give it, by the same rule that the loader uses. */
@Composable
private fun MemoryFact(state: ElvynUiState, weights: Long, contextLength: Int) {
    val needed = "about ${sizeText(ModelFit.needed(weights, contextLength))}"
    Fact("Memory it needs", state.fitOf(weights, contextLength)?.let { "$needed, ${fitLabel(it)}" } ?: needed)
}

internal fun fitLabel(fit: ModelFit): String = when (fit) {
    ModelFit.Copy -> "fits this phone"
    ModelFit.FileOnly -> "fits, but slower"
    is ModelFit.TooBig -> "too big for this phone"
}

/** Said before a download starts, because the loader would say it only after gigabytes had been fetched. */
internal fun downloadWarning(entry: ModelCatalogEntry, fit: ModelFit?): String? = when (fit) {
    null, ModelFit.Copy -> null
    ModelFit.FileOnly -> "${entry.displayName} fills much of this phone's memory, so it will write more slowly than it could."
    is ModelFit.TooBig -> "${fit.reason} Coco Pocket AI will not load it here."
}

/** The one consent dialog for a catalog download, used wherever a model can be fetched. */
@Composable
internal fun ModelDownloadDialog(
    entry: ModelCatalogEntry,
    fit: ModelFit?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    reason: String? = null,
) {
    val tooBig = fit as? ModelFit.TooBig
    AlertDialog(
        containerColor = Elvyn.Surface,
        onDismissRequest = onDismiss,
        title = { Text(if (tooBig != null) "Too big for this phone" else "Download ${entry.displayName}?", color = Elvyn.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    reason?.let { "$it\n\n" }.orEmpty() +
                        downloadWarning(entry, fit)?.let { "$it\n\n" }.orEmpty() +
                        "It takes ${sizeText(entry.expectedSizeBytes)}. The app connects to huggingface.co for this file and to nothing else. " +
                        "Your chats, memories and documents stay on this phone.\n\nLicence: ${entry.license}",
                    color = Elvyn.Dim,
                )
                Details { Text("File: ${entry.filename}\nSHA-256: ${entry.expectedSha256}", color = Elvyn.Dim) }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(if (tooBig != null) "Download anyway" else "Download now", color = Elvyn.Accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Elvyn.Dim) } },
    )
}

@Composable
private fun ModeModelDialog(
    mode: WorkMode,
    default: ModelCatalogEntry,
    installed: List<InstalledModel>,
    chosenModelId: String?,
    onChoose: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val chosen = installed.find { it.id == chosenModelId }
    AlertDialog(
        containerColor = Elvyn.Surface,
        onDismissRequest = onDismiss,
        title = { Text("Model for ${mode.label} mode", color = Elvyn.Text) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ModeModelOption("${default.displayName} (default)", selected = chosen == null) { onChoose(null) }
                for (mdl in installed.filter { it.catalogId != default.id }) {
                    ModeModelOption(mdl.displayName, selected = mdl.id == chosen?.id) { onChoose(mdl.id) }
                }
                Text(
                    "Any model on this phone can be used. You can add more in Library.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = Elvyn.Accent) } },
    )
}

@Composable
private fun ModeModelOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Panel(onClick = onClick, fill = if (selected) Elvyn.SurfaceHigh else Elvyn.Background, padding = PaddingValues(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleMedium, color = Elvyn.Text, modifier = Modifier.weight(1f))
            if (selected) Pill("IN USE", color = Elvyn.Good)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelConfigSheet(
    model: InstalledModel,
    defaults: GenerationSettings,
    onDismiss: () -> Unit,
    onLoadWithSettings: (GenerationSettings) -> Unit,
) {
    var ctxStr by remember(model.id) { mutableStateOf(defaults.contextLength.toString()) }
    var threadsStr by remember(model.id) { mutableStateOf(defaults.threads.toString()) }
    var maxTokStr by remember(model.id) { mutableStateOf(defaults.maxNewTokens.toString()) }
    var tempStr by remember(model.id) { mutableStateOf(defaults.temperature.toString()) }
    var enableThinking by remember(model.id) { mutableStateOf(defaults.enableThinking) }
    var enablePrefixCache by remember(model.id) { mutableStateOf(defaults.enablePrefixCache) }
    var profile by remember(model.id) { mutableStateOf(defaults.performanceProfile) }
    var sysOverride by remember(model.id) { mutableStateOf(defaults.systemPromptOverride.orEmpty()) }

    ModalBottomSheet(
        containerColor = Elvyn.Surface,
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Elvyn.Gutter, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(model.displayName, style = MaterialTheme.typography.titleLarge, color = Elvyn.Text)
            Details {
                Fact("Architecture", model.metadata?.architecture ?: "?", mono = true)
                Fact("Trained Context", "${model.metadata?.contextLength ?: "?"} tokens", mono = true)
                Fact("Quantization / FileType", model.metadata?.quantization ?: "?", mono = true)
                Fact("SHA-256", model.sha256?.take(20)?.plus("…") ?: "uncomputed", mono = true)
                Text(model.verificationNote, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = ctxStr, onValueChange = { ctxStr = it }, label = { Text("Memory of the chat (tokens)") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = threadsStr, onValueChange = { threadsStr = it }, label = { Text("Most processor cores") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = maxTokStr, onValueChange = { maxTokStr = it }, label = { Text("Longest reply (tokens)") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = tempStr, onValueChange = { tempStr = it }, label = { Text("Creativity (0 to 2)") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Text("Speed or battery", style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(PerformanceProfile.entries, key = { it.name }) { p ->
                    FilterChip(
                        selected = profile == p,
                        onClick = {
                            profile = p
                            threadsStr = p.defaultThreadsCap.toString()
                        },
                        label = { Text(p.label) },
                    )
                }
            }
            Text(profile.summary, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
            SettingSwitch("Start faster by keeping what was read", enablePrefixCache, { enablePrefixCache = it }, MaterialTheme.typography.bodyMedium)
            SettingSwitch("Let the model think before it answers", enableThinking, { enableThinking = it }, MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                value = sysOverride,
                onValueChange = { sysOverride = it },
                label = { Text("Instructions for this model (optional)") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 4,
            )
            PrimaryAction(
                text = "Load with these settings",
                onClick = {
                    onLoadWithSettings(
                        defaults.copy(
                            contextLength = (ctxStr.toIntOrNull() ?: defaults.contextLength).coerceIn(512, 32768),
                            threads = (threadsStr.toIntOrNull() ?: defaults.threads).coerceIn(1, 8),
                            maxNewTokens = (maxTokStr.toIntOrNull() ?: defaults.maxNewTokens).coerceIn(32, 2048),
                            temperature = (tempStr.toFloatOrNull() ?: defaults.temperature).coerceIn(0f, 2f),
                            enableThinking = enableThinking,
                            enablePrefixCache = enablePrefixCache,
                            performanceProfile = profile,
                            systemPromptOverride = sysOverride.trim().takeIf { it.isNotBlank() },
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
            )
        }
    }
}

private fun verificationLabelAndColor(state: ModelVerificationState) = when (state) {
    ModelVerificationState.VERIFIED_HASH_AND_LOAD -> "CHECKED AND WORKS" to Elvyn.Good
    ModelVerificationState.VERIFIED_HASH -> "FILE CHECKED" to Elvyn.Accent
    ModelVerificationState.VERIFIED_LOAD_ONLY -> "WORKS" to Elvyn.Good
    ModelVerificationState.VALIDATING -> "CHECKING" to Elvyn.Warning
    ModelVerificationState.DIGEST_MISMATCH -> "NOT THE ORIGINAL FILE" to Elvyn.Danger
    ModelVerificationState.UNSUPPORTED_ARCHITECTURE -> "NOT SUPPORTED" to Elvyn.Danger
    ModelVerificationState.CORRUPT -> "DAMAGED FILE" to Elvyn.Danger
    ModelVerificationState.QUARANTINED -> "SET ASIDE" to Elvyn.Danger
    ModelVerificationState.NOT_VERIFIED -> "NOT TRIED YET" to Elvyn.Warning
}

@Composable
fun AgentScreen(
    state: ElvynUiState,
    onBack: () -> Unit,
    onRunTool: (String, String) -> Unit,
    onDecideApproval: (ApprovalRequest, Boolean) -> Unit,
    onRunWorkspaceTask: () -> Unit,
) {
    var calcExpr by remember { mutableStateOf("(12 + 8) * 3.5") }
    val pending = remember(state.approvals) { state.approvals.filter { it.status == ApprovalStatus.PENDING } }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = Elvyn.Gutter),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "title") {
            ScreenTitle(
                title = "Agent and skills",
                subtitle = "What Coco can do on this phone besides talking, and what it needs your yes for.",
                onBack = onBack,
            )
        }
        item(key = "sec_tasks") {
            SectionLabel("Tasks in steps (${state.agentTasks.size})")
            Panel(fill = Elvyn.SurfaceHigh) {
                Text(
                    "Each finished step is saved, so a task goes on after a restart and does nothing twice.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
                PrimaryAction("Check this workspace", onClick = onRunWorkspaceTask, modifier = Modifier.fillMaxWidth())
            }
        }
        items(state.agentTasks.take(10), key = { "task_${it.id}" }) { task ->
            Panel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(task.goal, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Pill(
                        taskState(task.state),
                        color = when (task.state) {
                            AgentTaskState.COMPLETED -> Elvyn.Good
                            AgentTaskState.FAILED, AgentTaskState.CANCELLED -> Elvyn.Danger
                            else -> Elvyn.Warning
                        },
                    )
                }
                Fact("Progress", "Step ${task.currentStepIndex}", mono = true)
                if (!task.errorMessage.isNullOrBlank()) {
                    Text(task.errorMessage.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Danger)
                }
            }
        }
        if (pending.isNotEmpty()) {
            item(key = "sec_apr") { SectionLabel("Waiting for your yes (${pending.size})") }
            items(pending, key = { "apr_${it.id}" }) { req ->
                Panel(fill = Elvyn.SurfaceHigh) {
                    Pill("${req.toolName} • ${riskWords(req.riskTier)}", color = Elvyn.Warning)
                    Text(req.summary, style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryAction("Approve", onClick = { onDecideApproval(req, true) }, modifier = Modifier.weight(1f))
                        QuietAction("Reject", onClick = { onDecideApproval(req, false) }, danger = true, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        item(key = "quick_tools") {
            SectionLabel("Try a tool")
            Panel {
                OutlinedTextField(value = calcExpr, onValueChange = { calcExpr = it }, label = { Text("Sum to work out") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryAction(
                        "Calculate",
                        onClick = {
                            val escaped = calcExpr.replace("\\", "\\\\").replace("\"", "\\\"")
                            onRunTool("calculator", """{"expression":"$escaped"}""")
                        },
                        modifier = Modifier.weight(1f),
                    )
                    QuietAction("Local time", onClick = { onRunTool("date_time", "{}") }, modifier = Modifier.weight(1f))
                }
            }
        }
        item(key = "sec_tools") { SectionLabel("Tools (${state.tools.size})") }
        items(state.tools, key = { "tool_${it.name}" }) { tool ->
            Panel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(tool.name, style = MaterialTheme.typography.titleMedium.copy(fontFamily = Elvyn.Mono))
                    Pill(riskWords(tool.riskTier), color = if (tool.riskTier.requiresExplicitApprovalByDefault) Elvyn.Warning else Elvyn.Good)
                }
                Text(tool.description, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
            }
        }
        item(key = "sec_skills") { SectionLabel("Skills (${state.skills.size})") }
        items(state.skills, key = { "skill_${it.id}" }) { sk ->
            Panel {
                Text(sk.name, style = MaterialTheme.typography.titleMedium)
                Text(sk.summary, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                Text("Used when you write: ${sk.triggerKeywords.joinToString()}", style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
            }
        }
        if (state.actionReceipts.isNotEmpty()) {
            item(key = "sec_rcpts") { SectionLabel("What was done") }
            items(state.actionReceipts.take(10), key = { "rcpt_${it.id}" }) { r ->
                Panel {
                    Fact(r.toolName, riskWords(r.riskTier))
                    Text(r.resultJson.take(160), style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Elvyn.Mono), color = Elvyn.Dim)
                }
            }
        }
        item(key = "bottom_pad") { Text("", modifier = Modifier.padding(bottom = 8.dp)) }
    }
}
