package com.studyplanner.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Lightweight app settings, scoped per [Profile] so the decoy keeps its own.
 * Recording is "armed" when the user has switched the timetable on;
 * [bitrateKbps] controls AAC quality (64 / 96 / 128).
 */
class SettingsStore(context: Context, profile: Profile = Profile.REAL) {

    private val appContext = context.applicationContext
    private val store = storeFor(appContext, profile)

    val armed: Flow<Boolean> = store.data.map { it[ARMED] ?: false }
    val bitrateKbps: Flow<Int> = store.data.map { it[BITRATE] ?: DEFAULT_BITRATE }

    suspend fun setArmed(value: Boolean) {
        store.edit { it[ARMED] = value }
    }

    suspend fun setBitrateKbps(value: Int) {
        store.edit { it[BITRATE] = value }
    }

    /** One-shot read for use off the main thread (e.g. inside the service). */
    suspend fun bitrateOnce(): Int = bitrateKbps.first()

    companion object {
        private val ARMED = booleanPreferencesKey("armed")
        private val BITRATE = intPreferencesKey("bitrate_kbps")
        const val DEFAULT_BITRATE = 128

        private val stores = mutableMapOf<String, DataStore<Preferences>>()

        private fun storeFor(context: Context, profile: Profile): DataStore<Preferences> =
            synchronized(stores) {
                stores.getOrPut(profile.settingsName) {
                    PreferenceDataStoreFactory.create {
                        context.preferencesDataStoreFile(profile.settingsName)
                    }
                }
            }
    }
}
