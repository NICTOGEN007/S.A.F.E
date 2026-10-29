package com.studyplanner.app.news

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** What opening a story gave: its text, or a reason the reader can't show it (so the screen can offer the browser). */
sealed interface ArticleResult {
    data class Loaded(val article: Article) : ArticleResult

    /** The page loaded but holds no readable text: a paywall, a login wall or a page built by JavaScript. */
    data object Unreadable : ArticleResult

    /** The site couldn't be reached. */
    data object Offline : ArticleResult
}

/** The site answered but refused (a bot block, a 404, a login wall). Not an outage, so "try again" won't help. */
class SiteRefused(val code: Int) : Exception("HTTP $code")

/**
 * Downloads a story's page and extracts its text. Everything stays on the phone: the phone asks the news site
 * directly over HTTPS, as it does for the feeds. Opened stories are kept in memory so going back and forth is free.
 */
object ArticleRepository {
    private const val MAX_BYTES = 3 * 1024 * 1024

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false) // an https page never gets bounced to plain http
            .build()
    }

    private const val KEEP = 20

    /** The last [KEEP] stories opened, oldest dropped first. */
    private val cache = object : LinkedHashMap<String, Article>(KEEP, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Article>) = size > KEEP
    }

    /** [get] returns the page as text; tests pass a fake. */
    suspend fun load(link: String, get: suspend (String) -> String = ::download): ArticleResult {
        if (!link.startsWith("https://")) return ArticleResult.Unreadable
        synchronized(cache) { cache[link] }?.let { return ArticleResult.Loaded(it) }
        // Google News links are redirects resolved by JavaScript, so there is no article to read behind them.
        if (link.startsWith("https://news.google.com/")) return ArticleResult.Unreadable

        val html = try {
            get(link)
        } catch (e: SiteRefused) {
            return ArticleResult.Unreadable
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return ArticleResult.Offline
        }
        val article = withContext(Dispatchers.Default) { ArticleExtractor.extract(html, link) }
            ?: ampArticle(html, link, get)
            ?: return ArticleResult.Unreadable
        synchronized(cache) { cache[link] = article }
        return ArticleResult.Loaded(article)
    }

    /** A page built by scripts often has a plain AMP copy on the same site; try that before giving up. */
    private suspend fun ampArticle(html: String, link: String, get: suspend (String) -> String): Article? {
        val amp = ArticleExtractor.ampLink(html, link)?.takeIf { sameSite(link, it) && it != link } ?: return null
        val ampHtml = try {
            get(amp)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return withContext(Dispatchers.Default) { ArticleExtractor.extract(ampHtml, amp) }
    }

    /** Same host, ignoring a leading "www.": the AMP copy must come from the outlet itself, not a third party. */
    internal fun sameSite(a: String, b: String): Boolean {
        fun host(u: String) = u.toHttpUrlOrNull()?.host?.removePrefix("www.")
        return host(a) != null && host(a) == host(b)
    }

    private suspend fun download(link: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(link)
            .header("User-Agent", "Mozilla/5.0 (Android) SAFE-News")
            .header("Accept", "text/html,application/xhtml+xml")
            .build()
        client.newCall(request).execute().use { response ->
            // 5xx is the site being down; anything else non-2xx is the site saying no.
            if (!response.isSuccessful) throw if (response.code >= 500) java.io.IOException("HTTP ${response.code}") else SiteRefused(response.code)
            check(response.request.url.isHttps) { "redirected off https" }
            val body = checkNotNull(response.body) { "empty response" }
            val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
            String(NewsFetcher.readCapped(body.byteStream(), MAX_BYTES), charset)
        }
    }
}
