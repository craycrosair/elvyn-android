package dev.elvyn.companion.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val scheme = darkColorScheme(
    primary = Elvyn.Brand,
    onPrimary = Elvyn.OnAccent,
    primaryContainer = Elvyn.AccentWash,
    onPrimaryContainer = Elvyn.Accent,
    secondary = Elvyn.Dim,
    background = Elvyn.Background,
    onBackground = Elvyn.Text,
    surface = Elvyn.Surface,
    onSurface = Elvyn.Text,
    surfaceVariant = Elvyn.SurfaceHigh,
    onSurfaceVariant = Elvyn.Dim,
    surfaceContainer = Elvyn.Surface,
    surfaceContainerHigh = Elvyn.SurfaceHigh,
    surfaceContainerHighest = Elvyn.Pressed,
    outline = Elvyn.Line,
    outlineVariant = Elvyn.Line,
    error = Elvyn.Danger,
)

/**
 * Large, tight titles and calm body text: the system sans, set the way premium apps set it, with
 * negative tracking on big sizes and generous line height below.
 */
private val type = Typography().let { base ->
    base.copy(
        displaySmall = base.displaySmall.copy(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.8).sp),
        headlineSmall = base.headlineSmall.copy(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
        titleLarge = base.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
        titleMedium = base.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp),
        bodyLarge = base.bodyLarge.copy(fontSize = 16.sp, lineHeight = 23.sp, letterSpacing = 0.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
        labelLarge = base.labelLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        labelMedium = base.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.8.sp),
    )
}

@Composable
fun ElvynTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = type) {
        // Screens draw on plain backgrounds, not Material surfaces, so set the default text colour here.
        CompositionLocalProvider(LocalContentColor provides Elvyn.Text, content = content)
    }
}

/** The mascot's lighting as a border: bright along the top edge, fading out down the sides. */
fun Modifier.rimLight(shape: Shape, strength: Float = 1f): Modifier = border(
    BorderStroke(
        1.dp,
        Brush.verticalGradient(
            0f to Elvyn.Rim.copy(alpha = Elvyn.Rim.alpha * strength),
            0.45f to Elvyn.RimFaint,
            1f to Elvyn.RimFaint,
        ),
    ),
    shape,
)

/** A surface a step above the page, lit from above like the mascot. */
fun Modifier.raised(shape: Shape = RoundedCornerShape(Elvyn.Corner), fill: Color = Elvyn.Surface): Modifier =
    clip(shape)
        .background(Brush.verticalGradient(listOf(lerp(fill, Color.White, 0.025f), fill)))
        .rimLight(shape)

/** A quiet panel: the phone's version of the device's glass pane. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    padding: PaddingValues = PaddingValues(18.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .raised()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

/** A page title in the large style, with an optional back control above it. */
@Composable
fun ScreenTitle(title: String, subtitle: String? = null, onBack: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (onBack != null) {
            Text(
                "‹  Back",
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onBack).padding(vertical = 6.dp, horizontal = 2.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = Elvyn.Accent,
            )
        }
        Text(title, style = MaterialTheme.typography.displaySmall, color = Elvyn.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier = modifier.padding(start = 4.dp, top = 14.dp, bottom = 2.dp),
        style = MaterialTheme.typography.labelMedium,
        color = Elvyn.Faint,
    )
}

@Composable
fun PrimaryAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 52.dp),
        shape = RoundedCornerShape(Elvyn.CornerSmall),
        colors = ButtonDefaults.buttonColors(
            containerColor = Elvyn.Brand,
            contentColor = Elvyn.OnAccent,
            disabledContainerColor = Elvyn.SurfaceHigh,
            disabledContentColor = Elvyn.Faint,
        ),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

@Composable
fun QuietAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 52.dp),
        shape = RoundedCornerShape(Elvyn.CornerSmall),
        border = BorderStroke(1.dp, if (danger) Elvyn.Danger.copy(alpha = 0.55f) else Elvyn.Line),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = Elvyn.Surface,
            contentColor = if (danger) Elvyn.Danger else Elvyn.Text,
            disabledContentColor = Elvyn.Faint,
        ),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

/** A small round status light with a word beside it. */
@Composable
fun StatusDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
    }
}

/** A pill-shaped label, for a state or a count. */
@Composable
fun Pill(text: String, modifier: Modifier = Modifier, color: Color = Elvyn.Accent) {
    Text(
        text,
        modifier = modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.2.sp),
        color = color,
    )
}

/** A label and its value on one line, for facts about the device. */
@Composable
fun Fact(label: String, value: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim, modifier = Modifier.padding(end = 16.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = if (mono) Elvyn.Mono else FontFamily.Default),
            color = Elvyn.Text,
        )
    }
}

/** A tappable tile for one of the device's tools: a glyph, a name and a short line. */
@Composable
fun ToolTile(
    glyph: Glyph,
    title: String,
    line: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = 118.dp,
) {
    val shape = RoundedCornerShape(Elvyn.Corner)
    Column(
        modifier
            .heightIn(min = minHeight)
            .raised(shape)
            .let { if (enabled) it.clickable(onClick = onClick) else it }
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(if (enabled) Elvyn.AccentWash else Elvyn.SurfaceHigh),
            contentAlignment = Alignment.Center,
        ) {
            GlyphIcon(glyph, if (enabled) Elvyn.Accent else Elvyn.Faint)
        }
        Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled) Elvyn.Text else Elvyn.Faint)
        Text(
            if (enabled) line else "Not in this firmware",
            style = MaterialTheme.typography.bodyMedium,
            color = Elvyn.Dim,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
