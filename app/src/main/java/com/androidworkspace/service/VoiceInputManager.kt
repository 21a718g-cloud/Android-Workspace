package com.androidworkspace.service

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Manages real-time native speech-to-text dictation using Android SpeechRecognizer.
 * Transcribes spoken voice input straight into the prompt field, matching the
 * Antigravity CLI /voice dictation behavior with zero LLM transcription overhead.
 */
class VoiceInputManager(private val context: Context) {

    companion object {
        private const val TAG = "VoiceInputManager"
        private const val FINALIZATION_STOP_TIMEOUT_MS = 5000L
        private const val FINALIZATION_EOS_TIMEOUT_MS = 6000L

        fun isSpeechRecognitionAvailable(context: Context): Boolean {
            return SpeechRecognizer.isRecognitionAvailable(context)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _isProcessingSpeech = MutableStateFlow(false)
    val isProcessingSpeech: StateFlow<Boolean> = _isProcessingSpeech.asStateFlow()

    private val _rmsDb = MutableStateFlow(0f)
    val rmsDb: StateFlow<Float> = _rmsDb.asStateFlow()

    private val sessionSequence = AtomicLong(0L)
    private val callbackEpoch = AtomicLong(0L)

    @Volatile
    var recognitionSessionId: Long = 0L
        private set

    @Volatile
    private var callbacksClearedForSession: Boolean = false
    private var stopRequestedForSession: Boolean = false
    private var hasDeliveredPartialForSession: Boolean = false
    private var finalizationTimeoutRunnable: Runnable? = null

    @Volatile
    private var onPartialCallback: ((String) -> Unit)? = null
    @Volatile
    private var onFinalCallback: ((String) -> Unit)? = null
    @Volatile
    private var onErrorCallback: ((String) -> Unit)? = null
    @Volatile
    private var onFeedbackCallback: ((String) -> Unit)? = null
    @Volatile
    private var onServiceUnavailableCallback: ((String) -> Unit)? = null

    /**
     * Starts listening for spoken voice input.
     * Partial and final transcriptions are delivered via callbacks.
     */
    fun startListening(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit,
        onFeedback: ((String) -> Unit)? = null,
        onServiceUnavailable: ((String) -> Unit)? = null
    ) {
        val requestedSessionId = sessionSequence.incrementAndGet()
        val requestedEpoch = callbackEpoch.get()

        mainHandler.post {
            if (requestedSessionId != sessionSequence.get() || requestedEpoch != callbackEpoch.get()) {
                return@post
            }

            cancelInternal(clearCallbackRefs = true, invalidateSession = false)

            recognitionSessionId = requestedSessionId
            callbacksClearedForSession = false
            stopRequestedForSession = false
            hasDeliveredPartialForSession = false

            onPartialCallback = onPartial
            onFinalCallback = onFinal
            onErrorCallback = onError
            onFeedbackCallback = onFeedback
            onServiceUnavailableCallback = onServiceUnavailable

            try {
                val recognizer = if (isSpeechRecognitionAvailable(context)) {
                    SpeechRecognizer.createSpeechRecognizer(context)
                } else {
                    null
                }
                if (recognizer == null) {
                    notifyServiceUnavailable("Speech recognition service is unavailable on this device.")
                    return@post
                }
                speechRecognizer = recognizer

                val listenerSessionId = requestedSessionId
                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        if (listenerSessionId != sessionSequence.get()) return
                        Log.i(TAG, "SpeechRecognizer: onReadyForSpeech (session=$listenerSessionId)")
                        _isListening.value = true
                        _isProcessingSpeech.value = false
                    }

                    override fun onBeginningOfSpeech() {
                        if (listenerSessionId != sessionSequence.get()) return
                        Log.i(TAG, "SpeechRecognizer: onBeginningOfSpeech (session=$listenerSessionId)")
                    }

                    override fun onRmsChanged(rmsdB: Float) {
                        if (listenerSessionId != sessionSequence.get()) return
                        _rmsDb.value = rmsdB
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {
                        if (listenerSessionId != sessionSequence.get()) return
                    }

                    override fun onEndOfSpeech() {
                        if (listenerSessionId != sessionSequence.get()) return
                        Log.i(TAG, "SpeechRecognizer: onEndOfSpeech (session=$listenerSessionId)")
                        _isListening.value = false
                        _isProcessingSpeech.value = true
                        _rmsDb.value = 0f
                        scheduleFinalizationTimeout(listenerSessionId, FINALIZATION_EOS_TIMEOUT_MS)
                    }

                    override fun onError(error: Int) {
                        if (listenerSessionId != sessionSequence.get()) return
                        val msg = mapErrorMessage(error)
                        Log.w(TAG, "SpeechRecognizer error: $msg ($error, session=$listenerSessionId)")
                        val errorCb = onErrorCallback
                        val feedbackCb = onFeedbackCallback
                        val unavailableCb = onServiceUnavailableCallback
                        val callbacksCleared = callbacksClearedForSession

                        // Terminal error: destroy and null speechRecognizer cleanly without calling cancel()
                        cancelInternal(
                            clearCallbackRefs = true,
                            invalidateSession = true,
                            cancelRecognizer = false
                        )

                        if (callbacksCleared) return

                        when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                                emitSubtleFeedback(msg, feedbackCb)
                            }
                            SpeechRecognizer.ERROR_CLIENT -> {
                                (unavailableCb ?: errorCb)?.invoke(msg)
                            }
                            else -> {
                                errorCb?.invoke(msg)
                            }
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        if (listenerSessionId != sessionSequence.get()) return
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull()?.trim() ?: ""
                        val finalCb = onFinalCallback
                        val feedbackCb = onFeedbackCallback
                        val hadPartials = hasDeliveredPartialForSession
                        val callbacksCleared = callbacksClearedForSession

                        // Terminal result: destroy and null speechRecognizer cleanly without calling cancel()
                        cancelInternal(
                            clearCallbackRefs = true,
                            invalidateSession = true,
                            cancelRecognizer = false
                        )

                        if (callbacksCleared) return

                        if (text.isNotEmpty()) {
                            finalCb?.invoke(text)
                        } else if (!hadPartials) {
                            emitSubtleFeedback("No speech detected", feedbackCb)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (listenerSessionId != sessionSequence.get()) return
                        val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull()?.trim() ?: ""
                        if (text.isNotEmpty() && !callbacksClearedForSession) {
                            hasDeliveredPartialForSession = true
                            onPartialCallback?.invoke(text)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {
                        if (listenerSessionId != sessionSequence.get()) return
                    }
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
                }

                _isListening.value = true
                _isProcessingSpeech.value = false
                recognizer.startListening(intent)
                Log.i(TAG, "Started SpeechRecognizer listening session=$requestedSessionId")
            } catch (e: SecurityException) {
                Log.e(TAG, "Missing permission starting speech recognition: ${e.message}", e)
                val errorCb = onErrorCallback
                val callbacksCleared = callbacksClearedForSession
                cancelInternal(clearCallbackRefs = true, invalidateSession = true)
                if (!callbacksCleared) {
                    errorCb?.invoke("Microphone permission required for voice dictation")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed starting speech recognition: ${e.message}", e)
                notifyServiceUnavailable("Failed to start speech recognition: ${e.message}")
            }
        }
    }

    /**
     * Requests the recognition service to finish processing what was heard so far.
     * A second invocation while already finalizing force-cancels a hung recognizer.
     */
    fun stopListening() {
        mainHandler.post {
            val currentSession = sessionSequence.get()
            if (currentSession != recognitionSessionId ||
                (!_isListening.value && !_isProcessingSpeech.value)
            ) {
                _isListening.value = false
                _isProcessingSpeech.value = false
                _rmsDb.value = 0f
                return@post
            }

            if (_isProcessingSpeech.value && stopRequestedForSession) {
                Log.w(TAG, "Repeated stopListening() while finalizing; cancelling session=$currentSession")
                cancelInternal(clearCallbackRefs = true, invalidateSession = true)
                return@post
            }

            stopRequestedForSession = true
            _isListening.value = false
            _isProcessingSpeech.value = true
            _rmsDb.value = 0f
            scheduleFinalizationTimeout(currentSession, FINALIZATION_STOP_TIMEOUT_MS)

            try {
                speechRecognizer?.stopListening()
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping SpeechRecognizer: ${e.message}")
                val errorCb = onErrorCallback
                val callbacksCleared = callbacksClearedForSession
                cancelInternal(clearCallbackRefs = true, invalidateSession = true)
                if (!callbacksCleared) {
                    errorCb?.invoke("Failed to finalize speech recognition")
                }
            }
        }
    }

    /**
     * Invalidates dictation callbacks immediately so delayed recognizer events cannot mutate UI state.
     */
    fun clearCallbacks() {
        callbackEpoch.incrementAndGet()
        callbacksClearedForSession = true
        clearCallbackRefs()
    }

    /**
     * Cancels any active recognition session and releases native resources.
     */
    fun cancel() {
        sessionSequence.incrementAndGet()
        clearCallbacks()
        if (isOnMainThread()) {
            cancelInternal(clearCallbackRefs = true, invalidateSession = false)
        } else {
            mainHandler.post {
                cancelInternal(clearCallbackRefs = true, invalidateSession = false)
            }
        }
    }

    private fun clearCallbackRefs() {
        onPartialCallback = null
        onFinalCallback = null
        onErrorCallback = null
        onFeedbackCallback = null
        onServiceUnavailableCallback = null
    }

    private fun cancelFinalizationTimeout() {
        finalizationTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        finalizationTimeoutRunnable = null
    }

    private fun scheduleFinalizationTimeout(sessionId: Long, delayMs: Long) {
        cancelFinalizationTimeout()
        val runnable = Runnable {
            if (sessionId != sessionSequence.get()) return@Runnable
            Log.w(TAG, "SpeechRecognizer finalization timed out (session=$sessionId)")
            val feedbackCb = onFeedbackCallback
            val hadPartials = hasDeliveredPartialForSession
            val callbacksCleared = callbacksClearedForSession
            cancelInternal(clearCallbackRefs = true, invalidateSession = true)
            if (!callbacksCleared && !hadPartials) {
                emitSubtleFeedback("Speech recognition timed out", feedbackCb)
            }
        }
        finalizationTimeoutRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun notifyServiceUnavailable(message: String) {
        val unavailableCb = onServiceUnavailableCallback
        val errorCb = onErrorCallback
        val callbacksCleared = callbacksClearedForSession
        cancelInternal(clearCallbackRefs = true, invalidateSession = true)
        if (!callbacksCleared) {
            (unavailableCb ?: errorCb)?.invoke(message)
        }
    }

    private fun emitSubtleFeedback(message: String, feedbackCallback: ((String) -> Unit)?) {
        if (feedbackCallback != null) {
            feedbackCallback.invoke(message)
        } else {
            try {
                Toast.makeText(context.applicationContext ?: context, message, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Log.d(TAG, "Toast feedback skipped: ${e.message}")
            }
        }
    }

    private fun mapErrorMessage(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
        SpeechRecognizer.ERROR_CLIENT -> "Client error"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Insufficient permissions"
        SpeechRecognizer.ERROR_NETWORK -> "Network error during speech recognition"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
        SpeechRecognizer.ERROR_NO_MATCH -> "No speech detected"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognition service busy"
        SpeechRecognizer.ERROR_SERVER -> "Server error"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech input detected"
        else -> "Recognition error ($error)"
    }

    private fun isOnMainThread(): Boolean {
        val mainLooper = Looper.getMainLooper() ?: return false
        return Looper.myLooper() == mainLooper
    }

    private fun cancelInternal(
        clearCallbackRefs: Boolean = false,
        invalidateSession: Boolean = false,
        cancelRecognizer: Boolean = true
    ) {
        cancelFinalizationTimeout()
        if (invalidateSession) {
            val nextId = sessionSequence.incrementAndGet()
            recognitionSessionId = nextId
        }
        if (clearCallbackRefs) {
            clearCallbackRefs()
        }
        stopRequestedForSession = false
        hasDeliveredPartialForSession = false

        val recognizer = speechRecognizer
        speechRecognizer = null
        if (recognizer != null) {
            if (cancelRecognizer) {
                try {
                    recognizer.cancel()
                } catch (_: Exception) {}
            }
            try {
                recognizer.destroy()
            } catch (_: Exception) {}
        }

        _isListening.value = false
        _isProcessingSpeech.value = false
        _rmsDb.value = 0f
    }
}
