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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.Fact
import com.elvyn.core.designsystem.Panel
import com.elvyn.core.designsystem.Pill
import com.elvyn.core.designsystem.PrimaryAction
import com.elvyn.core.designsystem.QuietAction
import com.elvyn.core.designsystem.ScreenTitle
import com.elvyn.core.designsystem.SectionLabel
import com.elvyn.core.designsystem.mascot.CocoFigure
import com.elvyn.core.designsystem.mascot.CocoPose
import com.elvyn.core.inference.InferenceState
import com.elvyn.core.models.ModeModel
import com.elvyn.core.models.WorkModes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    state: ElvynUiState,
    animateMascot: Boolean,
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
                title = say(R.string.library),
                subtitle = say(R.string.the_models_that_answer_you_and_the),
            )
        }
        item(key = "tabs") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (tab == 0) {
                    PrimaryAction(say(R.string.models, state.installedModels.size), onClick = { tab = 0 }, modifier = Modifier.weight(1f))
                    QuietAction(say(R.string.documents, state.documents.size), onClick = { tab = 1 }, modifier = Modifier.weight(1f))
                } else {
                    QuietAction(say(R.string.models, state.installedModels.size), onClick = { tab = 0 }, modifier = Modifier.weight(1f))
                    PrimaryAction(say(R.string.documents, state.documents.size), onClick = { tab = 1 }, modifier = Modifier.weight(1f))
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
                    if (p != null) Fact(say(R.string.so_far), progressText(p.bytesTransferred, p.totalBytes))
                    if (transfer.isDownload) {
                        Text(say(R.string.you_can_leave_the_app_the_download), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    }
                    if (transfer.phase == ModelTransfer.Phase.PAUSED) {
                        PrimaryAction(say(R.string.continue_), onClick = onResumeTransfer, modifier = Modifier.fillMaxWidth())
                    }
                    QuietAction(if (transfer.isDownload) say(R.string.cancel_download) else say(R.string.cancel_import), onClick = onCancelTransfer, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        if (tab == 0) {
            item(key = "storage") {
                Panel {
                    Fact(say(R.string.free_space_on_this_phone), sizeText(state.availableStorageBytes))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryAction(say(R.string.open_a_model_file), onClick = { ggufPicker.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f))
                        QuietAction(say(R.string.from_a_link), onClick = { showCustomUrlDialog = true }, modifier = Modifier.weight(1f))
                    }
                }
            }
            item(key = "sec_modes") { SectionLabel(say(R.string.modes)) }
            items(WorkMode.entries, key = { "mode_${it.name}" }) { mode ->
                val target = state.modelFor(mode)
                Panel {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(modeName(mode), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (target is ModeModel.NeedsDownload) Pill(say(R.string.not_downloaded), color = Elvyn.Warning)
                    }
                    Text(modeSummary(mode), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    Text(modeModelLine(target), style = MaterialTheme.typography.bodyMedium, color = Elvyn.TertiaryReadable)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (target is ModeModel.NeedsDownload) {
                            PrimaryAction(say(R.string.download_2), onClick = { consentEntry = target.entry }, modifier = Modifier.weight(1f))
                        }
                        QuietAction(say(R.string.change_model), onClick = { changingMode = mode }, modifier = Modifier.weight(1f))
                    }
                }
            }
            if (state.installedModels.isNotEmpty()) {
                item(key = "sec_installed") { SectionLabel(say(R.string.on_this_phone, state.installedModels.size)) }
                items(state.installedModels, key = { "installed_${it.id}" }) { mdl ->
                    val isLoaded = state.loadedModel?.modelId == mdl.id
                    val (badgeLabel, badgeColor) = verificationLabelAndColor(mdl.verificationState)
                    Panel {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(mdl.displayName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            when {
                                isLoaded && state.inferenceState == InferenceState.BACKGROUND_RESIDENT ->
                                    Pill(say(R.string.loaded), color = Elvyn.Good)
                                isLoaded ->
                                    Pill(say(R.string.loaded), color = Elvyn.Good)
                                state.evictedRecord?.modelId == mdl.id ->
                                    Pill(say(R.string.closed_by_android_2), color = Elvyn.Warning)
                                else ->
                                    Pill(badgeLabel, color = badgeColor)
                            }
                        }
                        Fact(say(R.string.size), sizeText(mdl.fileSizeBytes))
                        MemoryFact(state, mdl.memoryBytes, state.defaultSettings.contextLength)
                        Details {
                            state.loadedModel?.takeIf { isLoaded }?.let { rt ->
                                Fact("Runtime", "${profileName(rt.performanceProfile)} • KV ${rt.kvCacheType} • batch ${rt.batchSize}/${rt.ubatchSize}", mono = true)
                            }
                            Fact("Arch / Quant", "${mdl.metadata?.architecture ?: "?"} • ${mdl.metadata?.quantization ?: "?"}", mono = true)
                            Fact(say(R.string.licence), mdl.license)
                            Fact(say(R.string.check), badgeLabel)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isLoaded) {
                                QuietAction(say(R.string.unload), onClick = onUnloadModel, modifier = Modifier.weight(1f))
                            } else {
                                PrimaryAction(say(R.string.load), onClick = { onLoadModel(mdl, null) }, modifier = Modifier.weight(1f))
                            }
                            QuietAction(say(R.string.adjust), onClick = { configuringModel = mdl })
                            QuietAction(say(R.string.remove), onClick = { confirmRemoveModel = mdl }, danger = true)
                        }
                        val shareable = remember(mdl) { ModelSharing.entryFor(mdl) }
                        if (shareable != null) {
                            QuietAction(say(R.string.send_to_a_friend), onClick = { onPassModelOn(mdl, shareable) }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }

            item(key = "sec_catalog") { SectionLabel(say(R.string.more_models, filteredCatalog.size)) }
            item(key = "catalog_categories") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item(key = "cat_all") {
                        FilterChip(
                            selected = selectedCategory == null,
                            onClick = { selectedCategory = null },
                            label = { Text(say(R.string.all, state.catalog.size)) },
                        )
                    }
                    items(ModelCategory.entries, key = { it.name }) { cat ->
                        val count = state.catalog.count { it.category == cat }
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = if (selectedCategory == cat) null else cat },
                            label = { Text("${categoryName(cat)} ($count)") },
                        )
                    }
                }
            }
            items(filteredCatalog, key = { "catalog_${it.id}" }) { entry ->
                val isInstalled = entry.id in installedCatalogIds
                Panel {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.displayName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Pill(categoryName(entry.category), color = if (isInstalled) Elvyn.Good else Elvyn.Accent)
                    }
                    Text(modelNote(entry), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    Fact(say(R.string.size), sizeText(entry.expectedSizeBytes))
                    MemoryFact(state, entry.memoryBytes, entry.recommendedContextLength)
                    Details {
                        Fact(say(R.string.source), entry.sourceRepo, mono = true)
                        Fact("Arch / Params", "${entry.architecture} • ${entry.parameterCount} • ${entry.quantization}", mono = true)
                        Fact(say(R.string.licence), entry.license)
                        Fact("SHA-256", "${entry.expectedSha256?.take(16)}…", mono = true)
                    }
                    if (isInstalled) {
                        QuietAction(say(R.string.download_again), onClick = { consentEntry = entry }, modifier = Modifier.fillMaxWidth())
                    } else {
                        QuietAction(say(R.string.download_3), onClick = { consentEntry = entry }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        } else {
            item(key = "doc_import") {
                Panel {
                    Fact(say(R.string.goes_into), if (state.activeProjectId != null) say(R.string.the_open_project) else say(R.string.no_project))
                    PrimaryAction(say(R.string.add_a_document), onClick = { docPicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth())
                }
            }
            if (state.readingDocument != null || state.documents.isEmpty()) {
                item(key = "coco_reads") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CocoFigure(
                            CocoPose.READING,
                            196.dp,
                            animate = animateMascot,
                            tilt = animateMascot && !state.isGenerating && state.readingDocument == null,
                            description = say(R.string.coco_with_an_open_book),
                        )
                        state.readingDocument?.let { name ->
                            Text(
                                say(R.string.coco_is_reading_file, name),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.titleMedium,
                                color = Elvyn.Text,
                            )
                        }
                    }
                }
            }
            item(key = "sec_docs") { SectionLabel(say(R.string.documents_coco_can_read, state.documents.size)) }
            if (state.documents.isEmpty()) {
                item(key = "docs_empty") {
                    Panel {
                        Text(say(R.string.no_documents_here_yet_pdf_word_text), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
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
                    QuietAction(say(R.string.remove), onClick = { onDeleteDocument(doc.id) }, danger = true, modifier = Modifier.fillMaxWidth())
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
            title = { Text(say(R.string.download_from_a_link), color = Elvyn.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        say(R.string.paste_the_link_of_a_model_file),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.Dim,
                    )
                    OutlinedTextField(value = customUrl, onValueChange = { customUrl = it }, label = { Text(say(R.string.link_to_the_file)) }, singleLine = true)
                    OutlinedTextField(value = customName, onValueChange = { customName = it }, label = { Text(say(R.string.name_optional)) }, singleLine = true)
                    OutlinedTextField(value = customSha, onValueChange = { customSha = it }, label = { Text(say(R.string.sha_256_to_check_the_file_with)) }, singleLine = true)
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
                ) { Text(say(R.string.download_2), color = Elvyn.Accent) }
            },
            dismissButton = { TextButton(onClick = { showCustomUrlDialog = false }) { Text(say(R.string.cancel), color = Elvyn.Dim) } },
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
            title = { Text(say(R.string.remove_2, target.displayName), color = Elvyn.Text) },
            text = { Text(say(R.string.this_deletes_the_model_file_from_this), color = Elvyn.Dim) },
            confirmButton = {
                TextButton(onClick = { onRemoveModel(target); confirmRemoveModel = null }) { Text(say(R.string.remove), color = Elvyn.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmRemoveModel = null }) { Text(say(R.string.keep), color = Elvyn.Dim) } },
        )
    }
}

/** What a model needs and whether this phone can give it, by the same rule that the loader uses. */
@Composable
private fun MemoryFact(state: ElvynUiState, weights: Long, contextLength: Int) {
    val needed = say(R.string.about, sizeText(ModelFit.needed(weights, contextLength)))
    Fact(say(R.string.memory_it_needs), state.fitOf(weights, contextLength)?.let { "$needed, ${fitLabel(it)}" } ?: needed)
}

internal fun fitLabel(fit: ModelFit): String = when (fit) {
    ModelFit.Copy -> say(R.string.fits_this_phone)
    ModelFit.FileOnly -> say(R.string.fits_but_slower)
    is ModelFit.TooBig -> say(R.string.too_big_for_this_phone)
}

/** Said before a download starts, because the loader would say it only after gigabytes had been fetched. */
internal fun downloadWarning(entry: ModelCatalogEntry, fit: ModelFit?): String? = when (fit) {
    null, ModelFit.Copy -> null
    ModelFit.FileOnly -> say(R.string.fills_much_of_this_phones_memory_so, entry.displayName)
    is ModelFit.TooBig -> say(R.string.coco_pocket_ai_will_not_load_it, fit.reason)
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
        title = { Text(if (tooBig != null) say(R.string.too_big_for_this_phone_2) else say(R.string.download_4, entry.displayName), color = Elvyn.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    reason?.let { "$it\n\n" }.orEmpty() +
                        downloadWarning(entry, fit)?.let { "$it\n\n" }.orEmpty() +
                        say(R.string.it_takes_the_app_connects_to_huggingface, sizeText(entry.expectedSizeBytes), entry.license),
                    color = Elvyn.Dim,
                )
                Details { Text("${entry.filename}\nSHA-256: ${entry.expectedSha256}", color = Elvyn.Dim) }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(if (tooBig != null) say(R.string.download_anyway) else say(R.string.download_now), color = Elvyn.Accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(say(R.string.cancel), color = Elvyn.Dim) } },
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
        title = { Text(say(R.string.model_for_mode, modeName(mode)), color = Elvyn.Text) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ModeModelOption(say(R.string.default_, default.displayName), selected = chosen == null) { onChoose(null) }
                for (mdl in installed.filter { it.catalogId != default.id }) {
                    ModeModelOption(mdl.displayName, selected = mdl.id == chosen?.id) { onChoose(mdl.id) }
                }
                Text(
                    say(R.string.any_model_on_this_phone_can_be),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(say(R.string.close), color = Elvyn.Accent) } },
    )
}

@Composable
private fun ModeModelOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Panel(onClick = onClick, fill = if (selected) Elvyn.SurfaceHigh else Elvyn.Background, padding = PaddingValues(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleMedium, color = Elvyn.Text, modifier = Modifier.weight(1f))
            if (selected) Pill(say(R.string.in_use), color = Elvyn.Good)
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
                OutlinedTextField(value = ctxStr, onValueChange = { ctxStr = it }, label = { Text(say(R.string.memory_of_the_chat_tokens)) }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = threadsStr, onValueChange = { threadsStr = it }, label = { Text(say(R.string.most_processor_cores)) }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = maxTokStr, onValueChange = { maxTokStr = it }, label = { Text(say(R.string.longest_reply_tokens)) }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = tempStr, onValueChange = { tempStr = it }, label = { Text(say(R.string.creativity_0_to_2)) }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Text(say(R.string.speed_or_battery), style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(PerformanceProfile.entries, key = { it.name }) { p ->
                    FilterChip(
                        selected = profile == p,
                        onClick = {
                            profile = p
                            threadsStr = p.defaultThreadsCap.toString()
                        },
                        label = { Text(profileName(p)) },
                    )
                }
            }
            Text(profileSummary(profile), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
            SettingSwitch(say(R.string.start_faster_by_keeping_what_was_read), enablePrefixCache, { enablePrefixCache = it }, MaterialTheme.typography.bodyMedium)
            SettingSwitch(say(R.string.let_the_model_think_before_it_answers), enableThinking, { enableThinking = it }, MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                value = sysOverride,
                onValueChange = { sysOverride = it },
                label = { Text(say(R.string.instructions_for_this_model_optional)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 4,
            )
            PrimaryAction(
                text = say(R.string.load_with_these_settings),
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
    ModelVerificationState.VERIFIED_HASH_AND_LOAD -> say(R.string.checked_and_works) to Elvyn.Good
    ModelVerificationState.VERIFIED_HASH -> say(R.string.file_checked) to Elvyn.Accent
    ModelVerificationState.VERIFIED_LOAD_ONLY -> say(R.string.works) to Elvyn.Good
    ModelVerificationState.VALIDATING -> say(R.string.checking) to Elvyn.Warning
    ModelVerificationState.DIGEST_MISMATCH -> say(R.string.not_the_original_file) to Elvyn.Danger
    ModelVerificationState.UNSUPPORTED_ARCHITECTURE -> say(R.string.not_supported) to Elvyn.Danger
    ModelVerificationState.CORRUPT -> say(R.string.damaged_file) to Elvyn.Danger
    ModelVerificationState.QUARANTINED -> say(R.string.set_aside) to Elvyn.Danger
    ModelVerificationState.NOT_VERIFIED -> say(R.string.not_tried_yet) to Elvyn.Warning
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
                title = say(R.string.agent_and_skills),
                subtitle = say(R.string.what_coco_can_do_on_this_phone),
                onBack = onBack,
            )
        }
        item(key = "sec_tasks") {
            SectionLabel(say(R.string.tasks_in_steps, state.agentTasks.size))
            Panel(fill = Elvyn.SurfaceHigh) {
                Text(
                    say(R.string.each_finished_step_is_saved_so_a),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
                PrimaryAction(say(R.string.check_this_workspace), onClick = onRunWorkspaceTask, modifier = Modifier.fillMaxWidth())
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
                Fact(say(R.string.progress), say(R.string.step, task.currentStepIndex), mono = true)
                if (!task.errorMessage.isNullOrBlank()) {
                    Text(task.errorMessage.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Danger)
                }
            }
        }
        if (pending.isNotEmpty()) {
            item(key = "sec_apr") { SectionLabel(say(R.string.waiting_for_your_yes, pending.size)) }
            items(pending, key = { "apr_${it.id}" }) { req ->
                Panel(fill = Elvyn.SurfaceHigh) {
                    Pill("${req.toolName} • ${riskWords(req.riskTier)}", color = Elvyn.Warning)
                    Text(req.summary, style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryAction(say(R.string.approve), onClick = { onDecideApproval(req, true) }, modifier = Modifier.weight(1f))
                        QuietAction(say(R.string.reject), onClick = { onDecideApproval(req, false) }, danger = true, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        item(key = "quick_tools") {
            SectionLabel(say(R.string.try_a_tool))
            Panel {
                OutlinedTextField(value = calcExpr, onValueChange = { calcExpr = it }, label = { Text(say(R.string.sum_to_work_out)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryAction(
                        say(R.string.calculate),
                        onClick = {
                            val escaped = calcExpr.replace("\\", "\\\\").replace("\"", "\\\"")
                            onRunTool("calculator", """{"expression":"$escaped"}""")
                        },
                        modifier = Modifier.weight(1f),
                    )
                    QuietAction(say(R.string.local_time), onClick = { onRunTool("date_time", "{}") }, modifier = Modifier.weight(1f))
                }
            }
        }
        item(key = "sec_tools") { SectionLabel(say(R.string.tools, state.tools.size)) }
        items(state.tools, key = { "tool_${it.name}" }) { tool ->
            Panel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(tool.name, style = MaterialTheme.typography.titleMedium.copy(fontFamily = Elvyn.Mono))
                    Pill(riskWords(tool.riskTier), color = if (tool.riskTier.requiresExplicitApprovalByDefault) Elvyn.Warning else Elvyn.Good)
                }
                Text(tool.description, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
            }
        }
        item(key = "sec_skills") { SectionLabel(say(R.string.skills, state.skills.size)) }
        items(state.skills, key = { "skill_${it.id}" }) { sk ->
            Panel {
                Text(sk.name, style = MaterialTheme.typography.titleMedium)
                Text(sk.summary, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                Text(say(R.string.used_when_you_write, sk.triggerKeywords.joinToString()), style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
            }
        }
        if (state.actionReceipts.isNotEmpty()) {
            item(key = "sec_rcpts") { SectionLabel(say(R.string.what_was_done)) }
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
