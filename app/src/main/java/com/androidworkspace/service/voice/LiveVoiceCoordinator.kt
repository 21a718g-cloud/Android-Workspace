package com.androidworkspace.service.voice

import android.content.Context
import com.androidworkspace.chat.LiveVoiceStreamEvent
import com.androidworkspace.chat.StreamJsonManager
import com.androidworkspace.runtime.DynamicModelRepository
import com.androidworkspace.runtime.EnvironmentBootstrapper
import com.androidworkspace.runtime.GlibcSymlinkManager
import com.androidworkspace.runtime.ProotRunner
import com.androidworkspace.runtime.PtyNative
import com.androidworkspace.runtime.PtySession
import com.androidworkspace.service.AgySessionService
import com.androidworkspace.service.AppSettings
import com.androidworkspace.service.ChatLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class LiveVoiceState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    MUTED,
    INTERRUPTING,
    ERROR
}

data class LiveVoiceUiState(
    val isActive: Boolean = false,
    val state: LiveVoiceState = LiveVoiceState.IDLE,
    val micRmsDb: Float = -60f,
    val isMuted: Boolean = false,
    val handsFreeDuplex: Boolean = true,
    val narrateToolSteps: Boolean = true,
    val isAecActive: Boolean = false,
    val availableRoutes: List<VoiceAudioRoute> = listOf(VoiceAudioRoute.SPEAKER, VoiceAudioRoute.EARPIECE),
    val selectedRoute: VoiceAudioRoute = VoiceAudioRoute.SPEAKER,
    val activeToolLabel: String? = null,
    val statusLabel: String = "Ready",
    val warningMessage: String? = null,
    val errorMessage: String? = null,
    val autoReadAloud: Boolean = false
)

/**
 * Coordinates native `agy` CLI `/voice live` (Gemini Live) sessions over an interactive
 * PRoot PTY + [JetskiAudioServer] (`ANTIGRAVITY_MIC` `JETSKI-AUDIO/1` loopback bridge),
 * with full [ChatLogger] voice activity diagnostics.
 *
 * Also handles standalone `/voice tts on` auto-read-aloud for text chat outside `/voice live`.
 */
class LiveVoiceCoordinator(
    private val context: Context,
    private val streamManager: StreamJsonManager,
    private val appSettings: AppSettings,
    private val onSendPrompt: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val chatLogger = ChatLogger.getInstance(context)
    private val audioServer = JetskiAudioServer(context)
    private val ttsPlayer = StreamingTtsPlayer(context)

    private val _uiState = MutableStateFlow(
        LiveVoiceUiState(
            handsFreeDuplex = appSettings.voiceHandsFreeDuplex.value,
            narrateToolSteps = appSettings.voiceNarrateToolSteps.value,
            autoReadAloud = appSettings.voiceAutoReadAloud.value
        )
    )
    val uiState: StateFlow<LiveVoiceUiState> = _uiState.asStateFlow()

    @Volatile
    private var voicePtySession: PtySession? = null
    private var launchJob: Job? = null
    private var ptyOutputJob: Job? = null
    private var launchCommandsJob: Job? = null
    private var startupWatchdogJob: Job? = null
    private var retryJob: Job? = null
    private var closingJob: Job? = null
    @Volatile
    private var voiceLiveCommandSent = false
    private var voiceLiveRetryCount = 0
    @Volatile
    private var cliModelReady = false
    @Volatile
    private var liveCallConnected = false
    private var liveSessionConvId: String? = null
    private var lastOnboardingEnterAtMs = 0L
    private var lastLoggedPtyLine = ""

    companion object {
        private val ANSI_REGEX = Regex("""\u001B\[[0-9;?]*[a-zA-Z@`]|\u001B\][^\u0007\u001B]*(?:\u0007|\u001B\\)|\u001B[=>()0-9A-Z]""")
    }

    init {
        ttsPlayer.setSpeechRate(appSettings.voiceTtsSpeechRate.value)
        AgySessionService.setOnStopAllCallback {
            scope.launch { stopLiveSession() }
        }

        scope.launch {
            audioServer.rmsDb.collect { db ->
                _uiState.update { it.copy(micRmsDb = db) }
            }
        }
        scope.launch {
            audioServer.isAecActive.collect { aec ->
                _uiState.update { prev ->
                    val updated = prev.copy(isAecActive = aec)
                    updated.copy(warningMessage = computeAecWarning(updated))
                }
            }
        }
        scope.launch {
            audioServer.availableRoutes.collect { routes ->
                _uiState.update { prev ->
                    val updated = prev.copy(availableRoutes = routes)
                    updated.copy(warningMessage = computeAecWarning(updated))
                }
            }
        }
        scope.launch {
            audioServer.selectedRoute.collect { route ->
                _uiState.update { prev ->
                    val updated = prev.copy(selectedRoute = route)
                    updated.copy(warningMessage = computeAecWarning(updated))
                }
            }
        }

        scope.launch {
            appSettings.voiceAutoReadAloud.collect { enabled ->
                _uiState.update { it.copy(autoReadAloud = enabled) }
                if (!enabled && !_uiState.value.isActive) {
                    ttsPlayer.stopImmediate()
                }
            }
        }
        scope.launch {
            appSettings.voiceNarrateToolSteps.collect { enabled ->
                _uiState.update { it.copy(narrateToolSteps = enabled) }
            }
        }
        scope.launch {
            appSettings.voiceHandsFreeDuplex.collect { enabled ->
                _uiState.update { prev ->
                    val updated = prev.copy(handsFreeDuplex = enabled)
                    updated.copy(warningMessage = computeAecWarning(updated))
                }
                audioServer.setDuplexEnabled(enabled)
            }
        }
        scope.launch {
            appSettings.voiceTtsSpeechRate.collect { rate ->
                ttsPlayer.setSpeechRate(rate)
            }
        }

        // Keep standalone /voice tts on working for regular text chat when /voice live is inactive
        scope.launch {
            streamManager.liveVoiceEvents.collect { event ->
                handleStandaloneTtsEvent(event)
            }
        }
    }

    fun startLiveSession() {
        if (_uiState.value.isActive && _uiState.value.state != LiveVoiceState.ERROR) {
            chatLogger.logVoice("SESSION_START_SKIP", "Already active in state=${_uiState.value.state}")
            return
        }

        // Stop any prior PTY session or standalone TTS before entering native /voice live
        launchJob?.cancel()
        ptyOutputJob?.cancel()
        launchCommandsJob?.cancel()
        launchCommandsJob = null
        startupWatchdogJob?.cancel()
        startupWatchdogJob = null
        retryJob?.cancel()
        retryJob = null
        voicePtySession?.let { old ->
            runCatching { old.terminate() }
        }
        voicePtySession = null
        ttsPlayer.stopImmediate()
        voiceLiveCommandSent = false
        voiceLiveRetryCount = 0
        cliModelReady = false
        liveCallConnected = false
        liveSessionConvId = streamManager.conversationId.value
        lastOnboardingEnterAtMs = 0L
        lastLoggedPtyLine = ""

        val duplex = appSettings.voiceHandsFreeDuplex.value
        audioServer.setDuplexEnabled(duplex)
        audioServer.setMuted(false)

        chatLogger.logVoice(
            "SESSION_START",
            "Starting native agy /voice live (duplex=$duplex, convId=${streamManager.conversationId.value ?: "<new>"})"
        )

        val portResult = audioServer.start()
        if (portResult.isFailure) {
            val err = portResult.exceptionOrNull()?.message ?: "Unable to start audio server"
            chatLogger.logVoice("SESSION_START_ERR", err)
            _uiState.update {
                it.copy(
                    isActive = true,
                    state = LiveVoiceState.ERROR,
                    statusLabel = "Voice unavailable",
                    errorMessage = err
                )
            }
            return
        }
        val audioPort = portResult.getOrThrow()
        chatLogger.logVoice("AUDIO_SERVER_PORT", "Bound ANTIGRAVITY_MIC=127.0.0.1:$audioPort")

        AgySessionService.setLiveVoiceActive(context, true)
        _uiState.update { prev ->
            val updated = prev.copy(
                isActive = true,
                state = LiveVoiceState.THINKING,
                isMuted = false,
                handsFreeDuplex = duplex,
                activeToolLabel = null,
                statusLabel = "Connecting /voice live...",
                errorMessage = null
            )
            updated.copy(warningMessage = computeAecWarning(updated))
        }

        launchJob?.cancel()
        launchJob = scope.launch {
            spawnVoiceLivePty(audioPort, duplex)
        }
        startupWatchdogJob?.cancel()
        startupWatchdogJob = scope.launch {
            delay(25_000L)
            if (_uiState.value.isActive && !liveCallConnected && _uiState.value.state != LiveVoiceState.ERROR) {
                chatLogger.logVoice("STARTUP_TIMEOUT", "Timed out waiting 25s for /voice live connection")
                _uiState.update {
                    it.copy(
                        state = LiveVoiceState.ERROR,
                        statusLabel = "Voice connection timed out",
                        errorMessage = "Timed out waiting for /voice live to connect. Please retry."
                    )
                }
            }
        }
    }

    private suspend fun spawnVoiceLivePty(audioPort: Int, duplex: Boolean) {
        try {
            closingJob?.let { job ->
                if (job.isActive) {
                    chatLogger.logVoice("PTY_WAIT_PREV", "Waiting for previous Voice PTY to finish closing")
                    job.join()
                }
            }
            val session = withContext(Dispatchers.IO) {
                val bootstrapper = EnvironmentBootstrapper(context)
                val glibcManager = GlibcSymlinkManager(context)
                bootstrapper.setupFilesystem().getOrThrow()
                glibcManager.ensureSymlinks().getOrThrow()

                val prootBin = ProotRunner.getProotBinary(context).absolutePath
                val loaderPath = glibcManager.getLoaderPath()
                val libPath = glibcManager.getLibraryPath()
                val enginePath = glibcManager.getEnginePath()

                val workspacePath = appSettings.activeWorkspace.value
                val workingDir = if (workspacePath.isNotBlank()) {
                    File(workspacePath).also { if (!it.exists()) it.mkdirs() }
                } else {
                    bootstrapper.homeDir
                }
                bootstrapper.deployProgressNarrationRule(workingDir)

                val engineArgs = mutableListOf<String>()
                val currentModel = appSettings.selectedModel.value
                val availableModels = DynamicModelRepository.getInstance(context).availableModels.value
                if (currentModel.isNotBlank() && availableModels.any { it.id == currentModel }) {
                    engineArgs += listOf("--model", currentModel)
                }
                val currentMode = appSettings.executionMode.value
                if (currentMode.isNotBlank() && !currentMode.equals("default", ignoreCase = true)) {
                    engineArgs += listOf("--mode", currentMode)
                }
                engineArgs += "--dangerously-skip-permissions"
                val convId = streamManager.conversationId.value
                if (!convId.isNullOrBlank()) {
                    engineArgs += listOf("--conversation", convId)
                }

                val commandList = ProotRunner.buildProotEngineCommand(
                    context = context,
                    loaderPath = loaderPath,
                    libraryPath = libPath,
                    enginePath = enginePath,
                    engineArgs = engineArgs,
                    workingDir = workingDir.absolutePath
                )
                val prootCmd = commandList.firstOrNull() ?: prootBin
                val prootArgv = if (commandList.size > 1) commandList.drop(1).toTypedArray() else emptyArray()

                val envMap = ProotRunner.getProotEngineEnvironment(context).toMutableMap()
                for (v in bootstrapper.clearedVars) {
                    envMap.remove(v)
                }
                envMap.remove("LD_PRELOAD")
                envMap.remove("TERMUX_VERSION")
                envMap["HOME"] = bootstrapper.homeDir.absolutePath
                envMap["TERM"] = "xterm-256color"
                envMap["COLORTERM"] = "truecolor"
                envMap["GODEBUG"] = "netdns=go"
                envMap["ANTIGRAVITY_MIC"] = "127.0.0.1:$audioPort"

                val envList = envMap.map { "${it.key}=${it.value}" }.toTypedArray()
                val ptyResult = PtyNative.forkPty(
                    rows = 40,
                    cols = 120,
                    command = prootCmd,
                    argv = prootArgv,
                    envp = envList,
                    cwd = workingDir.absolutePath
                ) ?: throw IllegalStateException("PtyNative.forkPty returned null")

                chatLogger.logVoice(
                    "PTY_SPAWN",
                    "pid=${ptyResult[1]}, cwd=${workingDir.absolutePath}, args=${engineArgs.joinToString(" ")}"
                )

                lateinit var session: PtySession
                session = PtySession(
                    sessionId = "voice-${UUID.randomUUID()}",
                    masterFd = ptyResult[0],
                    pid = ptyResult[1],
                    scope = scope,
                    onExit = { code ->
                        chatLogger.logVoice("PTY_EXIT", "Voice PTY exited with code=$code")
                        scope.launch {
                            if (voicePtySession === session && _uiState.value.isActive && _uiState.value.state != LiveVoiceState.ERROR) {
                                startupWatchdogJob?.cancel()
                                startupWatchdogJob = null
                                _uiState.update {
                                    it.copy(
                                        state = LiveVoiceState.ERROR,
                                        statusLabel = "Voice session ended ($code)",
                                        errorMessage = "agy /voice live process exited with code $code"
                                    )
                                }
                            }
                        }
                    }
                )
                session
            }

            if (!_uiState.value.isActive) {
                session.terminate()
                return
            }
            voicePtySession = session

            val ptyBuffer = StringBuilder()
            var lineCarry = ""
            ptyOutputJob?.cancel()
            ptyOutputJob = scope.launch {
                session.outputFlow.collect { chunk ->
                    val stripped = ANSI_REGEX.replace(chunk, "")
                        .replace("\r", "\n")
                    ptyBuffer.append(stripped)
                    if (ptyBuffer.length > 8192) {
                        ptyBuffer.delete(0, ptyBuffer.length - 4096)
                    }

                    val combined = lineCarry + stripped
                    val lastNl = combined.lastIndexOf('\n')
                    if (lastNl >= 0) {
                        val completePart = combined.substring(0, lastNl)
                        lineCarry = combined.substring(lastNl + 1)
                        completePart.lines()
                            .map { it.trim() }
                            .filter { it.length >= 3 && !isSpinnerOrNoiseLine(it) }
                            .forEach { line ->
                                if (line != lastLoggedPtyLine) {
                                    lastLoggedPtyLine = line
                                    chatLogger.logVoice("PTY_OUTPUT", line.take(240))
                                }
                                handleCliLine(line)
                            }
                    } else {
                        lineCarry = if (combined.length > 4096) combined.takeLast(2048) else combined
                    }

                    if (!voiceLiveCommandSent) {
                        val bufStr = ptyBuffer.toString()
                        val now = System.currentTimeMillis()
                        val isTosScreen = bufStr.contains("Terms of Service & Data Use") && bufStr.contains("[Done]")
                        val isColorOrTrustScreen = bufStr.contains("Choose your color scheme") ||
                            bufStr.contains("enter Confirm") ||
                            bufStr.contains("Yes, I trust")
                        if (isTosScreen && now - lastOnboardingEnterAtMs > 600L) {
                            lastOnboardingEnterAtMs = now
                            ptyBuffer.clear()
                            chatLogger.logVoice("ONBOARDING_TOS_DONE", "Navigating to [Done] and confirming CLI ToS")
                            // Move from checkbox -> [Previous] -> [Done] -> Enter
                            session.write("\u001B[B")
                            delay(80L)
                            session.write("\u001B[C")
                            delay(80L)
                            session.write("\r")
                        } else if (isColorOrTrustScreen && now - lastOnboardingEnterAtMs > 600L) {
                            lastOnboardingEnterAtMs = now
                            ptyBuffer.clear()
                            chatLogger.logVoice("ONBOARDING_ENTER", "Auto-confirming CLI first-run TUI prompt")
                            session.write("\r")
                        } else if (bufStr.contains("? for shortcuts") && launchCommandsJob == null) {
                            launchCommandsJob = scope.launch {
                                // Wait for CLI async account/entitlement sync (Google AI Pro / Trial) before /voice live
                                delay(1500L)
                                var waitedMs = 1500L
                                while (waitedMs < 4500L && !cliModelReady && _uiState.value.isActive && voicePtySession === session) {
                                    delay(150L)
                                    waitedMs += 150L
                                }
                                if (!_uiState.value.isActive || voicePtySession !== session) return@launch
                                voiceLiveCommandSent = true
                                sendCliCommand("/voice live")
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            chatLogger.logVoice("PTY_SPAWN_ERR", "${e.message}")
            _uiState.update {
                it.copy(
                    isActive = true,
                    state = LiveVoiceState.ERROR,
                    statusLabel = "Voice unavailable",
                    errorMessage = e.message ?: "Failed to launch agy /voice live"
                )
            }
        }
    }

    private fun isSpinnerOrNoiseLine(line: String): Boolean {
        if (line.all { it == '─' || it == '█' || it == '▀' || it == '▄' || it == '│' || it == '┼' || it == ' ' }) {
            return true
        }
        val first = line.firstOrNull() ?: return true
        // Ignore braille spinner animation frames (Generating..., Searching web..., Loading...)
        if (first in '\u2800'..'\u28FF') return true
        if (line.startsWith("WARNING: linker:") || line.startsWith("Warning: failed to find")) return true
        if (line.startsWith("[>") || line.startsWith("[?")) return true
        return false
    }

    private fun handleCliLine(line: String) {
        val lower = line.lowercase()
        if (lower.contains("now available!") || lower.contains("(google ai pro")) {
            cliModelReady = true
        }
        if (voiceLiveCommandSent && (lower.contains("started voice chat") || lower.contains("● live "))) {
            val newlyConnected = !liveCallConnected
            liveCallConnected = true
            retryJob?.cancel()
            retryJob = null
            startupWatchdogJob?.cancel()
            startupWatchdogJob = null
            if (newlyConnected) {
                chatLogger.logVoice("LIVE_CONNECTED", "Native /voice live call connected")
                scope.launch {
                    delay(300L)
                    if (liveCallConnected && _uiState.value.isActive) {
                        sendCliCommand(if (_uiState.value.handsFreeDuplex) "/voice duplex on" else "/voice duplex off")
                        if (_uiState.value.isMuted) {
                            delay(250L)
                            if (liveCallConnected && _uiState.value.isActive) {
                                sendCliCommand("/voice mute")
                            }
                        }
                    }
                }
            }
            _uiState.update {
                if (it.isActive && !it.isMuted && it.state == LiveVoiceState.THINKING && it.statusLabel.startsWith("Connecting")) {
                    it.copy(
                        state = LiveVoiceState.LISTENING,
                        statusLabel = "Live Voice Active",
                        errorMessage = null
                    )
                } else {
                    it.copy(errorMessage = null)
                }
            }
        }
        when {
            lower.contains("live mode isn't available") -> {
                // Ignore historical scrollback redraws once live call has connected or during pending retry
                if (liveCallConnected || retryJob?.isActive == true) return
                if (voiceLiveRetryCount < 3) {
                    voiceLiveRetryCount++
                    chatLogger.logVoice("CLI_RETRY", "Live mode not ready yet; retrying /voice live in 2s (attempt $voiceLiveRetryCount/3)")
                    retryJob = scope.launch {
                        delay(2000L)
                        if (_uiState.value.isActive && !liveCallConnected && _uiState.value.state != LiveVoiceState.ERROR) {
                            sendCliCommand("/voice live")
                        }
                    }
                } else {
                    startupWatchdogJob?.cancel()
                    startupWatchdogJob = null
                    chatLogger.logVoice("CLI_UNAVAILABLE", line)
                    _uiState.update {
                        it.copy(
                            state = LiveVoiceState.ERROR,
                            statusLabel = "Live mode unavailable",
                            errorMessage = line
                        )
                    }
                }
            }
            lower.contains("could not start") ||
                lower.contains("did not accept playback") ||
                lower.contains("model unavailable") ||
                lower.contains("model not available") ||
                lower.contains("not among the models available") ||
                lower.contains("no model configuration is available") ||
                (voiceLiveCommandSent && !liveCallConnected && lower.contains("not signed in")) -> {
                startupWatchdogJob?.cancel()
                startupWatchdogJob = null
                chatLogger.logVoice("CLI_UNAVAILABLE", line)
                _uiState.update {
                    it.copy(
                        state = LiveVoiceState.ERROR,
                        statusLabel = "Live mode unavailable",
                        errorMessage = line
                    )
                }
            }
            voiceLiveCommandSent && lower.contains("reconnecting") -> {
                _uiState.update {
                    if (it.state != LiveVoiceState.ERROR) {
                        it.copy(state = LiveVoiceState.THINKING, statusLabel = "Reconnecting...")
                    } else it
                }
            }
            liveCallConnected && (lower.contains("disconnected") || lower.contains("connection lost") || lower.contains("timed out")) -> {
                chatLogger.logVoice("CLI_DISCONNECTED", line)
                _uiState.update {
                    if (it.state != LiveVoiceState.ERROR) {
                        it.copy(
                            state = LiveVoiceState.ERROR,
                            statusLabel = "Voice disconnected",
                            errorMessage = line
                        )
                    } else it
                }
            }
            voiceLiveCommandSent && lower.contains("full duplex:") -> {
                _uiState.update { it.copy(handsFreeDuplex = true) }
            }
            voiceLiveCommandSent && lower.contains("half duplex:") -> {
                _uiState.update { it.copy(handsFreeDuplex = false) }
            }
            voiceLiveCommandSent && lower.contains("● live ") && lower.contains("speaking") -> {
                _uiState.update {
                    if (!it.isMuted && it.state != LiveVoiceState.ERROR) {
                        it.copy(state = LiveVoiceState.SPEAKING, statusLabel = "Speaking...", activeToolLabel = null)
                    } else it
                }
            }
            voiceLiveCommandSent && lower.contains("● live ") && lower.contains("listening") -> {
                _uiState.update {
                    if (!it.isMuted && it.state != LiveVoiceState.ERROR) {
                        it.copy(state = LiveVoiceState.LISTENING, statusLabel = "Listening...", activeToolLabel = null)
                    } else it
                }
            }
            voiceLiveCommandSent && lower.contains("● live ") && lower.contains("thinking") -> {
                _uiState.update {
                    if (!it.isMuted && it.state != LiveVoiceState.ERROR) {
                        it.copy(state = LiveVoiceState.THINKING, statusLabel = "Thinking...")
                    } else it
                }
            }
            lower.contains("searching web") || lower.contains("exploring ") -> {
                _uiState.update {
                    if (it.state != LiveVoiceState.ERROR) {
                        it.copy(activeToolLabel = "Searching web...")
                    } else it
                }
            }
        }
    }

    private fun sendCliCommand(cmd: String) {
        val session = voicePtySession ?: return
        if (!voiceLiveCommandSent) {
            chatLogger.logVoice("CLI_CMD_DEFERRED", "Skipping '$cmd' while CLI onboarding/startup is in progress")
            return
        }
        chatLogger.logVoice("CLI_CMD", cmd)
        session.write("$cmd\r")
    }

    fun stopLiveSession() {
        if (_uiState.value.isActive) {
            chatLogger.logVoice("SESSION_STOP", "Stopping /voice live session")
        }
        val wasConnected = liveCallConnected
        val convToSync = liveSessionConvId ?: streamManager.conversationId.value
        launchJob?.cancel()
        launchJob = null
        ptyOutputJob?.cancel()
        ptyOutputJob = null
        launchCommandsJob?.cancel()
        launchCommandsJob = null
        startupWatchdogJob?.cancel()
        startupWatchdogJob = null
        retryJob?.cancel()
        retryJob = null

        val closingSession = voicePtySession
        voicePtySession = null
        voiceLiveCommandSent = false
        liveCallConnected = false
        liveSessionConvId = null

        if (closingSession != null) {
            closingJob = scope.launch {
                runCatching {
                    closingSession.write("/voice stop\r")
                    delay(250L)
                }
                runCatching { closingSession.terminate(gracePeriodMs = 1500L) }
                val waitDeadline = System.currentTimeMillis() + 1800L
                while (closingSession.isAlive && System.currentTimeMillis() < waitDeadline) {
                    delay(100L)
                }
                if (wasConnected && !convToSync.isNullOrBlank()) {
                    streamManager.switchConversation(convToSync)
                }
            }
        } else if (wasConnected && !convToSync.isNullOrBlank()) {
            closingJob = scope.launch {
                streamManager.switchConversation(convToSync)
            }
        }

        audioServer.stop()
        AgySessionService.setLiveVoiceActive(context, false)

        _uiState.update {
            it.copy(
                isActive = false,
                state = LiveVoiceState.IDLE,
                micRmsDb = -60f,
                isMuted = false,
                activeToolLabel = null,
                statusLabel = "Ready",
                warningMessage = null,
                errorMessage = null
            )
        }
    }

    fun setMuted(muted: Boolean) {
        if (!_uiState.value.isActive) return
        audioServer.setMuted(muted)
        if (_uiState.value.isMuted != muted && voiceLiveCommandSent) {
            sendCliCommand("/voice mute")
        }
        chatLogger.logVoice("MUTE_TOGGLE", "muted=$muted")
        _uiState.update { prev ->
            prev.copy(
                isMuted = muted,
                state = if (muted) LiveVoiceState.MUTED else LiveVoiceState.LISTENING,
                statusLabel = if (muted) "Muted" else "Listening..."
            )
        }
    }

    fun toggleMute() {
        setMuted(!_uiState.value.isMuted)
    }

    fun toggleHandsFreeDuplex() {
        val next = !_uiState.value.handsFreeDuplex
        appSettings.setVoiceHandsFreeDuplex(next)
        audioServer.setDuplexEnabled(next)
        if (_uiState.value.isActive) {
            sendCliCommand(if (next) "/voice duplex on" else "/voice duplex off")
        }
        chatLogger.logVoice("DUPLEX_TOGGLE", "duplex=$next")
        _uiState.update { prev ->
            val updated = prev.copy(handsFreeDuplex = next)
            updated.copy(warningMessage = computeAecWarning(updated))
        }
    }

    fun toggleNarrateToolSteps() {
        val next = !_uiState.value.narrateToolSteps
        appSettings.setVoiceNarrateToolSteps(next)
    }

    fun selectAudioRoute(route: VoiceAudioRoute) {
        audioServer.selectRoute(route)
    }

    fun manualInterrupt() {
        if (!_uiState.value.isActive) return
        if (!voiceLiveCommandSent) {
            chatLogger.logVoice("MANUAL_INTERRUPT_SKIP", "Ignored ESC while CLI is still starting up")
            return
        }
        chatLogger.logVoice("MANUAL_INTERRUPT", "Sending ESC to /voice live PTY")
        voicePtySession?.write("\u001B")
        _uiState.update {
            it.copy(
                state = if (it.isMuted) LiveVoiceState.MUTED else LiveVoiceState.INTERRUPTING,
                statusLabel = if (it.isMuted) "Muted" else "Interrupting..."
            )
        }
    }

    fun stopAutoReadSpeaking() {
        ttsPlayer.stopImmediate()
    }

    fun notifyExternalTurnError(message: String) {
        chatLogger.logVoice("EXTERNAL_ERROR", message)
    }

    fun onAppBackgrounded() {
        // Keep Foreground Service live while /voice live session is active
    }

    fun release() {
        AgySessionService.setOnStopAllCallback(null)
        stopLiveSession()
        ttsPlayer.setOnPlaybackIdleListener(null)
        ttsPlayer.shutdown()
        scope.cancel()
    }

    private fun handleStandaloneTtsEvent(event: LiveVoiceStreamEvent) {
        if (_uiState.value.isActive || !appSettings.voiceAutoReadAloud.value) return
        when (event) {
            is LiveVoiceStreamEvent.TurnStarted -> {
                ttsPlayer.setCommunicationAudioMode(false)
                ttsPlayer.onTurnStarted()
            }
            is LiveVoiceStreamEvent.TextDelta -> ttsPlayer.appendDelta(event.delta)
            is LiveVoiceStreamEvent.TurnCompleted -> ttsPlayer.onTurnCompleted(event.finalResponse)
            is LiveVoiceStreamEvent.TurnInterrupted -> ttsPlayer.stopImmediate()
            else -> Unit
        }
    }

    private fun computeAecWarning(state: LiveVoiceUiState): String? {
        if (!state.isActive) return null
        val onSpeaker = state.selectedRoute == VoiceAudioRoute.SPEAKER
        if (!state.isAecActive && onSpeaker && state.handsFreeDuplex) {
            return "Echo cancel unavailable — tap orb to interrupt or switch Duplex Off"
        }
        return null
    }
}
