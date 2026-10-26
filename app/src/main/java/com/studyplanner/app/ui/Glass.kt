package com.studyplanner.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * "Glass" look: a deep gradient with soft colour glows behind translucent,
 * lightly-bordered panels. Android can't blur what's behind a panel cheaply on
 * every device, so the panels are tinted translucent layers over a background
 * that already has the glow baked in — which reads the same and costs nothing.
 */

private val Night = Color(0xFF0A0F26)
private val Indigo = Color(0xFF1A1763)
private val Teal = Color(0xFF0B4F66)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF9CC2FF),
    onPrimary = Color(0xFF0A1330),
    primaryContainer = Color(0xFF2B3B7A),
    onPrimaryContainer = Color(0xFFDCE7FF),
    secondary = Color(0xFFC1A8FF),
    onSecondary = Color(0xFF1B1040),
    secondaryContainer = Color(0x663B4C9A),
    onSecondaryContainer = Color(0xFFEAF0FF),
    tertiary = Color(0xFF7FE3D2),
    background = Night,
    onBackground = Color(0xFFEAF0FF),
    surface = Color(0xFF141A3D),
    onSurface = Color(0xFFEAF0FF),
    surfaceVariant = Color(0xFF232B5C),
    onSurfaceVariant = Color(0xFFB6C0E0),
    outline = Color(0x59FFFFFF),
    outlineVariant = Color(0x26FFFFFF),
    error = Color(0xFFFF8FA0),
    errorContainer = Color(0xFF5A1B2B),
    onErrorContainer = Color(0xFFFFDADF),
    surfaceContainer = Color(0xFF1A2150),
    surfaceContainerHigh = Color(0xFF1F2760),
    surfaceContainerHighest = Color(0xFF252E6E),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF2C4FD0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7E1FF),
    onPrimaryContainer = Color(0xFF0A1B5C),
    secondary = Color(0xFF6A4FD0),
    secondaryContainer = Color(0x66B9C6FF),
    onSecondaryContainer = Color(0xFF0A1B5C),
    background = Color(0xFFEAF0FF),
    onBackground = Color(0xFF0E1530),
    surface = Color(0xFFF4F6FF),
    onSurface = Color(0xFF0E1530),
    onSurfaceVariant = Color(0xFF475070),
    outline = Color(0x66203080),
    outlineVariant = Color(0x33203080),
    error = Color(0xFFB3261E),
)

@Composable
fun GlassTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme: ColorScheme = if (dark) DarkScheme else LightScheme
    MaterialTheme(colorScheme = scheme) {
        // Surface supplies the default text colour; the background draws behind it.
        Surface(color = Color.Transparent, contentColor = scheme.onBackground) {
            GlassBackground(dark) { content() }
        }
    }
}

/** Gradient plus a few large, soft colour glows for the glass panels to sit over. */
@Composable
fun GlassBackground(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                val w = size.width
                val h = size.height
                drawRect(
                    Brush.linearGradient(
                        colors = if (dark) listOf(Night, Indigo, Teal) else listOf(Color(0xFFE6EDFF), Color(0xFFD9D2FF), Color(0xFFCDEFF2)),
                        start = Offset(0f, 0f),
                        end = Offset(w, h),
                    ),
                )
                fun glow(color: Color, center: Offset, radius: Float) = drawRect(
                    Brush.radialGradient(listOf(color, Color.Transparent), center = center, radius = radius),
                )
                glow(Color(if (dark) 0x667C5CFF else 0x557C5CFF), Offset(w * 0.15f, h * 0.12f), w * 0.9f)
                glow(Color(if (dark) 0x5522D3C5 else 0x5522D3C5), Offset(w * 0.95f, h * 0.45f), w * 0.8f)
                glow(Color(if (dark) 0x55FF6FA8 else 0x44FF6FA8), Offset(w * 0.2f, h * 0.92f), w * 0.85f)
            },
    ) { content() }
}

private val GlassShape = RoundedCornerShape(24.dp)

private fun glassFill(dark: Boolean) = Brush.verticalGradient(
    if (dark) listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.06f))
    else listOf(Color.White.copy(alpha = 0.70f), Color.White.copy(alpha = 0.40f)),
)

private fun glassEdge(dark: Boolean) = Brush.linearGradient(
    if (dark) listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.08f), Color.White.copy(alpha = 0.28f))
    else listOf(Color.White.copy(alpha = 0.95f), Color.White.copy(alpha = 0.35f), Color.White.copy(alpha = 0.7f)),
)

/** A frosted panel: translucent fill, a bright top-left edge fading around the border. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = GlassShape,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dark = isSystemInDarkTheme()
    Column(
        modifier
            .clip(shape)
            .background(glassFill(dark))
            .border(BorderStroke(1.dp, glassEdge(dark)), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        content = content,
    )
}

/** The floating bar behind the bottom navigation. */
@Composable
fun GlassBar(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val shape = RoundedCornerShape(30.dp)
    Box(
        modifier
            .clip(shape)
            .background(if (dark) Color(0xFF10163A).copy(alpha = 0.72f) else Color.White.copy(alpha = 0.72f))
            .background(glassFill(dark))
            .border(BorderStroke(1.dp, glassEdge(dark)), shape),
    ) { content() }
}

/** A small pill label, e.g. "NOW" or "KEPT". */
@Composable
fun GlassChip(text: String, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.primary) {
    val shape = RoundedCornerShape(50)
    Text(
        text,
        modifier = modifier
            .clip(shape)
            .background(tint.copy(alpha = 0.20f))
            .border(BorderStroke(1.dp, tint.copy(alpha = 0.45f)), shape)
            .padding(horizontal = 10.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelSmall,
        color = tint,
        maxLines = 1,
        overflow = TextOverflow.Clip,
    )
}

@Composable
fun glassFieldColors(): TextFieldColors {
    val scheme = MaterialTheme.colorScheme
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = scheme.primary,
        unfocusedBorderColor = scheme.outline,
        focusedContainerColor = scheme.onSurface.copy(alpha = 0.08f),
        unfocusedContainerColor = scheme.onSurface.copy(alpha = 0.05f),
        focusedLabelColor = scheme.primary,
        unfocusedLabelColor = scheme.onSurfaceVariant,
        cursorColor = scheme.primary,
    )
}

@Composable
fun GlassField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    singleLine: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        isError = isError,
        singleLine = singleLine,
        visualTransformation = visualTransformation,
        shape = RoundedCornerShape(16.dp),
        colors = glassFieldColors(),
        modifier = modifier,
    )
}

@Composable
fun glassOutlineButtonBorder() = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)

@Composable
fun glassButtonColors() = ButtonDefaults.buttonColors()

/** Re-reads the clock every [intervalMs] so "now"-dependent UI stays current. */
@Composable
fun rememberNow(intervalMs: Long = 30_000): State<Long> =
    produceState(System.currentTimeMillis()) {
        while (true) {
            delay(intervalMs)
            value = System.currentTimeMillis()
        }
    }
