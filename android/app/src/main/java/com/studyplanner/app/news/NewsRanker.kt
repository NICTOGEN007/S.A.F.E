package com.studyplanner.app.news

import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow

/** One story after merging copies of it from different outlets. */
data class RankedStory(val story: RawStory, val coverage: Int, val score: Double)

/**
 * Chooses what is worth showing, with no AI: a story reported by several outlets ranks above one reported by
 * a single outlet, newer beats older, and fluff (deals, reviews, how-tos) is pushed down. In Jobs, only
 * stories about layoffs, hiring or AI's effect on work rank well.
 */
object NewsRanker {
    const val MAX_AGE_HOURS = 48.0
    const val RECENCY_HALF_LIFE_HOURS = 12.0

    /** How many of each topic make the daily brief, and how many each topic tab keeps. */
    val BRIEF_QUOTA = mapOf(NewsTopic.World to 5, NewsTopic.Tech to 4, NewsTopic.Science to 2, NewsTopic.Jobs to 2)
    const val PER_TOPIC = 10

    private val STOP = setOf(
        "the", "and", "for", "with", "from", "that", "this", "after", "over", "into", "about", "amid", "says", "said",
        "will", "has", "have", "was", "are", "its", "his", "her", "their", "what", "why", "how", "new", "more", "than",
        "also", "but", "not", "you", "your", "could", "would", "may", "can", "who", "now", "out", "off", "all",
    )
    private val FLUFF = Regex(
        """\b(best|deals?|discounts?|coupons?|review|reviewed|how to|gift guide|buying guide|vs\.?|horoscope|quiz|podcast|newsletter|invites media|media accreditation|webinar|apply now|call for proposals|sponsored|press release)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Paid press-release wires: an announcement, not reporting. Never shown. */
    private val PRESS_WIRES = setOf("pr newswire", "business wire", "globenewswire", "accesswire", "newsfile", "ein presswire", "openpr", "prweb")

    /** Outlets worth trusting when Google News is the one passing a story along (it gives every outlet the same feed weight). */
    private val TRUSTED = setOf(
        "reuters", "bloomberg", "associated press", "ap news", "the wall street journal", "financial times", "fortune", "cnbc",
        "bbc", "bbc news", "the new york times", "the guardian", "the washington post", "business insider", "axios", "forbes",
        "techcrunch", "the verge", "wired", "ars technica", "los angeles times", "npr", "politico", "the economist", "hr dive",
    )
    private val JOBS_TERMS = Regex(
        """\b(layoffs?|laid off|lays? off|job cuts?|cuts? jobs|redundanc\w+|hiring|hires|hiring freeze|unemployment|jobless|jobs report|job market|labor market|labour market|workforce|workers?|employment|payrolls?|ai jobs?|replace\w* (workers|jobs)|careers?|jobs?|roles|job losses|buyouts?|furlough\w*|headcount|staff)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val AI_TERMS = Regex("""\b(ai|a\.i\.|artificial intelligence|automation|automat\w+|chatbots?|robots?)\b""", RegexOption.IGNORE_CASE)

    internal fun tokens(title: String): Set<String> =
        title.lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .split(' ')
            .filter { it.length >= 3 && it !in STOP }
            .map { if (it.length > 4 && it.endsWith("s")) it.dropLast(1) else it }
            .toSet()

    private fun similar(a: Set<String>, b: Set<String>): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        val shared = a.count { it in b }
        if (shared < 3) return false
        // Two headlines about one event often share just a name, a verb and the key noun; judge by the shorter one.
        return shared.toDouble() / (a.size + b.size - shared) >= 0.4 || shared.toDouble() / min(a.size, b.size) >= 0.35
    }

    /** Merges copies of the same story, scores each, and returns them best first. Stories older than 48 h are dropped. */
    fun rank(stories: List<RawStory>, now: Long): List<RankedStory> {
        val fresh = stories.filter {
            (now - it.publishedAt) / 3_600_000.0 <= MAX_AGE_HOURS && it.publishedAt <= now + 3_600_000 &&
                it.source.lowercase() !in PRESS_WIRES
        }.map { if (it.source.lowercase() in TRUSTED && it.weight < 1.1) it.copy(weight = 1.1) else it }
        val clusters = ArrayList<MutableList<RawStory>>()
        val clusterTokens = ArrayList<MutableList<Set<String>>>()
        for (s in fresh.sortedByDescending { it.publishedAt }) {
            val t = tokens(s.title)
            val at = clusterTokens.indexOfFirst { members -> members.any { similar(it, t) } }
            if (at >= 0) { clusters[at].add(s); clusterTokens[at].add(t) }
            else { clusters.add(mutableListOf(s)); clusterTokens.add(mutableListOf(t)) }
        }
        return clusters.map { score(it, now) }.sortedByDescending { it.score }
    }

    private fun score(members: List<RawStory>, now: Long): RankedStory {
        // Show the copy from the most trusted outlet; the earliest wins a tie.
        val rep = members.sortedWith(compareByDescending<RawStory> { it.weight }.thenBy { it.publishedAt }).first()
        val coverage = members.map { it.source }.distinct().size
        val ageHours = ((now - members.maxOf { it.publishedAt }) / 3_600_000.0).coerceAtLeast(0.0)
        var s = rep.weight
        s += 1.5 * (min(coverage, 5) - 1)
        s += 3.0 * 0.5.pow(ageHours / RECENCY_HALF_LIFE_HOURS)
        s += min(1.5, ln(1.0 + members.maxOf { it.points } / 100.0))
        if (FLUFF.containsMatchIn(rep.title)) s -= 1.5
        if (rep.topic == NewsTopic.Jobs) {
            s += if (JOBS_TERMS.containsMatchIn(rep.title)) 1.5 else -1.5
            if (AI_TERMS.containsMatchIn(rep.title)) s += 1.0
        }
        return RankedStory(rep, coverage, s)
    }

    /** Best [PER_TOPIC] for each topic, in topic order then score order. */
    fun byTopic(ranked: List<RankedStory>): Map<NewsTopic, List<RankedStory>> =
        NewsTopic.entries.associateWith { t -> ranked.filter { it.story.topic == t }.take(PER_TOPIC) }

    /**
     * How many stories each switched-on topic gets in the brief. The brief keeps its usual length, so the share
     * of a topic that is off goes to the others in proportion (World 5, Tech 4, Science 2, Jobs 2 when all are on).
     */
    fun briefQuota(enabled: Set<NewsTopic>): Map<NewsTopic, Int> {
        val base = BRIEF_QUOTA.filterKeys { it in enabled }
        if (base.isEmpty()) return emptyMap()
        val total = BRIEF_QUOTA.values.sum()
        val baseSum = base.values.sum()
        val exact = base.mapValues { it.value * total.toDouble() / baseSum }
        val quota = exact.mapValues { it.value.toInt() }.toMutableMap()
        // Hand the leftover seats to the topics with the largest remainders.
        val left = total - quota.values.sum()
        exact.entries.sortedByDescending { it.value - it.value.toInt() }.take(left).forEach { quota[it.key] = quota.getValue(it.key) + 1 }
        return quota
    }

    /** The daily brief: each topic's best few, ordered by score so the biggest story leads. */
    fun brief(byTopic: Map<NewsTopic, List<RankedStory>>, quota: Map<NewsTopic, Int> = BRIEF_QUOTA): List<RankedStory> =
        quota.flatMap { (topic, n) -> byTopic[topic].orEmpty().take(n) }.sortedByDescending { it.score }
}
