package com.studyplanner.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Shared pieces of the bento look: coloured tiles, small caps labels, pills, the round check and the tilted add button.

/** A coloured tile. Text and icons inside default to the right colour for [color]. */
@Composable
fun BentoTile(
    modifier: Modifier = Modifier,
    color: Color,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassCard(modifier, onClick = onClick, container = color) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(3.dp), content = content)
    }
}

/** "NEXT CLASS" style caption at the top of a tile. */
@Composable
fun TileLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = 0.6.sp,
        color = LocalContentColor.current.copy(alpha = 0.68f),
    )
}

/** Secondary line inside a tile. */
@Composable
fun TileNote(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = 0.74f))
}

/** Screen title with a small grey note on the right. */
@Composable
fun BentoHeader(title: String, note: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold)
        if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A selectable pill, for day and filter rows. */
@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, hPad: Dp = 15.dp) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text,
        modifier
            .clip(CircleShape)
            .background(if (selected) scheme.onBackground else scheme.surface)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = hPad, vertical = 9.dp),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = if (selected) scheme.background else scheme.onSurfaceVariant,
        maxLines = 1,
    )
}

/** The round tick: a ring when open, a mint disc when done. */
@Composable
fun BentoCheck(done: Boolean, onClick: () -> Unit, ring: Color = LocalContentColor.current) {
    Box(
        Modifier
            .size(28.dp)
            .clip(CircleShape)
            .then(if (done) Modifier.background(Bento.Mint) else Modifier.border(2.5.dp, ring, CircleShape))
            .clickable(role = Role.Checkbox, onClick = onClick)
            .semantics { contentDescription = if (done) "Done" else "Not done" },
        contentAlignment = Alignment.Center,
    ) {
        if (done) Icon(Icons.Default.Check, contentDescription = null, tint = Bento.Ink, modifier = Modifier.size(18.dp))
    }
}

/** The lemon add button, set a little off-square. */
@Composable
fun BentoFab(onClick: () -> Unit, description: String, icon: ImageVector = Icons.Default.Add, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(58.dp)
            .rotate(-6f)
            .clip(RoundedCornerShape(20.dp))
            .background(Bento.Lemon)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = Bento.Ink, modifier = Modifier.size(26.dp)) }
}

/** A round ink button for a tile corner, e.g. the mic. */
@Composable
fun InkDisc(icon: ImageVector, tint: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(42.dp).clip(CircleShape).background(Bento.Ink), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = tint)
    }
}

/** Dark button for use on a coloured tile. */
@Composable
fun inkButtonColors() = ButtonDefaults.buttonColors(
    containerColor = Bento.Ink,
    contentColor = Color.White,
    disabledContainerColor = Bento.Ink.copy(alpha = 0.25f),
    disabledContentColor = Bento.Ink.copy(alpha = 0.5f),
)

/** A switch that reads on a coloured tile. */
@Composable
fun inkSwitchColors(): SwitchColors = SwitchDefaults.colors(
    checkedThumbColor = Bento.Lemon,
    checkedTrackColor = Bento.Ink,
    checkedBorderColor = Bento.Ink,
    uncheckedThumbColor = Bento.Ink,
    uncheckedTrackColor = Color.Transparent,
    uncheckedBorderColor = Bento.Ink,
)

fun Modifier.dimmed(on: Boolean): Modifier = if (on) alpha(0.45f) else this
