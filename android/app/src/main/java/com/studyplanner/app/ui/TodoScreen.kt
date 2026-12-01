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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.AlarmOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.studyplanner.app.data.TodoTask
import com.studyplanner.app.todo.TodoSchedule
import java.time.LocalDate
import java.time.ZoneId

internal fun isDoneNow(task: TodoTask, today: Long) =
    if (task.repeating) task.doneOn == today else task.doneOn >= 0

private fun overdue(task: TodoTask, now: Long): Boolean {
    if (task.repeating || task.doneOn >= 0) return false
    val at = TodoSchedule.occurrenceOn(task, LocalDate.ofEpochDay(task.dateEpochDay)) ?: return false
    return at < now
}

private enum class TodoFilter(val label: String) { All("All"), Today("Today"), Repeating("Repeating") }

/** When a task is due, for its card: "Weekdays · 9:00 AM" or "Tomorrow · 6:30 PM". */
private fun whenLine(task: TodoTask, today: LocalDate): String {
    val time = minuteToText(task.minuteOfDay)
    if (task.repeating) return "${daysText(task.daysMask)} · $time"
    val date = LocalDate.ofEpochDay(task.dateEpochDay)
    val day = when (date) {
        today -> "Today"
        today.plusDays(1) -> "Tomorrow"
        today.minusDays(1) -> "Yesterday"
        else -> formatEpochDay(task.dateEpochDay)
    }
    return "$day · $time"
}

/**
 * To-do list. A task is either one-time (a date) or repeats weekly on chosen days, each with a time. If its
 * alarm is on, the phone buzzes five times at that time and then goes quiet (see `todo/TodoAlarmReceiver`).
 */
@Composable
fun TodoScreen(vm: MainViewModel, modifier: Modifier) {
    val tasks by vm.todos.collectAsStateValue()
    val now by rememberNow()
    var editing by remember { mutableStateOf<TodoTask?>(null) }
    var showEditor by remember { mutableStateOf(false) }

    val today = remember(now) { LocalDate.now() }
    val ordered = remember(tasks, now) {
        val todayEpoch = today.toEpochDay()
        tasks.sortedBy { t ->
            when {
                isDoneNow(t, todayEpoch) -> Long.MAX_VALUE
                else -> TodoSchedule.nextAfter(t, now)
                    ?: TodoSchedule.latestAtOrBefore(t, now) // an overdue one-time task comes first
                    ?: Long.MAX_VALUE - 1
            }
        }
    }
    val open = ordered.count { !isDoneNow(it, today.toEpochDay()) }

    var filter by remember { mutableStateOf(TodoFilter.All) }
    val dow = today.dayOfWeek.value - 1
    val shown = remember(ordered, filter, now) {
        ordered.filter {
            when (filter) {
                TodoFilter.All -> true
                TodoFilter.Today ->
                    if (it.repeating) (it.daysMask shr dow) and 1 == 1 else it.dateEpochDay <= today.toEpochDay()
                TodoFilter.Repeating -> it.repeating
            }
        }
    }

    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        floatingActionButton = {
            BentoFab(onClick = { editing = null; showEditor = true }, description = "Add task")
        },
    ) { inner ->
        LazyColumn(
            Modifier.padding(inner).fillMaxSize(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { BentoHeader("To-do", "$open open") }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TodoFilter.entries.forEach { f -> Pill(f.label, selected = filter == f, onClick = { filter = f }) }
                }
            }

            if (tasks.isEmpty()) {
                item { Text("No tasks yet. Tap + to add one — it can buzz your phone when it's due.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else if (shown.isEmpty()) {
                item { Text("Nothing here.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp)) }
            }

            items(shown, key = { it.id }) { task ->
                val done = isDoneNow(task, today.toEpochDay())
                val late = overdue(task, now)
                val tile: Color? = when {
                    done -> null
                    task.repeating -> Bento.Lilac
                    late || task.dateEpochDay <= today.toEpochDay() -> Bento.Coral
                    task.dateEpochDay == today.toEpochDay() + 1 -> Bento.Lemon
                    else -> Bento.Mint
                }
                GlassCard(
                    Modifier.fillMaxWidth(),
                    onClick = { editing = task; showEditor = true },
                    container = tile ?: MaterialTheme.colorScheme.surface,
                ) {
                    Row(
                        Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BentoCheck(done = done, onClick = { vm.toggleTask(task) })
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                task.title,
                                style = MaterialTheme.typography.titleMedium,
                                textDecoration = if (done) TextDecoration.LineThrough else null,
                                color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else LocalContentColor.current,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(
                                    if (task.alarm) Icons.Default.Alarm else Icons.Default.AlarmOff,
                                    contentDescription = if (task.alarm) "Alarm on" else "Alarm off",
                                    modifier = Modifier.size(14.dp),
                                    tint = LocalContentColor.current.copy(alpha = if (done) 0.5f else 0.75f),
                                )
                                Text(
                                    whenLine(task, today),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else LocalContentColor.current.copy(alpha = 0.75f),
                                )
                                if (late) GlassChip("OVERDUE", tint = Bento.Ink)
                            }
                        }
                        IconButton(onClick = { vm.deleteTask(task) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = LocalContentColor.current.copy(alpha = 0.6f))
                        }
                    }
                }
            }
        }
    }

    if (showEditor) {
        TaskEditorDialog(
            initial = editing,
            onDismiss = { showEditor = false },
            onSave = { vm.saveTask(it); showEditor = false },
        )
    }
}

/** [offerAlarm] false hides the alarm switch: used for reminders made by the on-phone AI, which never set an alarm. */
@Composable
internal fun TaskEditorDialog(initial: TodoTask?, onDismiss: () -> Unit, onSave: (TodoTask) -> Unit, offerAlarm: Boolean = true) {
    val context = LocalContext.current
    val today = LocalDate.now()
    var title by remember { mutableStateOf(initial?.title ?: "") }
    var weekly by remember { mutableStateOf(initial?.repeating ?: false) }
    var daysMask by remember { mutableStateOf(initial?.daysMask ?: 0) }
    var date by remember { mutableStateOf(initial?.takeIf { !it.repeating }?.dateEpochDay ?: today.toEpochDay()) }
    var minute by remember { mutableStateOf(initial?.minuteOfDay ?: ((java.time.LocalTime.now().hour + 1) % 24) * 60) }
    var alarm by remember { mutableStateOf(initial?.alarm ?: true) }

    val weekdays = 0b0011111
    val everyDay = 0b1111111

    val draft = TodoTask(
        id = initial?.id ?: 0,
        title = title,
        minuteOfDay = minute,
        daysMask = if (weekly) daysMask else 0,
        dateEpochDay = if (weekly) 0 else date,
        alarm = alarm,
        // Changing when a task is due makes it a fresh, not-yet-done task.
        doneOn = if (initial != null && initial.minuteOfDay == minute &&
            initial.daysMask == (if (weekly) daysMask else 0) &&
            initial.dateEpochDay == (if (weekly) 0L else date)
        ) initial.doneOn else -1,
    )
    val passed = alarm && !weekly &&
        (TodoSchedule.occurrenceOn(draft, LocalDate.ofEpochDay(date), ZoneId.systemDefault()) ?: 0L) <= System.currentTimeMillis()

    fun pickTime() {
        TimePickerDialog(context, { _, h, m -> minute = h * 60 + m }, minute / 60, minute % 60, false).show()
    }

    fun pickDate() {
        val d = LocalDate.ofEpochDay(date)
        DatePickerDialog(
            context,
            { _, y, m, day -> date = LocalDate.of(y, m + 1, day).toEpochDay() },
            d.year, d.monthValue - 1, d.dayOfMonth,
        ).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank() && (!weekly || daysMask != 0),
                onClick = { onSave(draft) },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text(if (initial == null) "New task" else "Edit task") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                GlassField(title, { title = it }, "Task", Modifier.fillMaxWidth())

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !weekly, onClick = { weekly = false }, label = { Text("One time") })
                    FilterChip(
                        selected = weekly,
                        onClick = {
                            weekly = true
                            // Start with the day of the week it was going to happen on.
                            if (daysMask == 0) daysMask = 1 shl (LocalDate.ofEpochDay(date).dayOfWeek.value - 1)
                        },
                        label = { Text("Repeats weekly") },
                    )
                }

                if (weekly) {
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
                } else {
                    OutlinedButton(onClick = ::pickDate, modifier = Modifier.fillMaxWidth()) {
                        Text("Date  ${formatEpochDay(date)}")
                    }
                }

                OutlinedButton(onClick = ::pickTime, modifier = Modifier.fillMaxWidth()) {
                    Text("Time  ${minuteToText(minute, spellOut = true)}")
                }

                if (offerAlarm) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Buzz at this time", fontWeight = FontWeight.Bold)
                        Text(
                            "Five buzzes, no sound.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = alarm, onCheckedChange = { alarm = it })
                }

                if (offerAlarm && passed) {
                    Text(
                        "That time has already passed, so it won't buzz.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
    )
}
