package com.studyplanner.app.ai.local

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

/**
 * The app's action prompt must be the one the model was trained on, character for character (the engine adds `<bos>`). The example is written by
 * `training/functiongemma/render_decls.py` with the training chat template.
 */
class ActionPromptTest {
    @Test fun appPromptIsTheTrainingPrompt() {
        val ex = JSONObject(File("src/test/resources/ai/action_prompt_example.json").readText())
        val block = File("src/main/assets/ai/tools.prompt.txt").readText()
        val req = Prompts.action(ex.getString("user"), LocalDateTime.parse(ex.getString("now")))
        assertEquals(ex.getString("prompt").removePrefix("<bos>"), actionPrompt(req, block))
    }

    @Test fun keyboardCapitalIsLowered() {
        val ex = JSONObject(File("src/test/resources/ai/action_prompt_example.json").readText())
        val block = File("src/main/assets/ai/tools.prompt.txt").readText()
        val req = Prompts.action("Remind me to call Mum at 6pm tomorrow", LocalDateTime.parse(ex.getString("now")))
        assertEquals(ex.getString("prompt").removePrefix("<bos>"), actionPrompt(req, block))
    }
}
