package com.elvyn.app

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryScope
import com.elvyn.core.common.MemoryStatus
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.Fact
import com.elvyn.core.designsystem.Panel
import com.elvyn.core.designsystem.Pill
import com.elvyn.core.designsystem.PrimaryAction
import com.elvyn.core.designsystem.QuietAction
import com.elvyn.core.designsystem.ScreenTitle
import com.elvyn.core.designsystem.SectionLabel
import com.elvyn.core.memory.ForgetMatch

@Composable
fun ProjectsScreen(
    state: ElvynUiState,
    onSelectProject: (String?) -> Unit,
    onCreateProject: (String, String, String) -> Unit,
    onUpdateInstructions: (String, String) -> Unit,
    onDeleteProject: (id: String, deleteChats: Boolean) -> Unit,
) {
    // Typed text survives a rotation.
    var showCreate by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var desc by rememberSaveable { mutableStateOf("") }
    var inst by rememberSaveable { mutableStateOf("") }
    var editProjId by rememberSaveable { mutableStateOf<String?>(null) }
    var editInst by rememberSaveable { mutableStateOf("") }
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = Elvyn.Gutter),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "title") {
            ScreenTitle(
                title = say(R.string.projects),
                subtitle = say(R.string.each_project_keeps_its_own_chats_documents),
            )
        }
        item(key = "global_toggle") {
            QuietAction(
                text = if (state.activeProjectId == null) say(R.string.no_project_is_open) else say(R.string.leave_the_project),
                onClick = { onSelectProject(null) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item(key = "sec_projects") {
            SectionLabel(say(R.string.workspaces, state.projects.size), actionText = say(R.string.new_), onAction = { showCreate = true })
        }
        if (state.projects.isEmpty()) {
            item(key = "empty") {
                Panel {
                    Text(
                        say(R.string.no_projects_yet_make_one_to_keep),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.Dim,
                    )
                }
            }
        }
        items(state.projects, key = { it.id }) { proj ->
            val isActive = proj.id == state.activeProjectId
            Panel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(proj.name, style = MaterialTheme.typography.titleMedium, color = Elvyn.Text)
                    if (isActive) Pill(say(R.string.active), color = Elvyn.Good)
                }
                if (proj.description.isNotBlank()) {
                    Text(proj.description, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                }
                if (proj.instructions.isNotBlank()) {
                    Text(say(R.string.instructions, proj.instructions.take(200)), style = MaterialTheme.typography.bodyMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryAction(
                        text = if (isActive) say(R.string.selected) else say(R.string.activate),
                        onClick = { onSelectProject(proj.id) },
                        modifier = Modifier.weight(1f),
                        enabled = !isActive,
                    )
                    QuietAction(say(R.string.edit), onClick = { editProjId = proj.id; editInst = proj.instructions })
                    QuietAction(say(R.string.remove), onClick = { confirmDeleteId = proj.id }, danger = true)
                }
            }
        }

        if (state.projectDecisions.isNotEmpty()) {
            item(key = "sec_decisions") { SectionLabel(say(R.string.decisions_here)) }
            items(state.projectDecisions, key = { it.id }) { dec ->
                Panel {
                    Text(dec.title, style = MaterialTheme.typography.titleMedium)
                    Fact(say(R.string.choice), dec.choice)
                    Text(dec.rationale, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    if (dec.rejectedOptions.isNotEmpty()) {
                        Text(say(R.string.rejected, dec.rejectedOptions.joinToString()), style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
                    }
                }
            }
        }
        item(key = "create_bottom") {
            PrimaryAction(say(R.string.create_project), onClick = { showCreate = true }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
        }
    }

    if (showCreate) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showCreate = false },
            title = { Text(say(R.string.create_project_2), color = Elvyn.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(say(R.string.name)) }, singleLine = true)
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text(say(R.string.description)) })
                    OutlinedTextField(value = inst, onValueChange = { inst = it }, label = { Text(say(R.string.project_instructions)) }, minLines = 3)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onCreateProject(name, desc, inst)
                    name = ""; desc = ""; inst = ""; showCreate = false
                }) { Text(say(R.string.create), color = Elvyn.Accent) }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text(say(R.string.cancel), color = Elvyn.Dim) } },
        )
    }

    if (editProjId != null) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { editProjId = null },
            title = { Text(say(R.string.project_instructions), color = Elvyn.Text) },
            text = {
                OutlinedTextField(value = editInst, onValueChange = { editInst = it }, label = { Text(say(R.string.instructions_2)) }, minLines = 4)
            },
            confirmButton = {
                TextButton(onClick = { onUpdateInstructions(editProjId!!, editInst); editProjId = null }) { Text(say(R.string.save), color = Elvyn.Accent) }
            },
            dismissButton = { TextButton(onClick = { editProjId = null }) { Text(say(R.string.keep), color = Elvyn.Dim) } },
        )
    }

    confirmDeleteId?.let { id ->
        val target = state.projects.find { it.id == id }
        val chats = state.projectChatCounts[id] ?: 0
        val remove = { deleteChats: Boolean -> onDeleteProject(id, deleteChats); confirmDeleteId = null }
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { confirmDeleteId = null },
            title = { Text(say(R.string.remove_2, target?.name.orEmpty()), color = Elvyn.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(say(R.string.its_memories_decisions_and_documents_are_deleted), color = Elvyn.Dim)
                    if (chats > 0) {
                        Text(sayMany(R.plurals.what_about_its_chats, chats), color = Elvyn.Text)
                        Text(say(R.string.kept_chats_move_out_of_the_project), color = Elvyn.Dim)
                    }
                }
            },
            confirmButton = {
                if (chats > 0) {
                    TextButton(onClick = { remove(true) }) { Text(say(R.string.delete_chats_too), color = Elvyn.Danger) }
                    TextButton(onClick = { remove(false) }) { Text(say(R.string.keep_chats), color = Elvyn.Accent) }
                } else {
                    TextButton(onClick = { remove(false) }) { Text(say(R.string.remove), color = Elvyn.Danger) }
                }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteId = null }) { Text(say(R.string.cancel), color = Elvyn.Dim) } },
        )
    }
}

/** A request to forget (AUD-002). Only identical wording starts ticked, and nothing goes until Delete is pressed. */
@Composable
private fun ForgetRequestPanel(
    request: MemoryRecord,
    matches: List<ForgetMatch>,
    ticked: Set<String>,
    projectName: (String?) -> String?,
    onTick: (Set<String>) -> Unit,
    onConfirm: (Set<String>) -> Unit,
    onCancel: () -> Unit,
    onKeep: () -> Unit,
) {
    Panel {
        Pill(say(R.string.forget_request), color = Elvyn.Warning)
        Text(say(R.string.forget, request.content), style = MaterialTheme.typography.titleMedium)
        if (matches.isEmpty()) {
            Text(say(R.string.no_saved_memory_matches_nothing_was_deleted), style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
        }
        for (match in matches) {
            val memory = match.memory
            val isTicked = memory.id in ticked
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = isTicked,
                        role = Role.Checkbox,
                        onValueChange = { onTick(if (it) ticked + memory.id else ticked - memory.id) },
                    ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = isTicked, onCheckedChange = null)
                Column(Modifier.weight(1f)) {
                    Text(memory.content, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        listOfNotNull(
                            if (match.identicalWording) say(R.string.same_wording) else say(R.string.similar),
                            if (memory.projectId == null) say(R.string.every_chat) else projectName(memory.projectId) ?: say(R.string.project_2),
                            memory.status.name.takeIf { memory.status != MemoryStatus.COMMITTED },
                        ).joinToString(" • "),
                        style = MaterialTheme.typography.labelMedium,
                        color = Elvyn.Dim,
                    )
                }
            }
        }
        if (matches.isNotEmpty()) {
            Text(
                say(R.string.this_cannot_be_undone_your_chats_keep),
                style = MaterialTheme.typography.bodyMedium,
                color = Elvyn.Dim,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (matches.isNotEmpty()) {
                QuietAction(
                    sayMany(R.plurals.delete_memories, ticked.size),
                    onClick = { onConfirm(ticked) },
                    enabled = ticked.isNotEmpty(),
                    danger = true,
                    modifier = Modifier.weight(1f),
                )
            }
            QuietAction(if (matches.isEmpty()) say(R.string.remove_request) else say(R.string.cancel), onClick = onCancel, modifier = Modifier.weight(1f))
        }
        // An earlier version saved this entry, and the owner may have edited it into something worth keeping.
        if (request.revision > 1) {
            QuietAction(say(R.string.keep_as_a_memory), onClick = onKeep, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** The same minimum that the backup itself enforces. */
private const val MIN_PASSPHRASE_CHARS = 8

@Composable
fun MemoryScreen(
    state: ElvynUiState,
    onApprove: (String) -> Unit,
    onReject: (String) -> Unit,
    onConfirmForget: (String, Set<String>) -> Unit,
    onKeepForget: (String) -> Unit,
    onEdit: (String, String, Boolean) -> Unit,
    onAddManual: (String, MemoryLayer, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onLoadRevisions: (String) -> Unit,
    onToggleAutoCapture: (Boolean) -> Unit,
    onExportEncrypted: (Uri, String) -> Unit,
    onImportEncrypted: (Uri, String) -> Unit,
) {
    var filterLayer by remember { mutableStateOf<MemoryLayer?>(null) }
    var filterStatus by remember { mutableStateOf<MemoryStatus?>(null) }
    var search by remember { mutableStateOf("") }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var newText by rememberSaveable { mutableStateOf("") }
    var projectScoped by remember { mutableStateOf(state.activeProjectId != null) }
    var editing by remember { mutableStateOf<MemoryRecord?>(null) }
    var editText by remember { mutableStateOf("") }
    var editPinned by remember { mutableStateOf(false) }
    var showRevsFor by remember { mutableStateOf<MemoryRecord?>(null) }
    var pendingExportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var confirmDeleteMem by remember { mutableStateOf<MemoryRecord?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }
    val forgetTicks = remember { mutableStateMapOf<String, Set<String>>() }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) pendingExportUri = uri
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingImportUri = uri
    }

    val filtered = remember(state.memories, filterLayer, filterStatus, search) {
        state.memories.filter { m ->
            (filterLayer == null || m.layer == filterLayer) &&
                (filterStatus == null || m.status == filterStatus) &&
                (search.isBlank() || m.content.contains(search, ignoreCase = true) || m.entityKey.contains(search, ignoreCase = true))
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = Elvyn.Gutter),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "title") {
            ScreenTitle(
                title = say(R.string.memory),
                subtitle = say(R.string.what_coco_remembers_about_you_it_is),
            )
        }
        item(key = "controls") {
            Panel {
                SettingSwitch(say(R.string.remember_things_from_chats_by_itself), state.autoMemoryCapture, onToggleAutoCapture, MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietAction(say(R.string.export_encrypted), onClick = { exportLauncher.launch("coco-memories.elvx") }, modifier = Modifier.weight(1f))
                    QuietAction(say(R.string.import_backup), onClick = { importLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text(say(R.string.filter_memories)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        item(key = "filters") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    FilterChip(
                        selected = filterStatus == MemoryStatus.PENDING_REVIEW,
                        onClick = { filterStatus = if (filterStatus == MemoryStatus.PENDING_REVIEW) null else MemoryStatus.PENDING_REVIEW },
                        label = { Text(say(R.string.pending, state.memories.count { it.status == MemoryStatus.PENDING_REVIEW })) },
                    )
                }
                items(MemoryLayer.entries) { layer ->
                    FilterChip(
                        selected = filterLayer == layer,
                        onClick = { filterLayer = if (filterLayer == layer) null else layer },
                        label = { Text(layerWords(layer)) },
                    )
                }
            }
        }
        item(key = "sec_records") {
            SectionLabel(say(R.string.stored, filtered.size), actionText = say(R.string.add_memory), onAction = { showAdd = true })
        }
        if (filtered.isEmpty()) {
            item(key = "empty") {
                Panel {
                    Text(
                        say(R.string.no_memories_match_this_filter_tell_coco),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Elvyn.Dim,
                    )
                }
            }
        }
        items(filtered, key = { it.id }) { mem ->
            val forgetMatches = state.forgetMatches[mem.id]
            if (forgetMatches != null) {
                val identical = forgetMatches.filter { it.identicalWording }.map { it.memory.id }.toSet()
                val listed = forgetMatches.map { it.memory.id }.toSet()
                ForgetRequestPanel(
                    request = mem,
                    matches = forgetMatches,
                    ticked = forgetTicks[mem.id]?.intersect(listed) ?: identical,
                    projectName = { id -> state.projects.firstOrNull { it.id == id }?.name },
                    onTick = { forgetTicks[mem.id] = it },
                    onConfirm = { onConfirmForget(mem.id, it) },
                    onCancel = { onReject(mem.id) },
                    onKeep = { onKeepForget(mem.id) },
                )
                return@items
            }
            Panel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Pill(
                        text = "${layerWords(mem.layer)} • ${memoryStatus(mem.status)}",
                        color = if (mem.status == MemoryStatus.PENDING_REVIEW) Elvyn.Warning else Elvyn.Accent,
                    )
                    if (mem.pinned) Pill(say(R.string.pinned), color = Elvyn.Good)
                }
                Text(mem.content, style = MaterialTheme.typography.bodyMedium)
                Fact(say(R.string.used_in), if (mem.scope == MemoryScope.PROJECT) say(R.string.its_project) else say(R.string.every_chat))
                Details {
                    Fact(say(R.string.key), mem.entityKey, mono = true)
                    Fact(say(R.string.revision), "${mem.revision}")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (mem.status == MemoryStatus.PENDING_REVIEW) {
                        PrimaryAction(say(R.string.approve), onClick = { onApprove(mem.id) }, modifier = Modifier.weight(1f))
                        QuietAction(say(R.string.reject), onClick = { onReject(mem.id) }, danger = true, modifier = Modifier.weight(1f))
                    } else {
                        QuietAction(say(R.string.edit), onClick = { editing = mem; editText = mem.content; editPinned = mem.pinned }, modifier = Modifier.weight(1f))
                    }
                    QuietAction(say(R.string.history), onClick = { showRevsFor = mem; onLoadRevisions(mem.id) }, modifier = Modifier.weight(1f))
                    QuietAction(say(R.string.delete), onClick = { confirmDeleteMem = mem }, danger = true, modifier = Modifier.weight(1f))
                }
            }
        }
        item(key = "add_bottom") {
            PrimaryAction(say(R.string.add_memory), onClick = { showAdd = true }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
        }
    }

    if (showAdd) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showAdd = false },
            title = { Text(say(R.string.add_memory), color = Elvyn.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = newText, onValueChange = { newText = it }, label = { Text(say(R.string.fact_or_preference)) }, minLines = 3)
                    if (state.activeProjectId != null) {
                        SettingSwitch(say(R.string.only_for_the_open_project), projectScoped, { projectScoped = it }, MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onAddManual(newText, MemoryLayer.SEMANTIC, projectScoped)
                    newText = ""; showAdd = false
                }) { Text(say(R.string.save), color = Elvyn.Accent) }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text(say(R.string.cancel), color = Elvyn.Dim) } },
        )
    }

    if (editing != null) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { editing = null },
            title = { Text(say(R.string.edit_memory), color = Elvyn.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = editText, onValueChange = { editText = it }, minLines = 3)
                    SettingSwitch(say(R.string.pinned_2), editPinned, { editPinned = it }, MaterialTheme.typography.bodyLarge)
                }
            },
            confirmButton = {
                TextButton(onClick = { onEdit(editing!!.id, editText, editPinned); editing = null }) { Text(say(R.string.save), color = Elvyn.Accent) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(say(R.string.keep), color = Elvyn.Dim) } },
        )
    }

    if (showRevsFor != null) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showRevsFor = null },
            title = { Text(say(R.string.revision_history), color = Elvyn.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.selectedMemoryRevisions.forEach { rev ->
                        Text("${rev.revision} (${memoryStatus(rev.status)}, ${rev.reason}): ${rev.content}", style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showRevsFor = null }) { Text(say(R.string.close), color = Elvyn.Accent) } },
        )
    }

    if (confirmDeleteMem != null) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { confirmDeleteMem = null },
            title = { Text(say(R.string.delete_this_memory), color = Elvyn.Text) },
            text = { Text(say(R.string.it_is_deleted_from_the_encrypted_storage), color = Elvyn.Dim) },
            confirmButton = {
                TextButton(onClick = { onDelete(confirmDeleteMem!!.id); confirmDeleteMem = null }) { Text(say(R.string.delete), color = Elvyn.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteMem = null }) { Text(say(R.string.keep), color = Elvyn.Dim) } },
        )
    }

    if (pendingExportUri != null || pendingImportUri != null) {
        val isExport = pendingExportUri != null
        val close = { pendingExportUri = null; pendingImportUri = null; passphrase = ""; showPassphrase = false }
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = close,
            title = { Text(if (isExport) say(R.string.encrypt_backup) else say(R.string.decrypt_backup), color = Elvyn.Text) },
            text = {
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text(say(R.string.passphrase_min_8_chars)) },
                    singleLine = true,
                    visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                    // Tells the keyboard not to learn or suggest it.
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    trailingIcon = {
                        TextButton(onClick = { showPassphrase = !showPassphrase }) {
                            Text(if (showPassphrase) say(R.string.hide) else say(R.string.show), color = Elvyn.Accent)
                        }
                    },
                )
            },
            confirmButton = {
                val ready = passphrase.length >= MIN_PASSPHRASE_CHARS
                TextButton(
                    enabled = ready,
                    onClick = {
                        if (isExport) onExportEncrypted(pendingExportUri!!, passphrase)
                        else onImportEncrypted(pendingImportUri!!, passphrase)
                        close()
                    },
                ) { Text(if (isExport) say(R.string.export) else say(R.string.import_), color = if (ready) Elvyn.Accent else Elvyn.Faint) }
            },
            dismissButton = {
                TextButton(onClick = close) { Text(say(R.string.cancel), color = Elvyn.Dim) }
            },
        )
    }
}
