package com.elvyn.app

import android.content.ActivityNotFoundException
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.Panel
import com.elvyn.core.designsystem.PrimaryAction
import com.elvyn.core.designsystem.QuietAction
import java.time.LocalDate

/** Shows what would be set, in full, before anything happens. */
@Composable
internal fun OfferedActionCard(action: PhoneAction, onOpened: () -> Unit, onNoApp: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    Panel(Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }, padding = PaddingValues(12.dp), fill = Elvyn.SurfaceHigh) {
        Text(ActionWords.title(action, LocalDate.now(), DateFormat.is24HourFormat(context)), style = MaterialTheme.typography.titleMedium, color = Elvyn.Text)
        val label = ActionWords.label(action)
        if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val intent = action.intent()
            if (intent == null) {
                QuietAction(say(R.string.copy_result), onClick = { copyText(context, (action as PhoneAction.Sum).result); onDismiss() }, modifier = Modifier.weight(1f))
            } else {
                PrimaryAction(if (action is PhoneAction.Event) say(R.string.open_in_calendar) else say(R.string.open_in_clock), onClick = {
                    try {
                        context.startActivity(intent)
                        onOpened()
                    } catch (_: ActivityNotFoundException) {
                        onNoApp()
                    } catch (_: SecurityException) { // some clock apps ask for more than Android documents
                        onNoApp()
                    }
                }, modifier = Modifier.weight(1f))
            }
            QuietAction(if (intent == null) say(R.string.close) else say(R.string.not_now), onClick = onDismiss, modifier = Modifier.weight(1f))
        }
    }
}
