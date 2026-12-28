package com.elvyn.core.designsystem

import android.content.Context
import android.provider.Settings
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val ElvynDarkScheme = darkColorScheme(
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
    onError = Elvyn.Ink,
)

private val ElvynTypography = Typography().let { base ->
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
    // Dark-only theme matching authoritative ELVYN reference pack. No shadows, no glass effects.
    MaterialTheme(colorScheme = ElvynDarkScheme, typography = ElvynTypography) {
        CompositionLocalProvider(LocalContentColor provides Elvyn.Text, content = content)
    }
}

fun isReducedMotionEnabled(context: Context): Boolean = try {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
} catch (_: Exception) {
    false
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

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    padding: PaddingValues = PaddingValues(18.dp),
    fill: Color = Elvyn.Surface,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .raised(RoundedCornerShape(Elvyn.Corner), fill = fill)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
fun ScreenTitle(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (onBack != null) {
            Text(
                "‹  Back",
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = onBack)
                    .padding(vertical = 8.dp, horizontal = 6.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = Elvyn.Accent,
            )
        }
        Text(
            title,
            style = MaterialTheme.typography.displaySmall,
            color = Elvyn.Text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim)
        }
    }
}

@Composable
fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(start = 4.dp, top = 14.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = Elvyn.TertiaryReadable,
        )
        if (actionText != null && onAction != null) {
            Text(
                actionText,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = onAction)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge,
                color = Elvyn.Accent,
            )
        }
    }
}

@Composable
fun PrimaryAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        shape = RoundedCornerShape(Elvyn.CornerSmall),
        colors = ButtonDefaults.buttonColors(
            containerColor = Elvyn.Brand,
            contentColor = Elvyn.OnAccent,
            disabledContainerColor = Elvyn.SurfaceHigh,
            disabledContentColor = Elvyn.TertiaryReadable,
        ),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun QuietAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        shape = RoundedCornerShape(Elvyn.CornerSmall),
        border = BorderStroke(1.dp, if (danger) Elvyn.Danger.copy(alpha = 0.55f) else Elvyn.Line),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = Elvyn.Surface,
            contentColor = if (danger) Elvyn.Danger else Elvyn.Text,
            disabledContentColor = Elvyn.TertiaryReadable,
        ),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun StatusDot(color: Color, label: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = Elvyn.Dim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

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
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Technical facts that most people never need. Closed until somebody taps it. */
@Composable
fun Details(content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            if (open) "Hide details" else "Show details",
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button) { open = !open }
                .padding(vertical = 6.dp),
            style = MaterialTheme.typography.labelLarge,
            color = Elvyn.Accent,
        )
        if (open) content()
    }
}

@Composable
fun Fact(label: String, value: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Elvyn.Dim, modifier = Modifier.padding(end = 12.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = if (mono) Elvyn.Mono else FontFamily.Default,
                textAlign = TextAlign.End,
            ),
            color = Elvyn.Text,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
fun ToolTile(
    glyph: Glyph,
    title: String,
    line: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    disabledText: String = "Unavailable",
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
        Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled) Elvyn.Text else Elvyn.TertiaryReadable)
        Text(
            if (enabled) line else disabledText,
            style = MaterialTheme.typography.bodyMedium,
            color = Elvyn.Dim,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
