@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.studyplanner.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.size
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.studyplanner.app.data.NewsItem
import com.studyplanner.app.news.NewsTopic

private enum class NewsFilter(val label: String, val topic: NewsTopic?) {
    Brief("Brief", null),
    World("World", NewsTopic.World),
    Tech("Tech", NewsTopic.Tech),
    Science("Science", NewsTopic.Science),
    Jobs("Jobs", NewsTopic.Jobs),
}

/** Each topic keeps its colour everywhere it appears. */
internal fun topicColor(topic: NewsTopic): Color = when (topic) {
    NewsTopic.World -> Bento.Lilac
    NewsTopic.Tech -> Bento.Sky
    NewsTopic.Science -> Bento.Mint
    NewsTopic.Jobs -> Bento.Lemon
}

private fun topicOf(item: NewsItem): NewsTopic = NewsTopic.entries.firstOrNull { it.name == item.topic } ?: NewsTopic.World

/** The daily brief: each topic's best few, biggest story first. */
internal fun briefOf(items: List<NewsItem>, enabled: Set<NewsTopic> = NewsTopic.entries.toSet()): List<NewsItem> =
    items.filter { it.inBrief && topicOf(it) in enabled }.sortedByDescending { it.score }

/**
 * The News tab: a short daily brief, or one topic's stories. Pull down to refresh. A story opens in the in-app reader.
 */
@Composable
fun NewsScreen(vm: MainViewModel, modifier: Modifier) {
    val items by vm.news.collectAsStateValue()
    val refreshing by vm.newsRefreshing.collectAsStateValue()
    val updatedAt by vm.newsUpdatedAt.collectAsStateValue()
    val offline by vm.newsOffline.collectAsStateValue()
    val topics by vm.newsTopics.collectAsStateValue()
    val aiBrief by vm.aiBriefOn.collectAsStateValue()
    val summary by vm.briefSummary.collectAsStateValue()
    val now by rememberNow()
    var picked by remember { mutableStateOf(NewsFilter.Brief) }
    // The story open in the in-app reader, by id so a refresh underneath it doesn't close it.
    var readingId by rememberSaveable { mutableStateOf<String?>(null) }
    val reading = readingId?.let { id -> items.firstOrNull { it.id == id } }
    // A topic switched off in Settings can't stay selected.
    val filter = if (picked.topic == null || picked.topic in topics) picked else NewsFilter.Brief

    LaunchedEffect(Unit) { vm.refreshNews() }

    val shown = remember(items, filter, topics) {
        when (val topic = filter.topic) {
            null -> briefOf(items, topics)
            else -> items.filter { it.topic == topic.name }.sortedBy { it.rank }
        }
    }

    // The on-phone summary of the brief: written once per refresh, and only when that feature is on.
    LaunchedEffect(aiBrief, filter, updatedAt, shown) {
        if (aiBrief && filter == NewsFilter.Brief && reading == null) vm.loadBriefSummary(shown, updatedAt)
    }

    if (reading != null) {
        ReaderScreen(vm, reading, now, onBack = { readingId = null }, modifier = modifier)
        return
    }

    PullToRefreshBox(isRefreshing = refreshing, onRefresh = { vm.refreshNews(force = true) }, modifier = modifier) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { BentoHeader("News", if (updatedAt > 0) "Updated ${clockText(updatedAt)}" else null) }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NewsFilter.entries.filter { it.topic == null || it.topic in topics }.forEach { f ->
                        Pill(f.label, selected = filter == f, onClick = { picked = f })
                    }
                }
            }

            if (offline) {
                item {
                    BentoTile(Modifier.fillMaxWidth(), Bento.Coral) {
                        Text("Can't reach the news sites", style = MaterialTheme.typography.titleMedium)
                        TileNote(if (items.isEmpty()) "Check your connection, then pull down to try again." else "Showing the last stories we got. Pull down to try again.")
                    }
                }
            }

            if (aiBrief && filter == NewsFilter.Brief && shown.isNotEmpty()) {
                item { BriefSummaryTile(summary, onRedo = { vm.loadBriefSummary(shown, updatedAt, force = true) }) }
            }

            if (shown.isEmpty() && !offline) {
                item {
                    BentoTile(Modifier.fillMaxWidth(), MaterialTheme.colorScheme.surface) {
                        Text(if (refreshing) "Fetching the news…" else "No stories yet", style = MaterialTheme.typography.titleMedium)
                        TileNote(if (refreshing) "This takes a few seconds." else "Pull down to refresh.")
                    }
                }
            }

            items(shown.size, key = { shown[it].id }) { index ->
                val item = shown[index]
                val color = if (index == 0 && filter == NewsFilter.Brief) Bento.Blue else topicColor(topicOf(item))
                StoryTile(item, color, big = index == 0, now = now, onOpen = { readingId = item.id })
            }

            if (shown.isNotEmpty()) {
                item {
                    BentoTile(Modifier.fillMaxWidth(), MaterialTheme.colorScheme.surface) {
                        Text("You're caught up", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
                        TileNote("New stories arrive every few hours.")
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryTile(item: NewsItem, color: Color, big: Boolean, now: Long, onOpen: () -> Unit) {
    BentoTile(Modifier.fillMaxWidth(), color, onClick = onOpen) {
        TileLabel(topicOf(item).label)
        Text(
            item.title,
            style = if (big) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            fontSize = if (big) 24.sp else 17.sp,
            lineHeight = if (big) 28.sp else 22.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = if (big) 6 else 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = 2.dp),
        )
        TileNote(storyMeta(item, now))
    }
}

/** "BBC News · 3 h ago · 5 outlets": the outlet count shows when more than one reported it. */
internal fun storyMeta(item: NewsItem, now: Long): String =
    buildString {
        append(item.source).append(" · ").append(agoText(item.publishedAt, now))
        if (item.coverage >= 2) append(" · ").append(item.coverage).append(" outlets")
    }

/** "Today in brief": the model's few lines on the brief's stories, streamed in as they are written. */
@Composable
private fun BriefSummaryTile(summary: MainViewModel.BriefSummary, onRedo: () -> Unit) {
    BentoTile(Modifier.fillMaxWidth(), Bento.Mint) {
        TileLabel("Today in brief")
        if (summary.text.isNotEmpty()) {
            Text(summary.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 4.dp))
        } else if (summary.loading) {
            Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Bento.Ink)
                Text("Writing it on your phone…", style = MaterialTheme.typography.bodyMedium)
            }
        }
        summary.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold) }
        if (!summary.loading) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                TileNote(if (summary.text.isNotEmpty()) "Written on this phone from the headlines" else "")
                TextButton(onClick = onRedo) { Text(if (summary.text.isNotEmpty()) "Redo" else "Try again", color = Bento.Ink) }
            }
        }
    }
}
