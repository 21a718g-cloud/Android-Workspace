package com.androidworkspace.service.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Streaming parser for the `JETSKI-AUDIO/1 speaker` framed binary protocol.
 *
 * Wire format (verified against `agy` CLI `remotePlayer.writeLoop`):
 * - 5-byte header: `[1-byte type][4-byte unsigned little-endian payload length]`
 *   - `'A'` (`0x41`): PCM16 little-endian mono audio payload
 *   - `'C'` (`0x43`): Clear/flush queued playback (typically 0-byte payload)
 */
class JetskiSpeakerFrameParser(
    private val maxFrameBytes: Int = MAX_SPEAKER_FRAME_BYTES
) {
    companion object {
        const val HEADER_BYTES = 5
        const val TYPE_AUDIO: Byte = 'A'.code.toByte()
        const val TYPE_CLEAR: Byte = 'C'.code.toByte()
        const val MAX_SPEAKER_FRAME_BYTES = 1024 * 1024 // 1 MiB safety cap (~21.8s @ 24kHz PCM16)
    }

    sealed interface Event {
        data class AudioPayload(val bytes: ByteArray, val offset: Int, val length: Int) : Event
        data object ClearPlayback : Event
        data class ProtocolError(val reason: String) : Event
    }

    private enum class State {
        READING_HEADER,
        READING_AUDIO_PAYLOAD,
        SKIPPING_CLEAR_PAYLOAD,
        ERROR
    }

    private var state = State.READING_HEADER
    private val headerBuf = ByteArray(HEADER_BYTES)
    private var headerFill = 0
    private var payloadRemaining = 0
    var audioFrameCount: Long = 0L
        private set
    var clearFrameCount: Long = 0L
        private set

    fun reset() {
        state = State.READING_HEADER
        headerFill = 0
        payloadRemaining = 0
        audioFrameCount = 0L
        clearFrameCount = 0L
    }

    /**
     * Feeds [length] bytes from [chunk] starting at [offset] and invokes [onEvent] for each
     * parsed audio slice, clear command, or protocol error.
     *
     * @return `true` if stream remains valid, `false` if a protocol error occurred.
     */
    fun feed(
        chunk: ByteArray,
        offset: Int = 0,
        length: Int = chunk.size - offset,
        onEvent: (Event) -> Unit
    ): Boolean {
        if (state == State.ERROR) return false
        if (length <= 0) return true

        var pos = offset
        val end = offset + length

        while (pos < end) {
            when (state) {
                State.READING_HEADER -> {
                    val need = HEADER_BYTES - headerFill
                    val take = minOf(need, end - pos)
                    System.arraycopy(chunk, pos, headerBuf, headerFill, take)
                    headerFill += take
                    pos += take

                    if (headerFill == HEADER_BYTES) {
                        val frameType = headerBuf[0]
                        val unsignedLen = (headerBuf[1].toLong() and 0xFFL) or
                            ((headerBuf[2].toLong() and 0xFFL) shl 8) or
                            ((headerBuf[3].toLong() and 0xFFL) shl 16) or
                            ((headerBuf[4].toLong() and 0xFFL) shl 24)

                        if (frameType != TYPE_AUDIO && frameType != TYPE_CLEAR) {
                            state = State.ERROR
                            onEvent(Event.ProtocolError("Unknown speaker frame type: 0x%02x".format(frameType)))
                            return false
                        }
                        if (unsignedLen > maxFrameBytes.toLong()) {
                            state = State.ERROR
                            onEvent(Event.ProtocolError("Oversize speaker frame length: $unsignedLen (max=$maxFrameBytes)"))
                            return false
                        }

                        val len = unsignedLen.toInt()
                        headerFill = 0
                        if (frameType == TYPE_CLEAR) {
                            clearFrameCount++
                            onEvent(Event.ClearPlayback)
                            if (len > 0) {
                                payloadRemaining = len
                                state = State.SKIPPING_CLEAR_PAYLOAD
                            } else {
                                state = State.READING_HEADER
                            }
                        } else {
                            audioFrameCount++
                            if (len == 0) {
                                state = State.READING_HEADER
                            } else {
                                payloadRemaining = len
                                state = State.READING_AUDIO_PAYLOAD
                            }
                        }
                    }
                }

                State.READING_AUDIO_PAYLOAD -> {
                    val take = minOf(payloadRemaining, end - pos)
                    if (take > 0) {
                        onEvent(Event.AudioPayload(chunk, pos, take))
                        pos += take
                        payloadRemaining -= take
                    }
                    if (payloadRemaining == 0) {
                        state = State.READING_HEADER
                    }
                }

                State.SKIPPING_CLEAR_PAYLOAD -> {
                    val take = minOf(payloadRemaining, end - pos)
                    pos += take
                    payloadRemaining -= take
                    if (payloadRemaining == 0) {
                        state = State.READING_HEADER
                    }
                }

                State.ERROR -> return false
            }
        }
        return true
    }
}

/**
 * Resolution result for choosing [AudioTrack] sample rate.
 */
data class TrackRateDecision(
    val trackRateHz: Int,
    val upsampleEnabled: Boolean
)

/**
 * Resolves the playback sample rate for [AudioTrack].
 *
 * Prefers native Android resampling by creating [AudioTrack] at [inputRateHz] whenever
 * [minBufForInputRate] is valid (`> 0`). Only falls back to 2:1 software upsampling to
 * [nativeOutputRateHz] if [inputRateHz] is unsupported by the hardware mixer.
 */
fun resolveTrackRate(
    inputRateHz: Int,
    nativeOutputRateHz: Int,
    minBufForInputRate: Int
): TrackRateDecision {
    if (minBufForInputRate > 0) {
        return TrackRateDecision(trackRateHz = inputRateHz, upsampleEnabled = false)
    }
    if (inputRateHz * 2 == nativeOutputRateHz && nativeOutputRateHz > 0) {
        return TrackRateDecision(trackRateHz = nativeOutputRateHz, upsampleEnabled = true)
    }
    return TrackRateDecision(trackRateHz = inputRateHz, upsampleEnabled = false)
}

/**
 * Aligns an arbitrary byte stream of little-endian 16-bit signed PCM into complete [Short]
 * samples without ever splitting a 16-bit sample across chunk/TCP read boundaries.
 */
class Pcm16StreamAligner {
    private var hasCarry = false
    private var carryByte: Byte = 0

    fun reset() {
        hasCarry = false
        carryByte = 0
    }

    /**
     * Decodes complete little-endian 16-bit PCM samples from [bytes] (`offset`..`offset + length`)
     * into [outShorts], carrying over at most 1 trailing odd byte for the next call.
     *
     * @return Number of 16-bit samples written to [outShorts].
     */
    fun decodeChunk(
        bytes: ByteArray,
        offset: Int = 0,
        length: Int = bytes.size - offset,
        outShorts: ShortArray
    ): Int {
        if (length <= 0) return 0
        var pos = offset
        val end = offset + length
        var outIdx = 0

        if (hasCarry) {
            val lo = carryByte.toInt() and 0xFF
            val hi = bytes[pos].toInt()
            outShorts[outIdx++] = ((hi shl 8) or lo).toShort()
            pos++
            hasCarry = false
        }

        val remaining = end - pos
        val alignedBytes = remaining and 1.inv()
        if (alignedBytes > 0) {
            val sampleCount = alignedBytes / 2
            ByteBuffer.wrap(bytes, pos, alignedBytes)
                .order(ByteOrder.LITTLE_ENDIAN)
                .asShortBuffer()
                .get(outShorts, outIdx, sampleCount)
            outIdx += sampleCount
            pos += alignedBytes
        }

        if (pos < end) {
            carryByte = bytes[pos]
            hasCarry = true
        }
        return outIdx
    }
}

/**
 * 2:1 linear interpolation upsampler for fallback when [AudioTrack] requires [nativeRate = 2 * inRate].
 * Returns the last input sample to preserve continuity across chunk boundaries.
 */
fun upsample2xLinear(
    input: ShortArray,
    count: Int,
    prevSample: Short,
    output: ShortArray
): Short {
    if (count <= 0) return prevSample
    var prev = prevSample.toInt()
    for (i in 0 until count) {
        val cur = input[i].toInt()
        output[i * 2] = ((prev + cur) / 2).toShort()
        output[i * 2 + 1] = cur.toShort()
        prev = cur
    }
    return input[count - 1]
}

/**
 * Writes all [totalSamples] via [writeBlock], continuing with remaining samples on short positive
 * writes (`0 < written < remaining`). Returns `false` on negative error or zero-progress write.
 */
inline fun writeAllBlocking(
    totalSamples: Int,
    isActive: () -> Boolean = { true },
    writeBlock: (offset: Int, remaining: Int) -> Int,
    onShortWrite: (written: Int, remainingAfter: Int) -> Unit = { _, _ -> }
): Boolean {
    var writtenTotal = 0
    while (writtenTotal < totalSamples && isActive()) {
        val remaining = totalSamples - writtenTotal
        val written = writeBlock(writtenTotal, remaining)
        if (written < 0) return false
        if (written == 0) {
            onShortWrite(0, remaining)
            return false
        }
        writtenTotal += written
        if (writtenTotal < totalSamples) {
            onShortWrite(written, totalSamples - writtenTotal)
        }
    }
    return writtenTotal == totalSamples || !isActive()
}
