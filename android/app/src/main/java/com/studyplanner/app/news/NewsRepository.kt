package com.studyplanner.app.news

import android.content.Context
import android.util.Log
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.data.NewsItem
import com.studyplanner.app.data.Profile
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Pulls the feeds, ranks them and stores the result. News is public, so the same rows go into both profiles'
 * databases: the real app and the decoy planner each show a News tab, and a refresh needs neither unlocked.
 */
object NewsRepository {
    private const val TAG = "NewsRepository"
    private const val PREFS = "news"
    private const val KEY_UPDATED = "updated_at"

    private val lock = Mutex()
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private val _updatedAt = MutableStateFlow(0L)
    /** When the stories were last replaced (epoch millis), or 0 if never. */
    val updatedAt: StateFlow<Long> = _updatedAt.asStateFlow()

    enum class Outcome { Updated, Offline, Busy }

    fun loadUpdatedAt(context: Context): Long {
        val t = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_UPDATED, 0L)
        _updatedAt.value = t
        return t
    }

    /** Refreshes unless the stories are newer than [maxAgeMs]. */
    suspend fun refreshIfStale(context: Context, maxAgeMs: Long): Outcome {
        val last = if (_updatedAt.value > 0) _updatedAt.value else loadUpdatedAt(context)
        return if (System.currentTimeMillis() - last < maxAgeMs) Outcome.Updated else refresh(context)
    }

    /** Fetches, ranks and stores. Keeps the old stories if no feed answered. */
    suspend fun refresh(context: Context, now: Long = System.currentTimeMillis()): Outcome {
        if (!lock.tryLock()) return Outcome.Busy
        _refreshing.value = true
        try {
            val app = context.applicationContext
            // A topic switched on or off while this ran needs another pass, so the result matches the settings.
            var pass = 0
            while (true) {
                val topics = NewsPrefs.load(app)
                val result = NewsFetcher.fetchAll(NewsFeeds.ALL.filter { it.topic in topics })
                Log.i(TAG, "Fetched ${result.stories.size} stories from ${result.feedsOk}/${result.feedsTotal} feeds")
                if (result.feedsOk == 0) return Outcome.Offline
                val items = buildItems(NewsRanker.rank(result.stories, now), topics)
                for (profile in Profile.entries) AppDatabase.get(app, profile).newsDao().replaceAll(items)
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_UPDATED, now).apply()
                _updatedAt.value = now
                if (NewsPrefs.load(app) == topics || ++pass >= 2) return Outcome.Updated
            }
        } finally {
            _refreshing.value = false
            lock.unlock()
        }
    }

    /**
     * The rows to store: each topic's best stories, with the daily brief flagged. A story in both is one row.
     * [NewsItem.rank] is the position inside its topic (0 = best), which is also the order the topic tabs use.
     */
    fun buildItems(ranked: List<RankedStory>, enabled: Set<NewsTopic> = NewsTopic.entries.toSet()): List<NewsItem> {
        val byTopic = NewsRanker.byTopic(ranked)
        val brief = NewsRanker.brief(byTopic, NewsRanker.briefQuota(enabled)).map { it.story.link }.toSet()
        return byTopic.filterKeys { it in enabled }.flatMap { (topic, list) ->
            list.mapIndexed { i, r ->
                NewsItem(
                    id = idFor(r.story.link),
                    topic = topic.name,
                    title = r.story.title,
                    source = r.story.source,
                    link = r.story.link,
                    publishedAt = r.story.publishedAt,
                    score = r.score,
                    coverage = r.coverage,
                    inBrief = r.story.link in brief,
                    rank = i,
                    snippet = r.story.snippet,
                )
            }
        }.distinctBy { it.id }
    }

    internal fun idFor(link: String): String =
        MessageDigest.getInstance("SHA-1").digest(link.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)
}
