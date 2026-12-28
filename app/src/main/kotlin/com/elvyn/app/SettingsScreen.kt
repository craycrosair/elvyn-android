package com.elvyn.app

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.PerformanceProfile
import com.elvyn.core.common.sizeText
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.Fact
import com.elvyn.core.designsystem.Panel
import com.elvyn.core.designsystem.Pill
import com.elvyn.core.designsystem.PrimaryAction
import com.elvyn.core.designsystem.QuietAction
import com.elvyn.core.designsystem.ScreenTitle
import com.elvyn.core.designsystem.SectionLabel
import com.elvyn.core.models.ModelCatalog

@Composable
fun SettingsScreen(
    state: ElvynUiState,
    onBack: () -> Unit,
    onToggleStrictOffline: (Boolean) -> Unit,
    onToggleAutoMemory: (Boolean) -> Unit,
    onToggleReadReplies: (Boolean) -> Unit,
    onGetSearchByMeaning: () -> Unit,
    onRemoveSearchByMeaning: () -> Unit,
    pictures: PictureActions,
    onGetNaturalVoice: () -> Unit,
    onChooseVoice: (String) -> Unit,
    onRemoveNaturalVoice: () -> Unit,
    onToggleAppLock: (Boolean) -> Unit,
    onSelectPerformanceProfile: (PerformanceProfile) -> Unit,
    onUpdateDefaults: (GenerationSettings) -> Unit,
    onRunIntegrityCheck: () -> Unit,
    onUnloadModel: () -> Unit,
    onUnloadModelAndExit: () -> Unit,
    onFactoryReset: () -> Unit,
    onDismissResetReport: () -> Unit,
    onRefreshDiagnostics: () -> Unit,
    onCheckSpeed: () -> Unit,
    onStopSpeedCheck: () -> Unit,
    onReplayOnboarding: () -> Unit,
    onOpenLicenses: () -> Unit,
) {
    var ctxStr by remember(state.defaultSettings) { mutableStateOf(state.defaultSettings.ownContextLength?.toString().orEmpty()) }
    var threadsStr by remember(state.defaultSettings.threads) { mutableStateOf(state.defaultSettings.threads.toString()) }
    var maxTokStr by remember(state.defaultSettings) { mutableStateOf(state.defaultSettings.ownReplyLength?.toString().orEmpty()) }
    var tempStr by remember(state.defaultSettings.temperature) { mutableStateOf(state.defaultSettings.temperature.toString()) }
    var enableThinking by remember(state.defaultSettings.enableThinking) { mutableStateOf(state.defaultSettings.enableThinking) }
    var enablePrefixCache by remember(state.defaultSettings.enablePrefixCache) { mutableStateOf(state.defaultSettings.enablePrefixCache) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var resetConfirmationInput by remember { mutableStateOf("") }
    var showExitConfirm by remember { mutableStateOf(false) }
    var showMeaningDialog by remember { mutableStateOf(false) }
    if (showMeaningDialog) SearchByMeaningDialog(onConfirm = onGetSearchByMeaning, onDismiss = { showMeaningDialog = false })
    var showPictureDialog by remember { mutableStateOf(false) }
    if (showPictureDialog) PictureMakerDialog(onConfirm = pictures.download, onDismiss = { showPictureDialog = false })
    val primaryAbi = remember { Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown" }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = Elvyn.Gutter),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "title") {
            ScreenTitle(
                title = say(R.string.settings),
                subtitle = say(R.string.speed_privacy_how_replies_are_written_and),
                onBack = onBack,
            )
        }

        item(key = "residency") {
            SectionLabel(say(R.string.the_model))
            Panel(fill = Elvyn.SurfaceHigh) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(say(R.string.model_in_memory), style = MaterialTheme.typography.titleMedium)
                    Pill(
                        engineState(state.inferenceState),
                        color = if (state.loadedModel != null) Elvyn.Good else Elvyn.Warning,
                    )
                }
                Text(
                    say(R.string.a_loaded_model_stays_ready_while_you),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
                state.loadedModel?.let { rt ->
                    Fact(say(R.string.model), state.installedModels.find { it.id == rt.modelId }?.displayName ?: rt.modelId)
                    Details {
                        Fact("Model ID", rt.modelId, mono = true)
                        Fact("KV cache / mmap", "${rt.kvCacheType} • mmap=${rt.useMmap} • batch=${rt.batchSize}/${rt.ubatchSize}", mono = true)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietAction(
                        say(R.string.free_the_memory),
                        onClick = onUnloadModel,
                        enabled = state.loadedModel != null,
                        modifier = Modifier.weight(1f),
                    )
                    QuietAction(
                        say(R.string.close_the_app),
                        onClick = { showExitConfirm = true },
                        danger = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item(key = "profiles") {
            SectionLabel(say(R.string.speed_or_battery))
            Panel {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(PerformanceProfile.entries, key = { it.name }) { prof ->
                        FilterChip(
                            selected = state.defaultSettings.performanceProfile == prof,
                            onClick = { onSelectPerformanceProfile(prof) },
                            label = { Text(profileName(prof)) },
                        )
                    }
                }
                val active = state.defaultSettings.performanceProfile
                Text(profileSummary(active), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                Details {
                    Fact(
                        "Engine parameters",
                        "threads<=${active.defaultThreadsCap} • batch=${active.batchSize}/${active.ubatchSize} • KV=${if (active.quantizeKvCache) "Q8_0 (fallback F16)" else "F16"} • autoCtx<=${active.maxAutoContext}",
                        mono = true,
                    )
                }
            }
        }

        item(key = "speed") {
            val context = LocalContext.current
            SectionLabel(say(R.string.speed_check))
            Panel {
                Text(
                    say(R.string.tries_the_loaded_model_on_different_processor),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
                state.speedReport?.let { report ->
                    Text(report, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Elvyn.Mono), color = Elvyn.Text)
                    QuietAction(say(R.string.copy_result), onClick = { copyText(context, report) }, modifier = Modifier.fillMaxWidth())
                }
                if (state.isCheckingSpeed) {
                    QuietAction(say(R.string.measuring_tap_to_stop), onClick = onStopSpeedCheck, modifier = Modifier.fillMaxWidth())
                } else {
                    QuietAction(
                        if (state.loadedModel == null) say(R.string.load_a_model_first) else say(R.string.check_speed),
                        onClick = onCheckSpeed,
                        enabled = state.loadedModel != null && !state.isGenerating,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        item(key = "privacy") {
            SectionLabel(say(R.string.privacy))
            Panel {
                SettingSwitch(say(R.string.stay_offline), state.strictOfflineMode, onToggleStrictOffline)
                Text(
                    say(R.string.the_app_connects_only_for_a_download),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.TertiaryReadable,
                )
                SettingSwitch(say(R.string.remember_things_from_chats_by_itself), state.autoMemoryCapture, onToggleAutoMemory)
                SettingSwitch(say(R.string.read_replies_aloud), state.readReplies, onToggleReadReplies)
                Text(
                    say(R.string.a_voice_of_this_phone_reads_while),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.TertiaryReadable,
                )
                VoiceChoice(state.hasNaturalVoice, state.voice, onGetNaturalVoice, onChooseVoice, onRemoveNaturalVoice)
                SettingSwitch(say(R.string.lock_coco_pocket_ai), state.appLock, onToggleAppLock)
                Text(
                    say(R.string.asks_for_your_fingerprint_or_screen_lock),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.TertiaryReadable,
                )
                Text(say(R.string.search_by_meaning), style = MaterialTheme.typography.titleMedium)
                Text(
                    if (state.findsMeaning) say(R.string.on_search_also_finds_what_says_the) else say(R.string.finds_what_says_the_same_in_other, sizeText(ModelCatalog.MEANING.expectedSizeBytes)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.TertiaryReadable,
                )
                if (state.findsMeaning) QuietAction(say(R.string.remove_search_by_meaning), onClick = onRemoveSearchByMeaning, modifier = Modifier.fillMaxWidth())
                else QuietAction(say(R.string.get_search_by_meaning), onClick = { showMeaningDialog = true }, modifier = Modifier.fillMaxWidth())
                PictureSetting(state.makesPictures, onGet = { showPictureDialog = true }, onRemove = pictures.remove)
                QuietAction(say(R.string.show_the_welcome_page_again), onClick = onReplayOnboarding, modifier = Modifier.fillMaxWidth())
            }
        }

        item(key = "gen_defaults") {
            SectionLabel(say(R.string.how_replies_are_written))
            Panel {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SizeField(ctxStr, { ctxStr = it }, say(R.string.memory_of_the_chat_tokens))
                    OutlinedTextField(value = threadsStr, onValueChange = { threadsStr = it }, label = { Text(say(R.string.most_processor_cores)) }, modifier = Modifier.weight(1f), singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SizeField(maxTokStr, { maxTokStr = it }, say(R.string.longest_reply_tokens))
                    OutlinedTextField(value = tempStr, onValueChange = { tempStr = it }, label = { Text(say(R.string.creativity_0_to_2)) }, modifier = Modifier.weight(1f), singleLine = true)
                }
                SettingSwitch(say(R.string.start_faster_by_keeping_what_was_read), enablePrefixCache, { enablePrefixCache = it }, MaterialTheme.typography.bodyMedium)
                SettingSwitch(say(R.string.let_the_model_think_before_it_answers), enableThinking, { enableThinking = it }, MaterialTheme.typography.bodyMedium)
                Text(say(R.string.leave_these_empty_and_coco_picks), style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
                if ((ctxStr.toIntOrNull() ?: 0) > 4096) {
                    Text(say(R.string.more_than_4096_needs_more_memory_and), style = MaterialTheme.typography.labelMedium, color = Elvyn.Warning)
                }
                PrimaryAction(
                    text = say(R.string.save),
                    onClick = {
                        onUpdateDefaults(
                            state.defaultSettings.copy(
                                threads = (threadsStr.toIntOrNull() ?: state.defaultSettings.threads).coerceIn(1, 8),
                                temperature = (tempStr.toFloatOrNull() ?: 0.6f).coerceIn(0f, 2f),
                                enableThinking = enableThinking,
                                enablePrefixCache = enablePrefixCache,
                            ).withLimits(context = ctxStr.toIntOrNull(), reply = maxTokStr.toIntOrNull()),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item(key = "diagnostics") {
            SectionLabel(say(R.string.technical_details), actionText = say(R.string.refresh), onAction = onRefreshDiagnostics)
            Panel(fill = Elvyn.SurfaceHigh) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(say(R.string.this_phone), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Pill(say(R.string.not_measured_yet), color = Elvyn.Warning)
                }
                Text(
                    say(R.string.the_app_was_not_yet_measured_on, primaryAbi),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
                val mem = state.memorySnapshot
                Fact("App version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", mono = true)
                Fact("Primary ABI", primaryAbi, mono = true)
                Fact("Native engine", if (state.nativeAvailable) "Available ($primaryAbi)" else "Unavailable ($primaryAbi)")
                Fact("SQLCipher integrity", state.dbIntegrity, mono = true)
                Fact("VmRSS / Peak (VmHWM)", "${mem.vmRssMb} / ${mem.vmHwmMb} MiB", mono = true)
                Fact("Total PSS / Native / Java", "${mem.totalPssMb} / ${mem.nativeHeapAllocatedMb} / ${mem.javaHeapUsedMb} MiB", mono = true)
                Fact("System RAM (avail / total)", "${mem.systemAvailRamMb} / ${mem.systemTotalRamMb} MiB (low=${mem.lowMemory})", mono = true)
                if (mem.lastTrimLabel != null) {
                    Fact("Last OS trim signal", mem.lastTrimLabel.orEmpty(), mono = true)
                }
                state.hardwareTopology?.let { t ->
                    Fact("CPU cores (perf/eff)", "${t.totalCores} (${t.perfCores}P / ${t.efficiencyCores}E) • rec=${t.recommendedThreads}", mono = true)
                    Fact("CPU freq (min/max)", "${t.minFreqKhz / 1000} / ${t.maxFreqKhz / 1000} MHz", mono = true)
                    Fact("KleidiAI / Vulkan / NPU", "KleidiAI=${t.kleidiAiEnabled} • Vulkan=${t.vulkanAvailable} • NPU=${t.npuAvailable}", mono = true)
                    Text(t.acceleratorNote, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                }
                if (state.nativeSystemInfo.isNotBlank()) {
                    Text(state.nativeSystemInfo, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Elvyn.Mono), color = Elvyn.Dim)
                }
                QuietAction(say(R.string.check_the_encrypted_storage), onClick = onRunIntegrityCheck, modifier = Modifier.fillMaxWidth())
            }
        }

        if (state.storageUsageByDir.isNotEmpty()) {
            item(key = "storage_layout") {
                SectionLabel(say(R.string.space_used_by_the_app))
                Panel {
                    state.storageUsageByDir.forEach { (dir, bytes) ->
                        Fact(dir, sizeText(bytes))
                    }
                    Text(
                        say(R.string.when_you_uninstall_coco_pocket_ai_android),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.TertiaryReadable,
                    )
                }
            }
        }

        item(key = "factory_reset") {
            SectionLabel(say(R.string.delete_everything))
            Panel {
                Text(
                    say(R.string.deletes_every_model_chat_memory_project_document),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
                QuietAction(
                    text = if (state.isResetting) say(R.string.deleting_everything) else say(R.string.delete_everything),
                    onClick = { resetConfirmationInput = ""; showResetConfirm = true },
                    enabled = !state.isResetting,
                    danger = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item(key = "licenses") {
            SectionLabel(say(R.string.about_2))
            QuietAction(say(R.string.open_source_licences), onClick = onOpenLicenses, modifier = Modifier.fillMaxWidth())
        }

        if (state.lifecycleHistory.isNotEmpty()) {
            item(key = "sec_life") { SectionLabel(say(R.string.what_the_model_did, state.lifecycleHistory.size)) }
            items(state.lifecycleHistory.asReversed().take(12)) { ev ->
                Text(
                    "${ev.from} -> ${ev.to}: ${ev.reason}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Elvyn.TertiaryReadable,
                )
            }
        }

        item(key = "sec_net") { SectionLabel(say(R.string.connections, state.networkAuditEvents.size)) }
        items(state.networkAuditEvents.take(10)) { ev ->
            Text(listOf(ev.host, if (ev.allowed) "allowed" else "blocked", ev.reason).joinToString(" • "), style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
        }
        item(key = "sec_aud") { SectionLabel(say(R.string.security_log, state.auditEvents.size)) }
        items(state.auditEvents.take(15), key = { "aud_${it.id}" }) { ev ->
            Text("[${ev.severity}] ${ev.category}/${ev.action}: ${ev.detail}", style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
        }
        item(key = "bottom_pad") { Text("", modifier = Modifier.padding(bottom = 8.dp)) }
    }

    if (showExitConfirm) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showExitConfirm = false },
            title = { Text(say(R.string.close_the_app_2), color = Elvyn.Text) },
            text = {
                Text(
                    say(R.string.a_reply_that_is_being_written_stops),
                    color = Elvyn.Dim,
                )
            },
            confirmButton = {
                TextButton(onClick = { showExitConfirm = false; onUnloadModelAndExit() }) {
                    Text(say(R.string.close_the_app), color = Elvyn.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showExitConfirm = false }) { Text(say(R.string.cancel), color = Elvyn.Dim) }
            },
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showResetConfirm = false },
            title = { Text(say(R.string.delete_everything_in_coco_pocket_ai), color = Elvyn.Danger) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        say(R.string.all_models_chats_memories_projects_documents_and),
                        color = Elvyn.Dim,
                    )
                    OutlinedTextField(
                        value = resetConfirmationInput,
                        onValueChange = { resetConfirmationInput = it },
                        label = { Text(say(R.string.type_reset_to_confirm)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = resetConfirmationInput.trim().equals("RESET", ignoreCase = false),
                    onClick = {
                        showResetConfirm = false
                        resetConfirmationInput = ""
                        onFactoryReset()
                    },
                ) { Text(say(R.string.delete_everything), color = Elvyn.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text(say(R.string.cancel), color = Elvyn.Dim) }
            },
        )
    }

    state.lastResetReport?.let { report ->
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = onDismissResetReport,
            title = {
                Text(
                    if (report.allClean) say(R.string.reset_completed) else say(R.string.reset_finished_with_warnings),
                    color = if (report.allClean) Elvyn.Good else Elvyn.Warning,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    report.steps.forEach { st ->
                        Text(
                            "${if (st.succeeded) "OK" else "WARN"} • ${st.step}: ${st.detail}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (st.succeeded) Elvyn.Dim else Elvyn.Warning,
                        )
                    }
                    if (report.remainingOwnedPaths.isNotEmpty()) {
                        Text(
                            "Remaining: ${report.remainingOwnedPaths.joinToString()}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Elvyn.Danger,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissResetReport) { Text(say(R.string.close), color = Elvyn.Accent) }
            },
        )
    }
}

/** One target for the words and the switch, so a screen reader says what is switched. */
@Composable
internal fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit, style: TextStyle = MaterialTheme.typography.titleMedium) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = style, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** Coco's own voice: get it, choose one of ten by listening, or go back to the voice of the phone. */
@Composable
private fun VoiceChoice(isThere: Boolean, chosen: String, onGet: () -> Unit, onChoose: (String) -> Unit, onRemove: () -> Unit) {
    var asks by remember { mutableStateOf(false) }
    if (asks) NaturalVoiceDialog(onConfirm = onGet, onDismiss = { asks = false })
    Text(say(R.string.cocos_natural_voice), style = MaterialTheme.typography.titleMedium)
    Text(
        if (isThere) say(R.string.tap_a_voice_to_hear_it) else say(R.string.sounds_like_a_person_and_works_offline, sizeText(ModelCatalog.VOICE.expectedSizeBytes)),
        style = MaterialTheme.typography.bodyMedium,
        color = Elvyn.TertiaryReadable,
    )
    if (!isThere) return QuietAction(say(R.string.get_the_natural_voice), onClick = { asks = true }, modifier = Modifier.fillMaxWidth())
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(NaturalVoice.VOICES + NaturalVoice.OF_THE_PHONE, key = { it }) { voice ->
            FilterChip(selected = voice == chosen, onClick = { onChoose(voice) }, label = { Text(voiceName(voice)) })
        }
    }
    QuietAction(say(R.string.remove_the_natural_voice), onClick = onRemove, modifier = Modifier.fillMaxWidth())
}

private fun voiceName(voice: String): String = when (voice.first()) {
    'F' -> say(R.string.woman_number, voice.drop(1).toInt())
    'M' -> say(R.string.man_number, voice.drop(1).toInt())
    else -> say(R.string.voice_of_this_phone)
}

/** For a number that the app picks by itself as long as nothing is typed. */
@Composable
internal fun RowScope.SizeField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { Text(say(R.string.automatic)) },
        modifier = Modifier.weight(1f),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}
