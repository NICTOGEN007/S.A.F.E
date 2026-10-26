package com.studyplanner.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.studyplanner.app.data.DestroyReport
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private data class WipeLine(val label: String, val detail: String)

private fun count(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"

/**
 * Shown the moment the lockdown password is typed. By then the keys are already destroyed and the files are
 * being deleted — this is just the show: ink bars sweep across what was lost, a red stamp lands on each,
 * then the verdict hits. When it's over (and the wipe really has finished) the app closes itself.
 */
@Composable
fun SelfDestructScreen(report: DestroyReport?, onFinished: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val lines = listOf(
        WipeLine("Recordings", report?.let { count(it.recordings, "clip") } ?: "…"),
        WipeLine("Vault files", report?.let { count(it.vaultFiles, "file") } ?: "…"),
        WipeLine("Schedule & tasks", report?.let { count(it.classes + it.tasks, "item") } ?: "…"),
        WipeLine("Keys & passwords", "destroyed"),
        WipeLine("Settings & logs", "erased"),
    )

    var struck by remember { mutableIntStateOf(0) }
    var verdict by remember { mutableStateOf(false) }
    // A tap can end the show early, but only once the verdict has had time to be read; stray taps from
    // the wait for the unlock must not close it the instant it appears.
    var skippable by remember { mutableStateOf(false) }
    val shake = remember { Animatable(0f) }
    val slam = remember { Animatable(3.2f) }
    val flash = remember { Animatable(0f) }
    val finished by rememberUpdatedState(onFinished)

    LaunchedEffect(Unit) {
        delay(900)
        for (i in 1..lines.size) {
            struck = i
            delay(720)
        }
        delay(350)
        verdict = true
    }
    LaunchedEffect(verdict) {
        if (!verdict) return@LaunchedEffect
        launch { flash.snapTo(0.45f); flash.animateTo(0f, tween(800)) }
        launch { slam.animateTo(1f, spring(dampingRatio = 0.4f, stiffness = 520f)) }
        repeat(8) { shake.animateTo(if (it % 2 == 0) 16f else -16f, tween(45)) }
        shake.animateTo(0f, tween(70))
    }
    LaunchedEffect(verdict) {
        if (verdict) {
            delay(3500)
            skippable = true
        }
    }
    // Leave only after the verdict has been on screen a good while and the wipe has really finished.
    LaunchedEffect(verdict, report != null) {
        if (verdict && report != null) {
            delay(7500)
            finished()
        }
    }

    val rumble by rememberInfiniteTransition(label = "rumble").animateFloat(
        -2.5f, 2.5f, infiniteRepeatable(tween(70, easing = LinearEasing), RepeatMode.Reverse), label = "rumble",
    )

    Box(
        Modifier
            .fillMaxSize()
            .clickable(
                enabled = skippable && report != null,
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
            ) { finished() },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 24.dp)
                .offset { IntOffset(shake.value.roundToInt(), 0) },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
        ) {
            Box(contentAlignment = Alignment.BottomEnd) {
                OwlBadge(Modifier.rotate(if (verdict) 0f else rumble), size = 128.dp)
                if (verdict) {
                    Text(
                        "WIPED",
                        fontFamily = SlabFamily,
                        fontSize = 26.sp,
                        color = scheme.primary,
                        modifier = Modifier
                            .offset(x = 22.dp, y = 14.dp)
                            .graphicsLayer { scaleX = slam.value; scaleY = slam.value; rotationZ = -12f }
                            .background(scheme.background)
                            .border(3.dp, scheme.primary, RoundedCornerShape(6.dp))
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }

            Crossfade(verdict, label = "headline") { done ->
                Text(
                    if (done) "You couldn't fool me." else "Wiping this phone…",
                    style = if (done) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
            }

            AnimatedVisibility(verdict, enter = fadeIn(tween(500)) + slideInVertically(tween(500)) { it / 3 }) {
                Text("Everything on this phone is gone.", style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            }

            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                lines.forEachIndexed { i, line -> WipeRow(line, struck = i < struck) }
            }
        }
        // The red flash as the verdict lands; drawn over everything, never intercepts a tap.
        Box(Modifier.fillMaxSize().background(scheme.primary.copy(alpha = flash.value)))
    }
}

/** A row that gets inked out: a black bar sweeps across it, flipping the text to paper-on-ink, then a stamp lands. */
@Composable
private fun WipeRow(line: WipeLine, struck: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val sweep by animateFloatAsState(if (struck) 1f else 0f, tween(520, easing = FastOutSlowInEasing), label = "sweep")
    val stampScale = remember { Animatable(2.6f) }
    LaunchedEffect(struck) {
        if (struck) {
            delay(460)
            stampScale.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = 600f))
        }
    }
    val covered = remember(sweep) {
        object : Shape {
            override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: LayoutDirection, density: Density) =
                Outline.Rectangle(Rect(0f, 0f, size.width * sweep, size.height))
        }
    }

    @Composable
    fun Words(color: Color, detailColor: Color) {
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(line.label, style = MaterialTheme.typography.titleMedium, color = color, maxLines = 1)
                Text(line.detail, style = MaterialTheme.typography.bodySmall, color = detailColor, maxLines = 1)
            }
            Box(Modifier.width(76.dp))
        }
    }

    Box(Modifier.fillMaxWidth().height(58.dp).clip(RoundedCornerShape(6.dp))) {
        Words(scheme.onSurface, scheme.onSurfaceVariant)
        Canvas(Modifier.fillMaxSize()) {
            if (sweep > 0f) {
                val w = size.width * sweep
                val h = size.height
                // A hand-cut slant on the leading edge, like a stroke of the ink roller.
                drawPath(
                    Path().apply {
                        moveTo(0f, 0f); lineTo(w, 0f); lineTo(w - h * 0.18f, h); lineTo(0f, h); close()
                    },
                    scheme.onBackground,
                )
            }
        }
        Box(Modifier.fillMaxSize().clip(covered)) { Words(scheme.background, scheme.background.copy(alpha = 0.7f)) }
        if (struck && sweep > 0.95f) {
            Text(
                "GONE",
                fontFamily = SlabFamily,
                fontSize = 15.sp,
                color = scheme.primary,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 12.dp)
                    .graphicsLayer { scaleX = stampScale.value; scaleY = stampScale.value; rotationZ = -8f }
                    .background(scheme.background)
                    .border(2.dp, scheme.primary, RoundedCornerShape(4.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}
