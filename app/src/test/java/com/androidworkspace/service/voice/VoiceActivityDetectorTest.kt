package com.androidworkspace.service.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * Unit tests for [VoiceActivityDetector] covering speech segment entry (>= 100ms),
 * end-of-speech timeout (>= 1600ms), and barge-in tentative / abort / confirm thresholds.
 */
class VoiceActivityDetectorTest {

    private fun speechFrame(samples: Int = 320, sampleRateHz: Int = 16_000): ShortArray =
        ShortArray(samples) { i ->
            // 500 Hz voiced sine wave: high RMS and ZCR ~0.0625 (within 0.015..0.42)
            (8000.0 * sin(2.0 * PI * 500.0 * i / sampleRateHz)).toInt().toShort()
        }

    private fun silenceFrame(samples: Int = 320): ShortArray = ShortArray(samples)

    @Test
    fun speechBelow100msDoesNotEnterSegmentOrEmitEndOfSpeech() {
        val vad = VoiceActivityDetector(sampleRateHz = 16_000, frameSamples = 320)
        val speech = speechFrame()
        val silence = silenceFrame()

        // 4 frames = 80ms (< 100ms threshold)
        repeat(4) {
            val analysis = vad.processFrame(speech, isAgentSpeaking = false, allowAutoBargeIn = true)
            assertTrue(analysis.isSpeechFrame)
            assertEquals(VoiceActivityDetector.VadEvent.NONE, analysis.event)
        }

        // 80+ frames of silence = 1600ms+ should NOT emit END_OF_SPEECH because segment never started
        val silenceEvents = (1..85).map {
            vad.processFrame(silence, isAgentSpeaking = false, allowAutoBargeIn = true).event
        }
        assertFalse(VoiceActivityDetector.VadEvent.END_OF_SPEECH in silenceEvents)
    }

    @Test
    fun speechAtLeast100msEntersSegmentAndSilenceBelow1600msDoesNotEmitEndOfSpeech() {
        val vad = VoiceActivityDetector(sampleRateHz = 16_000, frameSamples = 320)
        val speech = speechFrame()
        val silence = silenceFrame()

        // 5 frames = 100ms -> enters speech segment
        repeat(5) {
            val analysis = vad.processFrame(speech, isAgentSpeaking = false, allowAutoBargeIn = false)
            assertTrue(analysis.isSpeechFrame)
            assertEquals(VoiceActivityDetector.VadEvent.NONE, analysis.event)
        }

        // 79 frames of silence = 1580ms (< 1600ms) -> must NOT emit END_OF_SPEECH
        repeat(79) {
            val analysis = vad.processFrame(silence, isAgentSpeaking = false, allowAutoBargeIn = false)
            assertFalse(analysis.isSpeechFrame)
            assertEquals(VoiceActivityDetector.VadEvent.NONE, analysis.event)
        }

        // 80th frame of silence = 1600ms -> emits END_OF_SPEECH exactly once
        val endFrame = vad.processFrame(silence, isAgentSpeaking = false, allowAutoBargeIn = false)
        assertEquals(VoiceActivityDetector.VadEvent.END_OF_SPEECH, endFrame.event)

        // Subsequent silence does not re-emit END_OF_SPEECH
        val postEnd = vad.processFrame(silence, isAgentSpeaking = false, allowAutoBargeIn = false)
        assertEquals(VoiceActivityDetector.VadEvent.NONE, postEnd.event)
    }

    @Test
    fun bargeInEmitsTentativeAt160msAndAbortsAfter140msSilenceBefore260ms() {
        val vad = VoiceActivityDetector(sampleRateHz = 16_000, frameSamples = 320)
        val speech = speechFrame()
        val silence = silenceFrame()

        // Frames 1..7 (20ms..140ms): no tentative speech yet
        repeat(7) {
            val res = vad.processFrame(speech, isAgentSpeaking = true, allowAutoBargeIn = true)
            assertTrue(res.isSpeechFrame)
            assertEquals(VoiceActivityDetector.VadEvent.NONE, res.event)
        }

        // Frame 8 (160ms): TENTATIVE_SPEECH
        val tentative = vad.processFrame(speech, isAgentSpeaking = true, allowAutoBargeIn = true)
        assertEquals(VoiceActivityDetector.VadEvent.TENTATIVE_SPEECH, tentative.event)

        // 2 more speech frames (200ms total < 260ms): still not confirmed
        repeat(2) {
            val res = vad.processFrame(speech, isAgentSpeaking = true, allowAutoBargeIn = true)
            assertEquals(VoiceActivityDetector.VadEvent.NONE, res.event)
        }

        // Silence frames 1..6 (20ms..120ms < 140ms): no abort yet
        repeat(6) {
            val res = vad.processFrame(silence, isAgentSpeaking = true, allowAutoBargeIn = true)
            assertEquals(VoiceActivityDetector.VadEvent.NONE, res.event)
        }

        // Silence frame 7 (140ms): SPEECH_ABORTED
        val aborted = vad.processFrame(silence, isAgentSpeaking = true, allowAutoBargeIn = true)
        assertEquals(VoiceActivityDetector.VadEvent.SPEECH_ABORTED, aborted.event)
    }

    @Test
    fun bargeInConfirmsAt260msAndSubsequentSilenceEndsSpeechAfterAgentStops() {
        val vad = VoiceActivityDetector(sampleRateHz = 16_000, frameSamples = 320)
        val speech = speechFrame()
        val silence = silenceFrame()

        val events = mutableListOf<VoiceActivityDetector.VadEvent>()
        // 13 frames * 20ms = 260ms
        repeat(13) {
            events += vad.processFrame(speech, isAgentSpeaking = true, allowAutoBargeIn = true).event
        }

        // Frame index 7 (160ms) -> TENTATIVE_SPEECH, frame index 12 (260ms) -> BARGE_IN_CONFIRMED
        assertEquals(VoiceActivityDetector.VadEvent.TENTATIVE_SPEECH, events[7])
        assertEquals(VoiceActivityDetector.VadEvent.BARGE_IN_CONFIRMED, events[12])
        for (i in events.indices) {
            if (i != 7 && i != 12) {
                assertEquals("Unexpected event at frame $i", VoiceActivityDetector.VadEvent.NONE, events[i])
            }
        }

        // Extra speech frame does not re-emit BARGE_IN_CONFIRMED
        val extra = vad.processFrame(speech, isAgentSpeaking = true, allowAutoBargeIn = true)
        assertEquals(VoiceActivityDetector.VadEvent.NONE, extra.event)

        // Once agent stops speaking, 1580ms silence does not end speech; 1600ms emits END_OF_SPEECH
        repeat(79) {
            assertEquals(
                VoiceActivityDetector.VadEvent.NONE,
                vad.processFrame(silence, isAgentSpeaking = false, allowAutoBargeIn = true).event
            )
        }
        assertEquals(
            VoiceActivityDetector.VadEvent.END_OF_SPEECH,
            vad.processFrame(silence, isAgentSpeaking = false, allowAutoBargeIn = true).event
        )
    }

    @Test
    fun bargeInSuppressedWhenAllowAutoBargeInIsFalseAndResetClearsState() {
        val vad = VoiceActivityDetector(sampleRateHz = 16_000, frameSamples = 320)
        val speech = speechFrame()
        val silence = silenceFrame()

        repeat(20) {
            val res = vad.processFrame(speech, isAgentSpeaking = true, allowAutoBargeIn = false)
            assertEquals(VoiceActivityDetector.VadEvent.NONE, res.event)
        }

        // Enter speech segment while agent is silent, then reset() before silence
        repeat(6) {
            vad.processFrame(speech, isAgentSpeaking = false, allowAutoBargeIn = true)
        }
        vad.reset()

        val eventsAfterReset = (1..85).map {
            vad.processFrame(silence, isAgentSpeaking = false, allowAutoBargeIn = true).event
        }
        assertFalse(VoiceActivityDetector.VadEvent.END_OF_SPEECH in eventsAfterReset)

        // Non-positive sampleCount returns safe default
        val emptyAnalysis = vad.processFrame(speech, sampleCount = 0, isAgentSpeaking = false, allowAutoBargeIn = true)
        assertEquals(-60f, emptyAnalysis.rmsDb)
        assertFalse(emptyAnalysis.isSpeechFrame)
        assertEquals(VoiceActivityDetector.VadEvent.NONE, emptyAnalysis.event)
    }
}
