package com.androidworkspace.service.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Pcm16StreamPipelineTest {

    @Test
    fun alignerPreservesSamplesAcrossOddByteTcpSplits() {
        val aligner = Pcm16StreamAligner()
        // Expected samples: [0x0102, -32768 (0x8000), 1234 (0x04D2), -1 (0xFFFF)]
        val fullStream = byteArrayOf(
            0x02, 0x01,
            0x00, 0x80.toByte(),
            0xD2.toByte(), 0x04,
            0xFF.toByte(), 0xFF.toByte()
        )

        val outBuf = ShortArray(8)
        val decoded = mutableListOf<Short>()

        // Feed irregular odd-sized TCP chunks: 1 byte, 2 bytes, 3 bytes, 2 bytes
        val chunkSizes = intArrayOf(1, 2, 3, 2)
        var offset = 0
        for (size in chunkSizes) {
            val count = aligner.decodeChunk(fullStream, offset, size, outBuf)
            for (i in 0 until count) {
                decoded += outBuf[i]
            }
            offset += size
        }

        assertEquals(
            listOf(0x0102.toShort(), Short.MIN_VALUE, 1234.toShort(), (-1).toShort()),
            decoded
        )
    }

    @Test
    fun resolveTrackRatePrefersNativeResamplingAtInputRate() {
        val decision = resolveTrackRate(
            inputRateHz = 24_000,
            nativeOutputRateHz = 48_000,
            minBufForInputRate = 3840
        )
        assertEquals(24_000, decision.trackRateHz)
        assertFalse(decision.upsampleEnabled)
    }

    @Test
    fun resolveTrackRateFallsBackTo2xUpsamplingOnlyWhenInputRateUnsupported() {
        val decision = resolveTrackRate(
            inputRateHz = 24_000,
            nativeOutputRateHz = 48_000,
            minBufForInputRate = -2
        )
        assertEquals(48_000, decision.trackRateHz)
        assertTrue(decision.upsampleEnabled)
    }

    @Test
    fun writeAllBlockingContinuesOnShortPositiveWrites() {
        val source = ShortArray(10) { (it + 1).toShort() }
        val sink = mutableListOf<Short>()
        val shortWrites = mutableListOf<Pair<Int, Int>>()

        // Simulate AudioTrack.write returning at most 4 samples per call
        val ok = writeAllBlocking(
            totalSamples = source.size,
            writeBlock = { offset, remaining ->
                val chunk = minOf(remaining, 4)
                for (i in 0 until chunk) {
                    sink += source[offset + i]
                }
                chunk
            },
            onShortWrite = { written, remainingAfter ->
                shortWrites += written to remainingAfter
            }
        )

        assertTrue(ok)
        assertArrayEquals(source, sink.toShortArray())
        assertEquals(listOf(4 to 6, 4 to 2), shortWrites)
    }

    @Test
    fun writeAllBlockingReturnsFalseOnNegativeError() {
        val ok = writeAllBlocking(
            totalSamples = 16,
            writeBlock = { _, _ -> -3 } // AudioTrack.ERROR_INVALID_OPERATION
        )
        assertFalse(ok)
    }

    @Test
    fun upsample2xLinearMaintainsContinuityAcrossFrames() {
        val frame1 = shortArrayOf(0, 100)
        val frame2 = shortArrayOf(200, 300)
        val out1 = ShortArray(4)
        val out2 = ShortArray(4)

        val last1 = upsample2xLinear(frame1, frame1.size, 0, out1)
        upsample2xLinear(frame2, frame2.size, last1, out2)

        assertArrayEquals(shortArrayOf(0, 0, 50, 100), out1)
        assertArrayEquals(shortArrayOf(150, 200, 250, 300), out2)
    }

    private fun buildFrame(type: Char, payload: ByteArray): ByteArray {
        val len = payload.size
        return byteArrayOf(
            type.code.toByte(),
            (len and 0xFF).toByte(),
            ((len ushr 8) and 0xFF).toByte(),
            ((len ushr 16) and 0xFF).toByte(),
            ((len ushr 24) and 0xFF).toByte()
        ) + payload
    }

    @Test
    fun frameParserExtractsExactSyntheticPcmPayloadAcross1ByteFragments() {
        val syntheticPcm = ByteArray(102) { i -> ((i * 37) and 0xFF).toByte() }
        val framed = buildFrame('A', syntheticPcm)

        val parser = JetskiSpeakerFrameParser()
        val aligner = Pcm16StreamAligner()
        val collectedPayload = mutableListOf<Byte>()
        val decodedShorts = mutableListOf<Short>()
        val shortBuf = ShortArray(64)

        // Feed 1 byte at a time to exercise every header/payload split boundary
        val oneByte = ByteArray(1)
        for (b in framed) {
            oneByte[0] = b
            val ok = parser.feed(oneByte, 0, 1) { event ->
                when (event) {
                    is JetskiSpeakerFrameParser.Event.AudioPayload -> {
                        for (i in 0 until event.length) {
                            collectedPayload += event.bytes[event.offset + i]
                        }
                        val count = aligner.decodeChunk(event.bytes, event.offset, event.length, shortBuf)
                        for (i in 0 until count) {
                            decodedShorts += shortBuf[i]
                        }
                    }
                    else -> throw AssertionError("Unexpected event: $event")
                }
            }
            assertTrue(ok)
        }

        assertEquals(1L, parser.audioFrameCount)
        assertEquals(0L, parser.clearFrameCount)
        assertArrayEquals(syntheticPcm, collectedPayload.toByteArray())
        assertEquals(syntheticPcm.size / 2, decodedShorts.size)
    }

    @Test
    fun frameParserHandlesCoalescedFramesClearResetAndOddPayloadBoundaries() {
        // Odd-length 'A' frame (3 bytes), followed by 'C' clear frame, followed by 4-byte 'A' frame
        val pcm1 = byteArrayOf(0x01, 0x02, 0x7F) // 1.5 samples (trailing 0x7F should be cleared by 'C')
        val pcm2 = byteArrayOf(0x10, 0x00, 0x20, 0x00) // [16, 32]
        val coalesced = buildFrame('A', pcm1) + buildFrame('C', ByteArray(0)) + buildFrame('A', pcm2)

        val parser = JetskiSpeakerFrameParser()
        val aligner = Pcm16StreamAligner()
        val decoded = mutableListOf<Short>()
        val shortBuf = ShortArray(16)
        var clears = 0

        val ok = parser.feed(coalesced, 0, coalesced.size) { event ->
            when (event) {
                is JetskiSpeakerFrameParser.Event.AudioPayload -> {
                    val count = aligner.decodeChunk(event.bytes, event.offset, event.length, shortBuf)
                    for (i in 0 until count) decoded += shortBuf[i]
                }
                is JetskiSpeakerFrameParser.Event.ClearPlayback -> {
                    clears++
                    aligner.reset()
                }
                is JetskiSpeakerFrameParser.Event.ProtocolError -> throw AssertionError(event.reason)
            }
        }

        assertTrue(ok)
        assertEquals(2L, parser.audioFrameCount)
        assertEquals(1L, parser.clearFrameCount)
        assertEquals(1, clears)
        assertEquals(listOf(0x0201.toShort(), 16.toShort(), 32.toShort()), decoded)
    }

    @Test
    fun frameParserRejectsUnknownTypeAndOversizeLength() {
        val badTypeParser = JetskiSpeakerFrameParser()
        var err1: String? = null
        val ok1 = badTypeParser.feed(buildFrame('X', byteArrayOf(1, 2, 3, 4))) { event ->
            if (event is JetskiSpeakerFrameParser.Event.ProtocolError) err1 = event.reason
            if (event is JetskiSpeakerFrameParser.Event.AudioPayload) throw AssertionError("Must not emit audio")
        }
        assertFalse(ok1)
        assertTrue(err1?.contains("Unknown speaker frame type") == true)

        val oversizeParser = JetskiSpeakerFrameParser(maxFrameBytes = 1024)
        var err2: String? = null
        val oversizeHeader = byteArrayOf(
            'A'.code.toByte(),
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()
        )
        val ok2 = oversizeParser.feed(oversizeHeader) { event ->
            if (event is JetskiSpeakerFrameParser.Event.ProtocolError) err2 = event.reason
            if (event is JetskiSpeakerFrameParser.Event.AudioPayload) throw AssertionError("Must not emit audio")
        }
        assertFalse(ok2)
        assertTrue(err2?.contains("Oversize speaker frame length") == true)
    }
}
