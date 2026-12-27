package com.elvyn.core.designsystem.mascot

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elvyn.core.common.PersonaMood
import com.elvyn.core.designsystem.Elvyn
import com.elvyn.core.designsystem.rimLight

/**
 * AI-domain persona lines preserving Elvyn's honest, problems-first voice from Persona.kt
 * without any Cardputer-specific companion text.
 */
data class ElvynLine(
    val text: String,
    val mood: PersonaMood,
    val attention: Boolean = false,
    val actionLabel: String? = null,
    val actionRoute: String? = null,
)

object ElvynPersona {
    fun aiLines(
        modelLoadedName: String?,
        pendingMemoryCount: Int,
        pendingApprovalCount: Int,
        strictOffline: Boolean,
        errorText: String?,
        hour: Int,
    ): List<ElvynLine> {
        val out = mutableListOf<ElvynLine>()
        if (!errorText.isNullOrBlank()) {
            out += ElvynLine(errorText.trimEnd('.') + ".", PersonaMood.WORRIED, attention = true)
        }
        if (pendingApprovalCount > 0) {
            out += ElvynLine(
                "$pendingApprovalCount agent action(s) are waiting for your explicit approval.",
                PersonaMood.WORRIED,
                attention = true,
                actionLabel = "Review approvals",
                actionRoute = "AGENT",
            )
        }
        if (pendingMemoryCount > 0) {
            out += ElvynLine(
                "$pendingMemoryCount memory candidate(s) need review before saving.",
                PersonaMood.CURIOUS,
                attention = true,
                actionLabel = "Open Memory",
                actionRoute = "MEMORY",
            )
        }
        if (modelLoadedName == null) {
            out += ElvynLine(
                "No model is loaded yet. Import a GGUF file or download one in Library to chat offline.",
                PersonaMood.SLEEPY,
                actionLabel = "Open Library",
                actionRoute = "LIBRARY",
            )
        } else {
            val greeting = when (hour) {
                in 5..11 -> "Good morning"
                in 12..16 -> "Good afternoon"
                in 17..22 -> "Good evening"
                else -> "Up late"
            }
            out += ElvynLine("$greeting. $modelLoadedName is loaded locally.", if (hour < 5 || hour >= 23) PersonaMood.SLEEPY else PersonaMood.CONTENT)
        }
        out += ElvynLine(
            if (strictOffline) "Strict Offline Mode is on. Conversations, documents, and memories stay on this phone."
            else "Strict Offline Mode is off. Only explicit model downloads may access HTTPS.",
            PersonaMood.IDLE,
        )
        return out
    }
}

@Composable
fun ElvynHero(
    lines: List<ElvynLine>,
    onAction: (String) -> Unit,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
) {
    val haptics = LocalHapticFeedback.current
    var index by remember { mutableIntStateOf(0) }
    var hop by remember { mutableIntStateOf(0) }
    var look by remember { mutableStateOf(Offset.Zero) }
    val headline = lines.firstOrNull()?.text
    LaunchedEffect(headline) { index = 0 }
    val shown = lines.getOrNull(index % lines.size.coerceAtLeast(1))

    fun next() {
        hop++
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (lines.isNotEmpty()) index = (index + 1) % lines.size
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth().height(176.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val radius = size.minDimension * 0.55f
                if (radius > 0f) {
                    drawCircle(
                        Brush.radialGradient(
                            listOf(Elvyn.Brand.copy(alpha = 0.22f), Elvyn.Brand.copy(alpha = 0.06f), Color.Transparent),
                            center = center,
                            radius = radius,
                        ),
                        radius = radius,
                    )
                }
            }
            Halftone(Modifier.width(248.dp).fillMaxSize(), strength = 0.8f)
            Box(
                Modifier
                    .size(152.dp)
                    .pointerInput(Unit) { detectTapGestures(onTap = { next() }) }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragEnd = { look = Offset.Zero },
                            onDragCancel = { look = Offset.Zero },
                        ) { change, _ ->
                            val pos = change.position
                            look = Offset(
                                ((pos.x / size.width) * 2f - 1f).coerceIn(-1f, 1f),
                                ((pos.y / size.height) * 2f - 1f).coerceIn(-1f, 1f),
                            )
                        }
                    }
                    .semantics { contentDescription = "Elvyn. Tap to cycle status notes." },
                contentAlignment = Alignment.Center,
            ) {
                ElvynMascot(
                    mood = shown?.mood ?: PersonaMood.IDLE,
                    size = 152.dp,
                    look = look,
                    hop = hop,
                    animate = animate,
                )
            }
        }

        if (shown != null) {
            val shape = RoundedCornerShape(Elvyn.Corner)
            Column(Modifier.fillMaxWidth()) {
                Canvas(Modifier.fillMaxWidth().height(9.dp)) {
                    val cx = size.width / 2f
                    val tail = Path().apply {
                        moveTo(cx - 10.dp.toPx(), size.height + 1f)
                        lineTo(cx, 0f)
                        lineTo(cx + 10.dp.toPx(), size.height + 1f)
                        close()
                    }
                    drawPath(tail, Elvyn.SurfaceHigh)
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(Brush.verticalGradient(listOf(Elvyn.SurfaceHigh, Elvyn.Surface)))
                        .rimLight(shape)
                        .clickable(onClick = ::next, role = Role.Button)
                        .padding(horizontal = 18.dp, vertical = 14.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (shown.attention) {
                            Box(Modifier.padding(top = 7.dp).size(8.dp).clip(CircleShape).background(Elvyn.Warning))
                        }
                        AnimatedContent(
                            targetState = shown.text,
                            transitionSpec = {
                                if (animate) {
                                    (fadeIn(tween(220)) + slideInVertically(tween(260)) { it / 4 }) togetherWith fadeOut(tween(120))
                                } else {
                                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                                }
                            },
                            label = "heroLine",
                            modifier = Modifier.weight(1f),
                        ) { text ->
                            Text(
                                text,
                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 24.sp),
                                color = Elvyn.Text,
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val route = shown.actionRoute
                        val label = shown.actionLabel
                        if (route != null && label != null) {
                            Text(
                                "$label  ›",
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(Elvyn.AccentWash)
                                    .clickable(role = Role.Button) { onAction(route) }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelLarge,
                                color = Elvyn.Accent,
                            )
                        }
                        Box(Modifier.weight(1f))
                        if (lines.size > 1) {
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                                for (i in 0 until lines.size.coerceAtMost(7)) {
                                    val on = i == (index % lines.size).coerceAtMost(6)
                                    Box(
                                        Modifier
                                            .size(width = if (on) 14.dp else 5.dp, height = 5.dp)
                                            .clip(CircleShape)
                                            .background(if (on) Elvyn.Accent else Elvyn.Line),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
