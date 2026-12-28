package com.elvyn.app

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.StringRes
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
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

enum class ElvynRoute(@param:StringRes val label: Int, val glyph: Glyph) {
    CHAT(R.string.chat, Glyph.CHAT),
    PROJECTS(R.string.projects, Glyph.FILES),
    MEMORY(R.string.memory, Glyph.MEMORY),
    LIBRARY(R.string.library, Glyph.CHIP),
    AGENT(R.string.agent, Glyph.SHIELD),
    SETTINGS(R.string.settings, Glyph.SETTINGS),
    LICENSES(R.string.licences, Glyph.DOC),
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

    private var afterCredential: () -> Unit = {}
    private val credential = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) afterCredential()
    }

    override fun onStart() {
        super.onStart()
        viewModel.appReturned()
    }

    override fun onStop() {
        viewModel.appLeft()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receive(intent)
    }

    /** Opening the app again from the list of recent apps repeats the old intent, which was already used. */
    private fun receive(intent: Intent) {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) SharedInput.from(intent, packageName)?.let(viewModel::receive)
    }

    private fun unlock() {
        val keyguard = getSystemService(KeyguardManager::class.java)
        // Whoever took the phone's own lock away had to know it, and without one ELVYN could never be opened again.
        if (keyguard.isDeviceSecure) confirmOwner(say(R.string.unlock_coco_pocket_ai), viewModel::unlocked) else viewModel.unlocked()
    }

    private fun changeLock(enabled: Boolean) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        when {
            keyguard.isDeviceSecure -> confirmOwner(if (enabled) say(R.string.lock_coco_pocket_ai_from_now_on) else say(R.string.remove_the_lock)) { viewModel.setAppLock(enabled) }
            enabled -> viewModel.showProblem(say(R.string.set_a_screen_lock_in_androids_settings))
            else -> viewModel.setAppLock(false)
        }
    }

    /** Android asks and answers. ELVYN never sees a fingerprint or a PIN. */
    private fun confirmOwner(title: String, then: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 30) {
            BiometricPrompt.Builder(this)
                .setTitle(title)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                .build()
                .authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = then()
                })
        } else {
            afterCredential = then
            @Suppress("DEPRECATION") // the only call that offers the PIN on Android 9
            getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent(title, null)?.let(credential::launch)
        }
    }

    /** The list of recent apps shows a picture of each app. */
    private fun hideFromRecents(hide: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!hide)
        else window.setFlags(if (hide) WindowManager.LayoutParams.FLAG_SECURE else 0, WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) receive(intent)
        setContent {
            val reducedMotion = remember { isReducedMotionEnabled(this) }
            ElvynTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                var route by rememberSaveable { mutableStateOf(ElvynRoute.CHAT) }
                LaunchedEffect(state.appLock) { hideFromRecents(state.appLock) }
                LaunchedEffect(state.chatRequests) { if (state.chatRequests > 0) route = ElvynRoute.CHAT }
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
                val replying = state.isBusy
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
                                Text(say(R.string.the_storage_could_not_be_opened), style = MaterialTheme.typography.titleLarge, color = Elvyn.Danger)
                                Text(state.initError.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                                PrimaryAction(say(R.string.retry), onClick = viewModel::retryInitialization, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    } else if (state.isInitializing || state.onboardingCompleted == null) {
                        // Immediate lightweight dark shell rendered before SQLCipher/Keystore finish off-main-thread.
                        Box(Modifier.fillMaxSize().padding(Elvyn.Gutter), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Coco Pocket AI", style = MaterialTheme.typography.headlineSmall, color = Elvyn.Text)
                                Text(say(R.string.opening_your_chats), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                            }
                        }
                    } else if (state.locked) {
                        LockScreen(onUnlock = ::unlock)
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
                                    modifier = Modifier.weight(1f).semantics { liveRegion = if (isErr) LiveRegionMode.Assertive else LiveRegionMode.Polite },
                                )
                                Text(
                                    say(R.string.dismiss),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(role = Role.Button, onClick = { viewModel.clearBanners() })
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
                                QuietAction(say(R.string.restore), onClick = viewModel::restoreEvictedModel)
                                Text(
                                    "×",
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(role = Role.Button, onClick = viewModel::dismissEvictionNotice)
                                        .semantics { contentDescription = say(R.string.dismiss) }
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
                                        onGoOn = viewModel::goOnWithLast,
                                        onNewConversation = viewModel::newConversation,
                                        onSelectConversation = viewModel::selectConversation,
                                        onRenameConversation = viewModel::renameConversation,
                                        onArchiveConversation = viewModel::archiveConversation,
                                        onToggleShowArchived = viewModel::toggleShowArchivedConversations,
                                        onDeleteConversation = { convId -> viewModel.deleteConversation(convId) },
                                        onForkMessage = viewModel::forkFromMessage,
                                        onSearchMessages = viewModel::searchMessages,
                                        onGetSearchByMeaning = viewModel::getSearchByMeaning,
                                        onImportDocument = viewModel::importDocumentFromUri,
                                        onStartListening = viewModel::startListening,
                                        onFinishListening = viewModel::finishListening,
                                        onMicrophoneRefused = viewModel::microphoneRefused,
                                        onToggleReadAloud = viewModel::toggleReadAloud,
                                        mayAddPhoto = viewModel::mayAddPhoto,
                                        onAddPhoto = viewModel::addPhoto,
                                        onRemovePhoto = viewModel::removeDraftPhoto,
                                        nightModels = viewModel::nightModels,
                                        onLeaveForTonight = viewModel::leaveForTonight,
                                        onCancelNightQuestion = viewModel::cancelNightQuestion,
                                        onOfferedOpened = viewModel::offeredOpened,
                                        onNoAppForOffered = viewModel::noAppForOffered,
                                        onDismissOffered = viewModel::dismissOffered,
                                        loadPhoto = viewModel::loadPhoto,
                                        pictures = viewModel.pictures,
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
                                        animateMascot = !reducedMotion,
                                        onImportGguf = viewModel::importGgufFromUri,
                                        onDownloadCatalog = viewModel::downloadCatalogModel,
                                        onDownloadCustomUrl = viewModel::downloadCustomModelUrl,
                                        onCancelTransfer = viewModel::cancelTransfer,
                                        onResumeTransfer = viewModel::resumeTransfer,
                                        onLoadModel = { mdl, cfg -> viewModel.loadModel(mdl, cfg) },
                                        onPassModelOn = { model, entry -> viewModel.passModelOn(model, entry) { startActivity(Intent.createChooser(it, null)) } },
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
                                        onGetSearchByMeaning = viewModel::getSearchByMeaning,
                                        onRemoveSearchByMeaning = viewModel::removeSearchByMeaning,
                                        pictures = viewModel.pictures,
                                        onGetNaturalVoice = viewModel::getNaturalVoice,
                                        onChooseVoice = viewModel::chooseVoice,
                                        onRemoveNaturalVoice = viewModel::removeNaturalVoice,
                                        onToggleAppLock = ::changeLock,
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
                                                .selectable(selected, role = Role.Tab) { route = dest }
                                                .padding(vertical = 6.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            GlyphIcon(dest.glyph, tint, size = 20.dp)
                                            Text(say(dest.label), style = MaterialTheme.typography.labelMedium, color = tint, textAlign = TextAlign.Center)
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
