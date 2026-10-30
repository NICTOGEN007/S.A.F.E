package com.studyplanner.app.ai

import com.studyplanner.app.ai.VoiceCommand.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandParserTest {

    private fun parse(s: String) = VoiceCommandParser.parse(s)

    @Test fun opensAppsAndIgnoresPoliteness() {
        assertEquals(OpenApp("whatsapp"), parse("Open WhatsApp."))
        assertEquals(OpenApp("camera"), parse("Hey, please open the camera app"))
        assertEquals(OpenApp("spotify"), parse("launch spotify please"))
    }

    @Test fun opensWebsites() {
        assertEquals(OpenUrl("youtube.com"), parse("open youtube.com"))
        assertEquals(OpenUrl("youtube.com"), parse("go to youtube dot com"))
        assertEquals(Search("best pizza near me"), parse("search for best pizza near me"))
    }

    @Test fun callsByNameOnly() {
        assertEquals(Call("ahmed"), parse("Call Ahmed"))
        assertEquals(Call("mom"), parse("call my mom"))
        assertEquals(Call("ahmed khan"), parse("phone up Ahmed Khan"))
    }

    @Test fun textsKeepTheMessageAsSpoken() {
        assertEquals(Text("ahmed", "I'm running late"), parse("Text Ahmed saying I'm running late"))
        assertEquals(Text("sara", "Dinner is at 8"), parse("send a message to Sara that Dinner is at 8"))
        assertNull(parse("text ahmed"))
    }

    @Test fun flashlight() {
        assertEquals(Flashlight(true), parse("turn on the flashlight"))
        assertEquals(Flashlight(false), parse("torch off"))
        assertNull(parse("what is a torch light made of and how does it work exactly on"))
    }

    @Test fun timersAndAlarms() {
        assertEquals(Timer(300), parse("set a timer for 5 minutes"))
        assertEquals(Timer(300), parse("start a five minute timer"))
        assertEquals(Timer(5400), parse("set a timer for an hour and 30 minutes"))
        assertEquals(Timer(1800), parse("set a timer for half an hour"))
        assertEquals(Alarm(7, 0), parse("set an alarm for 7 am"))
        assertEquals(Alarm(19, 30), parse("set an alarm for 7:30 pm"))
        assertEquals(Alarm(6, 0), parse("wake me up at six"))
        assertNull(parse("set an alarm for 25"))
    }

    @Test fun volumeAndMedia() {
        assertEquals(Volume(true), parse("volume up"))
        assertEquals(Volume(false), parse("turn it down"))
        assertEquals(Media(MediaAction.Pause), parse("pause the music"))
        assertEquals(Media(MediaAction.Play), parse("resume music"))
        assertEquals(Media(MediaAction.Next), parse("next song"))
        assertEquals(Media(MediaAction.Previous), parse("previous track"))
    }

    @Test fun ordinaryQuestionsAreLeftToTheAssistant() {
        assertNull(parse("what's the weather like today"))
        assertNull(parse("who should I call about my broken laptop"))
        assertNull(parse("tell me how to open a bank account"))
        assertNull(parse("play"))
        assertNull(parse(""))
    }

    @Test fun confirmations() {
        assertEquals(true, VoiceCommandParser.parseConfirmation("Yes."))
        assertEquals(true, VoiceCommandParser.parseConfirmation("yeah go ahead"))
        assertEquals(true, VoiceCommandParser.parseConfirmation("do it"))
        assertEquals(false, VoiceCommandParser.parseConfirmation("No, don't"))
        assertEquals(false, VoiceCommandParser.parseConfirmation("cancel"))
        assertNull(VoiceCommandParser.parseConfirmation("what time is it"))
        assertNull(VoiceCommandParser.parseConfirmation(""))
    }
}
