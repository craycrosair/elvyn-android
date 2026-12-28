package com.elvyn.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.ElvynTheme
import com.elvyn.core.designsystem.Glyph
import com.elvyn.core.designsystem.GlyphIcon
import com.elvyn.core.designsystem.Panel
import com.elvyn.core.designsystem.PrimaryAction
import com.elvyn.core.designsystem.QuietAction
import com.elvyn.core.designsystem.isReducedMotionEnabled
import com.elvyn.core.designsystem.rimLight

enum class ElvynRoute(val label: String, val glyph: Glyph) {
    CHAT("Chat", Glyph.CHAT),
    PROJECTS("Projects", Glyph.FILES),
    MEMORY("Memory", Glyph.MEMORY),
    LIBRARY("Library", Glyph.CHIP),
    AGENT("Agent", Glyph.SHIELD),
    SETTINGS("Settings", Glyph.SETTINGS),
    LICENSES("Licences", Glyph.DOC),
    ;

    /** Where Back leads. Null from Chat, where Android closes the app as usual (AUD-016). */
    val back: ElvynRoute?
        get() = when (this) {
            CHAT -> null
            LICENSES -> SETTINGS
            else -> CHAT
        }
}

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onStop() {
        viewModel.finishListening() // Android would take the microphone away anyway
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val reducedMotion = remember { isReducedMotionEnabled(this) }
            ElvynTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                var route by rememberSaveable { mutableStateOf(ElvynRoute.CHAT) }
                val density = LocalDensity.current
                val imeVisible = WindowInsets.ime.getBottom(density) > 0
                BackHandler(enabled = state.onboardingIsReplay, onBack = viewModel::completeOnboarding)
                BackHandler(enabled = state.onboardingCompleted == true && route.back != null) { route.back?.let { route = it } }
                val isPrimaryRoute = route in listOf(ElvynRoute.CHAT, ElvynRoute.PROJECTS, ElvynRoute.MEMORY, ElvynRoute.LIBRARY)

                // Without it a download still goes on, but shows neither progress nor Cancel outside the app.
                val askForNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
                val downloading = state.transfer?.isDownload == true
                LaunchedEffect(downloading) {
                    if (downloading && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) askForNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }

                // A dark screen would slow the reply down, and nobody touches the phone while reading along.
                val view = LocalView.current
                val replying = state.isGenerating || state.loadingMode != null
                DisposableEffect(view, replying) {
                    view.keepScreenOn = replying
                    onDispose { view.keepScreenOn = false }
                }

                LaunchedEffect(route) {
                    if (route == ElvynRoute.SETTINGS) {
                        viewModel.refreshDiagnostics()
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Elvyn.Background)
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding(),
                ) {
                    if (state.initError != null) {
                        Box(Modifier.fillMaxSize().padding(Elvyn.Gutter), contentAlignment = Alignment.Center) {
                            Panel(fill = Elvyn.SurfaceHigh) {
                                Text("Storage initialization failed", style = MaterialTheme.typography.titleLarge, color = Elvyn.Danger)
                                Text(state.initError.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                                PrimaryAction("Retry", onClick = viewModel::retryInitialization, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    } else if (state.isInitializing || state.onboardingCompleted == null) {
                        // Immediate lightweight dark shell rendered before SQLCipher/Keystore finish off-main-thread.
                        Box(Modifier.fillMaxSize().padding(Elvyn.Gutter), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Elvyn", style = MaterialTheme.typography.headlineSmall, color = Elvyn.Text)
                                Text("Unlocking encrypted local workspace…", style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                            }
                        }
                    } else {
                        val banner = state.errorBanner ?: state.statusBanner
                        if (banner != null) {
                            val isErr = state.errorBanner != null
                            val tint = if (isErr) Elvyn.Danger else Elvyn.Good
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Elvyn.Gutter, vertical = 6.dp)
                                    .clip(RoundedCornerShape(Elvyn.CornerSmall))
                                    .background(tint.copy(alpha = 0.14f))
                                    .rimLight(RoundedCornerShape(Elvyn.CornerSmall), strength = 0.5f)
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    banner,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tint,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "Dismiss",
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(onClick = { viewModel.clearBanners() })
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Elvyn.Text,
                                )
                            }
                        }

                        // Honest OS process-eviction recovery bar (never falsely claims model remained loaded).
                        val evicted = state.evictedRecord
                        if (evicted != null && state.loadedModel == null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Elvyn.Gutter, vertical = 4.dp)
                                    .clip(RoundedCornerShape(Elvyn.CornerSmall))
                                    .background(Elvyn.Warning.copy(alpha = 0.14f))
                                    .rimLight(RoundedCornerShape(Elvyn.CornerSmall), strength = 0.5f)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    evicted.lastReason,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Elvyn.Warning,
                                    modifier = Modifier.weight(1f),
                                )
                                QuietAction("Restore", onClick = viewModel::restoreEvictedModel)
                                Text(
                                    "×",
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(onClick = viewModel::dismissEvictionNotice)
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Elvyn.Dim,
                                )
                            }
                        }

                        if (state.onboardingCompleted == false) {
                            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                OnboardingScreen(
                                    state = state,
                                    animateMascot = !reducedMotion,
                                    onImportGguf = viewModel::importGgufFromUri,
                                    onDownloadCatalog = viewModel::downloadCatalogModel,
                                    onOpenLibrary = { route = ElvynRoute.LIBRARY },
                                    onComplete = viewModel::completeOnboarding,
                                )
                            }
                        } else {
                            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                when (route) {
                                    ElvynRoute.CHAT -> ChatScreen(
                                        state = state,
                                        animateMascot = !reducedMotion,
                                        hasDirtyStreamingFrame = viewModel::hasDirtyStreamingFrame,
                                        peekStreamingFrame = viewModel::peekStreamingFrame,
                                        drainStreamingFrame = viewModel::drainStreamingFrame,
                                        onDraftChanged = viewModel::updateComposerDraft,
                                        onSend = viewModel::sendMessage,
                                        onStop = viewModel::stopGeneration,
                                        onRegenerate = viewModel::regenerateLast,
                                        onNewConversation = viewModel::newConversation,
                                        onSelectConversation = viewModel::selectConversation,
                                        onRenameConversation = viewModel::renameConversation,
                                        onArchiveConversation = viewModel::archiveConversation,
                                        onToggleShowArchived = viewModel::toggleShowArchivedConversations,
                                        onDeleteConversation = { convId -> viewModel.deleteConversation(convId) },
                                        onForkMessage = viewModel::forkFromMessage,
                                        onSearchMessages = viewModel::searchMessages,
                                        onImportDocument = viewModel::importDocumentFromUri,
                                        onStartListening = viewModel::startListening,
                                        onFinishListening = viewModel::finishListening,
                                        onMicrophoneRefused = viewModel::microphoneRefused,
                                        onToggleReadAloud = viewModel::toggleReadAloud,
                                        mayAddPhoto = viewModel::mayAddPhoto,
                                        onAddPhoto = viewModel::addPhoto,
                                        onRemovePhoto = viewModel::removeDraftPhoto,
                                        loadPhoto = viewModel::loadPhoto,
                                        onDownloadPhotoReader = viewModel::downloadPhotoReader,
                                        onDismissPhotoReader = viewModel::dismissPhotoReader,
                                        onLoadModel = { mdl, cfg -> viewModel.loadModel(mdl, cfg) },
                                        onUnloadModel = viewModel::unloadModel,
                                        onChooseMode = viewModel::chooseMode,
                                        onDownloadCatalog = viewModel::downloadCatalogModel,
                                        onDismissModeDownload = viewModel::dismissModeDownload,
                                        onSelectProject = viewModel::selectProject,
                                        onNavigate = { target ->
                                            route = when (target) {
                                                "LIBRARY" -> ElvynRoute.LIBRARY
                                                "MEMORY" -> ElvynRoute.MEMORY
                                                "PROJECTS" -> ElvynRoute.PROJECTS
                                                "AGENT" -> ElvynRoute.AGENT
                                                "SETTINGS" -> ElvynRoute.SETTINGS
                                                else -> ElvynRoute.CHAT
                                            }
                                        },
                                    )
                                    ElvynRoute.PROJECTS -> ProjectsScreen(
                                        state = state,
                                        onSelectProject = viewModel::selectProject,
                                        onCreateProject = viewModel::createProject,
                                        onUpdateInstructions = viewModel::updateProjectInstructions,
                                        onDeleteProject = viewModel::deleteProject,
                                    )
                                    ElvynRoute.MEMORY -> MemoryScreen(
                                        state = state,
                                        onApprove = viewModel::approveMemory,
                                        onReject = viewModel::rejectMemory,
                                        onConfirmForget = viewModel::confirmForget,
                                        onKeepForget = viewModel::keepForgetRequestAsMemory,
                                        onEdit = viewModel::editMemory,
                                        onAddManual = viewModel::addManualMemory,
                                        onDelete = viewModel::deleteMemory,
                                        onLoadRevisions = viewModel::loadRevisions,
                                        onToggleAutoCapture = viewModel::setAutoMemoryCapture,
                                        onExportEncrypted = viewModel::exportEncryptedMemories,
                                        onImportEncrypted = viewModel::importEncryptedMemories,
                                    )
                                    ElvynRoute.LIBRARY -> LibraryScreen(
                                        state = state,
                                        onImportGguf = viewModel::importGgufFromUri,
                                        onDownloadCatalog = viewModel::downloadCatalogModel,
                                        onDownloadCustomUrl = viewModel::downloadCustomModelUrl,
                                        onCancelTransfer = viewModel::cancelTransfer,
                                        onResumeTransfer = viewModel::resumeTransfer,
                                        onLoadModel = { mdl, cfg -> viewModel.loadModel(mdl, cfg) },
                                        onUnloadModel = viewModel::unloadModel,
                                        onRemoveModel = viewModel::removeModel,
                                        onImportDocument = viewModel::importDocumentFromUri,
                                        onDeleteDocument = viewModel::deleteDocument,
                                        onSetModeModel = viewModel::setModeModel,
                                    )
                                    ElvynRoute.AGENT -> AgentScreen(
                                        state = state,
                                        onBack = { route = ElvynRoute.CHAT },
                                        onRunTool = viewModel::runToolQuick,
                                        onDecideApproval = viewModel::decideApproval,
                                        onRunWorkspaceTask = viewModel::runWorkspaceBriefTask,
                                    )
                                    ElvynRoute.SETTINGS -> SettingsScreen(
                                        state = state,
                                        onBack = { route = ElvynRoute.CHAT },
                                        onToggleStrictOffline = viewModel::setStrictOfflineMode,
                                        onToggleAutoMemory = viewModel::setAutoMemoryCapture,
                                        onToggleReadReplies = viewModel::setReadReplies,
                                        onSelectPerformanceProfile = viewModel::applyPerformanceProfile,
                                        onUpdateDefaults = viewModel::updateDefaultSettings,
                                        onRunIntegrityCheck = viewModel::runIntegrityCheck,
                                        onUnloadModel = viewModel::unloadModel,
                                        onUnloadModelAndExit = {
                                            viewModel.unloadModelAndExit { finishAndRemoveTask() }
                                        },
                                        onFactoryReset = viewModel::factoryResetAllData,
                                        onDismissResetReport = viewModel::dismissResetReport,
                                        onRefreshDiagnostics = viewModel::refreshDiagnostics,
                                        onCheckSpeed = viewModel::checkSpeed,
                                        onStopSpeedCheck = viewModel::stopGeneration,
                                        onReplayOnboarding = viewModel::openOnboarding,
                                        onOpenLicenses = { route = ElvynRoute.LICENSES },
                                    )
                                    ElvynRoute.LICENSES -> LicensesScreen(onBack = { route = ElvynRoute.SETTINGS })
                                }
                            }

                            if (!imeVisible && isPrimaryRoute) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(1.dp)
                                        .background(Elvyn.Line),
                                ) {}
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Elvyn.Surface)
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                ) {
                                    for (dest in listOf(ElvynRoute.CHAT, ElvynRoute.PROJECTS, ElvynRoute.MEMORY, ElvynRoute.LIBRARY)) {
                                        val selected = route == dest
                                        val tint = if (selected) Elvyn.Accent else Elvyn.TertiaryReadable
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 52.dp)
                                                .clip(RoundedCornerShape(Elvyn.CornerSmall))
                                                .background(if (selected) Elvyn.AccentWash else Color.Transparent)
                                                .clickable(role = Role.Tab) { route = dest }
                                                .padding(vertical = 6.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            GlyphIcon(dest.glyph, tint, size = 20.dp)
                                            Text(dest.label, style = MaterialTheme.typography.labelMedium, color = tint)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
