package com.studyplanner.app.ai.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What is switched on for the on-phone model. [enabled] is the master switch and is **off** until the person turns it
 * on: while it is off the model is never loaded and nothing in the app mentions it. The three feature switches only
 * matter once it is on.
 */
data class LocalAiSettings(
    val enabled: Boolean = false,
    val offlineAsk: Boolean = true,
    val briefSummary: Boolean = true,
    val notesHelper: Boolean = true,
)

/** Reads and writes [LocalAiSettings]. One store for the whole app; the screens only ever use it in the real profile. */
class LocalPrefs(context: Context, scope: CoroutineScope) {

    private val store: DataStore<Preferences> =
        PreferenceDataStoreFactory.create { context.applicationContext.preferencesDataStoreFile("local_ai") }

    init {
        // An older version stored which Gemma to use. It means nothing now, so it is removed rather than read.
        scope.launch { runCatching { store.edit { it.remove(OLD_MODEL) } } }
    }

    /** Starts at "everything off" until the file has been read, so nothing can run on a stale default. */
    val settings: StateFlow<LocalAiSettings> = store.data
        .map { p ->
            LocalAiSettings(
                enabled = p[ENABLED] ?: false,
                offlineAsk = p[OFFLINE_ASK] ?: true,
                briefSummary = p[BRIEF] ?: true,
                notesHelper = p[NOTES] ?: true,
            )
        }
        .stateIn(scope, SharingStarted.Eagerly, LocalAiSettings())

    suspend fun setEnabled(on: Boolean) = store.edit { it[ENABLED] = on }
    suspend fun setOfflineAsk(on: Boolean) = store.edit { it[OFFLINE_ASK] = on }
    suspend fun setBriefSummary(on: Boolean) = store.edit { it[BRIEF] = on }
    suspend fun setNotesHelper(on: Boolean) = store.edit { it[NOTES] = on }

    private companion object {
        val ENABLED = booleanPreferencesKey("enabled")
        /** The key an older version kept its chosen model under. There are two fixed slots now; the value is dropped. */
        val OLD_MODEL = stringPreferencesKey("model_id")
        val OFFLINE_ASK = booleanPreferencesKey("offline_ask")
        val BRIEF = booleanPreferencesKey("brief_summary")
        val NOTES = booleanPreferencesKey("notes_helper")
    }
}
