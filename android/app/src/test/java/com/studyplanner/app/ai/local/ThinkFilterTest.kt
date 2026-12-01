package com.studyplanner.app.ai.local

import org.junit.Assert.assertEquals
import org.junit.Test

class ThinkFilterTest {
    /** Feeds [chunks] one by one and joins everything shown, as the app does. */
    private fun run(vararg chunks: String): String {
        val f = ThinkFilter()
        val sb = StringBuilder()
        for (c in chunks) sb.append(f.feed(c))
        sb.append(f.finish())
        return sb.toString()
    }

    /** The same text, fed one character at a time: the worst case for tags split across chunks. */
    private fun byChar(text: String) = run(*text.map { it.toString() }.toTypedArray())

    @Test fun plainTextPassesThrough() = assertEquals("Paris is the capital.", run("Paris is ", "the capital."))

    @Test fun aThinkBlockIsRemoved() = assertEquals("42", run("<think>let me see\nstep 1</think>\n\n42"))

    @Test fun aThinkBlockSplitAcrossChunksIsRemoved() {
        assertEquals("Answer", run("<thi", "nk>reasoning", " more</thi", "nk>Ans", "wer"))
    }

    @Test fun theClosingTagMayComeMuchLater() {
        val f = ThinkFilter()
        assertEquals("", f.feed("<think>"))
        for (i in 1..50) assertEquals("", f.feed("still thinking $i. "))
        assertEquals("", f.feed("</th"))
        assertEquals("Done.", f.feed("ink>\n\nDone."))
        assertEquals("", f.finish())
    }

    @Test fun anUnfinishedThinkBlockShowsNothing() {
        assertEquals("", run("<think>looping and looping", " and looping"))
        assertEquals("Hi", run("Hi", "<think>never closes"))
    }

    @Test fun everySplitPointGivesTheSameResult() {
        val text = "<think>abc</think>\n\nHello <b>world</b> 1 < 2"
        assertEquals("Hello <b>world</b> 1 < 2", byChar(text))
        for (i in 0..text.length) assertEquals(text, "Hello <b>world</b> 1 < 2", run(text.substring(0, i), text.substring(i)))
    }

    @Test fun endOfTurnTokensAreRemoved() {
        assertEquals("Hello", run("Hello<|im_end|>"))
        assertEquals("Hello", run("Hello<|im", "_end|>"))
        assertEquals("Hello", byChar("Hello<|im_end|><|endoftext|>"))
        assertEquals("Hi there", run("<|im_start|>Hi there"))
    }

    @Test fun aLoneLessThanIsKept() {
        assertEquals("a < b", run("a ", "<", " b"))
        assertEquals("ends with <", run("ends with <"))
        assertEquals("x <thi", run("x <thi"))
    }

    @Test fun leadingBlankLinesAreDroppedButInnerOnesStay() {
        assertEquals("one\n\ntwo", run("\n\n  one\n\ntwo"))
        assertEquals("one\n\ntwo", run("<think></think>\n\none\n\ntwo"))
    }

    @Test fun aStrayClosingTagIsDropped() = assertEquals("Answer", run("Answer</think>"))

    @Test fun twoThinkBlocksAreBothRemoved() = assertEquals("A B", run("<think>x</think>A <think>y</think>B"))

    @Test fun cleanFiltersACompleteText() = assertEquals("ok", ThinkFilter.clean("<think>hmm</think>\nok<|im_end|>\n"))
}
