package com.studyplanner.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.foundation.layout.size
import com.studyplanner.app.ai.local.Prompts
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.studyplanner.app.data.NewsItem
import com.studyplanner.app.news.Article
import com.studyplanner.app.news.ArticleBlock
import com.studyplanner.app.news.ArticleRepository
import com.studyplanner.app.news.ArticleResult

private sealed interface ReaderState {
    data object Loading : ReaderState
    data class Done(val result: ArticleResult) : ReaderState
}

/**
 * A story read inside the app: its text on a plain page, with no ads or tracking scripts. Stories that can't be
 * read this way (paywalls, pages built by JavaScript) say so and offer the browser. Back returns to the list.
 */
@Composable
fun ReaderScreen(vm: MainViewModel, item: NewsItem, now: Long, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // Changing the key re-runs the load, which is how "Try again" works.
    var attempt by remember { mutableIntStateOf(0) }
    val state by produceState<ReaderState>(ReaderState.Loading, item.link, attempt) {
        value = ReaderState.Loading
        value = ReaderState.Done(ArticleRepository.load(item.link))
    }
    // The site's own page, shown in the app, for stories the text reader can't handle.
    var fullPage by remember { mutableStateOf(false) }
    BackHandler(enabled = !fullPage, onBack = onBack)

    fun openInBrowser() {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.link))) }
    }

    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to news") }
            Text(
                item.source,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = ::openInBrowser) { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open in browser") }
        }

        if (fullPage) {
            PageView(item.link, onClose = { fullPage = false }, modifier = Modifier.weight(1f))
            return@Column
        }

        when (val s = state) {
            ReaderState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text(item.title, Modifier.padding(horizontal = 28.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            is ReaderState.Done -> when (val r = s.result) {
                is ArticleResult.Loaded -> ArticleBody(vm, item, r.article, now)
                ArticleResult.Unreadable -> Fallback(
                    item,
                    title = "This story can't be shown as text",
                    note = "The site hides it behind a paywall, builds the page with scripts, or won't send it to the app. " +
                        "Loading the page here runs the site's own scripts.",
                    actionLabel = "Load the page here",
                    onAction = { fullPage = true },
                    secondLabel = "Open in browser",
                    onSecond = ::openInBrowser,
                )
                ArticleResult.Offline -> Fallback(
                    item,
                    title = "Couldn't load the story",
                    note = "Check your connection and try again.",
                    actionLabel = "Try again",
                    onAction = { attempt++ },
                    secondLabel = "Open in browser",
                    onSecond = ::openInBrowser,
                )
            }
        }
    }
}

@Composable
private fun ArticleBody(vm: MainViewModel, item: NewsItem, article: Article, now: Long) {
    val scheme = MaterialTheme.colorScheme
    // The feed's headline is what the reader tapped; the page's own title only fills in if that is missing.
    val headline = item.title.ifEmpty { article.title }
    // Summarize shows only with the on-phone AI on and a model installed; the summary is kept in memory, for this story only.
    val aiOn by vm.aiBriefOn.collectAsStateValue()
    val summary = rememberAiRun(vm)
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    headline,
                    fontSize = 26.sp,
                    lineHeight = 31.sp,
                    fontWeight = FontWeight.ExtraBold,
                    style = MaterialTheme.typography.headlineSmall,
                )
                val parts = listOfNotNull(
                    item.source,
                    article.byline?.takeIf { !it.equals(item.source, ignoreCase = true) },
                    agoText(item.publishedAt, now),
                    "${article.minutes} min read",
                )
                Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
        if (aiOn) item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(
                    onClick = { summary.start(Prompts.article(headline, article.blocks.joinToString("\n") { it.text })) },
                    enabled = !summary.loading,
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(if (summary.started) "  Summarize again" else "  Summarize", fontWeight = FontWeight.Bold)
                }
                AiAnswer(summary)
            }
        }
        items(article.blocks) { block ->
            when (block) {
                is ArticleBlock.Heading -> Text(
                    block.text,
                    Modifier.padding(top = 6.dp),
                    fontSize = 20.sp,
                    lineHeight = 25.sp,
                    fontWeight = FontWeight.Bold,
                )
                is ArticleBlock.Paragraph -> Text(block.text, fontSize = 17.sp, lineHeight = 27.sp)
                is ArticleBlock.Quote -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(scheme.onSurfaceVariant.copy(alpha = 0.5f)))
                    Text(
                        block.text,
                        Modifier.padding(start = 12.dp),
                        fontSize = 17.sp,
                        lineHeight = 27.sp,
                        fontStyle = FontStyle.Italic,
                        color = scheme.onSurfaceVariant,
                    )
                }
                is ArticleBlock.Bullet -> Row(Modifier.fillMaxWidth()) {
                    Text("•", Modifier.width(20.dp), fontSize = 17.sp, lineHeight = 27.sp)
                    Text(block.text, fontSize = 17.sp, lineHeight = 27.sp)
                }
            }
        }
        item {
            Text(
                "Read from ${item.source}. Open the original for photos, video and the full page.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }
}

@Composable
private fun Fallback(
    item: NewsItem,
    title: String,
    note: String,
    actionLabel: String,
    onAction: () -> Unit,
    secondLabel: String? = null,
    onSecond: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
        Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(item.title, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = onAction) { Text(actionLabel) }
        if (secondLabel != null && onSecond != null) TextButton(onClick = onSecond) { Text(secondLabel) }
    }
}
