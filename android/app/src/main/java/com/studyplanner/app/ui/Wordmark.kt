package com.studyplanner.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.studyplanner.app.R
import kotlin.random.Random

private data class Tile(val letter: Char, val tilt: Float, val seed: Int, val red: Boolean = false)

private val TILES = listOf(
    Tile('S', -3f, 1),
    Tile('A', 2f, 2),
    Tile('F', -2f, 3, red = true),
    Tile('E', 3f, 4),
)

/** A block with knife-cut corners and slightly wobbly edges, as if gouged out of lino by hand. */
private fun chiseled(seed: Int): Shape = GenericShape { s, _ ->
    val rnd = Random(seed)
    val wobble = s.minDimension * 0.035f
    fun j() = (rnd.nextFloat() - 0.5f) * 2 * wobble
    val c = s.minDimension * 0.16f
    val w = s.width
    val h = s.height
    moveTo(c + j(), j())
    lineTo(w - c + j(), j())
    lineTo(w + j(), c + j())
    lineTo(w + j(), h - c + j())
    lineTo(w - c + j(), h + j())
    lineTo(c + j(), h + j())
    lineTo(j(), h - c + j())
    lineTo(j(), c + j())
    close()
}

/**
 * "S·A·F·E" as four printed blocks: ink (cream in the dark) with the letter cut out in paper,
 * the F in the owl's vermilion, set in the same chunky slab and slightly out of line.
 */
@Composable
fun SafeWordmark(modifier: Modifier = Modifier, tile: Dp = 46.dp) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(tile / 9)) {
        TILES.forEachIndexed { i, t ->
            if (i > 0) Box(Modifier.size(tile / 7).background(scheme.secondary, CircleShape))
            LetterBlock(t, tile)
        }
    }
}

@Composable
private fun LetterBlock(t: Tile, size: Dp) {
    val scheme = MaterialTheme.colorScheme
    val shape = chiseled(t.seed)
    val fill = if (t.red) scheme.primary else scheme.onBackground
    val letter = if (t.red) scheme.onPrimary else scheme.background
    Box(Modifier.rotate(t.tilt), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(size)
                .inkShadow(shape, size / 12, scheme.onBackground.copy(alpha = 0.28f))
                .clip(shape)
                .background(fill),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                t.letter.toString(),
                color = letter,
                fontFamily = SlabFamily,
                fontWeight = FontWeight.Normal,
                fontSize = (size.value * 0.62f).sp,
            )
        }
    }
}

/** The owl print, framed like a card so it sits on the page as part of the same system. */
@Composable
fun OwlBadge(modifier: Modifier = Modifier, size: Dp = 96.dp) {
    val shape = RoundedCornerShape(size / 6)
    Box(
        modifier
            .size(size)
            .inkShadow(shape, size / 22, inkShadowColor())
            .clip(shape)
            .border(BorderStroke(2.dp, inkLine()), shape),
    ) {
        // The print has wide paper margins; crop in so the owl fills its frame.
        Image(painterResource(R.drawable.owl_mark), contentDescription = null, modifier = Modifier.fillMaxSize().scale(1.4f))
    }
}
