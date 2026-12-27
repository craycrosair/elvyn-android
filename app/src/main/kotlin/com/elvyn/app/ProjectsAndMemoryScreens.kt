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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryRecord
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
                title = "Projects",
                subtitle = "Isolated in SQLCipher by project_id, never by prompt alone.",
            )
        }
        item(key = "global_toggle") {
            QuietAction(
                text = if (state.activeProjectId == null) "Active scope: Global" else "Switch to Global scope",
                onClick = { onSelectProject(null) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item(key = "sec_projects") {
            SectionLabel("Workspaces (${state.projects.size})", actionText = "New", onAction = { showCreate = true })
        }
        if (state.projects.isEmpty()) {
            item(key = "empty") {
                Panel {
                    Text(
                        "No projects yet. Create a workspace to keep project memories, files, instructions, and decisions isolated.",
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
                    if (isActive) Pill("ACTIVE", color = Elvyn.Good)
                }
                if (proj.description.isNotBlank()) {
                    Text(proj.description, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                }
                if (proj.instructions.isNotBlank()) {
                    Text("Instructions: ${proj.instructions.take(200)}", style = MaterialTheme.typography.bodyMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryAction(
                        text = if (isActive) "Selected" else "Activate",
                        onClick = { onSelectProject(proj.id) },
                        modifier = Modifier.weight(1f),
                        enabled = !isActive,
                    )
                    QuietAction("Edit", onClick = { editProjId = proj.id; editInst = proj.instructions })
                    QuietAction("Remove", onClick = { confirmDeleteId = proj.id }, danger = true)
                }
            }
        }

        if (state.projectDecisions.isNotEmpty()) {
            item(key = "sec_decisions") { SectionLabel("Decisions in active scope") }
            items(state.projectDecisions, key = { it.id }) { dec ->
                Panel {
                    Text(dec.title, style = MaterialTheme.typography.titleMedium)
                    Fact("Choice", dec.choice)
                    Text(dec.rationale, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    if (dec.rejectedOptions.isNotEmpty()) {
                        Text("Rejected: ${dec.rejectedOptions.joinToString()}", style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
                    }
                }
            }
        }
        item(key = "create_bottom") {
            PrimaryAction("Create project", onClick = { showCreate = true }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
        }
    }

    if (showCreate) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showCreate = false },
            title = { Text("Create project?", color = Elvyn.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true)
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description") })
                    OutlinedTextField(value = inst, onValueChange = { inst = it }, label = { Text("Project instructions") }, minLines = 3)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onCreateProject(name, desc, inst)
                    name = ""; desc = ""; inst = ""; showCreate = false
                }) { Text("Create", color = Elvyn.Accent) }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text("Cancel", color = Elvyn.Dim) } },
        )
    }

    if (editProjId != null) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { editProjId = null },
            title = { Text("Project instructions", color = Elvyn.Text) },
            text = {
                OutlinedTextField(value = editInst, onValueChange = { editInst = it }, label = { Text("Instructions") }, minLines = 4)
            },
            confirmButton = {
                TextButton(onClick = { onUpdateInstructions(editProjId!!, editInst); editProjId = null }) { Text("Save", color = Elvyn.Accent) }
            },
            dismissButton = { TextButton(onClick = { editProjId = null }) { Text("Keep", color = Elvyn.Dim) } },
        )
    }

    confirmDeleteId?.let { id ->
        val target = state.projects.find { it.id == id }
        val chats = state.projectChatCounts[id] ?: 0
        val remove = { deleteChats: Boolean -> onDeleteProject(id, deleteChats); confirmDeleteId = null }
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { confirmDeleteId = null },
            title = { Text("Remove ${target?.name ?: "project"}?", color = Elvyn.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Its memories, decisions and documents are deleted from this phone. This cannot be undone.", color = Elvyn.Dim)
                    if (chats > 0) {
                        Text("What should happen to its ${if (chats == 1) "1 chat" else "$chats chats"}?", color = Elvyn.Text)
                        Text("Kept chats move out of the project, to Global.", color = Elvyn.Dim)
                    }
                }
            },
            confirmButton = {
                if (chats > 0) {
                    TextButton(onClick = { remove(true) }) { Text("Delete chats too", color = Elvyn.Danger) }
                    TextButton(onClick = { remove(false) }) { Text("Keep chats", color = Elvyn.Accent) }
                } else {
                    TextButton(onClick = { remove(false) }) { Text("Remove", color = Elvyn.Danger) }
                }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteId = null }) { Text("Cancel", color = Elvyn.Dim) } },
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
        Pill("Forget request", color = Elvyn.Warning)
        Text("Forget \"${request.content}\"?", style = MaterialTheme.typography.titleMedium)
        if (matches.isEmpty()) {
            Text("No saved memory matches. Nothing was deleted.", style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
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
                            if (match.identicalWording) "Same wording" else "Similar",
                            if (memory.projectId == null) "Global" else projectName(memory.projectId) ?: "Project",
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
                "This cannot be undone. Your chats keep their text, and an older backup can bring a memory back.",
                style = MaterialTheme.typography.bodyMedium,
                color = Elvyn.Dim,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (matches.isNotEmpty()) {
                QuietAction(
                    if (ticked.size == 1) "Delete 1 memory" else "Delete ${ticked.size} memories",
                    onClick = { onConfirm(ticked) },
                    enabled = ticked.isNotEmpty(),
                    danger = true,
                    modifier = Modifier.weight(1f),
                )
            }
            QuietAction(if (matches.isEmpty()) "Remove request" else "Cancel", onClick = onCancel, modifier = Modifier.weight(1f))
        }
        // An earlier version saved this entry, and the owner may have edited it into something worth keeping.
        if (request.revision > 1) {
            QuietAction("Keep as a memory", onClick = onKeep, modifier = Modifier.fillMaxWidth())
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
                title = "Memory",
                subtitle = "Durable and encrypted on this phone; independent of whichever model is loaded.",
            )
        }
        item(key = "controls") {
            Panel {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Automatic Tier 0 capture", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.autoMemoryCapture, onCheckedChange = onToggleAutoCapture)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietAction("Export encrypted", onClick = { exportLauncher.launch("elvyn-memories.elvx") }, modifier = Modifier.weight(1f))
                    QuietAction("Import backup", onClick = { importLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Filter memories") },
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
                        label = { Text("Pending (${state.memories.count { it.status == MemoryStatus.PENDING_REVIEW }})") },
                    )
                }
                items(MemoryLayer.entries) { layer ->
                    FilterChip(
                        selected = filterLayer == layer,
                        onClick = { filterLayer = if (filterLayer == layer) null else layer },
                        label = { Text(layer.label) },
                    )
                }
            }
        }
        item(key = "sec_records") {
            SectionLabel("Stored (${filtered.size})", actionText = "Add memory", onAction = { showAdd = true })
        }
        if (filtered.isEmpty()) {
            item(key = "empty") {
                Panel {
                    Text(
                        "No memories match this filter. Tell Elvyn \"Remember …\" in chat or tap Add memory.",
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
                        text = "${mem.layer.label} • ${mem.status.name}",
                        color = if (mem.status == MemoryStatus.PENDING_REVIEW) Elvyn.Warning else Elvyn.Accent,
                    )
                    if (mem.pinned) Pill("PINNED", color = Elvyn.Good)
                }
                Text(mem.content, style = MaterialTheme.typography.bodyMedium)
                Fact("Key", mem.entityKey, mono = true)
                Fact("Scope / Revision", "${mem.scope.name} • rev ${mem.revision}")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (mem.status == MemoryStatus.PENDING_REVIEW) {
                        PrimaryAction("Approve", onClick = { onApprove(mem.id) }, modifier = Modifier.weight(1f))
                        QuietAction("Reject", onClick = { onReject(mem.id) }, danger = true, modifier = Modifier.weight(1f))
                    } else {
                        QuietAction("Edit", onClick = { editing = mem; editText = mem.content; editPinned = mem.pinned }, modifier = Modifier.weight(1f))
                    }
                    QuietAction("History", onClick = { showRevsFor = mem; onLoadRevisions(mem.id) }, modifier = Modifier.weight(1f))
                    QuietAction("Delete", onClick = { confirmDeleteMem = mem }, danger = true, modifier = Modifier.weight(1f))
                }
            }
        }
        item(key = "add_bottom") {
            PrimaryAction("Add memory", onClick = { showAdd = true }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
        }
    }

    if (showAdd) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showAdd = false },
            title = { Text("Add memory", color = Elvyn.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = newText, onValueChange = { newText = it }, label = { Text("Fact or preference") }, minLines = 3)
                    if (state.activeProjectId != null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Scope to active project", style = MaterialTheme.typography.bodyMedium)
                            Switch(checked = projectScoped, onCheckedChange = { projectScoped = it })
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onAddManual(newText, MemoryLayer.SEMANTIC, projectScoped)
                    newText = ""; showAdd = false
                }) { Text("Save", color = Elvyn.Accent) }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text("Cancel", color = Elvyn.Dim) } },
        )
    }

    if (editing != null) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { editing = null },
            title = { Text("Edit memory", color = Elvyn.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = editText, onValueChange = { editText = it }, minLines = 3)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Pinned")
                        Switch(checked = editPinned, onCheckedChange = { editPinned = it })
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onEdit(editing!!.id, editText, editPinned); editing = null }) { Text("Save", color = Elvyn.Accent) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Keep", color = Elvyn.Dim) } },
        )
    }

    if (showRevsFor != null) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { showRevsFor = null },
            title = { Text("Revision history", color = Elvyn.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.selectedMemoryRevisions.forEach { rev ->
                        Text("rev ${rev.revision} (${rev.status} / ${rev.reason}): ${rev.content}", style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showRevsFor = null }) { Text("Close", color = Elvyn.Accent) } },
        )
    }

    if (confirmDeleteMem != null) {
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = { confirmDeleteMem = null },
            title = { Text("Delete this memory?", color = Elvyn.Text) },
            text = { Text("This deletes the record logically from the encrypted database (flash wear-leveling prevents forensic NAND erasure claims).", color = Elvyn.Dim) },
            confirmButton = {
                TextButton(onClick = { onDelete(confirmDeleteMem!!.id); confirmDeleteMem = null }) { Text("Delete", color = Elvyn.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteMem = null }) { Text("Keep", color = Elvyn.Dim) } },
        )
    }

    if (pendingExportUri != null || pendingImportUri != null) {
        val isExport = pendingExportUri != null
        val close = { pendingExportUri = null; pendingImportUri = null; passphrase = ""; showPassphrase = false }
        AlertDialog(
            containerColor = Elvyn.Surface,
            onDismissRequest = close,
            title = { Text(if (isExport) "Encrypt backup" else "Decrypt backup", color = Elvyn.Text) },
            text = {
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Passphrase (min 8 chars)") },
                    singleLine = true,
                    visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                    // Tells the keyboard not to learn or suggest it.
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    trailingIcon = {
                        TextButton(onClick = { showPassphrase = !showPassphrase }) {
                            Text(if (showPassphrase) "Hide" else "Show", color = Elvyn.Accent)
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
                ) { Text(if (isExport) "Export" else "Import", color = if (ready) Elvyn.Accent else Elvyn.Faint) }
            },
            dismissButton = {
                TextButton(onClick = close) { Text("Cancel", color = Elvyn.Dim) }
            },
        )
    }
}
