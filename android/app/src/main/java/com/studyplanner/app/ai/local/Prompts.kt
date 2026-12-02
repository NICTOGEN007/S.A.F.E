package com.studyplanner.app.ai.local

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One earlier line of the conversation, given to the model as context. */
data class Turn(val fromUser: Boolean, val text: String)

/** Everything one call to the model needs. [system] is the standing instruction; [user] is what is asked now. */
data class LocalRequest(
    val system: String,
    val user: String,
    val history: List<Turn> = emptyList(),
    /** Longest answer to allow. Keeps a runaway answer from draining the battery. */
    val maxTokens: Int = 400,
)

/** One story for the brief: the headline and the feed's own description, if it had one. */
data class BriefStory(val title: String, val source: String, val snippet: String)

/**
 * Every prompt the on-phone models are given, in one place, one section per model, so a fine-tune trained on a particular
 * format only needs this file changed.
 *
 *  - **Chat model (Qwen3.5 0.8B):** [chat], [brief], [article], [note], [askNote] and the JSON fallback [reminder]. These
 *    are plain system + user messages; the engine wraps them in the model's own chat template (ChatML), so no special
 *    tokens go here. Prompts are kept short on purpose: a small model answers better, and reads its input faster, when it
 *    is told one clear thing. If you fine-tune on other instructions, change the `system` strings to match them.
 *  - **Action model (FunctionGemma 270M):** [action]. Not a chat model: it only turns a sentence into a function call.
 *    The tools it knows are in `app/src/main/assets/ai/tools.json` (see the schema notes at [action]).
 */
object Prompts {
    /** About 2,000 tokens: with the instruction and the answer it fits the 4,096-token window the engine is given. */
    const val MAX_INPUT_WORDS = 1500

    private const val MAX_TURNS = 6
    private const val MAX_TURN_CHARS = 600
    private const val MAX_BRIEF_STORIES = 14

    /** Used by Settings > Test model. */
    val SPEED_TEST = LocalRequest(
        system = "You are a helpful assistant.",
        user = "Write about 80 words on why sleep matters for studying.",
        maxTokens = 160,
    )

    /**
     * Keeps the first [max] words of [text] and marks the cut. Text under the limit is returned as it was, so its
     * line breaks survive; a cut one is the first words with their original spacing, then " …".
     */
    fun trimWords(text: String, max: Int = MAX_INPUT_WORDS): String {
        if (max <= 0) return ""
        var count = 0
        for (m in WORD.findAll(text)) {
            if (++count > max) return text.substring(0, previousEnd(text, m.range.first)).trimEnd() + " …"
        }
        return text
    }

    private val WORD = Regex("\\S+")

    /** The index just after the last non-space character before [index]. */
    private fun previousEnd(text: String, index: Int): Int {
        var i = index
        while (i > 0 && text[i - 1].isWhitespace()) i--
        return i
    }

    // ============================== CHAT MODEL (Qwen3.5 0.8B) ==============================

    // --- Ask ---

    fun chat(question: String, history: List<Turn>, now: LocalDateTime = LocalDateTime.now()): LocalRequest = LocalRequest(
        system = "You are the assistant inside the S.A.F.E study planner, running on the person's own phone with no " +
            "internet. Answer briefly and plainly, in a few sentences. If you don't know, say so; never invent facts. " +
            "You cannot look anything up, set alarms or open apps. Now it is ${NOW.format(now)}.",
        user = question.trim(),
        history = history.takeLast(MAX_TURNS).map { Turn(it.fromUser, it.text.take(MAX_TURN_CHARS)) },
        maxTokens = 400,
    )

    private val NOW = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, h:mm a", Locale.ENGLISH)

    // --- reminders, when there is no action model: asks the chat model for JSON, which ReminderJson checks ---

    /** Asks for the reminder as strict JSON. The reply is read by [ReminderJson], which checks every field. */
    fun reminder(text: String, now: LocalDateTime = LocalDateTime.now()): LocalRequest = LocalRequest(
        system = "You turn a reminder request into JSON and output nothing else. Now it is ${NOW.format(now)}. " +
            "Reply with exactly one object: {\"title\": short task text without the time, " +
            "\"date\": \"YYYY-MM-DD\" or null, \"time\": \"HH:MM\" in 24 hours or null, " +
            "\"repeat\": list of weekdays from [\"mon\",\"tue\",\"wed\",\"thu\",\"fri\",\"sat\",\"sun\"], empty if it does not repeat}. " +
            "Use null for what was not said.",
        user = text.trim(),
        maxTokens = 120,
    )

    // --- news ---

    fun brief(stories: List<BriefStory>): LocalRequest = LocalRequest(
        system = "You write a short news brief. Using only the stories given, write 4 to 6 short bullet points, one " +
            "per important story, each starting with \"- \". Plain words, no opinions, nothing that is not in the list.",
        user = stories.take(MAX_BRIEF_STORIES).joinToString("\n") { s ->
            "- ${s.title} (${s.source})" + if (s.snippet.isBlank()) "" else ": ${s.snippet.take(300)}"
        },
        maxTokens = 350,
    )

    fun article(title: String, text: String): LocalRequest = LocalRequest(
        system = "You summarise a news article in 3 to 5 short bullet points, each starting with \"- \". Use only what " +
            "the article says. Plain words, no opinions.",
        user = "$title\n\n${trimWords(text)}",
        maxTokens = 300,
    )

    // --- vault notes (the text is the person's private note: it is only ever passed in, never stored or logged) ---

    fun note(text: String): LocalRequest = LocalRequest(
        system = "You summarise a personal note in 3 to 5 short bullet points, each starting with \"- \". Use only what " +
            "the note says.",
        user = trimWords(text),
        maxTokens = 300,
    )

    fun askNote(text: String, question: String): LocalRequest = LocalRequest(
        system = "You answer a question about the personal note below, using only what the note says. If the note does " +
            "not say, reply that the note doesn't say. Be brief.",
        user = "Note:\n${trimWords(text)}\n\nQuestion: ${question.trim()}",
        maxTokens = 300,
    )

    // ============================== ACTION MODEL (FunctionGemma 270M) ==============================

    private val ISO_NOW = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.ENGLISH)
    private val DAY_NAME = DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH)

    /**
     * The request for the action model: the person's sentence as the user turn, and a developer/system turn in the
     * format Google's FunctionGemma fine-tuning guide and Mobile Actions example use: the current date and time, the
     * day of the week, then the line that introduces the functions. The functions themselves are not written here: the
     * engine takes them from `assets/ai/tools.json` and its FunctionGemma template renders each as
     * `<start_function_declaration>declaration:NAME{...}<end_function_declaration>` after this text.
     *
     * Train your fine-tune on exactly this: the same system text, the same tools.json, and for each example the model
     * turn `<start_function_call>call:NAME{key:<escape>VALUE<escape>,...}<end_function_call>`. Strings sit in
     * `<escape>...<escape>`, keys are bare, a list is `[<escape>mon<escape>,<escape>thu<escape>]`.
     *
     * The reminder tool, `create_reminder`:
     *
     *  | argument      | type             | required | meaning |
     *  |---------------|------------------|----------|---------|
     *  | `title`       | string           | yes      | the task, short, without the time or day ("Call mum") |
     *  | `time`        | string           | no       | the time exactly as said ("6pm", "half past 10", "20.35", "noon"); left out when none was said (the app uses 9:00) |
     *  | `date`        | string           | no       | the day exactly as said ("tomorrow", "friday", "next monday", "20/4", "march 3rd"); left out for a repeating reminder or when no day was said |
     *  | `repeat_days` | list of string   | no       | any of `mon tue wed thu fri sat sun`; makes it repeat weekly on those days |
     *
     * Examples (user turn, then the model's turn; the model copies the words and never does time or date arithmetic,
     * the app reads them, see [ReminderParser.parseTimePhrase] and [ReminderParser.resolveDate]):
     *
     *  - "Remind me to call mum at 6pm tomorrow" ->
     *    `call:create_reminder{title:<escape>Call mum<escape>,time:<escape>6pm<escape>,date:<escape>tomorrow<escape>}`
     *  - "remind me every Monday and Thursday at 7:30am to take vitamins" ->
     *    `call:create_reminder{title:<escape>Take vitamins<escape>,time:<escape>7:30am<escape>,repeat_days:[<escape>mon<escape>,<escape>thu<escape>]}`
     *  - "set a reminder for friday half past 5 submit the report" ->
     *    `call:create_reminder{title:<escape>Submit the report<escape>,time:<escape>half past 5<escape>,date:<escape>friday<escape>}`
     *  - "remind me on 20/4 to buy a gift" ->
     *    `call:create_reminder{title:<escape>Buy a gift<escape>,date:<escape>20/4<escape>}`
     *
     * The app reads the call with the engine's own parser or, failing that, [FunctionCallParser], then checks it with
     * [ReminderJson.fromFields]. Other tools in tools.json are declared so the model can learn them but nothing acts on
     * them yet ([ActionDispatcher]).
     *
     * The first letter is lower-cased: the action model was trained on mostly lower-case sentences, and with the
     * keyboard's capital it drops the time from `Remind me to … at 6pm tomorrow`. Names further in keep their capitals.
     */
    fun action(text: String, now: LocalDateTime = LocalDateTime.now()): LocalRequest = LocalRequest(
        system = "Current date and time given in YYYY-MM-DDTHH:MM:SS format: ${ISO_NOW.format(now)}\n" +
            "Day of week is ${DAY_NAME.format(now)}\n" +
            "You are a model that can do function calling with the following functions",
        user = text.trim().replaceFirstChar { it.lowercase() }, // no keyboard capital first: see above
        maxTokens = 128,
    )
}
