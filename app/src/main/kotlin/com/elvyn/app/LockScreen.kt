package com.elvyn.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.PrimaryAction

/** Stands in place of everything else, so nothing of a chat is drawn while the app is locked. */
@Composable
internal fun LockScreen(onUnlock: () -> Unit) {
    LaunchedEffect(Unit) { onUnlock() }
    Box(Modifier.fillMaxSize().padding(Elvyn.Gutter), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(say(R.string.coco_pocket_ai_is_locked), style = MaterialTheme.typography.headlineSmall, color = Elvyn.Text)
            PrimaryAction(say(R.string.unlock), onClick = onUnlock)
        }
    }
}
