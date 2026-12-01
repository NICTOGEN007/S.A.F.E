package com.studyplanner.app.data

import androidx.sqlite.db.SupportSQLiteDatabase
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Runs the version 5 to 6 migration against a real SQLite database that holds the version 5 tables, to show a phone
 * updating from 0.4.x keeps its to-dos and chat. (Room's own migration test needs a device; this needs none.)
 */
class MigrationTest {
    private lateinit var conn: Connection

    // The version 5 tables, as the earlier migrations create them.
    private val v5 = listOf(
        "CREATE TABLE `todo_tasks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `minuteOfDay` INTEGER NOT NULL, " +
            "`daysMask` INTEGER NOT NULL, `dateEpochDay` INTEGER NOT NULL, `alarm` INTEGER NOT NULL, `doneOn` INTEGER NOT NULL)",
        "CREATE TABLE `chat_messages` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `fromUser` INTEGER NOT NULL, `text` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        "CREATE TABLE `news_items` (`id` TEXT NOT NULL, `topic` TEXT NOT NULL, `title` TEXT NOT NULL, `source` TEXT NOT NULL, `link` TEXT NOT NULL, " +
            "`publishedAt` INTEGER NOT NULL, `score` REAL NOT NULL, `coverage` INTEGER NOT NULL, `inBrief` INTEGER NOT NULL, `rank` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    )

    // What Room itself creates for version 6 (from the generated AppDatabase_Impl). Room opens the migrated file and checks
    // each table against this, so the migrated columns must come out the same.
    private val v6Fresh = mapOf(
        "chat_messages" to "CREATE TABLE `chat_messages` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `fromUser` INTEGER NOT NULL, `text` TEXT NOT NULL, " +
            "`createdAt` INTEGER NOT NULL, `onDevice` INTEGER NOT NULL DEFAULT 0)",
        "news_items" to "CREATE TABLE `news_items` (`id` TEXT NOT NULL, `topic` TEXT NOT NULL, `title` TEXT NOT NULL, `source` TEXT NOT NULL, `link` TEXT NOT NULL, " +
            "`publishedAt` INTEGER NOT NULL, `score` REAL NOT NULL, `coverage` INTEGER NOT NULL, `inBrief` INTEGER NOT NULL, `rank` INTEGER NOT NULL, " +
            "`snippet` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`))",
    )

    @Before fun open() {
        conn = DriverManager.getConnection("jdbc:sqlite::memory:")
        conn.createStatement().use { st -> v5.forEach(st::execute) }
    }

    @After fun close() = conn.close()

    /** Just enough of Room's database handle for a migration: it only ever calls execSQL. */
    private fun handle(): SupportSQLiteDatabase = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(SupportSQLiteDatabase::class.java),
    ) { _, method, args ->
        when (method.name) {
            "execSQL" -> { conn.createStatement().use { it.execute(args[0] as String) }; null }
            else -> error("The migration called ${method.name}")
        }
    } as SupportSQLiteDatabase

    private fun exec(sql: String) = conn.createStatement().use { it.execute(sql) }

    private fun columns(table: String): List<List<Any?>> = conn.createStatement().use { st ->
        st.executeQuery("PRAGMA table_info(`$table`)").use { rs ->
            buildList { while (rs.next()) add(listOf(rs.getString("name"), rs.getString("type"), rs.getInt("notnull"), rs.getString("dflt_value"), rs.getInt("pk"))) }
        }
    }

    @Test fun todosAndChatSurviveWithTheirData() {
        exec("INSERT INTO todo_tasks (title, minuteOfDay, daysMask, dateEpochDay, alarm, doneOn) VALUES ('Call mum', 1080, 0, 20000, 1, -1)")
        exec("INSERT INTO todo_tasks (title, minuteOfDay, daysMask, dateEpochDay, alarm, doneOn) VALUES ('Vitamins', 480, 31, 0, 0, 19999)")
        exec("INSERT INTO chat_messages (fromUser, text, createdAt) VALUES (1, 'hello', 111), (0, 'hi there', 222)")
        exec("INSERT INTO news_items VALUES ('abc', 'World', 'Headline', 'BBC', 'https://x/y', 1000, 1.5, 3, 1, 0)")

        AppDatabase.MIGRATION_5_6.migrate(handle())

        conn.createStatement().use { st ->
            st.executeQuery("SELECT title, minuteOfDay, daysMask, dateEpochDay, alarm, doneOn FROM todo_tasks ORDER BY id").use { rs ->
                rs.next(); assertEquals("Call mum", rs.getString(1)); assertEquals(1080, rs.getInt(2)); assertEquals(1, rs.getInt(5))
                rs.next(); assertEquals("Vitamins", rs.getString(1)); assertEquals(31, rs.getInt(3)); assertEquals(0, rs.getInt(5)); assertEquals(19999, rs.getInt(6))
            }
            st.executeQuery("SELECT fromUser, text, createdAt, onDevice FROM chat_messages ORDER BY id").use { rs ->
                rs.next(); assertEquals("hello", rs.getString(2)); assertEquals(0, rs.getInt(4))
                rs.next(); assertEquals("hi there", rs.getString(2)); assertEquals(222, rs.getInt(3)); assertEquals(0, rs.getInt(4))
            }
            st.executeQuery("SELECT title, snippet FROM news_items").use { rs ->
                rs.next(); assertEquals("Headline", rs.getString(1)); assertEquals("", rs.getString(2))
            }
        }
    }

    @Test fun migratedTablesMatchWhatRoomCreatesFresh() {
        AppDatabase.MIGRATION_5_6.migrate(handle())
        val migrated = v6Fresh.keys.associateWith { columns(it) }

        val fresh = DriverManager.getConnection("jdbc:sqlite::memory:")
        try {
            fresh.createStatement().use { st -> v6Fresh.values.forEach(st::execute) }
            v6Fresh.keys.forEach { table ->
                val expected = fresh.createStatement().use { st ->
                    st.executeQuery("PRAGMA table_info(`$table`)").use { rs ->
                        buildList { while (rs.next()) add(listOf(rs.getString("name"), rs.getString("type"), rs.getInt("notnull"), rs.getString("dflt_value"), rs.getInt("pk"))) }
                    }
                }
                assertEquals("columns of $table", expected, migrated.getValue(table))
            }
        } finally {
            fresh.close()
        }
    }

    @Test fun rowsWrittenAfterwardsCanUseTheNewColumns() {
        AppDatabase.MIGRATION_5_6.migrate(handle())
        exec("INSERT INTO chat_messages (fromUser, text, createdAt, onDevice) VALUES (0, 'from the phone', 5, 1)")
        exec("INSERT INTO news_items VALUES ('id1', 'Tech', 'T', 'S', 'https://x', 1, 1.0, 1, 0, 0, 'A snippet')")
        conn.createStatement().use { st ->
            st.executeQuery("SELECT onDevice FROM chat_messages").use { rs -> rs.next(); assertEquals(1, rs.getInt(1)) }
            st.executeQuery("SELECT snippet FROM news_items").use { rs -> rs.next(); assertEquals("A snippet", rs.getString(1)) }
        }
    }

    @Test fun databaseVersionIsSix() {
        assertEquals(5, AppDatabase.MIGRATION_5_6.startVersion)
        assertEquals(6, AppDatabase.MIGRATION_5_6.endVersion)
    }
}
