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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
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
import com.elvyn.core.designsystem.StatusDot
import com.elvyn.core.designsystem.mascot.CocoFigure
import com.elvyn.core.designsystem.mascot.CocoPose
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
    onGoOn: () -> Unit,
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
    pictures: PictureActions,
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
    LaunchedEffect(liveStreamingAnswer, liveStreamingThinking, state.picture) {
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

    // Whoever asked for a picture wants to see how far it is, also from further up in the chat.
    LaunchedEffect(state.picture != null) {
        if (state.picture != null && isStreamingHere) {
            withFrameNanos {} // the panel has to be in the list first
            listState.scrollToEnd()
        }
    }

    val mood = cocoMood(state, answerStarted = isStreamingHere && liveStreamingAnswer.isNotEmpty())

    // Screen readers hear when a reply is there, and what it says.
    var announcement by remember { mutableStateOf("") }
    LaunchedEffect(state.isGenerating) {
        val reply = state.messages.lastOrNull()?.takeIf { it.role == MessageRole.ASSISTANT }?.content.orEmpty()
        announcement = when {
            state.picture != null -> say(R.string.coco_is_making_your_picture)
            state.isGenerating -> say(R.string.coco_is_writing)
            announcement.isEmpty() -> ""
            state.readReplies || reply.isEmpty() -> say(R.string.coco_has_finished)
            else -> say(R.string.coco_says, SpokenText.plain(reply))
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
                    mood = mood,
                    size = 36.dp,
                    animate = animateMascot,
                    description = moodWords(mood),
                )
                Column {
                    Text(say(R.string.coco), style = MaterialTheme.typography.titleLarge, color = Elvyn.Text, maxLines = 1)
                    StatusDot(
                        color = when {
                            state.picture != null -> Elvyn.Warning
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
                        label = if (state.picture != null) say(R.string.making_a_picture) else when (state.inferenceState) {
                            InferenceState.LOADING -> say(R.string.loading_model)
                            InferenceState.RESTORING -> say(R.string.loading_model_again)
                            InferenceState.PREFILLING -> say(R.string.reading_your_message)
                            InferenceState.GENERATING -> say(R.string.writing_on_this_phone)
                            InferenceState.UNLOADING -> say(R.string.closing_model)
                            InferenceState.EVICTED_BY_SYSTEM -> say(R.string.closed_by_android)
                            InferenceState.BACKGROUND_RESIDENT -> say(R.string.ready)
                            InferenceState.READY_RESIDENT -> if (state.strictOfflineMode) say(R.string.ready_offline) else say(R.string.ready_downloads_allowed)
                            InferenceState.ERROR -> say(R.string.the_model_stopped)
                            InferenceState.UNLOADED -> if (state.strictOfflineMode) say(R.string.no_model_loaded_offline) else say(R.string.no_model_loaded)
                        },
                    )
                }
            }
            Row {
                HeaderIconButton(Glyph.SEARCH, say(R.string.history_and_search)) { showHistorySheet = true }
                HeaderIconButton(Glyph.PLUS, say(R.string.new_conversation)) { onNewConversation() }
                HeaderIconButton(
                    glyph = Glyph.SHIELD,
                    description = say(R.string.agent_and_approvals),
                    badgeDot = pendingAprCount > 0,
                ) { onNavigate("AGENT") }
                HeaderIconButton(Glyph.SETTINGS, say(R.string.settings_and_diagnostics)) { onNavigate("SETTINGS") }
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
                label = state.activeMode?.let { say(R.string.mode, modeName(it)) } ?: say(R.string.no_mode),
                tint = if (state.activeMode != null) Elvyn.Accent else Elvyn.Dim,
                onClick = { showModeSheet = true },
            )
            ContextChip(
                glyph = Glyph.CHIP,
                label = when {
                    loadedDisplayName != null ->
                        loadedDisplayName
                    state.inferenceState == InferenceState.EVICTED_BY_SYSTEM ->
                        say(R.string.closed_by_android_tap_to_load)
                    state.inferenceState == InferenceState.LOADING || state.inferenceState == InferenceState.RESTORING ->
                        say(R.string.loading_model)
                    state.installedModels.isNotEmpty() ->
                        say(R.string.choose_a_model, state.installedModels.size)
                    else ->
                        say(R.string.no_model_tap_to_add)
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
                label = activeProject?.name ?: say(R.string.no_project),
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
                        look = cocoInEmptyChat(state),
                        animateMascot = animateMascot,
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
                            if (msg.isPicture) say(R.string.picture_maker) else id?.let { mId -> state.installedModels.find { it.id == mId }?.displayName ?: mId }
                        },
                        loadPhoto = loadPhoto,
                        pictures = pictures,
                        isSpoken = state.spokenMessageId == msg.id,
                        onReadAloud = { onToggleReadAloud(msg) },
                        onCopy = { copyText(context, msg.content) },
                        onFork = { onForkMessage(msg.id) },
                    )
                    if (msg.id == visibleMessages.last().id && !state.isBusy && ChatTurnPlanner.canGoOn(msg)) {
                        QuietAction(say(R.string.go_on), onClick = onGoOn, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                    if (msg.id in state.nightQuestions) NightNote(onCancel = { onCancelNightQuestion(msg.id) })
                }
            }

            val transfer = state.transfer
            if (transfer != null && state.activeMode?.let(state::modelFor) is ModeModel.NeedsDownload) {
                item(key = "mode_download") {
                    val percent = transfer.progress?.takeIf { it.totalBytes > 0 }?.let { " • ${it.bytesTransferred * 100 / it.totalBytes}%" }.orEmpty()
                    Text(
                        say(R.string.you_can_cancel_it_in_library, transfer.label, percent),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.Dim,
                    )
                }
            }

            val loadingMode = state.loadingMode
            if (loadingMode != null) {
                item(key = "loading_mode") {
                    Panel(fill = Elvyn.Surface) {
                        Pill(say(R.string.loading_model_2), color = Elvyn.Warning)
                        Text(
                            say(R.string.loading_the_model_for_mode_your_reply, modeName(loadingMode)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Elvyn.Dim,
                        )
                    }
                }
            }

            state.reading?.takeIf { it.conversationId == state.activeConversationId }?.let { reading ->
                item(key = "reading") {
                    Panel(fill = Elvyn.Surface) {
                        Pill(say(R.string.reading), color = Elvyn.Warning)
                        Text(
                            say(R.string.reading_your_long_message_part, reading.part, reading.parts),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Elvyn.Dim,
                        )
                    }
                }
            }

            if (isStreamingHere) {
                item(key = "streaming", contentType = "streaming") {
                    val picture = state.picture
                    if (picture != null) PictureProgressPanel(picture) else Panel(fill = Elvyn.Surface) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Pill(
                                text = if (state.inferenceState == InferenceState.PREFILLING) say(R.string.reading) else say(R.string.writing),
                                color = Elvyn.Warning,
                            )
                            if (loadedDisplayName != null) {
                                Text(loadedDisplayName, style = MaterialTheme.typography.labelMedium, color = Elvyn.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (liveStreamingThinking.isNotBlank()) {
                            Text(
                                say(R.string.thinking, liveStreamingThinking),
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
                                if (state.inferenceState == InferenceState.PREFILLING) say(R.string.reading_your_message) else say(R.string.writing_the_first_words),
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
        if (state.pictureMode) PictureModeRow(onEnd = pictures.doNotAsk)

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
                    .semantics { contentDescription = say(R.string.attach_a_photo_or_document) },
                contentAlignment = Alignment.Center,
            ) {
                GlyphIcon(Glyph.PLUS, Elvyn.Accent, size = 18.dp)
                DropdownMenu(expanded = showAttachMenu, onDismissRequest = { showAttachMenu = false }, containerColor = Elvyn.SurfaceHigh) {
                    AttachItem(say(R.string.photo)) {
                        showAttachMenu = false
                        if (mayAddPhoto()) photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                    if (remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }) {
                        AttachItem(say(R.string.take_a_photo)) {
                            showAttachMenu = false
                            if (mayAddPhoto()) {
                                try {
                                    camera.launch(Photos.cameraUri(context))
                                } catch (_: ActivityNotFoundException) {
                                    Toast.makeText(context, say(R.string.no_camera_app_found), Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    AttachItem(say(R.string.make_a_picture)) {
                        showAttachMenu = false
                        pictures.ask()
                    }
                    if (input.isNotBlank() && state.installedModels.isNotEmpty()) {
                        AttachItem(say(R.string.answer_tonight)) {
                            showAttachMenu = false
                            showNightDialog = true
                        }
                    }
                    AttachItem(say(R.string.document)) {
                        showAttachMenu = false
                        docPicker.launch(arrayOf("*/*"))
                    }
                }
            }
            Box(Modifier.weight(1f).align(Alignment.CenterVertically).padding(horizontal = 4.dp, vertical = 6.dp)) {
                val hearing = state.hearing
                if (hearing != null) {
                    Text(
                        listOf(input.trim(), hearing.text.ifEmpty { say(R.string.listening) }).filter { it.isNotEmpty() }.joinToString(" ").takeLast(200), // the newest words
                        style = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
                        color = Elvyn.Accent,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                } else {
                    if (input.isEmpty()) {
                        Text(
                            if (state.pictureMode) say(R.string.describe_the_picture) else if (state.loadedModel != null || state.activeMode != null) say(R.string.message_coco) else say(R.string.write_a_note_or_load_a_model),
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
                        enabled = !state.isBusy,
                        textStyle = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, color = Elvyn.Text),
                        cursorBrush = SolidColor(Elvyn.Accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = {
                            if (input.isNotBlank() || state.draftPhotos.isNotEmpty()) onSend(input)
                        }),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = say(R.string.message_for_coco) },
                    )
                }
            }
            if (!state.isBusy && state.messages.any { it.role == MessageRole.USER }) {
                Box(
                    Modifier
                        .minimumInteractiveComponentSize()
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Elvyn.SurfaceHigh)
                        .clickable(role = Role.Button, onClick = onRegenerate)
                        .semantics { contentDescription = say(R.string.regenerate_last_reply) },
                    contentAlignment = Alignment.Center,
                ) {
                    GlyphIcon(Glyph.RETRY, Elvyn.Accent, size = 18.dp)
                }
            }
            val canSend = (input.isNotBlank() || state.draftPhotos.isNotEmpty()) && !state.isBusy
            val listening = state.hearing != null
            val mayListen = state.voiceInputAvailable && input.isBlank() && !state.isBusy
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
                        .semantics { contentDescription = if (listening) say(R.string.stop_listening) else say(R.string.speak_your_message) },
                    contentAlignment = Alignment.Center,
                ) {
                    GlyphIcon(if (listening) Glyph.CHECK else Glyph.MIC, if (listening) Elvyn.OnAccent else Elvyn.Accent, size = 18.dp)
                }
            }
            val canStop = state.isGenerating || state.reading != null
            if (!listening && (canSend || !mayListen)) {
                Box(
                    Modifier
                        .minimumInteractiveComponentSize()
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                canStop -> Elvyn.Danger.copy(alpha = 0.22f)
                                canSend -> Elvyn.Brand
                                else -> Elvyn.SurfaceHigh
                            },
                        )
                        .clickable(enabled = canStop || canSend, role = Role.Button) {
                            if (canStop) onStop()
                            else onSend(input)
                        }
                        .semantics { contentDescription = if (canStop) say(R.string.stop_generation) else say(R.string.send_message) },
                    contentAlignment = Alignment.Center,
                ) {
                    GlyphIcon(
                        glyph = if (canStop) Glyph.STOP else Glyph.SEND,
                        color = when {
                            canStop -> Elvyn.Danger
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
                    Text(say(R.string.chats_and_search), style = MaterialTheme.typography.titleLarge, color = Elvyn.Text)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QuietAction(
                            if (state.showArchivedConversations) say(R.string.hide_archived) else say(R.string.archived),
                            onClick = onToggleShowArchived,
                        )
                        QuietAction(say(R.string.new_), onClick = { onNewConversation(); showHistorySheet = false })
                    }
                }
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it; onSearchMessages(it) },
                    label = { Text(say(R.string.search_messages)) },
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
                                Text(say(R.string.no_messages_match, searchQuery), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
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
                                if (hit in state.similarResults) Text(say(R.string.similar_meaning), style = MaterialTheme.typography.labelMedium, color = Elvyn.Accent)
                                if (state.activeProjectId == null) {
                                    Text(
                                        hit.projectName?.let { say(R.string.project, it) } ?: say(R.string.no_project),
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
                                QuietAction(say(R.string.also_find_what_i_mean), onClick = { showMeaningDialog = true }, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    } else {
                        if (state.conversations.isEmpty()) {
                            item {
                                Text(say(R.string.no_chats_here_yet), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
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
                                        Text(chatTitle(c), style = MaterialTheme.typography.titleMedium, color = Elvyn.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            if (c.projectId != null) say(R.string.in_a_project) else say(R.string.no_project),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Elvyn.TertiaryReadable,
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (isSelected) Pill(say(R.string.active), color = Elvyn.Accent)
                                        if (c.archived) Pill(say(R.string.archived_2), color = Elvyn.Warning)
                                        Box(
                                            Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { renamingConvId = c.id; renameText = chatTitle(c) }
                                                .padding(6.dp)
                                                .semantics { contentDescription = say(R.string.rename_conversation) },
                                        ) {
                                            Text(say(R.string.rename), style = MaterialTheme.typography.labelMedium, color = Elvyn.Accent)
                                        }
                                        Box(
                                            Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { onArchiveConversation(c.id, !c.archived) }
                                                .padding(6.dp)
                                                .semantics { contentDescription = if (c.archived) say(R.string.restore_conversation) else say(R.string.archive_conversation) },
                                        ) {
                                            Text(if (c.archived) say(R.string.unarchive) else say(R.string.archive), style = MaterialTheme.typography.labelMedium, color = Elvyn.Dim)
                                        }
                                        Box(
                                            Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { deletingConv = c }
                                                .padding(6.dp)
                                                .semantics { contentDescription = say(R.string.delete_conversation) },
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
                Text(say(R.string.models_on_this_phone), style = MaterialTheme.typography.titleLarge, color = Elvyn.Text)
                if (state.installedModels.isEmpty()) {
                    Text(
                        say(R.string.there_is_no_model_on_this_phone),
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
                                        sizeText(mdl.fileSizeBytes),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Elvyn.Dim,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                if (isLoaded) {
                                    QuietAction(say(R.string.unload), onClick = { onUnloadModel(); showModelSheet = false })
                                } else {
                                    PrimaryAction(say(R.string.load), onClick = { onLoadModel(mdl, null); showModelSheet = false })
                                }
                            }
                        }
                    }
                }
                QuietAction(say(R.string.all_models_in_library), onClick = { showModelSheet = false; onNavigate("LIBRARY") }, modifier = Modifier.fillMaxWidth())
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
                Text(say(R.string.mode_2), style = MaterialTheme.typography.titleLarge, color = Elvyn.Text)
                Text(
                    if (state.messages.isEmpty()) {
                        say(R.string.each_mode_answers_with_its_own_model)
                    } else {
                        say(R.string.this_chat_keeps_its_mode_picking_another)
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
                                Text(mode?.let(::modeName) ?: say(R.string.no_mode), style = MaterialTheme.typography.titleMedium, color = Elvyn.Text)
                                Text(
                                    mode?.let(::modeSummary) ?: say(R.string.uses_whichever_model_is_loaded),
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
                            if (active) Pill(say(R.string.active), color = Elvyn.Good)
                        }
                    }
                }
                QuietAction(
                    say(R.string.change_a_modes_model_in_library),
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

    if (state.offersPictures) PictureMakerDialog(onConfirm = pictures.download, onDismiss = pictures.dismissOffer)

    state.photoReaderRequest?.let { wanted ->
        PhotoReaderDialog(wanted, onConfirm = { onDownloadPhotoReader(wanted) }, onDismiss = onDismissPhotoReader)
    }

    state.modeDownloadRequest?.let { entry ->
        ModelDownloadDialog(
            entry = entry,
            fit = state.fitOf(entry.memoryBytes, entry.recommendedContextLength),
            reason = say(R.string.this_chats_mode_needs_a_model_that),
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
                Text(say(R.string.open_a_project), style = MaterialTheme.typography.titleLarge, color = Elvyn.Text)
                Panel(
                    onClick = { onSelectProject(null); showProjectSheet = false },
                    fill = if (state.activeProjectId == null) Elvyn.SurfaceHigh else Elvyn.Background,
                    padding = PaddingValues(12.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(say(R.string.no_project), style = MaterialTheme.typography.titleMedium)
                        if (state.activeProjectId == null) Pill(say(R.string.active), color = Elvyn.Good)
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
                            if (active) Pill(say(R.string.active), color = Elvyn.Good)
                        }
                    }
                }
                QuietAction(say(R.string.manage_projects), onClick = { showProjectSheet = false; onNavigate("PROJECTS") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.size(16.dp))
            }
        }
    }

    deletingConv?.let { conv ->
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { deletingConv = null },
            title = { Text(say(R.string.delete_this_chat), color = Elvyn.Text) },
            text = {
                Text(
                    say(R.string.and_all_its_messages_are_deleted_from, chatTitle(conv)),
                    color = Elvyn.Dim,
                )
            },
            confirmButton = {
                TextButton(onClick = { onDeleteConversation(conv.id); deletingConv = null }) { Text(say(R.string.delete), color = Elvyn.Danger) }
            },
            dismissButton = { TextButton(onClick = { deletingConv = null }) { Text(say(R.string.keep), color = Elvyn.Dim) } },
        )
    }

    if (renamingConvId != null) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { renamingConvId = null },
            title = { Text(say(R.string.rename_conversation), color = Elvyn.Text) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text(say(R.string.title)) },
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
                ) { Text(say(R.string.save), color = Elvyn.Accent) }
            },
            dismissButton = {
                TextButton(onClick = { renamingConvId = null }) { Text(say(R.string.cancel), color = Elvyn.Dim) }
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
    look: EmptyChatLook,
    animateMascot: Boolean,
    onDownloadCatalog: (ModelCatalogEntry) -> Unit,
    onOpenModels: () -> Unit,
    onOpenLibrary: () -> Unit,
    onSelectPrompt: (String) -> Unit,
) {
    val starters = listOf(
        say(R.string.explain_how_a_rainbow_forms_in_simple),
        say(R.string.remember_that_i_like_short_answers),
        say(R.string.help_me_plan_my_week_in_three),
    )
    var confirmDownload by remember { mutableStateOf<ModelCatalogEntry?>(null) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            when (look) {
                EmptyChatLook.ASLEEP -> CocoFigure(CocoPose.ASLEEP, 168.dp, animate = animateMascot, description = say(R.string.coco_is_asleep))
                EmptyChatLook.MODEL_ARRIVED -> CocoFigure(CocoPose.THUMBS_UP, 188.dp, animate = animateMascot, description = say(R.string.coco_gives_a_thumbs_up))
                EmptyChatLook.AWAKE -> ElvynMascot(PersonaMood.CONTENT, size = 132.dp, animate = animateMascot)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = if (mode != null) say(R.string.mode, modeName(mode))
                else if (loadedModelName != null) say(R.string.ready_with, loadedModelName)
                else if (activeProjectName != null) say(R.string.workspace, activeProjectName)
                else say(R.string.what_can_i_help_you_with),
                style = MaterialTheme.typography.headlineSmall,
                color = Elvyn.Text,
            )
            Text(
                text = if (modeModel != null) {
                    modeModelLine(modeModel)
                } else if (loadedModelName != null) {
                    say(R.string.everything_stays_on_this_phone_your_chats)
                } else {
                    say(R.string.coco_needs_a_model_to_answer_pick)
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
                    label = { Text(modeName(option)) },
                )
            }
        }

        if (modeModel is ModeModel.NeedsDownload) {
            if (!downloadRunning) {
                PrimaryAction(
                    say(R.string.download, modeModel.entry.displayName),
                    onClick = { confirmDownload = modeModel.entry },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else if (modeModel == null && loadedModelName == null) {
            if (installedCount > 0) {
                PrimaryAction(say(R.string.choose_a_model_on_this_phone, installedCount), onClick = onOpenModels, modifier = Modifier.fillMaxWidth())
            } else {
                PrimaryAction(say(R.string.get_a_model), onClick = onOpenLibrary, modifier = Modifier.fillMaxWidth())
            }
        }

        Text(say(R.string.try_one_of_these), style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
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
        if (target.isLoaded) say(R.string.is_loaded, target.model.displayName)
        else say(R.string.loads_when_you_send_a_message, target.model.displayName)
    is ModeModel.NeedsDownload ->
        say(R.string.needs_a_download_of, target.entry.displayName, sizeText(target.entry.expectedSizeBytes))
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
    pictures: PictureActions,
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
                LongText.note(message)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable) }
                if (message.memoryReceipts.isNotEmpty()) {
                    Text(
                        say(R.string.saved_memory) + message.memoryReceipts.joinToString(", ") { it.status },
                        style = MaterialTheme.typography.labelMedium,
                        color = Elvyn.Good,
                    )
                }
            }
            Row {
                MessageActionIcon(Glyph.COPY, say(R.string.copy_message), onCopy)
                MessageActionIcon(Glyph.BRANCH, say(R.string.branch_conversation_here), onFork)
            }
        }
    } else {
        Panel(
            fill = Elvyn.Surface,
            padding = PaddingValues(14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    Text(say(R.string.coco), style = MaterialTheme.typography.titleMedium, color = Elvyn.Accent)
                    val mName = modelNameLookup(message.modelId)
                    if (mName != null) {
                        Text(mName, style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (message.status != MessageStatus.COMPLETE) {
                        Pill(message.status.name, color = if (message.status == MessageStatus.ERROR) Elvyn.Danger else Elvyn.Warning)
                    }
                }
                Row {
                    MessageActionIcon(if (isSpoken) Glyph.STOP else Glyph.SPEAKER, if (isSpoken) say(R.string.stop_reading_aloud) else say(R.string.read_aloud), onReadAloud)
                    MessageActionIcon(Glyph.COPY, say(R.string.copy_message), onCopy)
                    MessageActionIcon(Glyph.BRANCH, say(R.string.branch_conversation_here), onFork)
                }
            }

            endedEarly(message.generationDiagnostics?.finishReason)?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = Elvyn.Warning)
            }

            if (!message.thinkingContent.isNullOrBlank()) {
                Text(
                    if (showThinking) say(R.string.hide_reasoning) else say(R.string.show_reasoning),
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

            if (message.isPicture) message.photoIds.forEach { MadePictureView(it, loadPhoto, pictures) }
            ElvynMarkdownContent(
                content = message.content,
                onCopyCode = { code -> copyText(context, code) },
            )

            if (message.citations.isNotEmpty()) {
                Text(
                    say(R.string.sources) + message.citations.joinToString(" | ") {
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
                Details {
                    Text(
                        "in ${st.promptTokens}$reuseNote ($preSpeed) • out ${st.decodeTokens} ($decSpeed) • TTFT ${st.ttftMs} ms • peak ${st.peakRssMb} MiB",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = Elvyn.Mono, fontSize = 11.sp),
                        color = Elvyn.TertiaryReadable,
                    )
                    message.generationDiagnostics?.let { d ->
                        Text(
                            "${d.finishReason.name} · ${d.actualGeneratedTokenCount}/${d.effectiveOutputBudget} output · ${d.promptTokenCount} prompt · ${d.availableContext} context available" +
                                (d.budgetReductionReason?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = Elvyn.Mono),
                            color = Elvyn.TertiaryReadable,
                        )
                    }
                }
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
