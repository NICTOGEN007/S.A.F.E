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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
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
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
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
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

// The look: a linocut print. Cream paper, black ink, one vermilion accent — the owl's own palette.
// (Names like Glass* are kept from the earlier theme so every screen picks the new look up unchanged.)

private val Paper = Color(0xFFEAE1CD)
private val PaperRaised = Color(0xFFF6EFDF)
private val PaperSunk = Color(0xFFDDD2B8)
private val Ink = Color(0xFF232323)
private val Vermilion = Color(0xFFB91C1C)

private val InkField = Color(0xFF1B1A18)
private val InkRaised = Color(0xFF282623)
private val InkHigh = Color(0xFF34312B)
private val Cream = Color(0xFFEAE1CD)
private val Ember = Color(0xFFE2573B)

/** Gold for "kept" stars. */
val Ochre = Color(0xFFD9A441)

private val LightScheme = lightColorScheme(
    primary = Vermilion,
    onPrimary = PaperRaised,
    primaryContainer = Color(0xFFF1C9BC),
    onPrimaryContainer = Color(0xFF4A0B0B),
    secondary = Color(0xFFC2410C),
    onSecondary = PaperRaised,
    secondaryContainer = Color(0xFFE4D5AF),
    onSecondaryContainer = Ink,
    tertiary = Color(0xFF3B6B58),
    onTertiary = PaperRaised,
    background = Paper,
    onBackground = Ink,
    surface = PaperRaised,
    onSurface = Ink,
    surfaceVariant = PaperSunk,
    onSurfaceVariant = Color(0xFF574F42),
    outline = Ink,
    outlineVariant = Color(0x40232323),
    error = Color(0xFF9F1239),
    onError = PaperRaised,
    errorContainer = Color(0xFFF3C5C5),
    onErrorContainer = Color(0xFF3F0A0A),
    surfaceContainer = PaperRaised,
    surfaceContainerHigh = PaperRaised,
    surfaceContainerHighest = Color(0xFFFBF6EA),
)

private val DarkScheme = darkColorScheme(
    primary = Ember,
    onPrimary = InkField,
    primaryContainer = Color(0xFF5C2318),
    onPrimaryContainer = Color(0xFFF7D9D0),
    secondary = Color(0xFFE39B54),
    onSecondary = InkField,
    secondaryContainer = Color(0xFF4A3F27),
    onSecondaryContainer = Cream,
    tertiary = Color(0xFF8FBF9F),
    onTertiary = InkField,
    background = InkField,
    onBackground = Cream,
    surface = InkRaised,
    onSurface = Cream,
    surfaceVariant = InkHigh,
    onSurfaceVariant = Color(0xFFBDB39D),
    outline = Color(0xB3EAE1CD),
    outlineVariant = Color(0x33EAE1CD),
    error = Color(0xFFFF8A7A),
    onError = InkField,
    errorContainer = Color(0xFF5A1B16),
    onErrorContainer = Color(0xFFFFDAD3),
    surfaceContainer = InkRaised,
    surfaceContainerHigh = InkHigh,
    surfaceContainerHighest = Color(0xFF3E3A33),
)

private val Display = FontFamily(
    Font(R.font.dm_serif_display, FontWeight.Normal),
    Font(R.font.dm_serif_display, FontWeight.Medium),
    Font(R.font.dm_serif_display, FontWeight.SemiBold),
    Font(R.font.dm_serif_display, FontWeight.Bold),
)

/** The chunky slab used for the stamped wordmark. */
val SlabFamily = FontFamily(Font(R.font.alfa_slab_one))

private val Base = Typography()
private val InkTypography = Typography(
    displayLarge = Base.displayLarge.copy(fontFamily = Display),
    displayMedium = Base.displayMedium.copy(fontFamily = Display),
    displaySmall = Base.displaySmall.copy(fontFamily = Display),
    headlineLarge = Base.headlineLarge.copy(fontFamily = Display),
    headlineMedium = Base.headlineMedium.copy(fontFamily = Display),
    headlineSmall = Base.headlineSmall.copy(fontFamily = Display),
    titleLarge = Base.titleLarge.copy(fontFamily = Display),
    titleMedium = Base.titleMedium.copy(fontFamily = Display, fontWeight = FontWeight.Normal),
)

private val InkShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(22.dp),
)

@Composable
fun GlassTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme: ColorScheme = if (dark) DarkScheme else LightScheme
    MaterialTheme(colorScheme = scheme, typography = InkTypography, shapes = InkShapes) {
        // Surface supplies the default text colour; the paper draws behind it.
        Surface(color = Color.Transparent, contentColor = scheme.onBackground) {
            GlassBackground(dark) { content() }
        }
    }
}

/** Paper (or, in the dark, ink-black stock): flat colour, soft aged edges and a scatter of grain. */
@Composable
fun GlassBackground(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val w = size.width
                val h = size.height
                val base = if (dark) InkField else Paper
                val fleck = if (dark) Cream else Ink
                val rnd = Random(11)
                val specks = List(520) {
                    Triple(Offset(rnd.nextFloat() * w, rnd.nextFloat() * h), 0.5f + rnd.nextFloat() * 1.3f, 0.03f + rnd.nextFloat() * 0.07f)
                }
                val fibres = List(110) {
                    val at = Offset(rnd.nextFloat() * w, rnd.nextFloat() * h)
                    val angle = rnd.nextFloat() * 6.2832f
                    val len = 6f + rnd.nextFloat() * 14f
                    Triple(at, Offset(at.x + cos(angle) * len, at.y + sin(angle) * len), 0.03f + rnd.nextFloat() * 0.05f)
                }
                val edge = Brush.radialGradient(
                    listOf(Color.Transparent, (if (dark) Color.Black else Color(0xFF8A6B2F)).copy(alpha = if (dark) 0.35f else 0.16f)),
                    center = Offset(w / 2, h / 2),
                    radius = maxOf(w, h) * 0.78f,
                )
                onDrawBehind {
                    drawRect(base)
                    drawRect(edge)
                    specks.forEach { (at, r, a) -> drawCircle(fleck.copy(alpha = a), r, at) }
                    fibres.forEach { (a, b, alpha) -> drawLine(fleck.copy(alpha = alpha), a, b, strokeWidth = 0.8f) }
                }
            },
    ) { content() }
}

/** A hard, un-blurred offset shadow, like a block that was inked a hair out of register. */
fun Modifier.inkShadow(shape: Shape, offset: Dp = 4.dp, color: Color): Modifier = drawBehind {
    val o = offset.toPx()
    val outline = shape.createOutline(size, layoutDirection, this)
    translate(o, o) { drawOutline(outline, color) }
}

@Composable
fun inkShadowColor(): Color = if (isSystemInDarkTheme()) Color(0xFF0B0A09) else Ink

@Composable
fun inkLine(): Color = MaterialTheme.colorScheme.outline

private val CardShape = RoundedCornerShape(16.dp)

/** A printed panel: raised paper, a firm ink outline and a hard offset shadow. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = CardShape,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .inkShadow(shape, 4.dp, inkShadowColor())
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(BorderStroke(2.dp, inkLine()), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        content = content,
    )
}

/** The floating bar behind the bottom navigation. */
@Composable
fun GlassBar(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier
            .inkShadow(shape, 4.dp, inkShadowColor())
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(BorderStroke(2.dp, inkLine()), shape),
    ) { content() }
}

/** A small stamped label, e.g. "NOW" or "KEPT". */
@Composable
fun GlassChip(text: String, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.primary) {
    val shape = RoundedCornerShape(6.dp)
    Text(
        text,
        modifier = modifier
            .clip(shape)
            .background(tint.copy(alpha = 0.14f))
            .border(BorderStroke(1.5.dp, tint), shape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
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
        shape = RoundedCornerShape(12.dp),
        colors = glassFieldColors(),
        modifier = modifier,
    )
}

@Composable
fun glassOutlineButtonBorder() = BorderStroke(2.dp, MaterialTheme.colorScheme.outline)

/** Solid ink buttons (cream ones in the dark); the vermilion is saved for live and selected things. */
@Composable
fun glassButtonColors() = ButtonDefaults.buttonColors(
    containerColor = MaterialTheme.colorScheme.onBackground,
    contentColor = MaterialTheme.colorScheme.background,
    disabledContainerColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.18f),
    disabledContentColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.4f),
)

/** Re-reads the clock every [intervalMs] so "now"-dependent UI stays current. */
@Composable
fun rememberNow(intervalMs: Long = 30_000): State<Long> =
    produceState(System.currentTimeMillis()) {
        while (true) {
            delay(intervalMs)
            value = System.currentTimeMillis()
        }
    }
