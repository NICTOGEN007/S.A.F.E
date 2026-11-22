package com.studyplanner.app.ai

/**
 * Finds the app or contact you meant from what the speech-to-text heard, which is often slightly off
 * ("what's app", "ahmad" for "Ahmed"). It scores every name, takes the best, and says so when two are equally good
 * rather than guessing. Pure string work, tested without a phone.
 */
object NameMatcher {

    sealed interface Result {
        data object None : Result
        data class One(val index: Int) : Result
        /** Several names fit equally well; [indexes] are their positions, best first. */
        data class Many(val indexes: List<Int>) : Result
    }

    private const val MIN_SCORE = 50

    fun find(query: String, names: List<String>): Result {
        val scores = names.map { score(query, it) }
        val best = scores.maxOrNull() ?: return Result.None
        if (best < MIN_SCORE) return Result.None
        val tops = scores.indices.filter { scores[it] == best }
        return if (tops.size == 1) Result.One(tops[0]) else Result.Many(tops)
    }

    /** 0 for no match up to 100 for the same name. */
    fun score(query: String, name: String): Int {
        val q = norm(query)
        val n = norm(name)
        if (q.isEmpty() || n.isEmpty()) return 0
        if (q == n) return 100
        val sq = q.replace(" ", "")
        val sn = n.replace(" ", "")
        if (sq == sn) return 95
        if (n.startsWith("$q ") || n.startsWith(q)) return 85
        val qTokens = q.split(' ')
        val nTokens = n.split(' ')
        if (qTokens.all { qt -> nTokens.any { it.startsWith(qt) } }) return 75
        if (n.contains(q)) return 65
        if (sq.length >= 3 && sn.contains(sq)) return 60
        var best = 0
        if (sq.length >= 4) {
            val d = distance(sq, sn)
            if (d <= maxOf(1, minOf(sq.length, sn.length) / 4)) best = 50 - d + 10
            // A single spoken name against one word of a longer name: "ahmad" ~ "Ahmed Khan".
            if (qTokens.size == 1) {
                for (t in nTokens) {
                    if (t.length >= 4 && distance(sq, t) <= 1) best = maxOf(best, 55)
                }
            }
        }
        return best
    }

    private fun norm(s: String): String =
        s.lowercase().replace("'", "").replace("’", "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }
}
