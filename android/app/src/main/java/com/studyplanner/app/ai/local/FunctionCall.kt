package com.studyplanner.app.ai.local

import org.json.JSONArray
import java.time.LocalDateTime

/** A function call the action model made: [name] and its [args] (strings, numbers, booleans, lists, maps or null). */
data class FunctionCall(val name: String, val args: Map<String, Any?>)

/**
 * Reads FunctionGemma's call format out of text:
 *
 *     <start_function_call>call:create_reminder{title:<escape>Call mum<escape>,time:<escape>18:00<escape>}<end_function_call>
 *
 * The engine normally parses this itself and hands over finished calls; this is the fallback for when it returns the
 * text instead (a fine-tune whose metadata the engine doesn't recognise as FunctionGemma), and it also copes with the
 * wrapper tags being stripped or with other text around the call. Strings are `<escape>...<escape>` (plain `"..."` is
 * accepted too); numbers, true, false and null are bare; `[...]` is a list and `{...}` a nested object.
 * Malformed or cut-off calls give nothing rather than a guess.
 */
object FunctionCallParser {

    private val CALL_START = Regex("""call\s*:\s*([A-Za-z_][A-Za-z0-9_.\-]*)\s*\{""")
    private const val ESCAPE = "<escape>"

    /** Every well-formed call in [text], in order. */
    fun parseAll(text: String): List<FunctionCall> {
        val calls = ArrayList<FunctionCall>()
        var from = 0
        while (true) {
            val m = CALL_START.find(text, from) ?: break
            val reader = Reader(text, m.range.last) // at the "{"
            val args = reader.objectOrNull()
            if (args == null) {
                from = m.range.last + 1 // malformed: skip this one, a later call may be fine
                continue
            }
            calls += FunctionCall(m.groupValues[1], args)
            from = reader.pos
        }
        return calls
    }

    /** The first well-formed call in [text], or null. */
    fun parse(text: String): FunctionCall? = parseAll(text).firstOrNull()

    private class Reader(val s: String, var pos: Int) {
        private var depth = 0

        private fun skipSpace() { while (pos < s.length && s[pos].isWhitespace()) pos++ }

        fun objectOrNull(): Map<String, Any?>? = runCatching { readObject() }.getOrNull()

        private fun fail(): Nothing = throw IllegalArgumentException("malformed call")

        private fun readObject(): Map<String, Any?> {
            if (++depth > 8) fail()
            if (pos >= s.length || s[pos] != '{') fail()
            pos++
            val out = LinkedHashMap<String, Any?>()
            skipSpace()
            if (pos < s.length && s[pos] == '}') { pos++; depth--; return out }
            while (true) {
                skipSpace()
                val key = readKey()
                skipSpace()
                if (pos >= s.length || s[pos] != ':') fail()
                pos++
                out[key] = readValue()
                skipSpace()
                if (pos >= s.length) fail()
                when (s[pos++]) {
                    ',' -> continue
                    '}' -> { depth--; return out }
                    else -> fail()
                }
            }
        }

        private fun readKey(): String {
            if (s.startsWith(ESCAPE, pos) || (pos < s.length && s[pos] == '"')) return readString()
            val start = pos
            while (pos < s.length && (s[pos].isLetterOrDigit() || s[pos] == '_' || s[pos] == '-')) pos++
            if (pos == start) fail()
            return s.substring(start, pos)
        }

        private fun readValue(): Any? {
            skipSpace()
            if (pos >= s.length) fail()
            return when {
                s.startsWith(ESCAPE, pos) || s[pos] == '"' -> readString()
                s[pos] == '{' -> readObject()
                s[pos] == '[' -> readList()
                else -> readBare()
            }
        }

        private fun readString(): String {
            if (s.startsWith(ESCAPE, pos)) {
                val start = pos + ESCAPE.length
                val end = s.indexOf(ESCAPE, start)
                if (end < 0) fail()
                pos = end + ESCAPE.length
                return s.substring(start, end)
            }
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (pos >= s.length) fail()
                val c = s[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' && pos < s.length -> sb.append(when (val e = s[pos++]) { 'n' -> '\n'; 't' -> '\t'; else -> e })
                    else -> sb.append(c)
                }
            }
        }

        private fun readList(): List<Any?> {
            if (++depth > 8) fail()
            pos++ // [
            val out = ArrayList<Any?>()
            skipSpace()
            if (pos < s.length && s[pos] == ']') { pos++; depth--; return out }
            while (true) {
                out += readValue()
                skipSpace()
                if (pos >= s.length) fail()
                when (s[pos++]) {
                    ',' -> continue
                    ']' -> { depth--; return out }
                    else -> fail()
                }
            }
        }

        private fun readBare(): Any? {
            val start = pos
            while (pos < s.length && s[pos] != ',' && s[pos] != '}' && s[pos] != ']' && !s[pos].isWhitespace()) pos++
            val token = s.substring(start, pos)
            if (token.isEmpty()) fail()
            return when (token) {
                "null", "none" -> null
                "true" -> true
                "false" -> false
                else -> token.toLongOrNull() ?: token.toDoubleOrNull() ?: token
            }
        }
    }
}

/** One function the action model may call, from `assets/ai/tools.json`: the name and the declaration as JSON. */
data class ToolSpec(val name: String, val json: String)

/** Reads `assets/ai/tools.json`, the single list of tools the action model is declared and trained on. */
object ToolSpecs {
    fun parse(json: String): List<ToolSpec> {
        val array = JSONArray(json)
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            ToolSpec(o.getString("name"), o.toString())
        }
    }
}

/** What happened to a call the action model made. */
sealed interface ActionOutcome {
    /** A reminder to show on the confirmation card. */
    data class Reminder(val reminder: ParsedReminder) : ActionOutcome

    /** A function that is in tools.json but not connected to anything yet (or not in it at all). Nothing was done. */
    data class Unsupported(val name: String) : ActionOutcome {
        val message: String get() = "I can't do that yet."
    }

    /** A call for a function we do handle, but with arguments that don't pass the checks. */
    data object Invalid : ActionOutcome
}

/**
 * Sends a function call to what it should do. Only `create_reminder` is wired to anything. The other tools in
 * tools.json are declared for the model, so it can be trained on them, but they do nothing here: they answer
 * [ActionOutcome.Unsupported]. To wire one, add its name to [handlers] and the matching [ActionOutcome].
 */
object ActionDispatcher {
    private val handlers: Map<String, (FunctionCall, LocalDateTime) -> ActionOutcome> = mapOf(
        ReminderCall.NAME to { call, now ->
            ReminderCall.toReminder(call, now)?.let { ActionOutcome.Reminder(it) } ?: ActionOutcome.Invalid
        },
    )

    fun dispatch(call: FunctionCall, now: LocalDateTime = LocalDateTime.now()): ActionOutcome =
        handlers[call.name]?.invoke(call, now) ?: ActionOutcome.Unsupported(call.name)
}

/**
 * `create_reminder`: how its call becomes a [ParsedReminder]. The schema is in `assets/ai/tools.json`; what a call may
 * hold is checked by [ReminderJson.fromFields], the same checks as for the chat model's JSON. Arguments: `title`,
 * optional `time` and `date`, which the model copies as said ("half past 10", "20/4", "next monday"; the app reads
 * the words, and "HH:MM" / "YYYY-MM-DD" still work) and optional `repeat_days`.
 */
object ReminderCall {
    const val NAME = "create_reminder"

    private val ALL_DAYS = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

    /** The reminder in [call], or null if it isn't a `create_reminder` call or its arguments don't pass the checks. */
    fun toReminder(call: FunctionCall?, now: LocalDateTime = LocalDateTime.now()): ParsedReminder? {
        if (call == null || call.name != NAME) return null
        val title = call.args["title"] as? String ?: return null
        val time = (call.args["time"] as? String)?.takeIf { it.isNotBlank() }
        val date = (call.args["date"] as? String)?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        return ReminderJson.fromFields(title, date, time, repeatNames(call.args["repeat_days"] ?: call.args["repeat"]), now)
    }

    /** `["mon","fri"]` as asked; a small model may also write one string ("mon,fri", "daily", "weekdays"). */
    private fun repeatNames(value: Any?): List<String> = when (value) {
        is List<*> -> value.filterIsInstance<String>()
        is String -> when (val v = value.trim().lowercase()) {
            "daily", "everyday", "every day" -> ALL_DAYS
            "weekdays", "weekday" -> ALL_DAYS.take(5)
            "weekends", "weekend" -> ALL_DAYS.drop(5)
            else -> v.split(Regex("[,\\s]+")).filter { it.isNotEmpty() }
        }
        else -> emptyList()
    }
}
