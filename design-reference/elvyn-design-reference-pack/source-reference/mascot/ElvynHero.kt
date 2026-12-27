package dev.elvyn.companion.ui.mascot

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.elvyn.companion.ui.Elvyn
import dev.elvyn.persona.Command
import dev.elvyn.persona.Line
import dev.elvyn.persona.Tone
import dev.elvyn.persona.label

/**
 * Elvyn as the head of a screen: the mascot on its halftone, what it has to say in a speech
 * bubble, a suggestion to act on, and the command bar.
 *
 * Tapping Elvyn makes it hop and say the next thing; dragging a finger near it makes it watch the
 * finger. [reply] is Elvyn's answer to the last command and is shown ahead of [lines] until the
 * situation changes. Nothing here leaves the phone.
 */
@Composable
fun ElvynHero(
    lines: List<Line>,
    onSuggestion: (Command) -> Unit,
    onCommand: (String) -> Unit,
    modifier: Modifier = Modifier,
    reply: Line? = null,
    animate: Boolean = true,
    showCommandBar: Boolean = true,
) {
    val haptics = LocalHapticFeedback.current
    var index by remember { mutableIntStateOf(0) }
    var hop by remember { mutableIntStateOf(0) }
    var look by remember { mutableStateOf(Offset.Zero) }
    val headline = lines.firstOrNull()?.text
    LaunchedEffect(headline) { index = 0 } // something new to say: start from the top
    val shown = reply ?: lines.getOrNull(index % lines.size.coerceAtLeast(1))

    fun next() {
        hop++
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (lines.isNotEmpty()) index = (index + 1) % lines.size
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.fillMaxWidth().height(208.dp), contentAlignment = Alignment.Center) {
            // A soft blue light behind Elvyn so the black body reads on a black page.
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(
                    Brush.radialGradient(
                        listOf(Elvyn.Brand.copy(alpha = 0.22f), Elvyn.Brand.copy(alpha = 0.06f), Color.Transparent),
                        center = center,
                        radius = size.minDimension * 0.55f,
                    ),
                    radius = size.minDimension * 0.55f,
                )
            }
            Halftone(Modifier.width(260.dp).fillMaxSize(), strength = 0.8f)
            Box(
                Modifier
                    .size(184.dp)
                    .pointerInput(Unit) { detectTapGestures(onTap = { next() }) }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragEnd = { look = Offset.Zero },
                            onDragCancel = { look = Offset.Zero },
                        ) { change, _ ->
                            val p = change.position
                            look = Offset(
                                ((p.x / size.width) * 2f - 1f).coerceIn(-1f, 1f),
                                ((p.y / size.height) * 2f - 1f).coerceIn(-1f, 1f),
                            )
                        }
                    }
                    .semantics { contentDescription = "Elvyn. Tap to hear the next thing it has to say." },
                contentAlignment = Alignment.Center,
            ) {
                ElvynMascot(shown?.mood ?: dev.elvyn.persona.Mood.IDLE, size = 184.dp, look = look, hop = hop, animate = animate)
            }
        }

        if (shown != null) SpeechBubble(shown, lines.size, if (reply != null) -1 else index, animate, ::next, onSuggestion)
        if (showCommandBar) CommandBar(onCommand)
    }
}

@Composable
private fun SpeechBubble(
    line: Line,
    count: Int,
    index: Int,
    animate: Boolean,
    onNext: () -> Unit,
    onSuggestion: (Command) -> Unit,
) {
    val attention = line.tone == Tone.ATTENTION
    val shape = RoundedCornerShape(22.dp)
    Column(Modifier.fillMaxWidth()) {
        // The bubble's tail, pointing up at Elvyn.
        Canvas(Modifier.padding(start = 0.dp).fillMaxWidth().height(9.dp)) {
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
                .clickable(onClick = onNext, role = Role.Button)
                .padding(horizontal = 18.dp, vertical = 16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (attention) {
                    Box(Modifier.padding(top = 7.dp).size(8.dp).clip(CircleShape).background(Elvyn.Warning))
                }
                AnimatedContent(
                    targetState = line.text,
                    transitionSpec = {
                        if (animate) {
                            (fadeIn(tween(220)) + slideInVertically(tween(260)) { it / 4 }) togetherWith fadeOut(tween(120))
                        } else {
                            fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                        }
                    },
                    label = "line",
                    modifier = Modifier.weight(1f),
                ) { text ->
                    Text(text, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 24.sp), color = Elvyn.Text)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val s = line.suggestion
                if (s != null) {
                    Text(
                        s.label() + "  ›",
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Elvyn.AccentWash)
                            .clickable(role = Role.Button) { onSuggestion(s) }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = Elvyn.Accent,
                    )
                }
                Box(Modifier.weight(1f))
                if (count > 1 && index >= 0) PageDots(count, index)
            }
        }
    }
}

@Composable
private fun PageDots(count: Int, index: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        for (i in 0 until count.coerceAtMost(7)) {
            val on = i == index.coerceAtMost(6)
            Box(
                Modifier
                    .size(width = if (on) 14.dp else 5.dp, height = 5.dp)
                    .clip(CircleShape)
                    .background(if (on) Elvyn.Accent else Elvyn.Line),
            )
        }
    }
}

/**
 * The command bar, in the spirit of a terminal prompt: plain words in, nothing sent anywhere but
 * to Elvyn on this phone.
 */
@Composable
fun CommandBar(onCommand: (String) -> Unit, modifier: Modifier = Modifier) {
    var text by remember { mutableStateOf("") }
    fun send() {
        val t = text.trim()
        if (t.isNotEmpty()) {
            onCommand(t)
            text = ""
        }
    }
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clip(shape)
            .background(Elvyn.Ink)
            .padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("›", style = TextStyle(fontFamily = Elvyn.Mono, fontSize = 20.sp, fontWeight = FontWeight.Bold), color = Elvyn.Accent)
        Box(Modifier.weight(1f).padding(vertical = 14.dp)) {
            if (text.isEmpty()) {
                Text("Tell Elvyn what to do", style = TextStyle(fontFamily = Elvyn.Mono, fontSize = 15.sp), color = Elvyn.Faint)
            }
            BasicTextField(
                value = text,
                onValueChange = { text = it.take(300) },
                singleLine = true,
                textStyle = TextStyle(fontFamily = Elvyn.Mono, fontSize = 15.sp, color = Elvyn.Text),
                cursorBrush = SolidColor(Elvyn.Accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Command for Elvyn" },
            )
        }
        Box(
            Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(if (text.isBlank()) Elvyn.SurfaceHigh else Elvyn.Brand)
                .clickable(enabled = text.isNotBlank(), role = Role.Button) { send() }
                .semantics { contentDescription = "Send to Elvyn" },
            contentAlignment = Alignment.Center,
        ) {
            Text("↑", style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold), color = if (text.isBlank()) Elvyn.Faint else Color.White)
        }
    }
}
