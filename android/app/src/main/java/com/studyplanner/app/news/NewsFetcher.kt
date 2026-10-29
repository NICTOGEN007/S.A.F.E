package com.studyplanner.app.news

import android.util.Log
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** The result of pulling every feed: the stories, and how many feeds answered (for telling "offline" from "quiet"). */
data class FetchResult(val stories: List<RawStory>, val feedsOk: Int, val feedsTotal: Int)

/** Downloads the feeds in parallel. A feed that fails is skipped; the others still count. */
object NewsFetcher {
    private const val TAG = "NewsFetcher"
    private const val MAX_BYTES = 3 * 1024 * 1024
    private const val PARALLEL = 6

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** [get] is the network call; tests pass a fake. It returns the feed's bytes, or throws. */
    suspend fun fetchAll(
        feeds: List<NewsFeed> = NewsFeeds.ALL,
        get: suspend (NewsFeed) -> ByteArray = ::download,
        onFailure: (NewsFeed, Throwable) -> Unit = { f, e -> Log.w(TAG, "${f.name} failed: ${e.message}") },
    ): FetchResult = coroutineScope {
        val gate = Semaphore(PARALLEL)
        val results = feeds.map { feed ->
            async {
                gate.withPermit {
                    runCatching { RssParser.parse(get(feed), feed) }
                        .onFailure { onFailure(feed, it) }
                        .getOrNull()
                }
            }
        }.awaitAll()
        FetchResult(
            stories = results.filterNotNull().flatten(),
            // A feed that answered with nothing readable counts as failed, so a captive portal doesn't look like success.
            feedsOk = results.count { it != null && it.isNotEmpty() },
            feedsTotal = feeds.size,
        )
    }

    private suspend fun download(feed: NewsFeed): ByteArray = withContext(Dispatchers.IO) {
        // Headlines only ever come over HTTPS.
        require(feed.url.startsWith("https://")) { "not https" }
        val request = Request.Builder().url(feed.url).header("User-Agent", "Mozilla/5.0 (Android) SAFE-News").build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            readCapped(checkNotNull(response.body) { "empty response" }.byteStream(), MAX_BYTES)
        }
    }

    internal fun readCapped(input: InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            check(out.size() <= max) { "feed too large" }
        }
        return out.toByteArray()
    }
}
