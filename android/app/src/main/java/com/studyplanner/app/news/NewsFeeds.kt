package com.studyplanner.app.news

enum class NewsTopic(val label: String) {
    World("World"),
    Tech("Tech & AI"),
    Science("Science"),
    Jobs("Jobs & AI"),
}

/** [weight] is how much to trust the outlet when picking which of several copies of a story to show. */
data class NewsFeed(val name: String, val url: String, val topic: NewsTopic, val weight: Double = 1.0)

/** A headline as the feed gave it, before ranking. [source] is the outlet, which is what "covered by" counts. */
data class RawStory(
    val title: String,
    val link: String,
    val source: String,
    val publishedAt: Long,
    val topic: NewsTopic,
    val weight: Double,
    /** Hacker News points, when the feed reports them. */
    val points: Int = 0,
    /** The feed's own short description as plain text (empty if it has none, or only repeats the headline). */
    val snippet: String = "",
)

/**
 * Where headlines come from. Every URL here was fetched and returned a feed; outlets change or drop theirs,
 * so a feed that fails is skipped rather than failing the refresh.
 */
object NewsFeeds {
    private const val GN = "https://news.google.com/rss/search?hl=en&gl=US&ceid=US:en&q="

    val ALL = listOf(
        NewsFeed("BBC News", "https://feeds.bbci.co.uk/news/world/rss.xml", NewsTopic.World, 1.2),
        NewsFeed("Al Jazeera", "https://www.aljazeera.com/xml/rss/all.xml", NewsTopic.World, 1.0),
        NewsFeed("The Guardian", "https://www.theguardian.com/world/rss", NewsTopic.World, 1.1),
        NewsFeed("NPR", "https://feeds.npr.org/1004/rss.xml", NewsTopic.World, 1.0),
        NewsFeed("DW", "https://rss.dw.com/rdf/rss-en-world", NewsTopic.World, 0.9),
        NewsFeed("The New York Times", "https://rss.nytimes.com/services/xml/rss/nyt/World.xml", NewsTopic.World, 1.2),

        NewsFeed("Ars Technica", "https://feeds.arstechnica.com/arstechnica/index", NewsTopic.Tech, 1.1),
        NewsFeed("The Verge", "https://www.theverge.com/rss/index.xml", NewsTopic.Tech, 1.0),
        NewsFeed("Hacker News", "https://hnrss.org/frontpage?points=150", NewsTopic.Tech, 0.7),
        NewsFeed("TechCrunch", "https://techcrunch.com/feed/", NewsTopic.Tech, 1.0),
        NewsFeed("MIT Technology Review", "https://www.technologyreview.com/feed/", NewsTopic.Tech, 1.2),
        NewsFeed("Wired", "https://www.wired.com/feed/rss", NewsTopic.Tech, 1.0),

        NewsFeed("NASA", "https://www.nasa.gov/feed/", NewsTopic.Science, 0.8),
        NewsFeed("Quanta Magazine", "https://www.quantamagazine.org/feed/", NewsTopic.Science, 1.1),
        NewsFeed("ScienceDaily", "https://www.sciencedaily.com/rss/top/science.xml", NewsTopic.Science, 0.8),
        NewsFeed("Nature", "https://www.nature.com/nature.rss", NewsTopic.Science, 1.2),

        NewsFeed("TechCrunch", "https://techcrunch.com/tag/layoffs/feed/", NewsTopic.Jobs, 1.1),
        NewsFeed("HR Dive", "https://www.hrdive.com/feeds/news/", NewsTopic.Jobs, 1.0),
        NewsFeed("The Guardian", "https://www.theguardian.com/money/work-and-careers/rss", NewsTopic.Jobs, 1.0),
        NewsFeed("CNBC", "https://www.cnbc.com/id/10000113/device/rss/rss.html", NewsTopic.Jobs, 0.9),
        // Google News gives each result as "Headline - Outlet"; the parser splits the outlet off.
        NewsFeed("Google News", GN + "layoffs+OR+%22job+cuts%22+OR+%22hiring+freeze%22+when:2d", NewsTopic.Jobs, 0.7),
        NewsFeed("Google News", GN + "AI+jobs+OR+workforce+OR+%22labor+market%22+when:2d", NewsTopic.Jobs, 0.7),
    )
}
