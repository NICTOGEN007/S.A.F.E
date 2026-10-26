package com.studyplanner.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.studyplanner.app.data.Recording
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private fun dayOf(r: Recording): LocalDate =
    Instant.ofEpochMilli(r.startedAt).atZone(ZoneId.systemDefault()).toLocalDate()

/** Recordings grouped as date folders (newest first), each holding its hourly clips in order. */
@Composable
fun RecordingsScreen(vm: MainViewModel, modifier: Modifier) {
    val recordings by vm.recordings.collectAsStateValue()
    val playingId by vm.nowPlayingId.collectAsStateValue()
    val status by vm.recorderStatus.collectAsStateValue()

    val days = remember(recordings) {
        recordings
            .groupBy { dayOf(it) }
            .map { (day, clips) -> day to clips.sortedBy { it.startedAt } }
            .sortedByDescending { it.first }
    }

    // Until the user opens or closes a folder, only the newest day is open.
    var toggled by remember { mutableStateOf(emptySet<Long>()) }
    val newest = days.firstOrNull()?.first?.toEpochDay()
    fun isOpen(day: LocalDate): Boolean {
        val flipped = day.toEpochDay() in toggled
        return if (day.toEpochDay() == newest) !flipped else flipped
    }

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            ScreenTitle(
                "Recordings",
                "Filed by day. Deleted after 30 days — star one to keep it for good.",
            )
        }
        if (status.recording) item(key = "live") { LiveClipCard(status.label, status.since) }
        if (recordings.isEmpty() && !status.recording) {
            item { Text("No recordings yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        days.forEach { (day, clips) ->
            val open = isOpen(day)
            item(key = "day-${day.toEpochDay()}") {
                DayHeader(
                    day = day,
                    clips = clips,
                    open = open,
                    onToggle = {
                        val d = day.toEpochDay()
                        toggled = if (d in toggled) toggled - d else toggled + d
                    },
                    onKeepAll = { keep -> vm.setKeepForAll(clips, keep) },
                )
            }
            if (open) {
                items(clips, key = { it.id }) { rec ->
                    ClipRow(
                        rec = rec,
                        playing = playingId == rec.id,
                        onPlay = { vm.togglePlayback(rec) },
                        onKeep = { vm.toggleKeep(rec) },
                        onDelete = { vm.deleteRecording(rec) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DayHeader(
    day: LocalDate,
    clips: List<Recording>,
    open: Boolean,
    onToggle: () -> Unit,
    onKeepAll: (Boolean) -> Unit,
) {
    val allKept = clips.isNotEmpty() && clips.all { it.keepForever }
    GlassCard(Modifier.fillMaxWidth(), onClick = onToggle) {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (open) Icons.Default.FolderOpen else Icons.Default.Folder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(dayTitle(day), fontWeight = FontWeight.Bold)
                Text(
                    "${clips.size} ${if (clips.size == 1) "clip" else "clips"} · " +
                        "${formatDuration(clips.sumOf { it.durationMs })} · ${formatSize(clips.sumOf { it.sizeBytes })}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { onKeepAll(!allKept) }) {
                Icon(
                    if (allKept) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = if (allKept) "Unkeep day" else "Keep whole day",
                    tint = if (allKept) Color(0xFFFFD166) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 10.dp),
            )
        }
    }
}

@Composable
private fun ClipRow(
    rec: Recording,
    playing: Boolean,
    onPlay: () -> Unit,
    onKeep: () -> Unit,
    onDelete: () -> Unit,
) {
    val end = rec.startedAt + rec.durationMs
    GlassCard(Modifier.fillMaxWidth().padding(start = 18.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(42.dp)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = if (playing) 0.45f else 0.22f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                IconButton(onClick = onPlay) {
                    Icon(
                        if (playing) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = if (playing) "Stop" else "Play",
                    )
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("${clockText(rec.startedAt)} – ${clockText(end)}", fontWeight = FontWeight.Bold)
                Text(
                    "${rec.title} · ${formatDuration(rec.durationMs)} · ${formatSize(rec.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                if (rec.uploaded) {
                    GlassChip("BACKED UP", tint = MaterialTheme.colorScheme.tertiary)
                }
            }
            IconButton(onClick = onKeep) {
                Icon(
                    if (rec.keepForever) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = "Keep",
                    tint = if (rec.keepForever) Color(0xFFFFD166) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The clip being captured right now. It joins its day folder once the hour ends. */
@Composable
private fun LiveClipCard(label: String?, since: Long?) {
    GlassCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PulsingDot()
            Column {
                Text("Recording now", fontWeight = FontWeight.Bold)
                Text(
                    "${label ?: "Class"} · since ${since?.let { clockText(it) } ?: "—"}. " +
                        "It's saved to today's folder at the end of the hour.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
