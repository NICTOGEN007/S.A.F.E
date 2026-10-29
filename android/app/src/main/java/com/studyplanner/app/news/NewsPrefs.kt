package com.studyplanner.app.news

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Which topics are switched on. Shared by both profiles (news is public) and read by the background refresh. */
object NewsPrefs {
    private const val PREFS = "news"
    private const val KEY = "topics"

    private val _enabled = MutableStateFlow(NewsTopic.entries.toSet())
    val enabled: StateFlow<Set<NewsTopic>> = _enabled.asStateFlow()

    fun load(context: Context): Set<NewsTopic> {
        val saved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, null)
        _enabled.value = parse(saved)
        return _enabled.value
    }

    /** Returns false, and changes nothing, if this would switch off the last topic. */
    fun set(context: Context, topic: NewsTopic, on: Boolean): Boolean {
        val next = if (on) _enabled.value + topic else _enabled.value - topic
        if (next.isEmpty()) return false
        _enabled.value = next
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(KEY, next.map { it.name }.toSet()).apply()
        return true
    }

    /** Nothing saved, or nothing recognisable saved, means everything is on. */
    internal fun parse(names: Set<String>?): Set<NewsTopic> {
        val topics = names.orEmpty().mapNotNull { n -> NewsTopic.entries.firstOrNull { it.name == n } }.toSet()
        return topics.ifEmpty { NewsTopic.entries.toSet() }
    }
}
