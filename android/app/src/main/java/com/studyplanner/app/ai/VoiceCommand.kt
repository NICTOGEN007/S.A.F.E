package com.studyplanner.app.ai

enum class MediaAction { Play, Pause, Next, Previous }

/** Something the phone can do by itself when you ask for it aloud, instead of the assistant answering. */
sealed interface VoiceCommand {
    data class OpenApp(val name: String) : VoiceCommand
    data class OpenUrl(val url: String) : VoiceCommand
    data class Search(val query: String) : VoiceCommand
    data class Call(val name: String) : VoiceCommand
    data class Text(val name: String, val body: String) : VoiceCommand
    data class Flashlight(val on: Boolean) : VoiceCommand
    data class Timer(val seconds: Int) : VoiceCommand
    data class Alarm(val hour: Int, val minute: Int) : VoiceCommand
    data class Volume(val up: Boolean) : VoiceCommand
    data class Media(val action: MediaAction) : VoiceCommand
}

/**
 * Turns what the speech-to-text heard into a [VoiceCommand], or null when it's an ordinary question for the
 * assistant. It only matches whole, plainly worded commands ("open whatsapp", "call ahmed"): anything vaguer is
 * left to the assistant, so a chat about calling someone doesn't ring them. Pure string work, tested without a phone.
 */
object VoiceCommandParser {

    private val filler = Regex("^(?:(?:hey|ok|okay|please|can you|could you|would you|will you|i want you to|i want to|i need you to)\\s+)+", RegexOption.IGNORE_CASE)
    private val ci = RegexOption.IGNORE_CASE

    fun parse(raw: String): VoiceCommand? {
        // c keeps the speaker's capitals (for a text message's body); t is lower case for matching.
        val c = clean(raw)
        if (c.isEmpty()) return null
        val t = c.lowercase().replace(" dot ", ".")
        val words = t.split(' ').size

        match(urlRe, t)?.let { return VoiceCommand.OpenUrl(it[1]) }
        match(callRe, t)?.let { return VoiceCommand.Call(name(it[1])) }

        for (re in textRes) {
            re.matchEntire(c)?.let { m ->
                val body = m.groupValues[2].trim()
                if (body.isNotEmpty()) return VoiceCommand.Text(name(m.groupValues[1].lowercase()), body)
            }
        }

        match(searchRe, t)?.let { return VoiceCommand.Search(it[1].trim()) }

        if (words <= 7 && Regex("\\b(?:flash ?light|torch)\\b").containsMatchIn(t)) {
            val off = Regex("\\b(?:off|disable)\\b").containsMatchIn(t)
            val on = Regex("\\b(?:on|enable)\\b").containsMatchIn(t)
            if (off != on) return VoiceCommand.Flashlight(on)
        }

        val digits = numberWordsToDigits(t)
        for (re in timerRes) {
            match(re, digits)?.let { m -> duration(m[1])?.let { return VoiceCommand.Timer(it) } }
        }
        for (re in alarmRes) {
            match(re, digits)?.let { m -> clock(m[1])?.let { (h, min) -> return VoiceCommand.Alarm(h, min) } }
        }

        // After the timer and alarm checks: "start a timer" would otherwise read as "start an app".
        match(openRe, t)?.let { return VoiceCommand.OpenApp(it[1].trim()) }

        if (words <= 5) {
            Regex("\\bvolume (up|down)\\b|\\b(?:turn|make)(?: it| the volume)? (up|down)\\b").find(t)?.let { m ->
                return VoiceCommand.Volume((m.groupValues[1].ifEmpty { m.groupValues[2] }) == "up")
            }
            if (t == "louder") return VoiceCommand.Volume(true)
            if (t == "quieter" || t == "softer") return VoiceCommand.Volume(false)
        }

        match(pauseRe, t)?.let { return VoiceCommand.Media(MediaAction.Pause) }
        match(playRe, t)?.let { return VoiceCommand.Media(MediaAction.Play) }
        match(nextRe, t)?.let { return VoiceCommand.Media(MediaAction.Next) }
        match(prevRe, t)?.let { return VoiceCommand.Media(MediaAction.Previous) }
        return null
    }

    /** A spoken yes (true), no (false), or neither (null). */
    fun parseConfirmation(raw: String): Boolean? {
        val t = clean(raw).lowercase().replace(Regex("[^a-z' ]"), " ").trim().replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return null
        val first = t.substringBefore(' ')
        if (first in NO_WORDS || t in NO_PHRASES) return false
        if (first in YES_WORDS || t in YES_PHRASES) return true
        return null
    }

    // --- patterns ---

    private val urlRe = Regex("^(?:go to|open|visit|browse(?: to)?)\\s+(?:the\\s+)?(?:website\\s+)?((?:https?://)?[a-z0-9-]+(?:\\.[a-z0-9-]+)+(?:/\\S*)?)$")
    private val openRe = Regex("^(?:open|launch|start|run)\\s+(?:the\\s+)?(.+?)(?:\\s+app|\\s+application)?$")
    private val callRe = Regex("^(?:call|phone|dial|ring)(?:\\s+up)?\\s+(.+)$")
    private val searchRe = Regex("^(?:search(?: the web| the internet| online| google)?(?: for)?|google|look up|web search(?: for)?)\\s+(.+)$")
    private val textRes = listOf(
        Regex("^(?:text|sms)\\s+(.+?)\\s+(?:saying that|saying|that says|says|say|that)\\s+(.+)$", ci),
        Regex("^send\\s+(?:a\\s+|an\\s+)?(?:text|message|sms)(?:\\s+message)?\\s+to\\s+(.+?)\\s+(?:saying that|saying|that says|says|say|that)\\s+(.+)$", ci),
        Regex("^message\\s+(.+?)\\s+(?:saying that|saying|that says|says|that)\\s+(.+)$", ci),
    )
    private val timerRes = listOf(
        Regex("^(?:set|start|create)\\s+(?:a\\s+|an\\s+)?(?:timer|countdown)(?:\\s+(?:for|of))?\\s+(.+)$"),
        Regex("^(?:set|start)\\s+(?:a\\s+|an\\s+)?(.+?)\\s+(?:timer|countdown)$"),
        Regex("^timer(?:\\s+for)?\\s+(.+)$"),
    )
    private val alarmRes = listOf(
        Regex("^(?:set|create)\\s+(?:an?\\s+)?alarm(?:\\s+(?:for|at))?\\s+(.+)$"),
        Regex("^wake me(?:\\s+up)?\\s+(?:at\\s+)?(.+)$"),
    )
    private val pauseRe = Regex("^pause(?: the)?(?: music| song| media| playback| video)?$")
    private val playRe = Regex("^(?:play|resume)(?: the)?(?: music| song| media| playback)$")
    private val nextRe = Regex("^(?:next|skip)(?: the| this)?(?: song| track)?$")
    private val prevRe = Regex("^(?:previous|last|go back)(?: song| track)$")

    private val YES_WORDS = setOf("yes", "yeah", "yep", "yup", "sure", "ok", "okay", "confirm", "confirmed", "correct", "affirmative", "proceed")
    private val YES_PHRASES = setOf("do it", "go ahead", "send it", "call them", "please do")
    private val NO_WORDS = setOf("no", "nope", "nah", "cancel", "stop", "don't", "dont", "never", "negative", "abort", "not")
    private val NO_PHRASES = setOf("do not")

    // --- helpers ---

    private fun match(re: Regex, s: String): List<String>? = re.matchEntire(s)?.groupValues

    /** Trims politeness and punctuation: "Hey, please open WhatsApp." → "open WhatsApp". */
    internal fun clean(raw: String): String {
        var s = raw.replace(Regex("[^\\p{L}\\p{N}:.'@/&+\\- ]"), " ").replace(Regex("\\s+"), " ").trim().trim('.', ' ')
        s = filler.replace(s, "")
        s = s.replace(Regex("\\s+please$", ci), "")
        return s.trim()
    }

    private fun name(s: String): String = s.trim().removePrefix("my ").removePrefix("to ").trim()

    private val ones = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8,
        "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15,
        "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
    )
    private val tens = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60)

    /** "set a timer for twenty five minutes" → "set a timer for 25 minutes". */
    internal fun numberWordsToDigits(s: String): String {
        val words = s.split(' ')
        val out = ArrayList<String>()
        var i = 0
        while (i < words.size) {
            val w = words[i]
            val ten = tens[w]
            val next = words.getOrNull(i + 1)?.let { ones[it] }
            when {
                ten != null && next != null && next in 1..9 -> { out += (ten + next).toString(); i += 2 }
                ten != null -> { out += ten.toString(); i++ }
                ones[w] != null -> { out += ones[w].toString(); i++ }
                else -> { out += w; i++ }
            }
        }
        return out.joinToString(" ")
    }

    /** "5 minutes", "an hour and 30 minutes", "half an hour" → seconds (1 second to 24 hours), else null. */
    internal fun duration(s: String): Int? {
        var total = 0.0
        for (m in Regex("(\\d+(?:\\.\\d+)?|half an?|a|an)\\s*(hours?|hrs?|minutes?|mins?|seconds?|secs?)").findAll(s)) {
            val n = when (val q = m.groupValues[1]) {
                "a", "an" -> 1.0
                "half a", "half an" -> 0.5
                else -> q.toDouble()
            }
            val unit = m.groupValues[2]
            total += n * when {
                unit.startsWith("h") -> 3600
                unit.startsWith("m") -> 60
                else -> 1
            }
        }
        val seconds = total.toInt()
        return seconds.takeIf { it in 1..86_400 }
    }

    /** "7", "7:30 pm", "6 am" → (hour, minute) in 24-hour time, else null. */
    internal fun clock(s: String): Pair<Int, Int>? {
        val m = Regex("^(\\d{1,2})(?::(\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?)?$").find(s.trim()) ?: return null
        var hour = m.groupValues[1].toInt()
        val minute = m.groupValues[2].ifEmpty { "0" }.toInt()
        val meridiem = m.groupValues[3].firstOrNull()
        if (minute > 59) return null
        if (meridiem != null) {
            if (hour !in 1..12) return null
            hour = hour % 12 + if (meridiem == 'p') 12 else 0
        } else if (hour > 23) return null
        return hour to minute
    }
}
