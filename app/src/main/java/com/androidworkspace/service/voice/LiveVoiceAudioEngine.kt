package com.androidworkspace.service.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import com.androidworkspace.service.ChatLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class VoiceAudioRoute(val label: String) {
    SPEAKER("Speaker"),
    BLUETOOTH("Bluetooth"),
    WIRED_HEADSET("Headset"),
    EARPIECE("Earpiece")
}

/**
 * Full-duplex Android audio capture + hardware AcousticEchoCanceler + VAD + SpeechRecognizer pipe.
 */
class LiveVoiceAudioEngine(private val context: Context) {

    interface Listener {
        fun onPartialTranscript(text: String)
        fun onFinalTranscript(text: String)
        fun onSpeechActivity()
        fun onTentativeSpeechOnset()
        fun onSpeechOnsetCancelled()
        fun onBargeInConfirmed()
        fun onAudioFocusLost(transient: Boolean)
        fun onAudioFocusRegained()
        fun onError(message: String, fatal: Boolean)
    }

    companion object {
        private const val TAG = "LiveVoiceAudioEngine"
        private const val SAMPLE_RATE_HZ = 16_000
        private const val FRAME_SAMPLES = 320 // 20ms
        private const val PRE_ROLL_FRAMES = 16 // 320ms ring buffer
        private const val RESTART_COOLDOWN_MS = 140L
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val chatLogger = ChatLogger.getInstance(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val vad = VoiceActivityDetector(SAMPLE_RATE_HZ, FRAME_SAMPLES)
    private val isRunning = AtomicBoolean(false)
    private val isMutedFlag = AtomicBoolean(false)
    private val isAgentSpeakingFlag = AtomicBoolean(false)
    private val allowAutoBargeInFlag = AtomicBoolean(true)
    private val recognizerSessionSeq = AtomicLong(0L)

    @Volatile
    private var listener: Listener? = null

    private var audioFocusRequest: AudioFocusRequest? = null
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var previousSpeakerphone: Boolean = false

    @Volatile
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null
    @Volatile
    private var captureJob: Job? = null

    @Volatile
    private var speechRecognizer: SpeechRecognizer? = null
    @Volatile
    private var pipeReadFd: ParcelFileDescriptor? = null
    @Volatile
    private var pipeWriteStream: OutputStream? = null
    @Volatile
    private var pipeWriteFd: ParcelFileDescriptor? = null
    private val pipeLock = Any()

    // 320ms pre-roll PCM ring buffer so opening syllables are not clipped
    private val preRollBuffer = ArrayDeque<ByteArray>(PRE_ROLL_FRAMES)
    @Volatile
    private var lastPartialText = ""
    @Volatile
    private var deliveredFinalForCurrentTurn = false
    @Volatile
    private var pipeSupported = true
    @Volatile
    private var pipeConsecutiveErrors = 0
    @Volatile
    private var usedPipeForCurrentTurn = false

    private val _rmsDb = MutableStateFlow(-60f)
    val rmsDb: StateFlow<Float> = _rmsDb.asStateFlow()

    private val _isAecActive = MutableStateFlow(false)
    val isAecActive: StateFlow<Boolean> = _isAecActive.asStateFlow()

    private val _availableRoutes = MutableStateFlow<List<VoiceAudioRoute>>(listOf(VoiceAudioRoute.SPEAKER, VoiceAudioRoute.EARPIECE))
    val availableRoutes: StateFlow<List<VoiceAudioRoute>> = _availableRoutes.asStateFlow()

    private val _selectedRoute = MutableStateFlow(VoiceAudioRoute.SPEAKER)
    val selectedRoute: StateFlow<VoiceAudioRoute> = _selectedRoute.asStateFlow()

    fun setListener(l: Listener?) {
        listener = l
    }

    fun setMuted(muted: Boolean) {
        isMutedFlag.set(muted)
        if (muted) {
            _rmsDb.value = -60f
            vad.reset()
            stopSpeechRecognizerTurn()
        } else if (isRunning.get() && !isAgentSpeakingFlag.get()) {
            scheduleRecognizerStart(delayMs = 80L)
        }
    }

    private fun usesAecPipe(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && pipeSupported

    fun setAgentSpeaking(speaking: Boolean, allowAutoBargeIn: Boolean) {
        val wasSpeaking = isAgentSpeakingFlag.getAndSet(speaking)
        allowAutoBargeInFlag.set(allowAutoBargeIn)

        if (speaking && !wasSpeaking) {
            vad.reset()
            // When not piping AEC PCM directly into SpeechRecognizer, pause SpeechRecognizer while AI speaks
            // to avoid system mic hijacking and start/stop chimes; VAD on AEC AudioRecord handles barge-in!
            if (!usesAecPipe()) {
                stopSpeechRecognizerTurn()
            }
        } else if (!speaking && wasSpeaking && isRunning.get() && !isMutedFlag.get()) {
            vad.reset()
            if (!usesAecPipe()) {
                scheduleRecognizerStart(delayMs = RESTART_COOLDOWN_MS)
            } else if (speechRecognizer == null) {
                scheduleRecognizerStart(delayMs = 80L)
            }
        }
    }

    fun start(): Result<Unit> {
        if (isRunning.get()) return Result.success(Unit)
        val hasMicPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMicPerm) {
            return Result.failure(SecurityException("Microphone permission required"))
        }

        if (!isAnySpeechRecognitionAvailable()) {
            return Result.failure(IllegalStateException("Speech recognition service is not installed on this device."))
        }

        isRunning.set(true)
        vad.reset()
        configureCommunicationAudioMode()
        refreshAudioRoutes()
        applyPreferredInitialRoute()

        val recordResult = startAudioCaptureLoop()
        if (recordResult.isFailure) {
            chatLogger.logVoice("AUDIO_START_FAILED", recordResult.exceptionOrNull()?.message ?: "unknown")
            stop()
            return recordResult
        }

        chatLogger.logVoice(
            "AUDIO_STARTED",
            "route=${_selectedRoute.value.name}, aec=${_isAecActive.value}, usesPipe=${usesAecPipe()}, sdk=${Build.VERSION.SDK_INT}"
        )
        if (!isMutedFlag.get() && !isAgentSpeakingFlag.get()) {
            scheduleRecognizerStart(delayMs = 100L)
        }
        return Result.success(Unit)
    }

    fun restartListeningTurn() {
        if (!isRunning.get() || isMutedFlag.get()) return
        vad.reset()
        stopSpeechRecognizerTurn()
        scheduleRecognizerStart(delayMs = RESTART_COOLDOWN_MS)
    }

    /**
     * Ensures a SpeechRecognizer turn is armed when returning to LISTENING after a turn
     * (including turns where TTS did not play).
     */
    fun ensureListeningActive() {
        if (!isRunning.get() || isMutedFlag.get() || isAgentSpeakingFlag.get()) return
        mainHandler.post {
            if (!isRunning.get() || isMutedFlag.get() || isAgentSpeakingFlag.get()) return@post
            if (speechRecognizer == null) {
                scheduleRecognizerStart(delayMs = 80L)
            }
        }
    }

    fun stop() {
        if (!isRunning.getAndSet(false)) return
        recognizerSessionSeq.incrementAndGet()
        captureJob?.cancel()
        captureJob = null
        stopSpeechRecognizerTurn()
        releaseAudioRecordAndEffects()
        restoreAudioMode()
        _rmsDb.value = -60f
        _isAecActive.value = false
    }

    fun selectRoute(route: VoiceAudioRoute) {
        refreshAudioRoutes()
        if (route !in _availableRoutes.value) return
        _selectedRoute.value = route
        applyAudioRoute(route)
    }

    fun refreshAudioRoutes() {
        val routes = mutableListOf<VoiceAudioRoute>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = runCatching { audioManager.availableCommunicationDevices }.getOrDefault(emptyList())
            val hasBt = devices.any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_HEARING_AID
            }
            val hasWired = devices.any {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
            if (hasBt) routes += VoiceAudioRoute.BLUETOOTH
            if (hasWired) routes += VoiceAudioRoute.WIRED_HEADSET
            routes += VoiceAudioRoute.SPEAKER
            routes += VoiceAudioRoute.EARPIECE
        } else {
            val devices = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())
            val hasBt = devices.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            val hasWired = devices.any {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
            if (hasBt) routes += VoiceAudioRoute.BLUETOOTH
            if (hasWired) routes += VoiceAudioRoute.WIRED_HEADSET
            routes += VoiceAudioRoute.SPEAKER
            routes += VoiceAudioRoute.EARPIECE
        }
        _availableRoutes.value = routes.distinct()
    }

    private fun applyPreferredInitialRoute() {
        val routes = _availableRoutes.value
        val preferred = when {
            VoiceAudioRoute.BLUETOOTH in routes -> VoiceAudioRoute.BLUETOOTH
            VoiceAudioRoute.WIRED_HEADSET in routes -> VoiceAudioRoute.WIRED_HEADSET
            else -> VoiceAudioRoute.SPEAKER
        }
        _selectedRoute.value = preferred
        applyAudioRoute(preferred)
    }

    private fun applyAudioRoute(route: VoiceAudioRoute) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val devices = audioManager.availableCommunicationDevices
                val targetDevice = when (route) {
                    VoiceAudioRoute.BLUETOOTH -> devices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    }
                    VoiceAudioRoute.WIRED_HEADSET -> devices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                            it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                            it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                    }
                    VoiceAudioRoute.SPEAKER -> devices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    VoiceAudioRoute.EARPIECE -> devices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                    }
                }
                if (targetDevice != null) {
                    audioManager.setCommunicationDevice(targetDevice)
                }
            } else {
                @Suppress("DEPRECATION")
                when (route) {
                    VoiceAudioRoute.SPEAKER -> {
                        audioManager.stopBluetoothSco()
                        audioManager.isBluetoothScoOn = false
                        audioManager.isSpeakerphoneOn = true
                    }
                    VoiceAudioRoute.EARPIECE -> {
                        audioManager.stopBluetoothSco()
                        audioManager.isBluetoothScoOn = false
                        audioManager.isSpeakerphoneOn = false
                    }
                    VoiceAudioRoute.BLUETOOTH -> {
                        audioManager.isSpeakerphoneOn = false
                        audioManager.startBluetoothSco()
                        audioManager.isBluetoothScoOn = true
                    }
                    VoiceAudioRoute.WIRED_HEADSET -> {
                        audioManager.stopBluetoothSco()
                        audioManager.isBluetoothScoOn = false
                        audioManager.isSpeakerphoneOn = false
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed applying audio route $route: ${e.message}")
        }
    }

    private fun configureCommunicationAudioMode() {
        try {
            previousAudioMode = audioManager.mode
            @Suppress("DEPRECATION")
            previousSpeakerphone = audioManager.isSpeakerphoneOn

            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { change ->
                    when (change) {
                        AudioManager.AUDIOFOCUS_LOSS -> listener?.onAudioFocusLost(transient = false)
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> listener?.onAudioFocusLost(transient = true)
                        AudioManager.AUDIOFOCUS_GAIN -> listener?.onAudioFocusRegained()
                    }
                }
                .build()
            audioFocusRequest = focusRequest
            audioManager.requestAudioFocus(focusRequest)
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        } catch (e: Exception) {
            Log.w(TAG, "Failed configuring communication audio mode: ${e.message}")
        }
    }

    private fun restoreAudioMode() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { audioManager.clearCommunicationDevice() }
            } else {
                @Suppress("DEPRECATION")
                runCatching {
                    audioManager.stopBluetoothSco()
                    audioManager.isBluetoothScoOn = false
                    audioManager.isSpeakerphoneOn = previousSpeakerphone
                }
            }
            audioManager.mode = previousAudioMode
            audioFocusRequest?.let { req ->
                runCatching { audioManager.abandonAudioFocusRequest(req) }
            }
            audioFocusRequest = null
        } catch (e: Exception) {
            Log.w(TAG, "Failed restoring audio mode: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAudioCaptureLoop(): Result<Unit> {
        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(FRAME_SAMPLES * 4)

        val record = createAudioRecordWithFallback(minBufBytes * 2)
            ?: return Result.failure(IllegalStateException("Unable to initialize microphone AudioRecord"))

        audioRecord = record
        val sessionId = record.audioSessionId

        val aecAttached = if (AcousticEchoCanceler.isAvailable()) {
            runCatching {
                AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }.getOrNull()?.also { aec = it } != null
        } else {
            false
        }
        _isAecActive.value = aecAttached

        if (NoiseSuppressor.isAvailable()) {
            runCatching {
                NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }.getOrNull()?.also { noiseSuppressor = it }
        }
        if (AutomaticGainControl.isAvailable()) {
            runCatching {
                AutomaticGainControl.create(sessionId)?.apply { enabled = true }
            }.getOrNull()?.also { agc = it }
        }

        return runCatching {
            record.startRecording()
            captureJob = engineScope.launch(Dispatchers.IO) {
                val pcmShort = ShortArray(FRAME_SAMPLES)
                val pcmBytes = ByteArray(FRAME_SAMPLES * 2)

                while (isActive && isRunning.get()) {
                    val read = record.read(pcmShort, 0, FRAME_SAMPLES, AudioRecord.READ_BLOCKING)
                    if (read <= 0) {
                        if (read < 0) delay(20L)
                        continue
                    }

                    if (isMutedFlag.get()) {
                        _rmsDb.value = -60f
                        continue
                    }

                    val analysis = vad.processFrame(
                        pcm16 = pcmShort,
                        sampleCount = read,
                        isAgentSpeaking = isAgentSpeakingFlag.get(),
                        allowAutoBargeIn = allowAutoBargeInFlag.get()
                    )
                    _rmsDb.value = analysis.rmsDb

                    // Convert little-endian PCM16 shorts to bytes for pre-roll & API 33+ pipe
                    for (i in 0 until read) {
                        val sample = pcmShort[i].toInt()
                        pcmBytes[i * 2] = (sample and 0xFF).toByte()
                        pcmBytes[i * 2 + 1] = ((sample ushr 8) and 0xFF).toByte()
                    }
                    val frameBytes = if (read == FRAME_SAMPLES) pcmBytes.copyOf() else pcmBytes.copyOf(read * 2)
                    synchronized(preRollBuffer) {
                        if (preRollBuffer.size >= PRE_ROLL_FRAMES) {
                            preRollBuffer.removeFirst()
                        }
                        preRollBuffer.addLast(frameBytes)
                    }

                    when (analysis.event) {
                        VoiceActivityDetector.VadEvent.TENTATIVE_SPEECH -> {
                            listener?.onTentativeSpeechOnset()
                        }
                        VoiceActivityDetector.VadEvent.SPEECH_ABORTED -> {
                            listener?.onSpeechOnsetCancelled()
                        }
                        VoiceActivityDetector.VadEvent.BARGE_IN_CONFIRMED -> {
                            chatLogger.logVoice("VAD_BARGE_IN", "Confirmed barge-in")
                            listener?.onBargeInConfirmed()
                            if (!usesAecPipe()) {
                                scheduleRecognizerStart(delayMs = 80L)
                            }
                        }
                        VoiceActivityDetector.VadEvent.END_OF_SPEECH -> {
                            if (lastPartialText.isNotBlank() && !deliveredFinalForCurrentTurn) {
                                chatLogger.logVoice("VAD_EOS", "Silence detected with partialLen=${lastPartialText.length}; requesting stopListening()")
                                mainHandler.post {
                                    runCatching { speechRecognizer?.stopListening() }
                                }
                            }
                        }
                        VoiceActivityDetector.VadEvent.NONE -> {
                            if (analysis.isSpeechFrame && !isAgentSpeakingFlag.get()) {
                                listener?.onSpeechActivity()
                            }
                        }
                    }

                    // Stream AEC-cleaned PCM directly into SpeechRecognizer pipe on API 33+
                    synchronized(pipeLock) {
                        val stream = pipeWriteStream
                        if (stream != null) {
                            try {
                                stream.write(frameBytes)
                            } catch (_: IOException) {
                                closePipeLocked()
                            }
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecordWithFallback(bufferBytes: Int): AudioRecord? {
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    private fun releaseAudioRecordAndEffects() {
        runCatching { aec?.release() }
        aec = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching { agc?.release() }
        agc = null

        val record = audioRecord
        audioRecord = null
        if (record != null) {
            runCatching { record.stop() }
            runCatching { record.release() }
        }
        synchronized(preRollBuffer) {
            preRollBuffer.clear()
        }
    }

    private fun scheduleRecognizerStart(delayMs: Long) {
        val requestedSession = recognizerSessionSeq.incrementAndGet()
        mainHandler.postDelayed({
            if (!isRunning.get() || isMutedFlag.get()) return@postDelayed
            if (requestedSession != recognizerSessionSeq.get()) return@postDelayed
            if (isAgentSpeakingFlag.get() && !usesAecPipe()) {
                return@postDelayed
            }
            startSpeechRecognizerTurn(requestedSession)
        }, delayMs)
    }

    private fun startSpeechRecognizerTurn(sessionId: Long) {
        destroySpeechRecognizerOnMain()
        lastPartialText = ""
        deliveredFinalForCurrentTurn = false

        val recognizer = createBestSpeechRecognizer()
        if (recognizer == null) {
            listener?.onError("Speech recognition service is unavailable.", fatal = true)
            return
        }
        speechRecognizer = recognizer

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
            usedPipeForCurrentTurn = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && pipeSupported) {
                attachAecAudioPipeToIntent(this)
            }
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (sessionId == recognizerSessionSeq.get()) {
                    chatLogger.logVoice("STT_READY", "session=$sessionId, pipe=$usedPipeForCurrentTurn")
                }
            }
            override fun onBeginningOfSpeech() {
                if (sessionId == recognizerSessionSeq.get()) {
                    chatLogger.logVoice("STT_SPEECH_START", "session=$sessionId")
                }
            }
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                if (sessionId == recognizerSessionSeq.get()) {
                    chatLogger.logVoice("STT_SPEECH_END", "session=$sessionId, partialLen=${lastPartialText.length}")
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (sessionId != recognizerSessionSeq.get() || !isRunning.get()) return
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (text.isNotEmpty()) {
                    pipeConsecutiveErrors = 0
                    lastPartialText = text
                    listener?.onPartialTranscript(text)
                }
            }

            override fun onResults(results: Bundle?) {
                if (sessionId != recognizerSessionSeq.get() || !isRunning.get()) return
                pipeConsecutiveErrors = 0
                val finalText = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                    .ifEmpty { lastPartialText }

                chatLogger.logVoice("STT_RESULTS", "session=$sessionId, len=${finalText.length}, alreadyDelivered=$deliveredFinalForCurrentTurn")
                destroySpeechRecognizerOnMain()
                if (finalText.isNotEmpty() && !deliveredFinalForCurrentTurn) {
                    deliveredFinalForCurrentTurn = true
                    listener?.onFinalTranscript(finalText)
                }
                if (!isMutedFlag.get() && (!isAgentSpeakingFlag.get() || usesAecPipe())) {
                    scheduleRecognizerStart(delayMs = RESTART_COOLDOWN_MS)
                }
            }

            override fun onError(error: Int) {
                if (sessionId != recognizerSessionSeq.get() || !isRunning.get()) return
                val recoveredPartial = lastPartialText.trim()
                chatLogger.logVoice("STT_ERROR", "session=$sessionId, errorCode=$error, pipe=$usedPipeForCurrentTurn, recoveredLen=${recoveredPartial.length}")
                destroySpeechRecognizerOnMain()

                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        if (recoveredPartial.isNotEmpty() && !deliveredFinalForCurrentTurn) {
                            deliveredFinalForCurrentTurn = true
                            chatLogger.logVoice("STT_RECOVERED_PARTIAL", "Delivering partialLen=${recoveredPartial.length} after error=$error")
                            listener?.onFinalTranscript(recoveredPartial)
                        }
                        if (!isMutedFlag.get() && (!isAgentSpeakingFlag.get() || usesAecPipe())) {
                            scheduleRecognizerStart(delayMs = RESTART_COOLDOWN_MS)
                        }
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                        if (!isMutedFlag.get()) {
                            scheduleRecognizerStart(delayMs = 300L)
                        }
                    }
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        listener?.onError("Microphone permission required for Live Voice.", fatal = true)
                    }
                    SpeechRecognizer.ERROR_CLIENT,
                    SpeechRecognizer.ERROR_AUDIO -> {
                        if (recoveredPartial.isNotEmpty() && !deliveredFinalForCurrentTurn) {
                            deliveredFinalForCurrentTurn = true
                            listener?.onFinalTranscript(recoveredPartial)
                        } else {
                            if (usedPipeForCurrentTurn) {
                                pipeConsecutiveErrors++
                                if (pipeConsecutiveErrors >= 2) {
                                    Log.w(TAG, "Recognizer rejected EXTRA_AUDIO_SOURCE pipe; falling back to standard mic turn mode")
                                    chatLogger.logVoice("STT_PIPE_FALLBACK", "Disabling EXTRA_AUDIO_SOURCE pipe after $pipeConsecutiveErrors errors")
                                    pipeSupported = false
                                }
                            }
                        }
                        if (!isMutedFlag.get() && (!isAgentSpeakingFlag.get() || usesAecPipe())) {
                            scheduleRecognizerStart(delayMs = 250L)
                        }
                    }
                    else -> {
                        if (!isMutedFlag.get()) {
                            scheduleRecognizerStart(delayMs = 350L)
                        }
                    }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        try {
            recognizer.startListening(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Failed starting SpeechRecognizer turn: ${e.message}")
            destroySpeechRecognizerOnMain()
            listener?.onError("Speech recognizer failed to start.", fatal = false)
        }
    }

    private fun attachAecAudioPipeToIntent(intent: Intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        try {
            val pipe = ParcelFileDescriptor.createPipe()
            val readFd = pipe[0]
            val writeFd = pipe[1]
            val outStream = ParcelFileDescriptor.AutoCloseOutputStream(writeFd)

            // Flush pre-roll frames immediately so opening syllables aren't dropped
            val preRollSnapshot = synchronized(preRollBuffer) { preRollBuffer.toList() }
            for (frame in preRollSnapshot) {
                outStream.write(frame)
            }

            synchronized(pipeLock) {
                closePipeLocked()
                pipeReadFd = readFd
                pipeWriteFd = writeFd
                pipeWriteStream = outStream
            }

            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readFd)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE_HZ)
            usedPipeForCurrentTurn = true
        } catch (e: Exception) {
            Log.w(TAG, "Falling back to default SpeechRecognizer mic source: ${e.message}")
            synchronized(pipeLock) {
                closePipeLocked()
            }
        }
    }

    private fun stopSpeechRecognizerTurn() {
        recognizerSessionSeq.incrementAndGet()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            destroySpeechRecognizerOnMain()
        } else {
            mainHandler.post { destroySpeechRecognizerOnMain() }
        }
    }

    private fun destroySpeechRecognizerOnMain() {
        synchronized(pipeLock) {
            closePipeLocked()
        }
        val rec = speechRecognizer
        speechRecognizer = null
        if (rec != null) {
            runCatching { rec.cancel() }
            runCatching { rec.destroy() }
        }
    }

    private fun closePipeLocked() {
        runCatching { pipeWriteStream?.close() }
        pipeWriteStream = null
        runCatching { pipeWriteFd?.close() }
        pipeWriteFd = null
        runCatching { pipeReadFd?.close() }
        pipeReadFd = null
    }

    private fun isAnySpeechRecognitionAvailable(): Boolean {
        val standard = SpeechRecognizer.isRecognitionAvailable(context)
        val onDevice = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
        } else {
            false
        }
        return standard || onDevice
    }

    private fun createBestSpeechRecognizer(): SpeechRecognizer? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val onDevice = runCatching {
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            }.getOrDefault(false)
            if (onDevice) {
                runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }
                    .getOrNull()
                    ?.let { return it }
            }
        }
        return if (SpeechRecognizer.isRecognitionAvailable(context)) {
            runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
        } else {
            null
        }
    }
}
