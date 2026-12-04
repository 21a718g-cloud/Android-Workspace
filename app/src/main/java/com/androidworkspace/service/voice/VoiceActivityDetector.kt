package com.androidworkspace.service.voice

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Pure-Kotlin 20ms-frame Voice Activity Detector & Barge-In classifier.
 * Uses adaptive ambient noise floor tracking, RMS energy, and Zero-Crossing Rate.
 */
class VoiceActivityDetector(
    private val sampleRateHz: Int = 16_000,
    private val frameSamples: Int = 320 // 20ms @ 16kHz
) {
    enum class VadEvent {
        NONE,
        TENTATIVE_SPEECH,
        BARGE_IN_CONFIRMED,
        SPEECH_ABORTED,
        END_OF_SPEECH
    }

    data class FrameAnalysis(
        val rmsDb: Float,
        val isSpeechFrame: Boolean,
        val event: VadEvent
    )

    private var ambientRms = 180.0
    private var consecutiveSpeechMs = 0
    private var consecutiveSilenceMs = 0
    private var inSpeechSegment = false
    private var tentativeDispatched = false
    private var bargeInDispatched = false

    private val frameDurationMs = (frameSamples * 1000) / sampleRateHz

    fun reset() {
        consecutiveSpeechMs = 0
        consecutiveSilenceMs = 0
        inSpeechSegment = false
        tentativeDispatched = false
        bargeInDispatched = false
    }

    fun processFrame(
        pcm16: ShortArray,
        sampleCount: Int = pcm16.size,
        isAgentSpeaking: Boolean,
        allowAutoBargeIn: Boolean
    ): FrameAnalysis {
        if (sampleCount <= 0) {
            return FrameAnalysis(rmsDb = -60f, isSpeechFrame = false, event = VadEvent.NONE)
        }

        var sumSquares = 0.0
        var zeroCrossings = 0
        var prevSign = pcm16[0] >= 0

        for (i in 0 until sampleCount) {
            val s = pcm16[i].toDouble()
            sumSquares += s * s
            val sign = pcm16[i] >= 0
            if (sign != prevSign) {
                zeroCrossings++
                prevSign = sign
            }
        }

        val rms = sqrt(sumSquares / sampleCount)
        val zcr = zeroCrossings.toDouble() / sampleCount
        val rmsDb = if (rms > 1.0) (20.0 * log10(rms / 32768.0)).toFloat().coerceIn(-60f, 0f) else -60f

        // Voice speech typically exhibits moderate ZCR and energy well above ambient floor.
        val multiplier = if (isAgentSpeaking) 3.4 else 2.2
        val minEnergyThreshold = if (isAgentSpeaking) 750.0 else 420.0
        val speechThreshold = maxOf(minEnergyThreshold, ambientRms * multiplier)
        val isPlausibleVoiceZcr = zcr in 0.015..0.42
        val isSpeech = rms >= speechThreshold && isPlausibleVoiceZcr

        if (!isSpeech && !inSpeechSegment) {
            // Slowly adapt ambient noise floor during non-speech
            ambientRms = (ambientRms * 0.96) + (rms.coerceIn(80.0, 1200.0) * 0.04)
        }

        var event = VadEvent.NONE
        if (isSpeech) {
            consecutiveSilenceMs = 0
            consecutiveSpeechMs += frameDurationMs

            if (isAgentSpeaking) {
                if (allowAutoBargeIn) {
                    if (!tentativeDispatched && consecutiveSpeechMs >= 160) {
                        tentativeDispatched = true
                        event = VadEvent.TENTATIVE_SPEECH
                    }
                    if (!bargeInDispatched && consecutiveSpeechMs >= 260) {
                        bargeInDispatched = true
                        inSpeechSegment = true
                        event = VadEvent.BARGE_IN_CONFIRMED
                    }
                }
            } else {
                if (!inSpeechSegment && consecutiveSpeechMs >= 100) {
                    inSpeechSegment = true
                }
            }
        } else {
            consecutiveSilenceMs += frameDurationMs
            if (isAgentSpeaking && tentativeDispatched && !bargeInDispatched && consecutiveSilenceMs >= 140) {
                // Short glitch < 260ms: cancel tentative ducking
                tentativeDispatched = false
                consecutiveSpeechMs = 0
                event = VadEvent.SPEECH_ABORTED
            } else if (!isAgentSpeaking && inSpeechSegment && consecutiveSilenceMs >= 1600) {
                inSpeechSegment = false
                consecutiveSpeechMs = 0
                tentativeDispatched = false
                bargeInDispatched = false
                event = VadEvent.END_OF_SPEECH
            } else if (consecutiveSilenceMs >= 200) {
                consecutiveSpeechMs = 0
            }
        }

        return FrameAnalysis(
            rmsDb = rmsDb,
            isSpeechFrame = isSpeech,
            event = event
        )
    }
}
