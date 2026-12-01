package com.studyplanner.app.ai.local

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** `assets/ai/tools.json` is the one list of tools the action model is declared and trained on: keep it, and the code that reads it, in step. */
class ToolsJsonTest {
    private val json = File("src/main/assets/ai/tools.json").readText()
    private val specs = ToolSpecs.parse(json)

    @Test fun declaresTheEightTools() {
        assertEquals(
            listOf("create_reminder", "create_note", "open_news", "refresh_news", "turn_on_flashlight", "turn_off_flashlight", "lock_app", "open_camera"),
            specs.map { it.name },
        )
    }

    @Test fun createReminderHasTheSchemaTheCodeReads() {
        val p = JSONObject(specs.first { it.name == ReminderCall.NAME }.json).getJSONObject("parameters")
        val props = p.getJSONObject("properties")
        assertEquals(setOf("title", "time", "date", "repeat_days"), props.keys().asSequence().toSet())
        assertEquals("array", props.getJSONObject("repeat_days").getString("type"))
        assertEquals("string", props.getJSONObject("date").getString("type"))
        assertEquals(listOf("title"), (0 until p.getJSONArray("required").length()).map { p.getJSONArray("required").getString(it) })
        // The model copies time and day as said, so the descriptions say so and show the forms the app reads.
        val date = props.getJSONObject("date").getString("description")
        for (word in listOf("exactly as said", "today", "tomorrow", "next monday", "20/4")) assertTrue(word, date.contains(word))
        val time = props.getJSONObject("time").getString("description")
        for (word in listOf("exactly as said", "half past 10", "noon")) assertTrue(word, time.contains(word))
    }

    @Test fun everyToolIsAnObjectWithADescription() {
        for (s in specs) {
            val o = JSONObject(s.json)
            assertTrue(s.name, o.getString("description").isNotBlank())
            assertEquals(s.name, "object", o.getJSONObject("parameters").getString("type"))
        }
    }

    @Test fun everyDeclaredToolIsKnownToTheDispatcher() {
        // Wired or not, each gets an answer; none is silently dropped.
        for (s in specs) ActionDispatcher.dispatch(FunctionCall(s.name, emptyMap()))
    }
}
