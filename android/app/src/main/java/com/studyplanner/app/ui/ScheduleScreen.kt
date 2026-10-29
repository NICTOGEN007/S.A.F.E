@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.studyplanner.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.studyplanner.app.data.ScheduleSlot
import com.studyplanner.app.recording.RecordingPlan
import java.time.LocalDate

@Composable
fun ScheduleScreen(vm: MainViewModel, modifier: Modifier) {
    val slots by vm.slots.collectAsStateValue()
    val skipDates by vm.skipDates.collectAsStateValue()
    val context = LocalContext.current
    val now by rememberNow()
    var editing by remember { mutableStateOf<ScheduleSlot?>(null) }
    var showEditor by remember { mutableStateOf(false) }

    val skip = remember(skipDates) { skipDates.map { it.epochDay }.toSet() }
    val activeSlotId = remember(slots, skip, now) { RecordingPlan.activeAt(slots, skip, now)?.slot?.id }

    fun pickSkipDate() {
        val today = LocalDate.now()
        DatePickerDialog(
            context,
            { _, y, m, d -> vm.addSkipDate(LocalDate.of(y, m + 1, d).toEpochDay()) },
            today.year, today.monthValue - 1, today.dayOfMonth,
        ).show()
    }

    var selectedDay by remember { mutableStateOf(LocalDate.now().dayOfWeek.value - 1) }
    val nextSlotId = remember(slots, skip, now) { RecordingPlan.nextStart(slots, skip, now)?.first?.id }
    val shown = remember(slots, selectedDay) {
        slots.filter { (it.daysMask shr selectedDay) and 1 == 1 }.sortedBy { it.startMinute }
    }

    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        floatingActionButton = {
            BentoFab(onClick = { editing = null; showEditor = true }, description = "Add class")
        },
    ) { inner ->
        LazyColumn(
            Modifier.padding(inner).fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { BentoHeader("Schedule", if (slots.size == 1) "1 class" else "${slots.size} classes") }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    DAY_LABELS.forEachIndexed { i, name ->
                        Pill(name, selected = i == selectedDay, onClick = { selectedDay = i }, modifier = Modifier.weight(1f), hPad = 2.dp)
                    }
                }
            }
            if (slots.isEmpty()) {
                item { Text("No classes yet. Tap + to add one.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else if (shown.isEmpty()) {
                item {
                    Text(
                        "No classes on ${DAY_LABELS[selectedDay]}. Tap + to add one.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            itemsIndexed(shown, key = { _, it -> it.id }) { index, slot ->
                val live = slot.id == activeSlotId
                val color = if (live || slot.id == nextSlotId) Bento.Blue else Bento.Cycle[index % Bento.Cycle.size]
                BentoTile(Modifier.fillMaxWidth().dimmed(!slot.enabled), color, onClick = { editing = slot; showEditor = true }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TileLabel("${minuteToText(slot.startMinute)} – ${minuteToText(slot.endMinute)}")
                                if (live) GlassChip("NOW", tint = Bento.Lemon)
                                else if (slot.id == nextSlotId) GlassChip("NEXT", tint = Bento.Lemon)
                            }
                            Text(slot.label.ifBlank { "Class" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                            TileNote(daysText(slot.daysMask))
                        }
                        Switch(
                            checked = slot.enabled,
                            onCheckedChange = { vm.saveSlot(slot.copy(enabled = it)) },
                            colors = if (color == Bento.Blue) SwitchDefaults.colors(
                                checkedThumbColor = Bento.Blue, checkedTrackColor = Color.White, checkedBorderColor = Color.White,
                                uncheckedThumbColor = Color.White, uncheckedTrackColor = Color.Transparent, uncheckedBorderColor = Color.White,
                            ) else inkSwitchColors(),
                        )
                        IconButton(onClick = { vm.deleteSlot(slot) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete")
                        }
                    }
                }
            }

            item {
                Row(
                    Modifier.fillMaxWidth().padding(start = 4.dp, top = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Skip dates", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
                        Text(
                            "No recording on these days",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = { pickSkipDate() }) { Text("Add") }
                }
            }
            if (skipDates.isEmpty()) {
                item {
                    Text(
                        "None — recording follows your class days.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            items(skipDates, key = { it.epochDay }) { date ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(formatEpochDay(date.epochDay))
                        IconButton(onClick = { vm.removeSkipDate(date) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Remove")
                        }
                    }
                }
            }
        }
    }

    if (showEditor) {
        SlotEditorDialog(
            initial = editing,
            skipEpochDays = skip,
            onDismiss = { showEditor = false },
            onSave = { vm.saveSlot(it); showEditor = false },
        )
    }
}

@Composable
private fun SlotEditorDialog(
    initial: ScheduleSlot?,
    skipEpochDays: Set<Long>,
    onDismiss: () -> Unit,
    onSave: (ScheduleSlot) -> Unit,
) {
    val context = LocalContext.current
    var label by remember { mutableStateOf(initial?.label ?: "") }
    var daysMask by remember { mutableStateOf(initial?.daysMask ?: 0) }
    var start by remember { mutableStateOf(initial?.startMinute ?: 9 * 60) }
    var end by remember { mutableStateOf(initial?.endMinute ?: 10 * 60) }

    val weekdays = 0b0011111
    val everyDay = 0b1111111

    val draft = ScheduleSlot(
        id = initial?.id ?: 0, label = label, daysMask = daysMask,
        startMinute = start, endMinute = end, enabled = true,
    )
    // Saving a class that's already under way starts recording straight away; say so.
    val inProgress = daysMask != 0 && end > start &&
        RecordingPlan.activeAt(listOf(draft), skipEpochDays, System.currentTimeMillis()) != null

    fun pickTime(current: Int, onPicked: (Int) -> Unit) {
        // 12-hour clock with AM/PM — the labels below spell out midnight and noon.
        TimePickerDialog(context, { _, h, m -> onPicked(h * 60 + m) }, current / 60, current % 60, false).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        confirmButton = {
            TextButton(
                enabled = daysMask != 0 && end > start,
                onClick = { onSave(draft.copy(label = label.trim())) },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text(if (initial == null) "Add class" else "Edit class") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                GlassField(label, { label = it }, "Label", Modifier.fillMaxWidth())

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DAY_LABELS.forEachIndexed { i, name ->
                            FilterChip(
                                selected = (daysMask shr i) and 1 == 1,
                                onClick = { daysMask = daysMask xor (1 shl i) },
                                label = { Text(name) },
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { daysMask = weekdays }) { Text("Weekdays") }
                        TextButton(onClick = { daysMask = everyDay }) { Text("Every day") }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { pickTime(start) { start = it } }, modifier = Modifier.fillMaxWidth()) {
                        Text("Starts  ${minuteToText(start, spellOut = true)}")
                    }
                    OutlinedButton(onClick = { pickTime(end) { end = it } }, modifier = Modifier.fillMaxWidth()) {
                        Text("Ends  ${minuteToText(end, spellOut = true)}")
                    }
                }

                when {
                    end <= start -> Text(
                        "The end time must be after the start time.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    inProgress -> Text(
                        "This class is on right now — recording starts as soon as you save.",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    else -> Text(
                        "Recorded in one-hour parts, filed under each day.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
    )
}
