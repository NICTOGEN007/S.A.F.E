package com.studyplanner.app.ai.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FunctionCallParserTest {

    @Test fun readsAGoodCallWithItsTags() {
        val c = FunctionCallParser.parse(
            "<start_function_call>call:create_reminder{title:<escape>Call mum<escape>,time:<escape>18:00<escape>,date:<escape>tomorrow<escape>}<end_function_call>",
        )
        assertNotNull(c)
        assertEquals("create_reminder", c!!.name)
        assertEquals(mapOf("title" to "Call mum", "time" to "18:00", "date" to "tomorrow"), c.args)
    }

    @Test fun readsACallWhoseTagsWereStripped() {
        val c = FunctionCallParser.parse("call:create_note{text:<escape>Buy milk, eggs<escape>}")
        assertEquals("Buy milk, eggs", c!!.args["text"]) // a comma inside <escape> is part of the text
    }

    @Test fun readsListsNumbersBooleansAndNull() {
        val c = FunctionCallParser.parse(
            "call:x{days:[<escape>mon<escape>,<escape>thu<escape>],n:5,f:2.5,ok:true,no:false,none:null,empty:[],nested:{a:<escape>b<escape>}}",
        )!!
        assertEquals(listOf("mon", "thu"), c.args["days"])
        assertEquals(5L, c.args["n"])
        assertEquals(2.5, c.args["f"])
        assertEquals(true, c.args["ok"])
        assertEquals(false, c.args["no"])
        assertNull(c.args["none"])
        assertTrue(c.args.containsKey("none"))
        assertEquals(emptyList<Any?>(), c.args["empty"])
        assertEquals(mapOf("a" to "b"), c.args["nested"])
    }

    @Test fun readsAQuotedStringToo() {
        assertEquals("a \"b\"", FunctionCallParser.parse("call:x{t:\"a \\\"b\\\"\"}")!!.args["t"])
    }

    @Test fun readsACallWithNoArguments() {
        val c = FunctionCallParser.parse("<start_function_call>call:turn_on_flashlight{}<end_function_call>")!!
        assertEquals("turn_on_flashlight", c.name)
        assertTrue(c.args.isEmpty())
    }

    @Test fun ignoresTextAroundTheCall() {
        val c = FunctionCallParser.parse(
            "Sure! Here you go:\n<start_function_call>call:create_reminder{title:<escape>Gym<escape>,time:<escape>07:00<escape>}<end_function_call>\nAnything else?<end_of_turn>",
        )
        assertEquals("Gym", c!!.args["title"])
    }

    @Test fun readsTheFirstOfSeveralCalls() {
        val all = FunctionCallParser.parseAll(
            "call:open_camera{}<end_function_call><start_function_call>call:lock_app{}",
        )
        assertEquals(listOf("open_camera", "lock_app"), all.map { it.name })
    }

    @Test fun skipsAMalformedCallButFindsALaterGoodOne() {
        val all = FunctionCallParser.parseAll("call:broken{title:<escape>oops} call:ok{a:1}")
        assertEquals(listOf("ok"), all.map { it.name })
    }

    @Test fun malformedCallsGiveNothing() {
        assertNull(FunctionCallParser.parse(""))
        assertNull(FunctionCallParser.parse("just some words"))
        assertNull(FunctionCallParser.parse("call:create_reminder"))                    // no arguments block
        assertNull(FunctionCallParser.parse("call:create_reminder{title:<escape>Gym"))   // cut off
        assertNull(FunctionCallParser.parse("call:create_reminder{title<escape>Gym<escape>}")) // no colon
        assertNull(FunctionCallParser.parse("call:create_reminder{title:<escape>Gym<escape> time:<escape>1<escape>}")) // no comma
        assertNull(FunctionCallParser.parse("call:create_reminder{days:[<escape>mon<escape>}")) // unclosed list
        assertNull(FunctionCallParser.parse("call:x{a:}"))
    }

    @Test fun absurdNestingIsRefused() {
        assertNull(FunctionCallParser.parse("call:x{a:" + "{b:".repeat(20) + "1" + "}".repeat(21)))
    }
}
