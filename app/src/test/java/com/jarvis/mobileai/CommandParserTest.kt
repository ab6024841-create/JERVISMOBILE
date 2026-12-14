package com.jarvis.mobileai

import com.jarvis.mobileai.brain.CommandParser
import com.jarvis.mobileai.brain.JarvisAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandParserTest {

    @Test
    fun parsesMultiStepYouTubeSearchInBengali() {
        val actions = CommandParser.parseMultiStep(
            "JARVIS, YouTube খোলো এবং Techno Gamerz-এর ভিডিও সার্চ করো"
        )
        assertEquals(2, actions.size)
        assertEquals(JarvisAction.OpenApp("YouTube"), actions[0])
        assertTrue(actions[1] is JarvisAction.YouTubeSearch)
        assertEquals("Techno Gamerz", (actions[1] as JarvisAction.YouTubeSearch).query)
    }

    @Test
    fun parsesMultiStepChromeImageSearch() {
        val actions = CommandParser.parseMultiStep(
            "JARVIS, Chrome খোলো, Google-এ Virat Kohli-এর ছবি সার্চ করো"
        )
        assertEquals(2, actions.size)
        assertEquals(JarvisAction.OpenApp("Chrome"), actions[0])
        assertTrue(actions[1] is JarvisAction.ImageSearch)
        assertEquals("Virat Kohli", (actions[1] as JarvisAction.ImageSearch).query)
    }

    @Test
    fun parsesMultiStepCalculatorCommand() {
        val actions = CommandParser.parseMultiStep(
            "JARVIS, Calculator খোলো এবং 250 multiplied by 40 হিসাব করো"
        )
        assertEquals(2, actions.size)
        assertEquals(JarvisAction.OpenApp("Calculator"), actions[0])
        assertEquals(JarvisAction.Calculate("250*40"), actions[1])
    }

    @Test
    fun parsesSensitiveCallCommand() {
        val actions = CommandParser.parseMultiStep("রহিমকে কল করো")
        assertEquals(1, actions.size)
        assertTrue(actions[0].isSensitive)
        assertEquals(JarvisAction.CallContact("রহিম"), actions[0])
    }
}
