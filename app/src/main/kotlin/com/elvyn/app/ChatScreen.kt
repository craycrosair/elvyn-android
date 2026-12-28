package com.elvyn.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elvyn.core.common.ApprovalStatus
import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.Conversation
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.InstalledModel
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.MessageStatus
import com.elvyn.core.common.ModelCatalogEntry
import com.elvyn.core.common.ModelFit
import com.elvyn.core.common.WorkMode
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.Glyph
import com.elvyn.core.designsystem.GlyphIcon
import com.elvyn.core.designsystem.Panel
import com.elvyn.core.designsystem.Pill
import com.elvyn.core.designsystem.PrimaryAction
import com.elvyn.core.designsystem.QuietAction
import com.elvyn.core.designsystem.StatusDot
import com.elvyn.core.designsystem.mascot.ElvynMascot
import com.elvyn.core.designsystem.rimLight
import com.elvyn.core.inference.InferenceState
import com.elvyn.core.models.ModeModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: ElvynUiState,
    animateMascot: Boolean,
    hasDirtyStreamingFrame: () -> Boolean,
    peekStreamingFrame: () -> Pair<String, String>,
    drainStreamingFrame: () -> Pair<String, String>,
    onDraftChanged: (String) -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onRegenerate: () -> Unit,
    onNewConversation: () -> Unit,
    onSelectConversation: (String) -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onArchiveConversation: (String, Boolean) -> Unit,
    onToggleShowArchived: () -> Unit,
    onDeleteConversation: (String) -> Unit,
    onForkMessage: (String) -> Unit,
    onSearchMessages: (String) -> Unit,
    onGetSearchByMeaning: () -> Unit,
    onImportDocument: (Uri) -> Unit,
    onStartListening: () -> Unit,
    onFinishListening: () -> Unit,
    onMicrophoneRefused: () -> Unit,
    onToggleReadAloud: (ChatMessage) -> Unit,
    mayAddPhoto: () -> Boolean,
    onAddPhoto: (uri: Uri, fromCamera: Boolean) -> Unit,
    onOfferedOpened: (OfferedAction) -> Unit,
    onNoAppForOffered: () -> Unit,
    onDismissOffered: () -> Unit,
    nightModels: () -> List<InstalledModel>,
    onLeaveForTonight: (String, InstalledModel, Boolean) -> Unit,
    onCancelNightQuestion: (String) -> Unit,
    onRemovePhoto: (String) -> Unit,
    loadPhoto: suspend (String) -> ByteArray?,
    onDownloadPhotoReader: (Sight.NeedsReader) -> Unit,
    onDismissPhotoReader: () -> Unit,
    onLoadModel: (InstalledModel, GenerationSettings?) -> Unit,
    onUnloadModel: () -> Unit,
    onChooseMode: (WorkMode?) -> Unit,
    onDownloadCatalog: (ModelCatalogEntry) -> Unit,
    onDismissModeDownload: () -> Unit,
    onSelectProject: (String?) -> Unit,
    onNavigate: (String) -> Unit,
) {
    val input = state.composerDraft
    var showHistorySheet by remember { mutableStateOf(false) }
    var showNightDialog by remember { mutableStateOf(false) }
    var showMeaningDialog by remember { mutableStateOf(false) }
    var showModelSheet by remember { mutableStateOf(false) }
    var showProjectSheet by remember { mutableStateOf(false) }
    var showModeSheet by remember { mutableStateOf(false) }
    var renamingConvId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deletingConv by remember { mutableStateOf<Conversation?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var liveStreamingAnswer by remember { mutableStateOf("") }
    var liveStreamingThinking by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { given -> if (given) onStartListening() else onMicrophoneRefused() }
    var showAttachMenu by remember { mutableStateOf(false) }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { onAddPhoto(it, false) } }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        if (taken) onAddPhoto(Photos.cameraUri(context), true) else Photos.deleteCameraPicture(context)
    }

    val isStreamingHere = state.isGenerating &&
        (state.streamingConversationId == null || state.streamingConversationId == state.activeConversationId)

    // Frame-synchronized streaming drain: adapts automatically to 60/90/120 Hz with no fixed timer lag.
    // Peek once immediately on entry so returning to Chat mid-stream renders accumulated text without waiting.
    LaunchedEffect(state.isGenerating) {
        if (!state.isGenerating) {
            liveStreamingAnswer = ""
            liveStreamingThinking = ""
            return@LaunchedEffect
        }
        val (initialAns, initialThink) = peekStreamingFrame()
        if (initialAns.isNotEmpty() || initialThink.isNotEmpty()) {
            liveStreamingAnswer = initialAns
            liveStreamingThinking = initialThink
        }
        while (true) {
            withFrameNanos {
                if (hasDirtyStreamingFrame()) {
                    val (ans, think) = drainStreamingFrame()
                    liveStreamingAnswer = ans
                    liveStreamingThinking = think
                }
            }
        }
    }

    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportDocument(uri)
    }

    val activeProject = remember(state.projects, state.activeProjectId) {
        state.projects.find { it.id == state.activeProjectId }
    }
    val loadedDisplayName = remember(state.installedModels, state.loadedModel) {
        val loaded = state.loadedModel ?: return@remember null
        state.installedModels.find { it.id == loaded.modelId }?.displayName ?: loaded.modelId
    }
    val pendingAprCount = remember(state.approvals) {
        state.approvals.count { it.status == ApprovalStatus.PENDING }
    }

    val nearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount == 0 || last >= info.totalItemsCount - 3
        }
    }
    val followsReply by rememberFollowsReply(listState)
    var wasStreamingHere by remember { mutableStateOf(false) }
    LaunchedEffect(liveStreamingAnswer, liveStreamingThinking) {
        if (isStreamingHere && followsReply) listState.scrollToEnd()
    }
    LaunchedEffect(state.messages.size, isStreamingHere) {
        val justFinished = wasStreamingHere && !isStreamingHere
        wasStreamingHere = isStreamingHere
        if (justFinished) {
            // The finished message takes the place of the live one. Stay where the reader is.
            if (followsReply) listState.scrollToEnd()
        } else if (state.messages.isNotEmpty() && nearBottom) {
            val targetIdx = ((state.messages.size + if (isStreamingHere) 1 else 0) - 1).coerceAtLeast(0)
            listState.animateScrollToItem(targetIdx)
        }
    }

    // Screen readers hear when a reply is there, and what it says.
    var announcement by remember { mutableStateOf("") }
    LaunchedEffect(state.isGenerating) {
        val reply = state.messages.lastOrNull()?.takeIf { it.role == MessageRole.ASSISTANT }?.content.orEmpty()
        announcement = when {
            state.isGenerating -> "Coco is writing."
            announcement.isEmpty() -> ""
            state.readReplies || reply.isEmpty() -> "Coco has finished."
            else -> "Coco says: " + SpokenText.plain(reply)
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = Elvyn.Gutter)) {
        if (announcement.isNotEmpty()) {
            Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = announcement })
        }

        // Compact header with subtle 28 dp mascot badge instead of dominant hero
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ElvynMascot(
                    mood = state.mood,
                    size = 28.dp,
                    animate = animateMascot,
                )
                Column {
                    Text("Coco", style = MaterialTheme.typography.titleLarge, color = Elvyn.Text, maxLines = 1)
                    StatusDot(
                        color = when {
                            state.errorBanner != null || state.inferenceState == InferenceState.ERROR -> Elvyn.Danger
                            state.inferenceState in setOf(
                                InferenceState.LOADING,
                                InferenceState.RESTORING,
                                InferenceState.PREFILLING,
                                InferenceState.UNLOADING,
                                InferenceState.EVICTED_BY_SYSTEM,
                            ) -> Elvyn.Warning
                            state.loadedModel != null -> Elvyn.Good
                            else -> Elvyn.Warning
                        },
                        label = when (state.inferenceState) {
                            InferenceState.LOADING -> "Loading model…"
                            InferenceState.RESTORING -> "Restoring model…"
                            InferenceState.PREFILLING -> "Prefilling prompt…"
                            InferenceState.GENERATING -> "Generating locally"
                            InferenceState.UNLOADING -> "Unloading model…"
                            InferenceState.EVICTED_BY_SYSTEM -> "Reclaimed by Android"
                            InferenceState.BACKGROUND_RESIDENT -> "Resident (background)"
                            InferenceState.READY_RESIDENT -> if (state.strictOfflineMode) "Resident • Offline" else "Resident • Downloads open"
                            InferenceState.ERROR -> "Runtime error"
                            InferenceState.UNLOADED -> if (state.strictOfflineMode) "Unloaded • Offline" else "Unloaded"
                        },
                    )
                }
            }
            Row {
                HeaderIconButton(Glyph.SEARCH, "History and search") { showHistorySheet = true }
                HeaderIconButton(Glyph.PLUS, "New conversation") { onNewConversation() }
                HeaderIconButton(
                    glyph = Glyph.SHIELD,
                    description = "Agent and approvals",
                    badgeDot = pendingAprCount > 0,
                ) { onNavigate("AGENT") }
                HeaderIconButton(Glyph.SETTINGS, "Settings and diagnostics") { onNavigate("SETTINGS") }
            }
        }

        // Interactive Model + Workspace context selector strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ContextChip(
                glyph = Glyph.CHAT,
                label = state.activeMode?.let { "${it.label} mode" } ?: "No mode",
                tint = if (state.activeMode != null) Elvyn.Accent else Elvyn.Dim,
                onClick = { showModeSheet = true },
            )
            ContextChip(
                glyph = Glyph.CHIP,
                label = when {
                    loadedDisplayName != null ->
                        "$loadedDisplayName • ${state.loadedModel?.kvCacheType ?: "F16"} • ${state.loadedModel?.contextLength ?: 4096} ctx"
                    state.inferenceState == InferenceState.EVICTED_BY_SYSTEM ->
                        "Evicted • Tap to reload"
                    state.inferenceState == InferenceState.LOADING || state.inferenceState == InferenceState.RESTORING ->
                        "Loading model…"
                    state.installedModels.isNotEmpty() ->
                        "Select model (${state.installedModels.size} installed)"
                    else ->
                        "No model • Tap to add"
                },
                tint = when {
                    loadedDisplayName != null -> Elvyn.Good
                    state.inferenceState == InferenceState.ERROR -> Elvyn.Danger
                    else -> Elvyn.Warning
                },
                onClick = { showModelSheet = true },
            )
            ContextChip(
                glyph = Glyph.FILES,
                label = activeProject?.name ?: "Global",
                tint = if (activeProject != null) Elvyn.Accent else Elvyn.Dim,
                onClick = { showProjectSheet = true },
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.messages.isEmpty() && !state.isGenerating) {
                item(key = "empty_workspace") {
                    EmptyChatWorkspace(
                        loadedModelName = loadedDisplayName,
                        installedCount = state.installedModels.size,
                        activeProjectName = activeProject?.name,
                        mode = state.activeMode,
                        modeModel = state.activeMode?.let(state::modelFor),
                        fitOf = { state.fitOf(it.memoryBytes, it.recommendedContextLength) },
                        onChooseMode = onChooseMode,
                        downloadRunning = state.transfer != null,
                        onDownloadCatalog = onDownloadCatalog,
                        onOpenModels = { showModelSheet = true },
                        onOpenLibrary = { onNavigate("LIBRARY") },
                        onSelectPrompt = { prompt -> onSend(prompt) },
                    )
                }
            } else {
                val visibleMessages = if (isStreamingHere && state.streamingPlaceholderMessageId != null) {
                    state.messages.filterNot { it.id == state.streamingPlaceholderMessageId }
                } else {
                    state.messages
                }
                items(
                    items = visibleMessages,
                    key = { it.id },
                    contentType = { it.role.name },
                ) { msg ->
                    ChatMessageItem(
                        message = msg,
                        modelNameLookup = { id ->
                            id?.let { mId -> state.installedModels.find { it.id == mId }?.displayName ?: mId }
                        },
                        loadPhoto = loadPhoto,
                        isSpoken = state.spokenMessageId == msg.id,
                        onReadAloud = { onToggleReadAloud(msg) },
                        onCopy = { copyText(context, msg.content) },
                        onFork = { onForkMessage(msg.id) },
                    )
                    if (msg.id in state.nightQuestions) NightNote(onCancel = { onCancelNightQuestion(msg.id) })
                }
            }

            val transfer = state.transfer
            if (transfer != null && state.activeMode?.let(state::modelFor) is ModeModel.NeedsDownload) {
                item(key = "mode_download") {
                    val percent = transfer.progress?.takeIf { it.totalBytes > 0 }?.let { " • ${it.bytesTransferred * 100 / it.totalBytes}%" }.orEmpty()
                    Text(
                        "${transfer.label}$percent. You can cancel it in Library.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.Dim,
                    )
                }
            }

            val loadingMode = state.loadingMode
            if (loadingMode != null) {
                item(key = "loading_mode") {
                    Panel(fill = Elvyn.Surface) {
                        Pill("LOADING MODEL", color = Elvyn.Warning)
                        Text(
                            "Loading the model for ${loadingMode.label} mode. Your reply starts after that.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Elvyn.Dim,
                        )
                    }
                }
            }

            if (isStreamingHere) {
                item(key = "streaming", contentType = "streaming") {
                    Panel(fill = Elvyn.Surface) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Pill(
                                text = if (state.inferenceState == InferenceState.PREFILLING) "PREFILLING PROMPT" else "GENERATING",
                                color = Elvyn.Warning,
                            )
                            if (loadedDisplayName != null) {
                                Text(loadedDisplayName, style = MaterialTheme.typography.labelMedium, color = Elvyn.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (liveStreamingThinking.isNotBlank()) {
                            Text(
                                "Thinking: $liveStreamingThinking",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Elvyn.Mono, fontSize = 12.sp),
                                color = Elvyn.Dim,
                            )
                        }
                        if (liveStreamingAnswer.isNotEmpty()) {
                            ElvynMarkdownContent(
                                content = liveStreamingAnswer,
                                onCopyCode = { code -> copyText(context, code) },
                                streaming = true,
                            )
                        } else {
                            Text(
                                if (state.inferenceState == InferenceState.PREFILLING) "Evaluating prompt on local CPU…" else "Decoding response tokens…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Elvyn.Dim,
                            )
                        }
                    }
                }
            }
        }

        state.offered?.takeIf { it.chat == state.activeConversationId }?.let { offer ->
            OfferedActionCard(offer.action, onOpened = { onOfferedOpened(offer) }, onNoApp = onNoAppForOffered, onDismiss = onDismissOffered)
        }
        DraftPhotoRow(state.draftPhotos, onRemovePhoto)

        // Clean multi-line ChatGPT/Claude-inspired composer using readable natural typography
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 8.dp)
                .heightIn(min = 54.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Elvyn.Surface)
                .rimLight(RoundedCornerShape(22.dp), strength = 0.75f)
                .padding(horizontal = 4.dp, vertical = 3.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(
                Modifier
                    .minimumInteractiveComponentSize()
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Elvyn.SurfaceHigh)
                    .clickable(role = Role.Button) { showAttachMenu = true }
                    .semantics { contentDescription = "Attach a photo or document" },
                contentAlignment = Alignment.Center,
            ) {
                GlyphIcon(Glyph.PLUS, Elvyn.Accent, size = 18.dp)
                DropdownMenu(expanded = showAttachMenu, onDismissRequest = { showAttachMenu = false }, containerColor = Elvyn.SurfaceHigh) {
                    AttachItem("Photo") {
                        showAttachMenu = false
                        if (mayAddPhoto()) photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                    if (remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }) {
                        AttachItem("Take a photo") {
                            showAttachMenu = false
                            if (mayAddPhoto()) {
                                try {
                                    camera.launch(Photos.cameraUri(context))
                                } catch (_: ActivityNotFoundException) {
                                    Toast.makeText(context, "No camera app found.", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    if (input.isNotBlank() && state.installedModels.isNotEmpty()) {
                        AttachItem("Answer tonight") {
                            showAttachMenu = false
                            showNightDialog = true
                        }
                    }
                    AttachItem("Document") {
                        showAttachMenu = false
                        docPicker.launch(arrayOf("*/*"))
                    }
                }
            }
            Box(Modifier.weight(1f).align(Alignment.CenterVertically).padding(horizontal = 4.dp, vertical = 6.dp)) {
                val hearing = state.hearing
                if (hearing != null) {
                    Text(
                        listOf(input.trim(), hearing.text.ifEmpty { "Listening…" }).filter { it.isNotEmpty() }.joinToString(" ").takeLast(200), // the newest words
                        style = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
                        color = Elvyn.Accent,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                } else {
                    if (input.isEmpty()) {
                        Text(
                            if (state.loadedModel != null || state.activeMode != null) "Message Coco…" else "Write a note or load a model to chat…",
                            style = TextStyle(fontSize = 15.sp, lineHeight = 20.sp),
                            color = Elvyn.TertiaryReadable,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = input,
                        onValueChange = onDraftChanged,
                        maxLines = 5,
                        enabled = !state.isGenerating && state.loadingMode == null,
                        textStyle = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, color = Elvyn.Text),
                        cursorBrush = SolidColor(Elvyn.Accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = {
                            if (input.isNotBlank() || state.draftPhotos.isNotEmpty()) onSend(input)
                        }),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Message for Coco" },
                    )
                }
            }
            if (!state.isGenerating && state.loadingMode == null && state.messages.any { it.role == MessageRole.USER }) {
                Box(
                    Modifier
                        .minimumInteractiveComponentSize()
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Elvyn.SurfaceHigh)
                        .clickable(role = Role.Button, onClick = onRegenerate)
                        .semantics { contentDescription = "Regenerate last reply" },
                    contentAlignment = Alignment.Center,
                ) {
                    GlyphIcon(Glyph.RETRY, Elvyn.Accent, size = 18.dp)
                }
            }
            val canSend = (input.isNotBlank() || state.draftPhotos.isNotEmpty()) && !state.isGenerating && state.loadingMode == null
            val listening = state.hearing != null
            val mayListen = state.voiceInputAvailable && input.isBlank() && !state.isGenerating && state.loadingMode == null
            if (listening || mayListen) {
                Box(
                    Modifier
                        .minimumInteractiveComponentSize()
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(if (listening) Elvyn.Brand else Elvyn.SurfaceHigh)
                        .clickable(role = Role.Button) {
                            when {
                                listening -> onFinishListening()
                                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> onStartListening()
                                else -> microphone.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                        .semantics { contentDescription = if (listening) "Stop listening" else "Speak your message" },
                    contentAlignment = Alignment.Center,
                ) {
                    GlyphIcon(if (listening) Glyph.CHECK else Glyph.MIC, if (listening) Elvyn.OnAccent else Elvyn.Accent, size = 18.dp)
                }
            }
            if (!listening && (canSend || !mayListen)) {
                Box(
                    Modifier
                        .minimumInteractiveComponentSize()
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                state.isGenerating -> Elvyn.Danger.copy(alpha = 0.22f)
                                canSend -> Elvyn.Brand
                                else -> Elvyn.SurfaceHigh
                            },
                        )
                        .clickable(enabled = state.isGenerating || canSend, role = Role.Button) {
                            if (state.isGenerating) onStop()
                            else onSend(input)
                        }
                        .semantics { contentDescription = if (state.isGenerating) "Stop generation" else "Send message" },
                    contentAlignment = Alignment.Center,
                ) {
                    GlyphIcon(
                        glyph = if (state.isGenerating) Glyph.STOP else Glyph.SEND,
                        color = when {
                            state.isGenerating -> Elvyn.Danger
                            canSend -> Elvyn.OnAccent
                            else -> Elvyn.Faint
                        },
                        size = 18.dp,
                    )
                }
            }
        }
    }

    if (showHistorySheet) {
        // Chats and projects may have changed since the words were typed.
        LaunchedEffect(state.activeProjectId) { if (searchQuery.isNotBlank()) onSearchMessages(searchQuery) }
        ModalBottomSheet(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showHistorySheet = false },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Elvyn.Gutter, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Conversations & Search", style = MaterialTheme.typography.titleLarge, color = Elvyn.Text)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QuietAction(
                            if (state.showArchivedConversations) "Hide archived" else "Archived",
                            onClick = onToggleShowArchived,
                        )
                        QuietAction("New", onClick = { onNewConversation(); showHistorySheet = false })
                    }
                }
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it; onSearchMessages(it) },
                    label = { Text("Search messages") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (searchQuery.isNotBlank()) {
                        if (state.searchResults.isEmpty() && state.similarResults.isEmpty()) {
                            item {
                                Text("No messages match \"$searchQuery\".", style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                            }
                        }
                        items(state.searchResults + state.similarResults, key = { "srch_${it.message.id}" }) { hit ->
                            val m = hit.message
                            Panel(
                                onClick = { onSelectConversation(m.conversationId); showHistorySheet = false },
                                padding = PaddingValues(12.dp),
                                fill = Elvyn.SurfaceHigh,
                            ) {
                                Text("${m.role.name}: ${m.content.take(120)}", style = MaterialTheme.typography.bodyMedium)
                                if (hit in state.similarResults) Text("Similar meaning", style = MaterialTheme.typography.labelMedium, color = Elvyn.Accent)
                                if (state.activeProjectId == null) {
                                    Text(
                                        hit.projectName?.let { "Project: $it" } ?: "Global",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Elvyn.TertiaryReadable,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (!state.findsMeaning) {
                            item(key = "find_meaning") {
                                QuietAction("Also find what I mean", onClick = { showMeaningDialog = true }, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    } else {
                        if (state.conversations.isEmpty()) {
                            item {
                                Text("No conversations in this scope yet.", style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                            }
                        }
                        items(state.conversations, key = { "conv_${it.id}" }) { c ->
                            val isSelected = c.id == state.activeConversationId
                            Panel(
                                onClick = { onSelectConversation(c.id); showHistorySheet = false },
                                padding = PaddingValues(12.dp),
                                fill = if (isSelected) Elvyn.SurfaceHigh else Elvyn.Background,
                            ) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(c.title, style = MaterialTheme.typography.titleMedium, color = Elvyn.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            if (c.projectId != null) "Project scoped" else "Global",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Elvyn.TertiaryReadable,
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (isSelected) Pill("ACTIVE", color = Elvyn.Accent)
                                        if (c.archived) Pill("ARCHIVED", color = Elvyn.Warning)
                                        Box(
                                            Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { renamingConvId = c.id; renameText = c.title }
                                                .padding(6.dp)
                                                .semantics { contentDescription = "Rename conversation" },
                                        ) {
                                            Text("Rename", style = MaterialTheme.typography.labelMedium, color = Elvyn.Accent)
                                        }
                                        Box(
                                            Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { onArchiveConversation(c.id, !c.archived) }
                                                .padding(6.dp)
                                                .semantics { contentDescription = if (c.archived) "Restore conversation" else "Archive conversation" },
                                        ) {
                                            Text(if (c.archived) "Unarchive" else "Archive", style = MaterialTheme.typography.labelMedium, color = Elvyn.Dim)
                                        }
                                        Box(
                                            Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { deletingConv = c }
                                                .padding(6.dp)
                                                .semantics { contentDescription = "Delete conversation" },
                                        ) {
                                            GlyphIcon(Glyph.TRASH, Elvyn.Danger, size = 16.dp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.size(16.dp))
            }
        }
    }

    if (showModelSheet) {
        ModalBottomSheet(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showModelSheet = false },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Elvyn.Gutter, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Local Models", style = MaterialTheme.typography.titleLarge, color = Elvyn.Text)
                if (state.installedModels.isEmpty()) {
                    Text(
                        "No local GGUF model installed yet. Download a verified model or import one from phone storage.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.Dim,
                    )
                } else {
                    for (mdl in state.installedModels) {
                        val isLoaded = state.loadedModel?.modelId == mdl.id
                        Panel(fill = if (isLoaded) Elvyn.SurfaceHigh else Elvyn.Background, padding = PaddingValues(12.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(mdl.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${mdl.metadata?.architecture ?: "?"} • ${mdl.fileSizeBytes / (1024 * 1024)} MiB",
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = Elvyn.Mono),
                                        color = Elvyn.Dim,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                if (isLoaded) {
                                    QuietAction("Unload", onClick = { onUnloadModel(); showModelSheet = false })
                                } else {
                                    PrimaryAction("Load", onClick = { onLoadModel(mdl, null); showModelSheet = false })
                                }
                            }
                        }
                    }
                }
                QuietAction("Open full Model Library", onClick = { showModelSheet = false; onNavigate("LIBRARY") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.size(16.dp))
            }
        }
    }

    if (showModeSheet) {
        ModalBottomSheet(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showModeSheet = false },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Elvyn.Gutter, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Mode", style = MaterialTheme.typography.titleLarge, color = Elvyn.Text)
                Text(
                    if (state.messages.isEmpty()) {
                        "Each mode answers with its own model."
                    } else {
                        "This chat keeps its mode. Picking another one starts a new chat."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Elvyn.Dim,
                )
                for (mode in listOf<WorkMode?>(null) + WorkMode.entries) {
                    val active = mode == state.activeMode
                    Panel(
                        onClick = {
                            if (!active) onChooseMode(mode)
                            showModeSheet = false
                        },
                        fill = if (active) Elvyn.SurfaceHigh else Elvyn.Background,
                        padding = PaddingValues(12.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(mode?.label ?: "No mode", style = MaterialTheme.typography.titleMedium, color = Elvyn.Text)
                                Text(
                                    mode?.summary ?: "Uses whichever model is loaded",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Elvyn.Dim,
                                )
                                if (mode != null) {
                                    Text(
                                        modeModelLine(state.modelFor(mode)),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Elvyn.TertiaryReadable,
                                    )
                                }
                            }
                            if (active) Pill("ACTIVE", color = Elvyn.Good)
                        }
                    }
                }
                QuietAction(
                    "Change a mode's model in Library",
                    onClick = { showModeSheet = false; onNavigate("LIBRARY") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.size(16.dp))
            }
        }
    }

    if (showNightDialog) {
        NightDialog(
            models = remember { nightModels() },
            documents = state.documents.size,
            onConfirm = { model, readAll -> onLeaveForTonight(input, model, readAll) },
            onDismiss = { showNightDialog = false },
        )
    }

    if (showMeaningDialog) SearchByMeaningDialog(onConfirm = onGetSearchByMeaning, onDismiss = { showMeaningDialog = false })

    state.photoReaderRequest?.let { wanted ->
        PhotoReaderDialog(wanted, onConfirm = { onDownloadPhotoReader(wanted) }, onDismiss = onDismissPhotoReader)
    }

    state.modeDownloadRequest?.let { entry ->
        ModelDownloadDialog(
            entry = entry,
            fit = state.fitOf(entry.memoryBytes, entry.recommendedContextLength),
            reason = "This chat's mode needs a model that isn't on this phone yet. Your message is kept.",
            onConfirm = { onDownloadCatalog(entry); onDismissModeDownload() },
            onDismiss = onDismissModeDownload,
        )
    }

    if (showProjectSheet) {
        ModalBottomSheet(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showProjectSheet = false },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Elvyn.Gutter, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Switch Workspace", style = MaterialTheme.typography.titleLarge, color = Elvyn.Text)
                Panel(
                    onClick = { onSelectProject(null); showProjectSheet = false },
                    fill = if (state.activeProjectId == null) Elvyn.SurfaceHigh else Elvyn.Background,
                    padding = PaddingValues(12.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Global workspace", style = MaterialTheme.typography.titleMedium)
                        if (state.activeProjectId == null) Pill("ACTIVE", color = Elvyn.Good)
                    }
                }
                for (proj in state.projects) {
                    val active = proj.id == state.activeProjectId
                    Panel(
                        onClick = { onSelectProject(proj.id); showProjectSheet = false },
                        fill = if (active) Elvyn.SurfaceHigh else Elvyn.Background,
                        padding = PaddingValues(12.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(proj.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            if (active) Pill("ACTIVE", color = Elvyn.Good)
                        }
                    }
                }
                QuietAction("Manage Projects", onClick = { showProjectSheet = false; onNavigate("PROJECTS") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.size(16.dp))
            }
        }
    }

    deletingConv?.let { conv ->
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { deletingConv = null },
            title = { Text("Delete this chat?", color = Elvyn.Text) },
            text = {
                Text(
                    "\"${conv.title}\" and all its messages are deleted from this phone. This cannot be undone. Memories saved from it stay.",
                    color = Elvyn.Dim,
                )
            },
            confirmButton = {
                TextButton(onClick = { onDeleteConversation(conv.id); deletingConv = null }) { Text("Delete", color = Elvyn.Danger) }
            },
            dismissButton = { TextButton(onClick = { deletingConv = null }) { Text("Keep", color = Elvyn.Dim) } },
        )
    }

    if (renamingConvId != null) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { renamingConvId = null },
            title = { Text("Rename conversation", color = Elvyn.Text) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = renameText.isNotBlank(),
                    onClick = {
                        onRenameConversation(renamingConvId!!, renameText)
                        renamingConvId = null
                    },
                ) { Text("Save", color = Elvyn.Accent) }
            },
            dismissButton = {
                TextButton(onClick = { renamingConvId = null }) { Text("Cancel", color = Elvyn.Dim) }
            },
        )
    }
}

/**
 * Keeps the end of a growing reply in view, until the user drags the list to read something else. Coming back to the
 * end follows again. Without this a long reply kept growing below the edge of the screen.
 */
@Composable
private fun rememberFollowsReply(listState: LazyListState): MutableState<Boolean> {
    val follows = remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) follows.value = false }
    }
    LaunchedEffect(listState) {
        snapshotFlow { !listState.isScrollInProgress && !listState.canScrollForward }.collect { atEnd -> if (atEnd) follows.value = true }
    }
    return follows
}

private suspend fun LazyListState.scrollToEnd() {
    val count = layoutInfo.totalItemsCount
    if (count > 0) scrollToItem(count - 1, scrollOffset = Int.MAX_VALUE / 2)
}

@Composable
private fun ContextChip(
    glyph: Glyph,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .background(Elvyn.Surface)
            .rimLight(CircleShape, strength = 0.55f)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        GlyphIcon(glyph, tint, size = 14.dp)
        Text(label, style = MaterialTheme.typography.labelMedium, color = Elvyn.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun EmptyChatWorkspace(
    loadedModelName: String?,
    installedCount: Int,
    activeProjectName: String?,
    mode: WorkMode?,
    modeModel: ModeModel?,
    fitOf: (ModelCatalogEntry) -> ModelFit?,
    onChooseMode: (WorkMode?) -> Unit,
    downloadRunning: Boolean,
    onDownloadCatalog: (ModelCatalogEntry) -> Unit,
    onOpenModels: () -> Unit,
    onOpenLibrary: () -> Unit,
    onSelectPrompt: (String) -> Unit,
) {
    val starters = listOf(
        "Summarize the key principles of offline-first SQLCipher storage.",
        "Remember I prefer concise Kotlin examples with clear tests.",
        "Give a 3-point plan to structure my active project cleanly.",
    )
    var confirmDownload by remember { mutableStateOf<ModelCatalogEntry?>(null) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = if (mode != null) "${mode.label} mode"
                else if (loadedModelName != null) "Ready on $loadedModelName"
                else if (activeProjectName != null) "Workspace: $activeProjectName"
                else "Local encrypted workspace",
                style = MaterialTheme.typography.headlineSmall,
                color = Elvyn.Text,
            )
            Text(
                text = if (modeModel != null) {
                    modeModelLine(modeModel)
                } else if (loadedModelName != null) {
                    "Conversations, indexed docs, and 8-layer memory run locally and survive model switches."
                } else {
                    "No model is currently loaded in RAM. Pick or import a GGUF file in Library to generate replies offline."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Elvyn.Dim,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in WorkMode.entries) {
                FilterChip(
                    selected = option == mode,
                    onClick = { onChooseMode(option.takeIf { it != mode }) },
                    label = { Text(option.label) },
                )
            }
        }

        if (modeModel is ModeModel.NeedsDownload) {
            if (!downloadRunning) {
                PrimaryAction(
                    "Download ${modeModel.entry.displayName}",
                    onClick = { confirmDownload = modeModel.entry },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else if (modeModel == null && loadedModelName == null) {
            if (installedCount > 0) {
                PrimaryAction("Load an installed model ($installedCount)", onClick = onOpenModels, modifier = Modifier.fillMaxWidth())
            } else {
                PrimaryAction("Choose or import a GGUF model", onClick = onOpenLibrary, modifier = Modifier.fillMaxWidth())
            }
        }

        Text("SUGGESTED PROMPTS", style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
        for (prompt in starters) {
            Panel(
                onClick = { onSelectPrompt(prompt) },
                padding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                fill = Elvyn.Surface,
            ) {
                Text(prompt, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Text)
            }
        }
    }

    confirmDownload?.let { entry ->
        ModelDownloadDialog(
            entry = entry,
            fit = fitOf(entry),
            onConfirm = { onDownloadCatalog(entry); confirmDownload = null },
            onDismiss = { confirmDownload = null },
        )
    }
}

/** What a mode answers with, in one line. Sizes come from the catalog; nothing here claims a measured speed. */
internal fun modeModelLine(target: ModeModel): String = when (target) {
    is ModeModel.Installed ->
        if (target.isLoaded) "${target.model.displayName} is loaded"
        else "${target.model.displayName}, loads when you send a message"
    is ModeModel.NeedsDownload ->
        "${target.entry.displayName}, needs a ${target.entry.expectedSizeBytes / (1024 * 1024)} MiB download"
}

@Composable
private fun HeaderIconButton(
    glyph: Glyph,
    description: String,
    badgeDot: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .minimumInteractiveComponentSize()
            .size(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Elvyn.Surface)
            .rimLight(RoundedCornerShape(12.dp), strength = 0.6f)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        GlyphIcon(glyph, Elvyn.Accent, size = 18.dp)
        if (badgeDot) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(Elvyn.Warning),
            )
        }
    }
}

@Composable
private fun AttachItem(label: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label, color = Elvyn.Text) }, onClick = onClick)
}

@Composable
private fun ChatMessageItem(
    message: ChatMessage,
    modelNameLookup: (String?) -> String?,
    loadPhoto: suspend (String) -> ByteArray?,
    isSpoken: Boolean,
    onReadAloud: () -> Unit,
    onCopy: () -> Unit,
    onFork: () -> Unit,
) {
    var showThinking by remember(message.id) { mutableStateOf(false) }
    val context = LocalContext.current
    val isUser = message.role == MessageRole.USER

    if (isUser) {
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            Column(
                modifier = Modifier
                    .padding(start = 44.dp)
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 6.dp))
                    .background(Elvyn.SurfaceHigh)
                    .rimLight(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 6.dp), strength = 0.65f)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                message.photoIds.forEachIndexed { index, id -> MessagePhoto(id, index + 1, loadPhoto) }
                Text(message.content, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = Elvyn.Text)
                if (message.memoryReceipts.isNotEmpty()) {
                    Text(
                        "Saved memory: " + message.memoryReceipts.joinToString(", ") { it.status },
                        style = MaterialTheme.typography.labelMedium,
                        color = Elvyn.Good,
                    )
                }
            }
            Row {
                MessageActionIcon(Glyph.COPY, "Copy message", onCopy)
                MessageActionIcon(Glyph.BRANCH, "Branch conversation here", onFork)
            }
        }
    } else {
        Panel(
            fill = Elvyn.Surface,
            padding = PaddingValues(14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    Text("Coco", style = MaterialTheme.typography.titleMedium, color = Elvyn.Accent)
                    val mName = modelNameLookup(message.modelId)
                    if (mName != null) {
                        Text(mName, style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (message.status != MessageStatus.COMPLETE) {
                        Pill(message.status.name, color = if (message.status == MessageStatus.ERROR) Elvyn.Danger else Elvyn.Warning)
                    }
                }
                Row {
                    MessageActionIcon(if (isSpoken) Glyph.STOP else Glyph.SPEAKER, if (isSpoken) "Stop reading aloud" else "Read aloud", onReadAloud)
                    MessageActionIcon(Glyph.COPY, "Copy message", onCopy)
                    MessageActionIcon(Glyph.BRANCH, "Branch conversation here", onFork)
                }
            }

            message.generationDiagnostics?.let { d ->
                if (d.finishReason.name != "MODEL_END_TOKEN" || d.effectiveOutputBudget < d.requestedOutputBudget) {
                    Text(
                        "${d.finishReason.name} · ${d.actualGeneratedTokenCount}/${d.effectiveOutputBudget} output · ${d.promptTokenCount} prompt · ${d.availableContext} context available" +
                            (d.budgetReductionReason?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = Elvyn.Mono),
                        color = Elvyn.TertiaryReadable,
                    )
                }
            }

            if (!message.thinkingContent.isNullOrBlank()) {
                Text(
                    if (showThinking) "Hide reasoning" else "Show reasoning",
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showThinking = !showThinking }
                        .padding(vertical = 4.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = Elvyn.Accent,
                )
                if (showThinking) {
                    Text(
                        message.thinkingContent.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Elvyn.Mono, fontSize = 12.sp),
                        color = Elvyn.Dim,
                    )
                }
            }

            ElvynMarkdownContent(
                content = message.content,
                onCopyCode = { code -> copyText(context, code) },
            )

            if (message.citations.isNotEmpty()) {
                Text(
                    "Sources: " + message.citations.joinToString(" | ") {
                        buildString {
                            append(it.documentName)
                            if (it.pageNumber != null) append(" p.${it.pageNumber}")
                            if (!it.sectionTitle.isNullOrBlank()) append(" §${it.sectionTitle}")
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = Elvyn.Accent,
                )
            }

            message.tokenStats?.let { st ->
                val decSpeed = if (st.decodeMs > 0) "%.1f tok/s".format(st.decodeTokPerSec) else "—"
                val preSpeed = if (st.promptEvalMs > 0) "%.1f tok/s".format(st.promptTokPerSec) else "—"
                val reuseNote = if (st.prefixReusedTokens > 0) " (reused ${st.prefixReusedTokens})" else ""
                Text(
                    "in ${st.promptTokens}$reuseNote ($preSpeed) • out ${st.decodeTokens} ($decSpeed) • TTFT ${st.ttftMs} ms • peak ${st.peakRssMb} MiB",
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = Elvyn.Mono, fontSize = 11.sp),
                    color = Elvyn.TertiaryReadable,
                )
            }
        }
    }
}

@Composable
private fun MessageActionIcon(glyph: Glyph, desc: String, onClick: () -> Unit) {
    Box(
        Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(6.dp)
            .semantics { contentDescription = desc },
    ) {
        GlyphIcon(glyph, Elvyn.TertiaryReadable, size = 15.dp)
    }
}

internal fun copyText(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Coco Pocket AI", text))
}
