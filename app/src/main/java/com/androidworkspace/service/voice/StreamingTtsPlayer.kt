package com.androidworkspace.service.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.androidworkspace.service.ChatLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Streaming sentence-chunked Android TextToSpeech player.
 * Supports hardware AEC reference routing via USAGE_VOICE_COMMUNICATION in live duplex mode,
 * instant barge-in cancellation (<30ms), and gentle volume ducking during tentative speech onset.
 */
class StreamingTtsPlayer(private val context: Context) {

    companion object {
        private const val TAG = "StreamingTtsPlayer"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val chatLogger = ChatLogger.getInstance(context)
    private val utteranceSeq = AtomicLong(0L)
    private val chunker = StreamingSpokenChunker()
    private val chunkerLock = Any()

    private val activeUtterances = ConcurrentHashMap<String, String>()
    private val isInitialized = AtomicBoolean(false)
    private val isInitializing = AtomicBoolean(false)
    private val isReleased = AtomicBoolean(false)

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var speechRate: Float = 1.05f
    @Volatile
    private var speechPitch: Float = 1.0f
    @Volatile
    private var communicationAudioMode: Boolean = false
    @Volatile
    private var isDucked: Boolean = false
    @Volatile
    private var onPlaybackIdleListener: (() -> Unit)? = null

    private val pendingWaiters = mutableListOf<(Boolean) -> Unit>()
    private val waitersLock = Any()

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _ttsError = MutableStateFlow<String?>(null)
    val ttsError: StateFlow<String?> = _ttsError.asStateFlow()

    private val _currentSpokenChunk = MutableStateFlow<String?>(null)
    val currentSpokenChunk: StateFlow<String?> = _currentSpokenChunk.asStateFlow()

    fun setOnPlaybackIdleListener(listener: (() -> Unit)?) {
        onPlaybackIdleListener = listener
    }

    fun setCommunicationAudioMode(enabled: Boolean) {
        if (communicationAudioMode == enabled) return
        communicationAudioMode = enabled
        applyAudioAttributes()
    }

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.6f, 1.8f)
        tts?.let { engine ->
            if (isInitialized.get()) {
                runCatching { engine.setSpeechRate(speechRate) }
            }
        }
    }

    fun setSpeechPitch(pitch: Float) {
        speechPitch = pitch.coerceIn(0.75f, 1.35f)
        tts?.let { engine ->
            if (isInitialized.get()) {
                runCatching { engine.setPitch(speechPitch) }
            }
        }
    }

    /**
     * Temporarily ducks TTS volume (e.g. during 150-300ms tentative user speech onset before
     * confirming barge-in).
     */
    fun setDucking(ducked: Boolean) {
        isDucked = ducked
    }

    /**
     * Pre-warms the Android TextToSpeech engine. Safe to call repeatedly.
     */
    fun ensureInitialized(onResult: ((Boolean) -> Unit)? = null) {
        if (isReleased.get()) {
            onResult?.invoke(false)
            return
        }
        if (isInitialized.get() && tts != null) {
            onResult?.invoke(true)
            return
        }
        if (onResult != null) {
            synchronized(waitersLock) {
                pendingWaiters += onResult
            }
        }
        if (!isInitializing.compareAndSet(false, true)) return

        mainHandler.post {
            if (isReleased.get()) {
                isInitializing.set(false)
                notifyWaiters(false)
                return@post
            }
            try {
                lateinit var engine: TextToSpeech
                engine = TextToSpeech(context.applicationContext) { status ->
                    isInitializing.set(false)
                    if (isReleased.get()) {
                        runCatching { engine.shutdown() }
                        notifyWaiters(false)
                        return@TextToSpeech
                    }
                    if (status == TextToSpeech.SUCCESS) {
                        val langResult = runCatching {
                            engine.setLanguage(Locale.getDefault())
                        }.getOrDefault(TextToSpeech.LANG_MISSING_DATA)

                        if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                            langResult == TextToSpeech.LANG_NOT_SUPPORTED
                        ) {
                            runCatching { engine.setLanguage(Locale.US) }
                        }

                        runCatching {
                            engine.setSpeechRate(speechRate)
                            engine.setPitch(speechPitch)
                        }
                        tts = engine
                        isInitialized.set(true)
                        applyAudioAttributes()
                        attachUtteranceListener(engine)
                        _ttsError.value = null
                        _isReady.value = true
                        chatLogger.logVoice("TTS_INIT", "Ready (langResult=$langResult, commMode=$communicationAudioMode)")
                        notifyWaiters(true)
                    } else {
                        Log.w(TAG, "TextToSpeech initialization failed with status=$status")
                        chatLogger.logVoice("TTS_INIT_FAILED", "status=$status")
                        _ttsError.value = "Text-to-speech engine unavailable on this device."
                        _isReady.value = false
                        isInitialized.set(false)
                        runCatching { engine.shutdown() }
                        notifyWaiters(false)
                    }
                }
            } catch (e: Exception) {
                isInitializing.set(false)
                Log.e(TAG, "Failed creating TextToSpeech instance: ${e.message}", e)
                _ttsError.value = "Text-to-speech engine failed to initialize."
                _isReady.value = false
                notifyWaiters(false)
            }
        }
    }

    fun onTurnStarted() {
        isDucked = false
        synchronized(chunkerLock) {
            chunker.reset()
        }
    }

    /**
     * Feeds a streaming `text_delta` into the sentence chunker and enqueues any completed chunks.
     */
    fun appendDelta(delta: String) {
        if (delta.isEmpty()) return
        val readyChunks = synchronized(chunkerLock) {
            chunker.appendDelta(delta)
        }
        if (readyChunks.isNotEmpty()) {
            enqueueChunks(readyChunks)
        }
    }

    /**
     * Flushes remaining buffered speech at the end of a turn, falling back to [fallbackResponse]
     * if no text_delta chunks were streamed during the turn.
     */
    fun onTurnCompleted(fallbackResponse: String = "") {
        val remainingChunks = synchronized(chunkerLock) {
            chunker.flushRemaining(fallbackResponse)
        }
        if (remainingChunks.isNotEmpty()) {
            enqueueChunks(remainingChunks)
        } else if (activeUtterances.isEmpty()) {
            isDucked = false
            _isSpeaking.value = false
            _currentSpokenChunk.value = null
            onPlaybackIdleListener?.invoke()
        }
    }

    /**
     * Speaks a standalone short cue (such as tool status narration or a complete message)
     * without disrupting already-queued sentences when [flushQueue] is false.
     */
    fun speakText(text: String, flushQueue: Boolean = false) {
        val sanitized = SpokenTextSanitizer.sanitizeMarkdownForSpeech(text)
        if (sanitized.isBlank()) return
        if (flushQueue) {
            stopImmediate()
        }
        enqueueChunks(listOf(sanitized))
    }

    /**
     * Immediately halts TTS playback and clears pending chunks (barge-in).
     */
    fun stopImmediate() {
        synchronized(chunkerLock) {
            chunker.reset()
        }
        activeUtterances.clear()
        isDucked = false
        _isSpeaking.value = false
        _currentSpokenChunk.value = null
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        isReleased.set(true)
        stopImmediate()
        isInitialized.set(false)
        _isReady.value = false
        val engine = tts
        tts = null
        if (engine != null) {
            runCatching { engine.setOnUtteranceProgressListener(null) }
            runCatching { engine.shutdown() }
        }
        notifyWaiters(false)
    }

    private fun enqueueChunks(chunks: List<String>) {
        if (chunks.isEmpty() || isReleased.get()) return
        ensureInitialized { ready ->
            if (!ready || isReleased.get()) return@ensureInitialized
            val engine = tts ?: return@ensureInitialized
            for (chunk in chunks) {
                val utteranceId = "agy_utt_${utteranceSeq.incrementAndGet()}"
                activeUtterances[utteranceId] = chunk
                _isSpeaking.value = true
                val params = Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, if (isDucked) 0.20f else 1.0f)
                }
                val result = runCatching {
                    engine.speak(chunk, TextToSpeech.QUEUE_ADD, params, utteranceId)
                }.getOrDefault(TextToSpeech.ERROR)
                if (result == TextToSpeech.ERROR) {
                    chatLogger.logVoice("TTS_SPEAK_ERR", "utteranceId=$utteranceId, len=${chunk.length}")
                    activeUtterances.remove(utteranceId)
                    if (activeUtterances.isEmpty()) {
                        _isSpeaking.value = false
                        _currentSpokenChunk.value = null
                    }
                } else {
                    chatLogger.logVoice("TTS_SPEAK_QUEUED", "utteranceId=$utteranceId, len=${chunk.length}, commMode=$communicationAudioMode")
                }
            }
        }
    }

    private fun applyAudioAttributes() {
        val engine = tts ?: return
        if (!isInitialized.get()) return
        val attrs = if (communicationAudioMode) {
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        } else {
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        }
        runCatching { engine.setAudioAttributes(attrs) }
    }

    private fun attachUtteranceListener(engine: TextToSpeech) {
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                val text = utteranceId?.let { activeUtterances[it] }
                _isSpeaking.value = true
                if (!text.isNullOrBlank()) {
                    _currentSpokenChunk.value = text
                }
            }

            override fun onDone(utteranceId: String?) {
                handleUtteranceFinished(utteranceId)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                handleUtteranceFinished(utteranceId)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                Log.w(TAG, "TTS utterance error code=$errorCode")
                chatLogger.logVoice("TTS_UTT_ERROR", "utteranceId=$utteranceId, errorCode=$errorCode")
                handleUtteranceFinished(utteranceId)
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                handleUtteranceFinished(utteranceId)
            }
        })
    }

    private fun handleUtteranceFinished(utteranceId: String?) {
        if (utteranceId != null) {
            activeUtterances.remove(utteranceId)
        }
        if (activeUtterances.isEmpty()) {
            isDucked = false
            _isSpeaking.value = false
            _currentSpokenChunk.value = null
            onPlaybackIdleListener?.invoke()
        }
    }

    private fun notifyWaiters(ready: Boolean) {
        val snapshot = synchronized(waitersLock) {
            val copy = pendingWaiters.toList()
            pendingWaiters.clear()
            copy
        }
        snapshot.forEach { it(ready) }
    }
}
