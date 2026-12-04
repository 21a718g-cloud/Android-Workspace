package com.androidworkspace.service.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.androidworkspace.service.ChatLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Localhost loopback TCP audio server implementing the `JETSKI-AUDIO/1` (`ANTIGRAVITY_MIC`)
 * protocol for `agy` CLI's `/voice live` mode.
 *
 * Bridges Android hardware [AudioRecord] (`VOICE_COMMUNICATION` + [AcousticEchoCanceler])
 * and [AudioTrack] (`USAGE_VOICE_COMMUNICATION`) directly to `agy` CLI without Android TTS
 * or SpeechRecognizer, while logging all voice activity to [ChatLogger].
 */
class JetskiAudioServer(private val context: Context) {

    companion object {
        private const val TAG = "JetskiAudioServer"
        private const val CAPTURE_SAMPLE_RATE_HZ = 16_000
        private const val DEFAULT_PLAYBACK_RATE_HZ = 24_000
        private const val FRAME_SAMPLES = 320 // 20ms @ 16kHz
        private const val FRAME_BYTES = FRAME_SAMPLES * 2
        private const val MAX_FRAME_BYTES = 65_536
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val chatLogger = ChatLogger.getInstance(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val focusMuted = AtomicBoolean(false)
    private val duplexEnabled = AtomicBoolean(true)
    private val speakerPlaying = AtomicBoolean(false)
    private val activeSpeakerWrites = AtomicInteger(0)
    private val lastSpeakerAudioAtMs = AtomicLong(0L)

    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var acceptJob: Job? = null
    @Volatile
    private var captureJob: Job? = null

    @Volatile
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null
    @Volatile
    private var audioTrack: AudioTrack? = null

    private var audioFocusRequest: AudioFocusRequest? = null
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var previousSpeakerphone: Boolean = false

    private val clientSockets = mutableSetOf<Socket>()
    private val micSubscribers = mutableSetOf<DataOutputStream>()
    private val clientsLock = Any()

    private val _port = MutableStateFlow(0)
    val port: StateFlow<Int> = _port.asStateFlow()

    private val _rmsDb = MutableStateFlow(-60f)
    val rmsDb: StateFlow<Float> = _rmsDb.asStateFlow()

    private val _isAecActive = MutableStateFlow(false)
    val isAecActive: StateFlow<Boolean> = _isAecActive.asStateFlow()

    private val _availableRoutes = MutableStateFlow(listOf(VoiceAudioRoute.SPEAKER, VoiceAudioRoute.EARPIECE))
    val availableRoutes: StateFlow<List<VoiceAudioRoute>> = _availableRoutes.asStateFlow()

    private val _selectedRoute = MutableStateFlow(VoiceAudioRoute.SPEAKER)
    val selectedRoute: StateFlow<VoiceAudioRoute> = _selectedRoute.asStateFlow()

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshRoutes()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshRoutes()
        }
    }

    fun start(): Result<Int> {
        if (running.get() && _port.value > 0) {
            return Result.success(_port.value)
        }
        val hasMicPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMicPerm) {
            chatLogger.logVoice("AUDIO_START_ERR", "RECORD_AUDIO permission missing")
            return Result.failure(SecurityException("Microphone permission required for /voice live"))
        }

        return runCatching {
            val srv = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
            serverSocket = srv
            _port.value = srv.localPort

            configureAudioModeAndFocus()
            startAudioCapture()
            running.set(true)

            chatLogger.logVoice(
                "AUDIO_SERVER_START",
                "Listening on 127.0.0.1:${srv.localPort}, route=${_selectedRoute.value.name}, aec=${_isAecActive.value}, duplex=${duplexEnabled.get()}"
            )

            acceptJob = scope.launch {
                while (isActive && running.get()) {
                    try {
                        val client = srv.accept()
                        synchronized(clientsLock) { clientSockets.add(client) }
                        chatLogger.logVoice("MICWIRE_CONN", "Accepted client ${client.inetAddress.hostAddress}:${client.port}")
                        launch { handleClient(client) }
                    } catch (e: Exception) {
                        if (running.get()) {
                            chatLogger.logVoice("MICWIRE_ACCEPT_ERR", "${e.message}")
                        }
                        break
                    }
                }
            }
            srv.localPort
        }.onFailure { err ->
            chatLogger.logVoice("AUDIO_START_ERR", "Failed starting JetskiAudioServer: ${err.message}")
            stop()
        }
    }

    fun stop() {
        if (!running.getAndSet(false) && serverSocket == null) return
        chatLogger.logVoice("AUDIO_SERVER_STOP", "Stopping JetskiAudioServer (port=${_port.value})")
        _port.value = 0
        _rmsDb.value = -60f
        _isAecActive.value = false
        muted.set(false)
        focusMuted.set(false)
        speakerPlaying.set(false)
        activeSpeakerWrites.set(0)

        acceptJob?.cancel()
        acceptJob = null
        captureJob?.cancel()
        captureJob = null

        runCatching { serverSocket?.close() }
        serverSocket = null

        synchronized(clientsLock) {
            micSubscribers.clear()
            clientSockets.forEach { runCatching { it.close() } }
            clientSockets.clear()
        }

        releaseAudioCapture()
        releaseAudioTrack()
        restoreAudioModeAndFocus()
    }

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
        if (isMuted) _rmsDb.value = -60f
        chatLogger.logVoice("AUDIO_MUTE", "muted=$isMuted")
    }

    fun setDuplexEnabled(enabled: Boolean) {
        duplexEnabled.set(enabled)
        chatLogger.logVoice("AUDIO_DUPLEX", "duplexEnabled=$enabled")
    }

    fun selectRoute(route: VoiceAudioRoute) {
        _selectedRoute.value = route
        applyAudioRoute(route)
        chatLogger.logVoice("AUDIO_ROUTE", "Selected route=${route.name}")
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 500
            val bis = BufferedInputStream(socket.getInputStream())
            val dos = DataOutputStream(socket.getOutputStream())

            val firstLine = try {
                readHandshakeLine(bis)
            } catch (_: java.net.SocketTimeoutException) {
                chatLogger.logVoice("MICWIRE_HELLO", "timeout (no client line -> mic capture client)")
                null
            }
            socket.soTimeout = 0
            if (firstLine != null) {
                chatLogger.logVoice("MICWIRE_HELLO", "line=$firstLine")
            }

            if (firstLine != null && firstLine.startsWith("JETSKI-AUDIO/1 speaker")) {
                val rateMatch = Regex("""rate=(\d+)""").find(firstLine)
                val rate = rateMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?.coerceIn(8_000, 48_000) ?: DEFAULT_PLAYBACK_RATE_HZ
                dos.write("JETSKI-AUDIO/1 OK\n".toByteArray(Charsets.UTF_8))
                dos.flush()
                chatLogger.logVoice("SPEAKER_READY", "Negotiated playback rate=$rate Hz")
                handleSpeakerStream(bis, rate)
            } else {
                if (firstLine != null && firstLine.startsWith("JETSKI-AUDIO/1")) {
                    dos.write("JETSKI-AUDIO/1 OK\n".toByteArray(Charsets.UTF_8))
                    dos.flush()
                }
                synchronized(clientsLock) { micSubscribers.add(dos) }
                chatLogger.logVoice("MIC_STREAM_READY", "Streaming 16kHz PCM16 capture frames to client (subscribers=${micSubscribers.size})")
                // Keep socket open until client disconnects
                val drainBuf = ByteArray(256)
                while (running.get() && bis.read(drainBuf) >= 0) {
                    // Drain any client control/keepalive bytes
                }
                synchronized(clientsLock) { micSubscribers.remove(dos) }
            }
        } catch (e: Exception) {
            if (running.get()) {
                chatLogger.logVoice("MICWIRE_CLIENT_ERR", "${e.message}")
            }
        } finally {
            synchronized(clientsLock) { clientSockets.remove(socket) }
            runCatching { socket.close() }
        }
    }

    private fun readHandshakeLine(input: BufferedInputStream): String? {
        input.mark(256)
        val sb = StringBuilder()
        var count = 0
        while (count < 256) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                return sb.toString().trimEnd('\r')
            }
            if (b < 0x20 && b != '\t'.code) {
                // Binary stream without text handshake
                input.reset()
                return null
            }
            sb.append(b.toChar())
            count++
        }
        input.reset()
        return null
    }

    private fun handleSpeakerStream(input: InputStream, sampleRate: Int) {
        val nativeRate = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
            ?.toIntOrNull()
            ?.takeIf { it in 8_000..96_000 } ?: 48_000
        val minBufForInputRate = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val rateDecision = resolveTrackRate(
            inputRateHz = sampleRate,
            nativeOutputRateHz = nativeRate,
            minBufForInputRate = minBufForInputRate
        )

        val track = createAudioTrack(rateDecision.trackRateHz) ?: return
        var loggedFirstPacket = false
        val readBuf = ByteArray(4096)
        val frameParser = JetskiSpeakerFrameParser()
        val aligner = Pcm16StreamAligner()
        val decodedShorts = ShortArray((readBuf.size / 2) + 1)
        val upsampledShorts = if (rateDecision.upsampleEnabled) ShortArray(decodedShorts.size * 2) else null
        var lastSample: Short = 0

        var totalBytesRead = 0L
        var totalPayloadBytes = 0L
        var totalSamplesWritten = 0L
        var shortWriteCount = 0
        var lastLoggedUnderruns = 0
        var playStarted = false
        var playStartedAtMs = 0L
        var writeFailed = false

        try {
            val frameSizeSamples = ((sampleRate / 50)).coerceAtLeast(160)
            chatLogger.logVoice(
                "SPEAKER_FORMAT",
                "inRate=$sampleRate nativeRate=$nativeRate trackRate=${rateDecision.trackRateHz} " +
                    "upsample=${rateDecision.upsampleEnabled} framed=JETSKI-AUDIO/1(5B) frameSamples=$frameSizeSamples " +
                    "readBufBytes=${readBuf.size} trackBufFrames=${track.bufferSizeInFrames}"
            )

            while (running.get() && !writeFailed) {
                val n = input.read(readBuf, 0, readBuf.size)
                if (n < 0) break
                if (n == 0) continue

                totalBytesRead += n
                if (!loggedFirstPacket) {
                    loggedFirstPacket = true
                    val firstType = readBuf[0].toInt() and 0xFF
                    chatLogger.logVoice(
                        "SPEAKER_FIRST_PACKET",
                        "rate=$sampleRate firstReadBytes=$n firstByte=0x%02x".format(firstType)
                    )
                }

                val streamOk = frameParser.feed(readBuf, 0, n) { event ->
                    if (!running.get() || writeFailed) return@feed
                    when (event) {
                        is JetskiSpeakerFrameParser.Event.ProtocolError -> {
                            chatLogger.logVoice("SPEAKER_PROTO_ERR", event.reason)
                            writeFailed = true
                        }
                        is JetskiSpeakerFrameParser.Event.ClearPlayback -> {
                            aligner.reset()
                            lastSample = 0
                            speakerPlaying.set(false)
                            if (playStarted) {
                                runCatching {
                                    track.pause()
                                    track.flush()
                                    track.play()
                                }
                            }
                            chatLogger.logVoice("SPEAKER_CLEAR", "clearFrames=${frameParser.clearFrameCount}")
                        }
                        is JetskiSpeakerFrameParser.Event.AudioPayload -> {
                            totalPayloadBytes += event.length
                            val sampleCount = aligner.decodeChunk(event.bytes, event.offset, event.length, decodedShorts)
                            if (sampleCount <= 0) return@feed

                            val outBuf: ShortArray
                            val outCount: Int
                            if (rateDecision.upsampleEnabled && upsampledShorts != null) {
                                lastSample = upsample2xLinear(decodedShorts, sampleCount, lastSample, upsampledShorts)
                                outBuf = upsampledShorts
                                outCount = sampleCount * 2
                            } else {
                                outBuf = decodedShorts
                                outCount = sampleCount
                            }

                            if (!playStarted) {
                                track.play()
                                playStarted = true
                                playStartedAtMs = System.currentTimeMillis()
                                chatLogger.logVoice("SPEAKER_PLAY", "startedAtMs=$playStartedAtMs firstSamples=$outCount")
                            }

                            activeSpeakerWrites.incrementAndGet()
                            markSpeakerActive()
                            val ok = try {
                                writeAllBlocking(
                                    totalSamples = outCount,
                                    isActive = { running.get() },
                                    writeBlock = { offset, remaining ->
                                        val written = track.write(outBuf, offset, remaining, AudioTrack.WRITE_BLOCKING)
                                        if (written < 0) {
                                            chatLogger.logVoice("SPEAKER_WRITE_ERR", "AudioTrack.write returned $written")
                                        }
                                        written
                                    },
                                    onShortWrite = { written, remainingAfter ->
                                        shortWriteCount++
                                        chatLogger.logVoice(
                                            "SPEAKER_SHORT_WRITE",
                                            "written=$written remaining=$remainingAfter totalShortWrites=$shortWriteCount"
                                        )
                                    }
                                )
                            } finally {
                                activeSpeakerWrites.decrementAndGet()
                                markSpeakerActive()
                            }
                            if (!ok) {
                                writeFailed = true
                                return@feed
                            }
                            totalSamplesWritten += outCount

                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                                val underruns = runCatching { track.underrunCount }.getOrDefault(lastLoggedUnderruns)
                                if (underruns > lastLoggedUnderruns) {
                                    lastLoggedUnderruns = underruns
                                    chatLogger.logVoice("SPEAKER_UNDERRUN", "underrunCount=$underruns")
                                }
                            }
                        }
                    }
                }
                if (!streamOk) break
            }
        } catch (_: EOFException) {
            chatLogger.logVoice("SPEAKER_EOF", "Playback stream closed (bytes=$totalBytesRead)")
        } catch (e: Exception) {
            if (running.get()) {
                chatLogger.logVoice("SPEAKER_ERR", "${e.message}")
            }
        } finally {
            speakerPlaying.set(false)
            val finalUnderruns = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching { track.underrunCount }.getOrDefault(lastLoggedUnderruns)
            } else {
                0
            }
            val durationMs = if (playStartedAtMs > 0L) System.currentTimeMillis() - playStartedAtMs else 0L
            chatLogger.logVoice(
                "SPEAKER_DONE",
                "audioFrames=${frameParser.audioFrameCount} clearFrames=${frameParser.clearFrameCount} " +
                    "totalBytesRead=$totalBytesRead totalPayloadBytes=$totalPayloadBytes " +
                    "totalSamplesWritten=$totalSamplesWritten shortWrites=$shortWriteCount " +
                    "underruns=$finalUnderruns durationMs=$durationMs"
            )
            runCatching {
                if (!running.get()) {
                    track.pause()
                    track.flush()
                }
                if (playStarted) {
                    track.stop()
                }
                track.release()
            }
            if (audioTrack === track) audioTrack = null
        }
    }

    private fun markSpeakerActive() {
        speakerPlaying.set(true)
        lastSpeakerAudioAtMs.set(System.currentTimeMillis())
    }

    private fun readUpTo(input: InputStream, buf: ByteArray, target: Int): Int {
        var total = 0
        while (total < target) {
            val n = input.read(buf, total, target - total)
            if (n < 0) return if (total == 0) -1 else total
            total += n
        }
        return total
    }

    private fun readExact(input: InputStream, buf: ByteArray, target: Int) {
        var offset = 0
        while (offset < target) {
            val n = input.read(buf, offset, target - offset)
            if (n < 0) throw EOFException("Unexpected EOF reading $target bytes")
            offset += n
        }
    }

    private fun createAudioTrack(sampleRate: Int): AudioTrack? {
        return runCatching {
            val rawMinBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (rawMinBuf <= 0) {
                chatLogger.logVoice("AUDIO_TRACK_ERR", "Invalid AudioTrack.getMinBufferSize=$rawMinBuf for rate=$sampleRate")
                return null
            }
            val minBuf = rawMinBuf.coerceAtLeast(4096)

            val usage = if (_selectedRoute.value == VoiceAudioRoute.EARPIECE) {
                AudioAttributes.USAGE_VOICE_COMMUNICATION
            } else {
                AudioAttributes.USAGE_MEDIA
            }
            val builder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 4)
                .setTransferMode(AudioTrack.MODE_STREAM)
            val track = builder.build()
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                chatLogger.logVoice("AUDIO_TRACK_ERR", "AudioTrack failed to initialize (state=${track.state})")
                runCatching { track.release() }
                return null
            }
            audioTrack = track
            track
        }.onFailure {
            chatLogger.logVoice("AUDIO_TRACK_ERR", "Failed creating AudioTrack: ${it.message}")
        }.getOrNull()
    }

    private fun startAudioCapture() {
        val rawMinBuf = AudioRecord.getMinBufferSize(
            CAPTURE_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (rawMinBuf <= 0) {
            chatLogger.logVoice("AUDIO_RECORD_ERR", "Invalid AudioRecord.getMinBufferSize=$rawMinBuf")
            return
        }
        val minBuf = rawMinBuf.coerceAtLeast(FRAME_BYTES * 4)

        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            CAPTURE_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("AudioRecord failed to initialize")
        }
        audioRecord = record

        val sid = record.audioSessionId
        if (AcousticEchoCanceler.isAvailable()) {
            aec = runCatching { AcousticEchoCanceler.create(sid)?.apply { enabled = true } }.getOrNull()
        }
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = runCatching { NoiseSuppressor.create(sid)?.apply { enabled = true } }.getOrNull()
        }
        if (AutomaticGainControl.isAvailable()) {
            agc = runCatching { AutomaticGainControl.create(sid)?.apply { enabled = true } }.getOrNull()
        }
        _isAecActive.value = aec?.enabled == true

        record.startRecording()

        captureJob = scope.launch {
            val pcmShort = ShortArray(FRAME_SAMPLES)
            val pcmBytes = ByteArray(FRAME_BYTES)
            val silenceBytes = ByteArray(FRAME_BYTES)

            while (isActive && running.get()) {
                val readCount = record.read(pcmShort, 0, FRAME_SAMPLES, AudioRecord.READ_BLOCKING)
                if (readCount < 0) {
                    chatLogger.logVoice("AUDIO_RECORD_ERR", "AudioRecord.read error=$readCount")
                    _rmsDb.value = -60f
                    break
                }
                if (readCount == 0) continue

                val hangoverMs = if (_selectedRoute.value == VoiceAudioRoute.BLUETOOTH) 650L else 450L
                val speakingNow = activeSpeakerWrites.get() > 0 || (
                    speakerPlaying.get() &&
                        (System.currentTimeMillis() - lastSpeakerAudioAtMs.get() < hangoverMs)
                    )
                if (!speakingNow) speakerPlaying.set(false)

                val gateMic = muted.get() || focusMuted.get() || (!duplexEnabled.get() && speakingNow)
                if (gateMic) {
                    _rmsDb.value = -60f
                } else {
                    var sumSq = 0.0
                    for (i in 0 until readCount) {
                        val s = pcmShort[i].toDouble()
                        sumSq += s * s
                    }
                    val rms = sqrt(sumSq / readCount)
                    val db = if (rms > 1.0) (20.0 * log10(rms / 32768.0)).toFloat().coerceIn(-60f, 0f) else -60f
                    _rmsDb.value = db
                }

                val payload = if (gateMic) {
                    silenceBytes
                } else {
                    ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcmShort, 0, readCount)
                    pcmBytes
                }
                val byteLen = readCount * 2

                val subscribers = synchronized(clientsLock) { micSubscribers.toList() }
                for (sub in subscribers) {
                    runCatching {
                        sub.write(payload, 0, byteLen)
                        sub.flush()
                    }.onFailure {
                        synchronized(clientsLock) { micSubscribers.remove(sub) }
                    }
                }
            }
        }
    }

    private fun releaseAudioCapture() {
        runCatching { aec?.release() }; aec = null
        runCatching { noiseSuppressor?.release() }; noiseSuppressor = null
        runCatching { agc?.release() }; agc = null
        _isAecActive.value = false
        runCatching {
            audioRecord?.stop()
            audioRecord?.release()
        }
        audioRecord = null
    }

    private fun releaseAudioTrack() {
        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
            audioTrack?.release()
        }
        audioTrack = null
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun updateAudioModeForRoute(route: VoiceAudioRoute) {
        val targetMode = when (route) {
            VoiceAudioRoute.EARPIECE, VoiceAudioRoute.BLUETOOTH -> AudioManager.MODE_IN_COMMUNICATION
            VoiceAudioRoute.SPEAKER, VoiceAudioRoute.WIRED_HEADSET -> AudioManager.MODE_NORMAL
        }
        if (audioManager.mode != targetMode) {
            runCatching { audioManager.mode = targetMode }
        }
    }

    private fun configureAudioModeAndFocus() {
        previousAudioMode = audioManager.mode
        @Suppress("DEPRECATION")
        previousSpeakerphone = audioManager.isSpeakerphoneOn
        updateAudioModeForRoute(_selectedRoute.value)

        val mainHandler = Handler(Looper.getMainLooper())
        val focusUsage = if (_selectedRoute.value == VoiceAudioRoute.EARPIECE) {
            AudioAttributes.USAGE_VOICE_COMMUNICATION
        } else {
            AudioAttributes.USAGE_MEDIA
        }
        val attrs = AudioAttributes.Builder()
            .setUsage(focusUsage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener({ change ->
                chatLogger.logVoice("AUDIO_FOCUS", "change=$change")
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                        audioTrack?.setVolume(0.25f)
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        focusMuted.set(true)
                        audioTrack?.setVolume(0f)
                    }
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        focusMuted.set(false)
                        audioTrack?.setVolume(1.0f)
                    }
                }
            }, mainHandler)
            .build()
        audioFocusRequest = req
        val focusRes = audioManager.requestAudioFocus(req)
        if (focusRes == AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
            chatLogger.logVoice("AUDIO_FOCUS_ERR", "requestAudioFocus returned AUDIOFOCUS_REQUEST_FAILED")
        }

        runCatching { audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler) }
        refreshRoutes()
        applyAudioRoute(_selectedRoute.value)
    }

    private fun restoreAudioModeAndFocus() {
        runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
        audioFocusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        audioFocusRequest = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        }
        @Suppress("DEPRECATION")
        runCatching {
            audioManager.stopBluetoothSco()
            audioManager.isBluetoothScoOn = false
        }
        @Suppress("DEPRECATION")
        audioManager.isSpeakerphoneOn = previousSpeakerphone
        audioManager.mode = previousAudioMode
    }

    private fun refreshRoutes() {
        val routes = mutableListOf<VoiceAudioRoute>()
        val canUseBt = hasBluetoothConnectPermission()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = audioManager.availableCommunicationDevices
            if (canUseBt && devices.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_HEARING_AID
                }
            ) {
                routes += VoiceAudioRoute.BLUETOOTH
            }
            if (devices.any {
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
            ) {
                routes += VoiceAudioRoute.WIRED_HEADSET
            }
        } else {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            if (canUseBt && outputs.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                }
            ) {
                routes += VoiceAudioRoute.BLUETOOTH
            }
            if (outputs.any {
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
            ) {
                routes += VoiceAudioRoute.WIRED_HEADSET
            }
        }
        routes += VoiceAudioRoute.SPEAKER
        routes += VoiceAudioRoute.EARPIECE
        _availableRoutes.value = routes
        if (_selectedRoute.value !in routes) {
            val fallbackRoute = when {
                VoiceAudioRoute.BLUETOOTH in routes -> VoiceAudioRoute.BLUETOOTH
                VoiceAudioRoute.WIRED_HEADSET in routes -> VoiceAudioRoute.WIRED_HEADSET
                else -> VoiceAudioRoute.SPEAKER
            }
            _selectedRoute.value = fallbackRoute
            applyAudioRoute(fallbackRoute)
        }
    }

    private fun applyAudioRoute(route: VoiceAudioRoute) {
        if (route == VoiceAudioRoute.BLUETOOTH && !hasBluetoothConnectPermission()) {
            chatLogger.logVoice("AUDIO_ROUTE_WARN", "BLUETOOTH_CONNECT permission not granted; falling back to SPEAKER")
            _selectedRoute.value = VoiceAudioRoute.SPEAKER
            applyAudioRoute(VoiceAudioRoute.SPEAKER)
            return
        }
        updateAudioModeForRoute(route)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = audioManager.availableCommunicationDevices
            val target = when (route) {
                VoiceAudioRoute.BLUETOOTH -> devices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_HEARING_AID
                }
                VoiceAudioRoute.WIRED_HEADSET -> devices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
                VoiceAudioRoute.SPEAKER -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                VoiceAudioRoute.EARPIECE -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
            }
            if (target != null) {
                val applied = runCatching { audioManager.setCommunicationDevice(target) }.getOrDefault(false)
                if (applied) return
                chatLogger.logVoice("AUDIO_ROUTE_WARN", "setCommunicationDevice failed for ${route.name}, using fallback")
            }
        }
        @Suppress("DEPRECATION")
        when (route) {
            VoiceAudioRoute.SPEAKER -> {
                runCatching {
                    audioManager.stopBluetoothSco()
                    audioManager.isBluetoothScoOn = false
                }
                audioManager.isSpeakerphoneOn = true
            }
            VoiceAudioRoute.EARPIECE -> {
                runCatching {
                    audioManager.stopBluetoothSco()
                    audioManager.isBluetoothScoOn = false
                }
                audioManager.isSpeakerphoneOn = false
            }
            VoiceAudioRoute.BLUETOOTH -> {
                audioManager.isSpeakerphoneOn = false
                runCatching {
                    audioManager.startBluetoothSco()
                    audioManager.isBluetoothScoOn = true
                }
            }
            VoiceAudioRoute.WIRED_HEADSET -> {
                runCatching {
                    audioManager.stopBluetoothSco()
                    audioManager.isBluetoothScoOn = false
                }
                audioManager.isSpeakerphoneOn = false
            }
        }
    }
}
