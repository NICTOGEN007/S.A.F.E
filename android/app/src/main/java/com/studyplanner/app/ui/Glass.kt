package com.studyplanner.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.studyplanner.app.R
import kotlinx.coroutines.delay

// The look: bento. Flat colour tiles on a quiet canvas, big rounded corners, one chunky grotesque.
// (Names like Glass* are kept from the earlier themes so every screen picks the new look up unchanged.)

/** The tile colours. Text on them is always [Bento.Ink] (white on [Bento.Blue]), in both themes. */
object Bento {
    val Ink = Color(0xFF141418)
    val Blue = Color(0xFF4059FF)
    val Lemon = Color(0xFFFFE45C)
    val Coral = Color(0xFFFF7A59)
    val Mint = Color(0xFF7DEFC0)
    val Lilac = Color(0xFFC8B7FF)
    val Sky = Color(0xFF8AD7FF)

    /** The dark floating bar behind the bottom navigation, in both themes. */
    val Bar = Color(0xFF26262E)
    val BarIdle = Color(0xFF9A9AA6)

    /** What to draw on top of a tile of colour [tile]. */
    fun on(tile: Color): Color = if (tile == Blue) Color.White else Ink

    /** Classes after the next one cycle through these. */
    val Cycle = listOf(Lemon, Coral, Mint, Lilac, Sky)
}

private val CanvasDark = Color(0xFF141418)
private val TileDark = Color(0xFF26262E)
private val TileDarkHigh = Color(0xFF30303A)
private val CanvasLight = Color(0xFFF3F3F6)
private val TileLight = Color(0xFFFFFFFF)

/** Gold for "kept" stars. */
val Ochre = Color(0xFFD9A441)

private val LightScheme = lightColorScheme(
    primary = Bento.Blue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE2FF),
    onPrimaryContainer = Color(0xFF0B1A8C),
    secondary = Color(0xFFD9502E),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE0D6),
    onSecondaryContainer = Bento.Ink,
    tertiary = Color(0xFF16805A),
    onTertiary = Color.White,
    background = CanvasLight,
    onBackground = Bento.Ink,
    surface = TileLight,
    onSurface = Bento.Ink,
    surfaceVariant = Color(0xFFE6E6EC),
    onSurfaceVariant = Color(0xFF626270),
    outline = Color(0xFFB4B4C0),
    outlineVariant = Color(0xFFDADAE2),
    error = Color(0xFFC62828),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD4),
    onErrorContainer = Color(0xFF410002),
    surfaceContainer = TileLight,
    surfaceContainerHigh = TileLight,
    surfaceContainerHighest = Color(0xFFF7F7FA),
)

private val DarkScheme = darkColorScheme(
    primary = Bento.Lemon,
    onPrimary = Bento.Ink,
    primaryContainer = Color(0xFF3A3410),
    onPrimaryContainer = Color(0xFFFFF1A8),
    secondary = Bento.Coral,
    onSecondary = Bento.Ink,
    secondaryContainer = Color(0xFF4D2A20),
    onSecondaryContainer = Color(0xFFFFDAD0),
    tertiary = Bento.Mint,
    onTertiary = Bento.Ink,
    background = CanvasDark,
    onBackground = Color(0xFFF4F4F6),
    surface = TileDark,
    onSurface = Color(0xFFF4F4F6),
    surfaceVariant = TileDarkHigh,
    onSurfaceVariant = Color(0xFFA4A4B0),
    outline = Color(0xFF5A5A66),
    outlineVariant = Color(0xFF3A3A44),
    error = Color(0xFFFF8A7A),
    onError = Bento.Ink,
    errorContainer = Color(0xFF5A1B16),
    onErrorContainer = Color(0xFFFFDAD3),
    surfaceContainer = TileDark,
    surfaceContainerHigh = TileDarkHigh,
    surfaceContainerHighest = Color(0xFF3A3A44),
)

private val Display = FontFamily(
    Font(R.font.bricolage_medium, FontWeight.Normal),
    Font(R.font.bricolage_medium, FontWeight.Medium),
    Font(R.font.bricolage_bold, FontWeight.SemiBold),
    Font(R.font.bricolage_bold, FontWeight.Bold),
    Font(R.font.bricolage_extrabold, FontWeight.ExtraBold),
)

/** The chunky slab used for the stamped wordmark on the lock screen. */
val SlabFamily = FontFamily(Font(R.font.alfa_slab_one))

private val Base = Typography()
private val BentoTypography = Typography(
    displayLarge = Base.displayLarge.copy(fontFamily = Display),
    displayMedium = Base.displayMedium.copy(fontFamily = Display),
    displaySmall = Base.displaySmall.copy(fontFamily = Display),
    headlineLarge = Base.headlineLarge.copy(fontFamily = Display),
    headlineMedium = Base.headlineMedium.copy(fontFamily = Display, fontWeight = FontWeight.Bold),
    headlineSmall = Base.headlineSmall.copy(fontFamily = Display, fontWeight = FontWeight.Bold),
    titleLarge = Base.titleLarge.copy(fontFamily = Display, fontWeight = FontWeight.Bold),
    titleMedium = Base.titleMedium.copy(fontFamily = Display, fontWeight = FontWeight.Bold),
    titleSmall = Base.titleSmall.copy(fontFamily = Display),
    bodyLarge = Base.bodyLarge.copy(fontFamily = Display),
    bodyMedium = Base.bodyMedium.copy(fontFamily = Display),
    bodySmall = Base.bodySmall.copy(fontFamily = Display),
    labelLarge = Base.labelLarge.copy(fontFamily = Display),
    labelMedium = Base.labelMedium.copy(fontFamily = Display),
    labelSmall = Base.labelSmall.copy(fontFamily = Display),
)

private val BentoShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun GlassTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme: ColorScheme = if (dark) DarkScheme else LightScheme
    MaterialTheme(colorScheme = scheme, typography = BentoTypography, shapes = BentoShapes) {
        // Surface supplies the default text colour; the canvas draws behind it.
        Surface(color = Color.Transparent, contentColor = scheme.onBackground) {
            GlassBackground(dark) { content() }
        }
    }
}

/** The canvas: one flat colour. */
@Composable
fun GlassBackground(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(if (dark) CanvasDark else CanvasLight)) { content() }
}

/** A hard, un-blurred offset shadow. Still used by the lock screen's stamped wordmark. */
fun Modifier.inkShadow(shape: Shape, offset: Dp = 4.dp, color: Color): Modifier = drawBehind {
    val o = offset.toPx()
    val outline = shape.createOutline(size, layoutDirection, this)
    translate(o, o) { drawOutline(outline, color) }
}

@Composable
fun inkShadowColor(): Color = if (isSystemInDarkTheme()) Color(0xFF0B0A09) else Bento.Ink

@Composable
fun inkLine(): Color = MaterialTheme.colorScheme.outline

private val CardShape = RoundedCornerShape(26.dp)

/**
 * A tile. Plain ones are the neutral surface; pass a [container] colour from [Bento] for a coloured one
 * (its text colour follows, so only use colour-aware text inside).
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = CardShape,
    onClick: (() -> Unit)? = null,
    container: Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit,
) {
    val onTile = if (container == MaterialTheme.colorScheme.surface) MaterialTheme.colorScheme.onSurface else Bento.on(container)
    CompositionLocalProvider(LocalContentColor provides onTile) {
        Column(
            modifier
                .clip(shape)
                .background(container)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
            content = content,
        )
    }
}

/** The floating dark pill behind the bottom navigation. */
@Composable
fun GlassBar(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.clip(CircleShape).background(Bento.Bar)) { content() }
}

/** A small label, e.g. "NOW" or "KEPT". */
@Composable
fun GlassChip(text: String, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.primary) {
    Text(
        text,
        modifier = modifier
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.18f))
            .padding(horizontal = 9.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.ExtraBold,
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
        errorBorderColor = scheme.error,
        focusedContainerColor = scheme.surface,
        unfocusedContainerColor = scheme.surface,
        errorContainerColor = scheme.surface,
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
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        isError = isError,
        singleLine = singleLine,
        maxLines = maxLines,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        shape = RoundedCornerShape(16.dp),
        colors = glassFieldColors(),
        modifier = modifier,
    )
}

@Composable
fun glassOutlineButtonBorder() = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline)

/** Solid accent buttons: lemon in the dark, blue in the light. */
@Composable
fun glassButtonColors() = ButtonDefaults.buttonColors(
    containerColor = MaterialTheme.colorScheme.primary,
    contentColor = MaterialTheme.colorScheme.onPrimary,
    disabledContainerColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.14f),
    disabledContentColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.4f),
)

/**
 * Re-reads the clock every [intervalMs] so "now"-dependent UI stays current. It only ticks while the app is on
 * screen, and reads the clock again the moment the app comes back.
 */
@Composable
fun rememberNow(intervalMs: Long = 30_000): State<Long> {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    return produceState(System.currentTimeMillis(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            value = System.currentTimeMillis()
            while (true) {
                delay(intervalMs)
                value = System.currentTimeMillis()
            }
        }
    }
}
