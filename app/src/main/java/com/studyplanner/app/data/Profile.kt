package com.studyplanner.app.data

/**
 * The app keeps two fully separate data spaces so the decoy never reveals the
 * real one. REAL holds your lectures and real timetable; DECOY is the innocent
 * "study planner" an onlooker sees. The recorder always writes to REAL,
 * regardless of which profile the UI is showing.
 */
enum class Profile(val dbName: String, val dirName: String, val settingsName: String) {
    REAL("studyplanner.db", "recordings", "settings"),
    DECOY("planner_decoy.db", "recordings_decoy", "settings_decoy"),
}
