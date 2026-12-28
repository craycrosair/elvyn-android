package com.elvyn.app

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.unit.dp
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.PerformanceProfile
import com.elvyn.core.models.ModelCatalog
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.Fact
import com.elvyn.core.designsystem.Panel
import com.elvyn.core.designsystem.Pill
import com.elvyn.core.designsystem.PrimaryAction
import com.elvyn.core.designsystem.QuietAction
import com.elvyn.core.designsystem.ScreenTitle
import com.elvyn.core.designsystem.SectionLabel

@Composable
fun SettingsScreen(
    state: ElvynUiState,
    onBack: () -> Unit,
    onToggleStrictOffline: (Boolean) -> Unit,
    onToggleAutoMemory: (Boolean) -> Unit,
    onToggleReadReplies: (Boolean) -> Unit,
    onGetSearchByMeaning: () -> Unit,
    onRemoveSearchByMeaning: () -> Unit,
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
    var ctxStr by remember(state.defaultSettings.contextLength) { mutableStateOf(state.defaultSettings.contextLength.toString()) }
    var threadsStr by remember(state.defaultSettings.threads) { mutableStateOf(state.defaultSettings.threads.toString()) }
    var maxTokStr by remember(state.defaultSettings.maxNewTokens) { mutableStateOf(state.defaultSettings.maxNewTokens.toString()) }
    var tempStr by remember(state.defaultSettings.temperature) { mutableStateOf(state.defaultSettings.temperature.toString()) }
    var enableThinking by remember(state.defaultSettings.enableThinking) { mutableStateOf(state.defaultSettings.enableThinking) }
    var enablePrefixCache by remember(state.defaultSettings.enablePrefixCache) { mutableStateOf(state.defaultSettings.enablePrefixCache) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var resetConfirmationInput by remember { mutableStateOf("") }
    var showExitConfirm by remember { mutableStateOf(false) }
    var showMeaningDialog by remember { mutableStateOf(false) }
    if (showMeaningDialog) SearchByMeaningDialog(onConfirm = onGetSearchByMeaning, onDismiss = { showMeaningDialog = false })
    val primaryAbi = remember { Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown" }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = Elvyn.Gutter),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "title") {
            ScreenTitle(
                title = "Settings",
                subtitle = "Privacy, model residency, performance profiles, storage wipe, and hardware diagnostics.",
                onBack = onBack,
            )
        }

        item(key = "residency") {
            SectionLabel("Model Lifecycle & Residency")
            Panel(fill = Elvyn.SurfaceHigh) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Engine state", style = MaterialTheme.typography.titleMedium)
                    Pill(
                        state.inferenceState.name,
                        color = if (state.loadedModel != null) Elvyn.Good else Elvyn.Warning,
                    )
                }
                Text(
                    "Once loaded, your model stays resident for as long as Android preserves the app's process—even across screens or app switches. Android may still reclaim background process memory under system pressure; the app never uses keepalive hacks or idle-unload timers.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
                state.loadedModel?.let { rt ->
                    Fact("Active model", rt.modelId, mono = true)
                    Fact("KV cache / mmap", "${rt.kvCacheType} • mmap=${rt.useMmap} • batch=${rt.batchSize}/${rt.ubatchSize}", mono = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietAction(
                        "Unload Model",
                        onClick = onUnloadModel,
                        enabled = state.loadedModel != null,
                        modifier = Modifier.weight(1f),
                    )
                    QuietAction(
                        "Unload & Exit",
                        onClick = { showExitConfirm = true },
                        danger = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item(key = "profiles") {
            SectionLabel("Performance Profile")
            Panel {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(PerformanceProfile.entries, key = { it.name }) { prof ->
                        FilterChip(
                            selected = state.defaultSettings.performanceProfile == prof,
                            onClick = { onSelectPerformanceProfile(prof) },
                            label = { Text(prof.label) },
                        )
                    }
                }
                val active = state.defaultSettings.performanceProfile
                Text(active.summary, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                Fact(
                    "Engine parameters",
                    "threads<=${active.defaultThreadsCap} • batch=${active.batchSize}/${active.ubatchSize} • KV=${if (active.quantizeKvCache) "Q8_0 (fallback F16)" else "F16"} • autoCtx<=${active.maxAutoContext}",
                    mono = true,
                )
            }
        }

        item(key = "speed") {
            val context = LocalContext.current
            SectionLabel("Speed Check")
            Panel {
                Text(
                    "Tries the loaded model on different processor cores and shows how fast each one reads and writes, next to how the app worked before. Takes about a minute and warms the phone. The result holds nothing from your chats.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
                state.speedReport?.let { report ->
                    Text(report, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Elvyn.Mono), color = Elvyn.Text)
                    QuietAction("Copy result", onClick = { copyText(context, report) }, modifier = Modifier.fillMaxWidth())
                }
                if (state.isCheckingSpeed) {
                    QuietAction("Measuring… tap to stop", onClick = onStopSpeedCheck, modifier = Modifier.fillMaxWidth())
                } else {
                    QuietAction(
                        if (state.loadedModel == null) "Load a model first" else "Check speed",
                        onClick = onCheckSpeed,
                        enabled = state.loadedModel != null && !state.isGenerating,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        item(key = "privacy") {
            SectionLabel("Privacy & Offline Control")
            Panel {
                SettingSwitch("Strict Offline Mode", state.strictOfflineMode, onToggleStrictOffline)
                Text(
                    "Blocks all outbound traffic except explicit single-host GGUF downloads approved in Library. Cloud Auto Backup and device-to-device transfers exclude all private data of the app.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.TertiaryReadable,
                )
                SettingSwitch("Automatic Tier 0 Memory", state.autoMemoryCapture, onToggleAutoMemory)
                SettingSwitch("Read replies aloud", state.readReplies, onToggleReadReplies)
                Text(
                    "A voice of this phone reads while the reply is written. Only voices that work offline are used.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.TertiaryReadable,
                )
                SettingSwitch("Lock Coco Pocket AI", state.appLock, onToggleAppLock)
                Text(
                    "Asks for your fingerprint or screen lock when you come back after a minute. The encryption does not depend on it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.TertiaryReadable,
                )
                Text("Search by meaning", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (state.findsMeaning) "On. Search also finds what says the same in other words." else "Finds what says the same in other words or another language. Needs a file of ${ModelCatalog.MEANING.expectedSizeBytes / (1024 * 1024)} MiB.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.TertiaryReadable,
                )
                if (state.findsMeaning) QuietAction("Remove search by meaning", onClick = onRemoveSearchByMeaning, modifier = Modifier.fillMaxWidth())
                else QuietAction("Get search by meaning", onClick = { showMeaningDialog = true }, modifier = Modifier.fillMaxWidth())
                QuietAction("Replay onboarding overview", onClick = onReplayOnboarding, modifier = Modifier.fillMaxWidth())
            }
        }

        item(key = "gen_defaults") {
            SectionLabel("Local Inference Defaults")
            Panel {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = ctxStr, onValueChange = { ctxStr = it }, label = { Text("Context") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = threadsStr, onValueChange = { threadsStr = it }, label = { Text("Threads (most)") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = maxTokStr, onValueChange = { maxTokStr = it }, label = { Text("Max tokens") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = tempStr, onValueChange = { tempStr = it }, label = { Text("Temp") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                SettingSwitch("Prefix KV-cache reuse", enablePrefixCache, { enablePrefixCache = it }, MaterialTheme.typography.bodyMedium)
                SettingSwitch("Reasoning / thinking tags", enableThinking, { enableThinking = it }, MaterialTheme.typography.bodyMedium)
                val parsedCtx = ctxStr.toIntOrNull() ?: 4096
                if (parsedCtx > 4096) {
                    Text("RAM/thermal warning: Context > 4096 increases KV-cache memory pressure.", style = MaterialTheme.typography.labelMedium, color = Elvyn.Warning)
                }
                PrimaryAction(
                    text = "Save inference defaults",
                    onClick = {
                        onUpdateDefaults(
                            state.defaultSettings.copy(
                                contextLength = parsedCtx.coerceIn(512, 32768),
                                threads = (threadsStr.toIntOrNull() ?: state.defaultSettings.threads).coerceIn(1, 8),
                                maxNewTokens = (maxTokStr.toIntOrNull() ?: 1024).coerceIn(32, 2048),
                                temperature = (tempStr.toFloatOrNull() ?: 0.6f).coerceIn(0f, 2f),
                                enableThinking = enableThinking,
                                enablePrefixCache = enablePrefixCache,
                            ),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item(key = "diagnostics") {
            SectionLabel("Hardware & Memory Diagnostics", actionText = "Refresh", onAction = onRefreshDiagnostics)
            Panel(fill = Elvyn.SurfaceHigh) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Target device", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Pill("NOT DEVICE-VERIFIED", color = Elvyn.Warning)
                }
                Text(
                    "Physical Nothing Phone (2a) Plus hardware benchmarks remain unverified until connected directly; metrics below reflect this active Android host ($primaryAbi).",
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
                QuietAction("Run SQLCipher integrity check", onClick = onRunIntegrityCheck, modifier = Modifier.fillMaxWidth())
            }
        }

        if (state.storageUsageByDir.isNotEmpty()) {
            item(key = "storage_layout") {
                SectionLabel("Owned Storage Layout (filesDir/elvyn)")
                Panel {
                    state.storageUsageByDir.forEach { (dir, bytes) ->
                        Fact(dir, "%.2f MiB".format(bytes / (1024.0 * 1024.0)), mono = true)
                    }
                    Text(
                        "Android automatically removes app-specific storage when Coco Pocket AI is uninstalled. No uninstall callback exists and the app does not claim forensic NAND flash erasure.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.TertiaryReadable,
                    )
                }
            }
        }

        item(key = "factory_reset") {
            SectionLabel("Data Wipe & Factory Reset")
            Panel {
                Text(
                    "Irreversibly wipes all of the app's models, partial downloads, encrypted database, conversations, memory, projects, cached docs, preferences, persisted SAF grants, and Keystore DB key. Original user files outside the app's folders are untouched.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
                QuietAction(
                    text = if (state.isResetting) "Wiping all data…" else "Factory Reset / Wipe All Data",
                    onClick = { resetConfirmationInput = ""; showResetConfirm = true },
                    enabled = !state.isResetting,
                    danger = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item(key = "licenses") {
            SectionLabel("About")
            QuietAction("Open-source licences", onClick = onOpenLicenses, modifier = Modifier.fillMaxWidth())
        }

        if (state.lifecycleHistory.isNotEmpty()) {
            item(key = "sec_life") { SectionLabel("Model Lifecycle History (${state.lifecycleHistory.size})") }
            items(state.lifecycleHistory.asReversed().take(12)) { ev ->
                Text(
                    "${ev.from} -> ${ev.to}: ${ev.reason}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Elvyn.TertiaryReadable,
                )
            }
        }

        item(key = "sec_net") { SectionLabel("Network Gate Audit (${state.networkAuditEvents.size})") }
        items(state.networkAuditEvents.take(10)) { ev ->
            Text("${ev.host} • allowed=${ev.allowed} • ${ev.reason}", style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
        }
        item(key = "sec_aud") { SectionLabel("Security Audit Log (${state.auditEvents.size})") }
        items(state.auditEvents.take(15), key = { "aud_${it.id}" }) { ev ->
            Text("[${ev.severity}] ${ev.category}/${ev.action}: ${ev.detail}", style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
        }
        item(key = "bottom_pad") { Text("", modifier = Modifier.padding(bottom = 8.dp)) }
    }

    if (showExitConfirm) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showExitConfirm = false },
            title = { Text("Unload model & exit?", color = Elvyn.Text) },
            text = {
                Text(
                    "Stops active generation, flushes database state, releases native model allocations cleanly, and closes the app normally.",
                    color = Elvyn.Dim,
                )
            },
            confirmButton = {
                TextButton(onClick = { showExitConfirm = false; onUnloadModelAndExit() }) {
                    Text("Unload & Exit", color = Elvyn.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showExitConfirm = false }) { Text("Cancel", color = Elvyn.Dim) }
            },
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showResetConfirm = false },
            title = { Text("Factory reset Coco Pocket AI?", color = Elvyn.Danger) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "This permanently deletes all of the app's models, downloads, chats, memories, projects, indexed documents, preferences, and destroys the Keystore database key.\n\nExternal original files are NOT deleted. Type RESET to confirm.",
                        color = Elvyn.Dim,
                    )
                    OutlinedTextField(
                        value = resetConfirmationInput,
                        onValueChange = { resetConfirmationInput = it },
                        label = { Text("Type RESET to confirm") },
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
                ) { Text("Wipe All Data", color = Elvyn.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text("Cancel", color = Elvyn.Dim) }
            },
        )
    }

    state.lastResetReport?.let { report ->
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = onDismissResetReport,
            title = {
                Text(
                    if (report.allClean) "Reset completed" else "Reset finished with warnings",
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
                TextButton(onClick = onDismissResetReport) { Text("Close", color = Elvyn.Accent) }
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
