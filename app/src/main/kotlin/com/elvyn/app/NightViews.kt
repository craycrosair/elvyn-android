package com.elvyn.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.elvyn.core.common.InstalledModel
import com.elvyn.core.designsystem.Elvyn

@Composable
internal fun NightDialog(models: List<InstalledModel>, documents: Int, onConfirm: (InstalledModel, Boolean) -> Unit, onDismiss: () -> Unit) {
    var chosen by remember { mutableStateOf(models.firstOrNull()) }
    var readAll by remember { mutableStateOf(false) }
    AlertDialog(
        containerColor = Elvyn.Surface,
        onDismissRequest = onDismiss,
        title = { Text(say(R.string.answer_this_tonight), color = Elvyn.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (models.isEmpty()) say(R.string.none_of_your_models_fits_into_this)
                    else say(R.string.the_question_waits_until_the_phone_is),
                    color = Elvyn.Dim,
                )
                for (model in models) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(model == chosen, role = Role.RadioButton) { chosen = model },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        RadioButton(selected = model == chosen, onClick = null)
                        Text(model.displayName, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Text)
                    }
                }
                if (documents > 0 && models.isNotEmpty()) {
                    SettingSwitch(
                        sayMany(R.plurals.read_documents_first, documents),
                        readAll, { readAll = it }, MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { chosen?.let { onConfirm(it, readAll) }; onDismiss() }, enabled = chosen != null) { Text(say(R.string.leave_it_for_tonight), color = Elvyn.Accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(say(R.string.cancel), color = Elvyn.Dim) } },
    )
}

/** Under a question that waits. */
@Composable
internal fun NightNote(onCancel: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        Text(say(R.string.answered_while_the_phone_charges), style = MaterialTheme.typography.labelMedium, color = Elvyn.TertiaryReadable)
        TextButton(onClick = onCancel) { Text(say(R.string.cancel), color = Elvyn.Dim) }
    }
}
