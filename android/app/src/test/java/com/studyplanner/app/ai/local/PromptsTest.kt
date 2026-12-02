package com.studyplanner.app.ai.local

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptsTest {
    private fun words(n: Int) = (1..n).joinToString(" ") { "w$it" }

    @Test fun shortTextIsReturnedUntouched() {
        val text = "one two\nthree   four"
        assertSame(text, Prompts.trimWords(text, 4))
    }

    @Test fun longTextIsCutAtTheWordLimitAndMarked() {
        assertEquals("one two …", Prompts.trimWords("one two three four", 2))
        val cut = Prompts.trimWords(words(2000))
        assertEquals(Prompts.MAX_INPUT_WORDS, cut.removeSuffix(" …").split(" ").size)
        assertTrue(cut.endsWith("w1500 …"))
    }

    @Test fun trimKeepsInnerSpacingAndDropsTrailingSpace() {
        assertEquals("a  b …", Prompts.trimWords("a  b   c d", 2))
        assertEquals("a b …", Prompts.trimWords("a b\n\n c", 2))
    }

    @Test fun zeroWordsGivesNothing() = assertEquals("", Prompts.trimWords("anything", 0))

    @Test fun articleAndNotePromptsAreTrimmed() {
        val long = words(Prompts.MAX_INPUT_WORDS + 300)
        val article = Prompts.article("Headline", long)
        assertTrue(article.user.startsWith("Headline\n\nw1 w2"))
        assertTrue(article.user.endsWith(" …"))
        assertFalse(article.user.contains("w${Prompts.MAX_INPUT_WORDS + 1} "))
        assertTrue(Prompts.note(long).user.endsWith(" …"))
        val ask = Prompts.askNote(long, "  What is it?  ")
        assertTrue(ask.user.contains("Question: What is it?"))
        assertTrue(ask.user.contains("w1 w2"))
        assertFalse(ask.user.contains("w${Prompts.MAX_INPUT_WORDS + 1} "))
    }

    @Test fun chatKeepsOnlyTheRecentTurnsAndShortensThem() {
        val history = (1..20).map { Turn(it % 2 == 1, "line $it " + "x".repeat(2000)) }
        val req = Prompts.chat("  hello  ", history, LocalDateTime.of(2026, 11, 11, 14, 0))
        assertEquals("hello", req.user)
        assertEquals("remind me to text Ravi at 9", Prompts.action("  Remind me to text Ravi at 9 ").user)
        assertEquals(6, req.history.size)
        assertTrue(req.history.first().text.startsWith("line 15"))
        assertTrue(req.history.all { it.text.length <= 600 })
        assertTrue(req.system.contains("Wednesday 11 November 2026, 2:00 PM"))
    }

    @Test fun briefListsHeadlinesAndShortensSnippets() {
        val stories = (1..20).map { BriefStory("Story $it", "Wire", if (it == 1) "s".repeat(1000) else "") }
        val req = Prompts.brief(stories)
        val lines = req.user.lines()
        assertEquals(14, lines.size)
        assertEquals("- Story 2 (Wire)", lines[1])
        assertTrue(lines[0].length < 340)
    }

    @Test fun reminderPromptCarriesTheClock() {
        val req = Prompts.reminder("remind me", LocalDateTime.of(2026, 11, 11, 14, 0))
        assertTrue(req.system.contains("Wednesday 11 November 2026"))
        assertTrue(req.system.contains("JSON"))
    }
}
