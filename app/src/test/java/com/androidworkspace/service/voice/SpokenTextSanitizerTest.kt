package com.androidworkspace.service.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SpokenTextSanitizerTest {

    @Test
    fun sanitizeMarkdownStripsFormattingLinksAndDeepPaths() {
        val input = """
            ### Summary
            I updated **/data/data/com.termux/files/home/app/ChatScreen.kt** and [the docs](https://example.com/guide).
            Check https://status.example.com for live metrics and `VoiceInputManager`.
        """.trimIndent()

        val spoken = SpokenTextSanitizer.sanitizeMarkdownForSpeech(input)

        assertFalse(spoken.contains("###"))
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("`"))
        assertFalse(spoken.contains("https://"))
        assertTrue(spoken.contains("ChatScreen.kt"))
        assertTrue(spoken.contains("the docs"))
        assertTrue(spoken.contains("a link"))
        assertTrue(spoken.contains("VoiceInputManager"))
    }

    @Test
    fun sanitizeMarkdownReplacesCodeBlocksWithSpokenCue() {
        val input = """
            Here is the fix:
            ```kotlin
            fun hello() = println("world")
            ```
            Let me know if you want to run tests.
        """.trimIndent()

        val spoken = SpokenTextSanitizer.sanitizeMarkdownForSpeech(input)

        assertFalse(spoken.contains("println"))
        assertTrue(spoken.contains(SpokenTextSanitizer.CODE_BLOCK_SPOKEN_CUE))
        assertTrue(spoken.contains("Let me know if you want to run tests."))
    }

    @Test
    fun streamingChunkerHandlesSplitCodeFenceAndSentenceBoundaries() {
        val chunker = StreamingSpokenChunker()
        val emitted = mutableListOf<String>()

        emitted += chunker.appendDelta("I checked the repository. ")
        emitted += chunker.appendDelta("Here is v1.5.20 update``")
        emitted += chunker.appendDelta("`kotlin\nval x = 1\n```")
        emitted += chunker.appendDelta(" All done!")
        emitted += chunker.flushRemaining()

        assertTrue(emitted.any { it == "I checked the repository." })
        assertTrue(emitted.any { it.contains("v1.5.20 update") })
        assertTrue(emitted.any { it == SpokenTextSanitizer.CODE_BLOCK_SPOKEN_CUE })
        assertTrue(emitted.any { it == "All done!" })
        assertFalse(emitted.any { it.contains("val x = 1") })
    }

    @Test
    fun streamingChunkerFlushesFallbackWhenNoDeltasStreamed() {
        val chunker = StreamingSpokenChunker()
        val chunks = chunker.flushRemaining("Completed the build in **Release** mode.")
        assertEquals(listOf("Completed the build in Release mode."), chunks)
    }

    @Test
    fun describeToolForSpeechReturnsFriendlyNarration() {
        assertEquals("Searching the workspace...", SpokenTextSanitizer.describeToolForSpeech("default_api:grep_search"))
        assertEquals("Running a command...", SpokenTextSanitizer.describeToolForSpeech("run_command"))
        assertEquals("Reading a file...", SpokenTextSanitizer.describeToolForSpeech("read_file"))
    }

    @Test
    fun vadDetectsTentativeSpeechAndConfirmedBargeInWhileIgnoringMicroGlitch() {
        val vad = VoiceActivityDetector(sampleRateHz = 16_000, frameSamples = 320)
        val silence = ShortArray(320)
        val speech = ShortArray(320) { i ->
            // ~500 Hz voiced sine wave with strong RMS and speech-range ZCR
            (8000.0 * sin(2.0 * PI * 500.0 * i / 16_000.0)).toInt().toShort()
        }

        // Micro-glitch (100ms = 5 frames) should NOT confirm barge-in
        val eventsGlitch = mutableListOf<VoiceActivityDetector.VadEvent>()
        repeat(5) {
            eventsGlitch += vad.processFrame(speech, isAgentSpeaking = true, allowAutoBargeIn = true).event
        }
        assertFalse(VoiceActivityDetector.VadEvent.BARGE_IN_CONFIRMED in eventsGlitch)

        // Silence aborts tentative onset
        repeat(8) {
            vad.processFrame(silence, isAgentSpeaking = true, allowAutoBargeIn = true)
        }

        // Sustained speech (>= 280ms = 14 frames) triggers TENTATIVE_SPEECH then BARGE_IN_CONFIRMED
        val sustainedEvents = mutableListOf<VoiceActivityDetector.VadEvent>()
        repeat(15) {
            sustainedEvents += vad.processFrame(speech, isAgentSpeaking = true, allowAutoBargeIn = true).event
        }
        assertTrue(VoiceActivityDetector.VadEvent.TENTATIVE_SPEECH in sustainedEvents)
        assertTrue(VoiceActivityDetector.VadEvent.BARGE_IN_CONFIRMED in sustainedEvents)
    }
}
