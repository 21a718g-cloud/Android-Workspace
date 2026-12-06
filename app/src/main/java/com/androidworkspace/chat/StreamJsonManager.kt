package com.androidworkspace.chat

import android.content.Context
import android.os.PowerManager
import android.util.Log
import com.androidworkspace.model.ArtifactItem
import com.androidworkspace.model.ChatMessage
import com.androidworkspace.model.ChecklistStep
import com.androidworkspace.model.QueuedPrompt
import com.androidworkspace.model.TokenUsage
import com.androidworkspace.model.ToolCall
import com.androidworkspace.model.parseArtifactFromWriteFile
import com.androidworkspace.model.parseChecklistSteps
import com.androidworkspace.ui.chat.ActionResolver
import com.androidworkspace.runtime.AuthEvent
import com.androidworkspace.runtime.AuthManager
import com.androidworkspace.runtime.DynamicModelRepository
import com.androidworkspace.runtime.EnvironmentBootstrapper
import com.androidworkspace.runtime.GlibcSymlinkManager
import com.androidworkspace.runtime.ProotRunner
import com.androidworkspace.service.AgySessionService
import com.androidworkspace.service.AppSettings
import com.androidworkspace.service.ChatLogger
import com.androidworkspace.service.ConversationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

sealed class LiveVoiceStreamEvent {
    data class TurnStarted(val turnId: Long) : LiveVoiceStreamEvent()
    data class TextDelta(val turnId: Long, val delta: String) : LiveVoiceStreamEvent()
    data class ToolStarted(val turnId: Long, val toolName: String) : LiveVoiceStreamEvent()
    data class TurnCompleted(
        val turnId: Long,
        val finalResponse: String,
        val isError: Boolean
    ) : LiveVoiceStreamEvent()
    data class ErrorNotice(val turnId: Long, val message: String) : LiveVoiceStreamEvent()
    data class TurnInterrupted(val turnId: Long) : LiveVoiceStreamEvent()
}

/**
 * Manages the bidirectional stream-json process lifecycle with agy.
 * Communicates via NDJSON turns over standard I/O pipes.
 */
class StreamJsonManager private constructor(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    companion object {
        private const val TAG = "StreamJsonManager"
        private const val AGENT_DELTA_FLUSH_WINDOW_MS = 50L
        @Volatile private var instance: StreamJsonManager? = null

        fun getInstance(context: Context): StreamJsonManager =
            instance ?: synchronized(this) {
                instance ?: StreamJsonManager(context.applicationContext).also { instance = it }
            }

        internal fun scopeMessagesToCurrentTurn(messages: List<ChatMessage>): List<ChatMessage> {
            val lastUserIdx = messages.indexOfLast { it is ChatMessage.User }
            return if (lastUserIdx >= 0) messages.drop(lastUserIdx + 1) else messages
        }

        internal fun computeTokenUsageSummary(messages: List<ChatMessage>): Pair<TokenUsage, TokenUsage> {
            var input = 0
            var output = 0
            var thinking = 0
            var total = 0
            var latestTurn: TokenUsage? = null
            for (msg in messages) {
                if (msg is ChatMessage.Agent && msg.usage != null) {
                    input += msg.usage.inputTokens
                    output += msg.usage.outputTokens
                    thinking += msg.usage.thinkingTokens
                    total += msg.usage.totalTokens
                    latestTurn = msg.usage
                }
            }
            val cumulative = TokenUsage(
                inputTokens = input,
                outputTokens = output,
                thinkingTokens = thinking,
                totalTokens = total
            )
            return cumulative to (latestTurn ?: TokenUsage())
        }

        internal fun resolveFinalTurnAgentContent(
            turnMessages: List<ChatMessage>,
            lastAgent: ChatMessage.Agent,
            finalResponse: String
        ): String {
            val agentMessages = turnMessages.filterIsInstance<ChatMessage.Agent>()
            var cleanResponse = finalResponse.trim()
            for (prior in agentMessages.dropLast(1)) {
                val pText = prior.content.trim()
                if (pText.isNotBlank() && cleanResponse.startsWith(pText)) {
                    cleanResponse = cleanResponse.removePrefix(pText).trimStart()
                }
            }
            return if (cleanResponse.isNotBlank() && cleanResponse.length > lastAgent.content.length) {
                cleanResponse
            } else if (lastAgent.content.isNotBlank()) {
                lastAgent.content
            } else {
                finalResponse
            }
        }

        internal fun shouldHandleProcessEvent(
            activeProcess: Process?,
            eventProcess: Process,
            eventGeneration: Long,
            currentGeneration: Long
        ): Boolean = activeProcess === eventProcess && eventGeneration == currentGeneration

        internal fun resolveTurnDurationSeconds(
            engineDurationSec: Double,
            turnStartNs: Long,
            nowNs: Long = System.nanoTime()
        ): Double {
            if (turnStartNs <= 0L) return engineDurationSec.coerceAtLeast(0.0)
            val clientElapsedSec = ((nowNs - turnStartNs).coerceAtLeast(0L)) / 1_000_000_000.0
            return if (engineDurationSec <= 0.0 || engineDurationSec > clientElapsedSec + 2.0) {
                clientElapsedSec
            } else {
                engineDurationSec
            }
        }
    }

    private val logger = ChatLogger.getInstance(context)
    // BUG-009: Mutex guards against concurrent session start/restart/stop races
    private val sendPromptMutex = Mutex()
    private val sessionMutex = Mutex()
    private val stdinWriteMutex = Mutex()
    private val sessionGeneration = AtomicLong(0L)
    private var streamWakeLock: PowerManager.WakeLock? = null
    private var process: Process? = null
    private var stdinWriter: BufferedWriter? = null
    private var stdoutReaderJob: Job? = null
    private var stderrReaderJob: Job? = null

    // Thread-safe lock guarding atomic updates to _messages
    private val messagesLock = Any()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    // Thread-safe lock guarding atomic updates to _swarmSession
    private val swarmSessionLock = Any()
    @Volatile private var swarmSessionGeneration = 0L

    private val _swarmSession = MutableStateFlow(com.androidworkspace.model.SwarmSession())
    val swarmSession: StateFlow<com.androidworkspace.model.SwarmSession> = _swarmSession.asStateFlow()
    private var swarmWatcherJob: Job? = null

    private val ignoredMentionTokens = setOf(
        "all", "coordinator", "composable", "optin", "suppress", "override",
        "test", "before", "after", "volatile", "synchronized", "deprecated",
        "inject", "provides", "module", "preview", "stable", "immutable",
        "keep", "parcelize", "jvmstatic", "jvmfield", "throws", "singleton",
        "hiltviewmodel", "androidentrypoint", "entity", "dao", "query",
        "serialname", "transient", "param", "return", "see", "author", "since"
    )
    private val negatedCompletionRegex = Regex(
        """(?i)\b(?:not|never|yet\s+to|failed\s+to|unable\s+to|hasn't|haven't|isn't|aren't|wasn't|weren't|didn't)\b"""
    )

    private val _sessionTokenUsage = MutableStateFlow(TokenUsage())
    val sessionTokenUsage: StateFlow<TokenUsage> = _sessionTokenUsage.asStateFlow()

    private val _latestTurnTokenUsage = MutableStateFlow(TokenUsage())
    val latestTurnTokenUsage: StateFlow<TokenUsage> = _latestTurnTokenUsage.asStateFlow()

    private val _turnTokenUsageEvents = MutableSharedFlow<Pair<TokenUsage, String>>(extraBufferCapacity = 16)
    val turnTokenUsageEvents: SharedFlow<Pair<TokenUsage, String>> = _turnTokenUsageEvents.asSharedFlow()
    private var lastEmittedTurnUsageKey: String? = null

    private val _artifacts = MutableStateFlow<List<ArtifactItem>>(emptyList())
    val artifacts: StateFlow<List<ArtifactItem>> = _artifacts.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _conversationId = MutableStateFlow<String?>(null)
    val conversationId: StateFlow<String?> = _conversationId.asStateFlow()

    private val _statusText = MutableStateFlow("Ready")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    val authManager = AuthManager(context)
    val bootstrapper = EnvironmentBootstrapper(context)
    private val _authEvent = MutableStateFlow<AuthEvent?>(null)
    val authEvent: StateFlow<AuthEvent?> = _authEvent.asStateFlow()

    private val _engineError = MutableStateFlow<String?>(null)
    val engineError: StateFlow<String?> = _engineError.asStateFlow()

    // Active session configuration tracking
    private val _activeModel = MutableStateFlow<String?>(null)
    val activeModel: StateFlow<String?> = _activeModel.asStateFlow()

    private val _activeEffort = MutableStateFlow<String?>(null)
    val activeEffort: StateFlow<String?> = _activeEffort.asStateFlow()

    private val _activeExecutionMode = MutableStateFlow<String?>(null)
    val activeExecutionMode: StateFlow<String?> = _activeExecutionMode.asStateFlow()

    private val _liveSteps = MutableStateFlow<List<ChecklistStep>>(emptyList())
    val liveSteps: StateFlow<List<ChecklistStep>> = _liveSteps.asStateFlow()

    private val currentVoiceTurnId = AtomicLong(0L)
    private val turnStartNs = AtomicLong(0L)
    private val _liveVoiceEvents = MutableSharedFlow<LiveVoiceStreamEvent>(extraBufferCapacity = 256)
    val liveVoiceEvents: SharedFlow<LiveVoiceStreamEvent> = _liveVoiceEvents.asSharedFlow()

    private var activePermissionMode: String? = null
    private var activeSandbox: Boolean? = null
    private var activeWorkspace: String? = null
    private var activeAlpine: Boolean? = null
    private var activeHasCredentials: Boolean? = null
    @Volatile private var deferredRestartPending: Boolean = false
    @Volatile private var deferredWorkspaceSwitchPending: Boolean = false

    private val queuedPromptsLock = Any()
    private val _queuedPrompts = MutableStateFlow<List<QueuedPrompt>>(emptyList())
    val queuedPrompts: StateFlow<List<QueuedPrompt>> = _queuedPrompts.asStateFlow()

    // Temporary turn accumulator
    private val agentAccumulatorLock = Any()
    private var currentAgentMessageId: String? = null
    private var currentAgentContent = StringBuilder()
    private var currentAgentThinking = StringBuilder()
    private var pendingDeltaFlushJob: Job? = null
    private var hasPendingAgentDelta = false
    private var pendingAgentName: String? = null
    private var pendingAgentRole: String? = null
    private var pendingIsThinking = false
    private val pendingAudioFiles = ConcurrentHashMap<String, File>()
    private val preservedAudioPaths = ConcurrentHashMap.newKeySet<String>()
    private val autoFallbackRejectedModels = ConcurrentHashMap.newKeySet<String>()

    private fun flushPendingAgentDeltaLocked() {
        if (!hasPendingAgentDelta) return
        val msgId = currentAgentMessageId
        val fullText = currentAgentContent.toString()
        val fullThinking = currentAgentThinking.toString().trim().ifEmpty { null }
        val agentName = pendingAgentName
        val agentRole = pendingAgentRole
        val isThinking = pendingIsThinking
        hasPendingAgentDelta = false
        if (msgId != null) {
            updateOrAppendAgentMessage(
                id = msgId,
                content = if (fullText.isNotBlank()) fullText else "",
                isStreaming = true,
                agentName = agentName,
                agentRole = agentRole,
                thinking = fullThinking,
                isThinking = isThinking
            )
        }
    }

    private fun flushPendingAgentDelta() {
        synchronized(agentAccumulatorLock) {
            pendingDeltaFlushJob = null
            flushPendingAgentDeltaLocked()
        }
    }

    private fun flushPendingAgentDeltaSync() {
        synchronized(agentAccumulatorLock) {
            pendingDeltaFlushJob?.cancel()
            pendingDeltaFlushJob = null
            flushPendingAgentDeltaLocked()
        }
    }

    private fun resetAgentAccumulatorLocked() {
        pendingDeltaFlushJob?.cancel()
        pendingDeltaFlushJob = null
        hasPendingAgentDelta = false
        pendingAgentName = null
        pendingAgentRole = null
        pendingIsThinking = false
        currentAgentMessageId = null
        if (currentAgentContent.length > 65536) {
            currentAgentContent = StringBuilder()
        } else {
            currentAgentContent.setLength(0)
        }
        if (currentAgentThinking.length > 65536) {
            currentAgentThinking = StringBuilder()
        } else {
            currentAgentThinking.setLength(0)
        }
    }

    private inline fun updateMessages(crossinline transform: (List<ChatMessage>) -> List<ChatMessage>) {
        synchronized(messagesLock) {
            _messages.value = transform(_messages.value)
        }
    }

    private inline fun updateSwarmSession(
        crossinline transform: (com.androidworkspace.model.SwarmSession) -> com.androidworkspace.model.SwarmSession
    ): com.androidworkspace.model.SwarmSession {
        return synchronized(swarmSessionLock) {
            val next = transform(_swarmSession.value)
            _swarmSession.value = next
            next
        }
    }

    private fun markWorkingWorkersStopped() {
        updateSwarmSession { current ->
            val hasWorking = current.workers.any { it.state == com.androidworkspace.model.SwarmWorkerState.WORKING }
            if (!hasWorking && !current.isActive) {
                current
            } else {
                current.copy(
                    workers = current.workers.map { worker ->
                        if (worker.state == com.androidworkspace.model.SwarmWorkerState.WORKING) {
                            worker.copy(
                                state = com.androidworkspace.model.SwarmWorkerState.STOPPED,
                                lastUpdated = System.currentTimeMillis()
                            )
                        } else worker
                    },
                    isActive = false
                )
            }
        }
    }

    private suspend fun preloadSwarmSnapshotFromDisk(
        conversationId: String?,
        allowActiveFromDisk: Boolean
    ) {
        if (conversationId.isNullOrBlank()) return
        val nativeSnap = SubagentTranscriptReader.readNativeSwarmSnapshot(
            homeDir = bootstrapper.homeDir,
            conversationId = conversationId,
            allowActiveFromDisk = allowActiveFromDisk
        ) ?: return
        updateSwarmSession { current ->
            if (current.workers.isEmpty() && current.board.isEmpty()) {
                com.androidworkspace.model.SwarmSession(
                    title = nativeSnap.title,
                    goalLine = nativeSnap.goalLine,
                    workers = nativeSnap.workers,
                    board = nativeSnap.board,
                    isActive = allowActiveFromDisk && nativeSnap.workers.any {
                        it.state == com.androidworkspace.model.SwarmWorkerState.WORKING
                    }
                )
            } else current
        }
    }

    @Synchronized
    private fun setGeneratingState(generating: Boolean, status: String? = null) {
        _isGenerating.value = generating
        if (status != null) {
            _statusText.value = status
        }
        if (generating) {
            acquireStreamWakeLock()
        } else {
            releaseStreamWakeLock()
        }
    }

    private fun acquireStreamWakeLock() {
        try {
            if (streamWakeLock == null) {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                streamWakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "agya:chat_stream_wakelock")?.apply {
                    setReferenceCounted(false)
                }
            }
            streamWakeLock?.acquire(30 * 60 * 1000L) // 30 min safety timeout
            Log.d(TAG, "Acquired chat stream WakeLock")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire chat stream WakeLock: ${e.message}")
        }
        try {
            AgySessionService.registerSession(context, "chat_stream_session", "Generating Antigravity Response")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register chat_stream_session with AgySessionService: ${e.message}")
        }
    }

    private fun releaseStreamWakeLock() {
        try {
            if (streamWakeLock?.isHeld == true) {
                streamWakeLock?.release()
                Log.d(TAG, "Released chat stream WakeLock")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to release chat stream WakeLock: ${e.message}")
        }
        try {
            AgySessionService.unregisterSession(context, "chat_stream_session")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unregister chat_stream_session from AgySessionService: ${e.message}")
        }
    }

    init {
        val appSettings = AppSettings.getInstance(context)
        // Auto-restart stream-json session dynamically when user changes model in Settings or TopBar
        // DEFERRED: If currently generating, queue the change and apply after the turn finishes
        scope.launch {
            appSettings.selectedModel.collect { newModel ->
                val currentActiveModel = _activeModel.value
                if (process != null && isProcessAlive(process) && currentActiveModel != null && newModel != currentActiveModel) {
                    if (_isGenerating.value) {
                        deferredRestartPending = true
                        logger.logSettings("DEFERRED_MODEL_CHANGE", "$currentActiveModel -> $newModel (queued, generating)")
                        Log.i(TAG, "Deferring model change ($currentActiveModel -> $newModel) until generation completes.")
                    } else {
                        logger.logSettings("AUTO_RESTART_MODEL", "$currentActiveModel -> $newModel")
                        Log.i(TAG, "Dynamic model change ($currentActiveModel -> $newModel). Restarting session.")
                        restartSession()
                    }
                }
            }
        }
        scope.launch {
            appSettings.reasoningEffort.collect { newEffort ->
                val currentActiveModel = _activeModel.value
                val currentActiveEffort = _activeEffort.value
                if (process != null && isProcessAlive(process) && currentActiveModel != null &&
                    !modelHasEffort(currentActiveModel) && currentActiveEffort != null && newEffort != currentActiveEffort
                ) {
                    if (_isGenerating.value) {
                        deferredRestartPending = true
                        logger.logSettings("DEFERRED_EFFORT_CHANGE", "$currentActiveEffort -> $newEffort (queued, generating)")
                        Log.i(TAG, "Deferring effort change ($currentActiveEffort -> $newEffort) until generation completes.")
                    } else {
                        logger.logSettings("AUTO_RESTART_EFFORT", "$currentActiveEffort -> $newEffort")
                        Log.i(TAG, "Dynamic effort change ($currentActiveEffort -> $newEffort). Restarting session.")
                        restartSession()
                    }
                }
            }
        }
        scope.launch {
            appSettings.executionMode.collect { newMode ->
                val currentActiveMode = _activeExecutionMode.value
                if (process != null && isProcessAlive(process) && currentActiveMode != null && newMode != currentActiveMode) {
                    if (_isGenerating.value) {
                        deferredRestartPending = true
                        logger.logSettings("DEFERRED_MODE_CHANGE", "$currentActiveMode -> $newMode (queued, generating)")
                        Log.i(TAG, "Deferring mode change ($currentActiveMode -> $newMode) until generation completes.")
                    } else {
                        logger.logSettings("AUTO_RESTART_MODE", "$currentActiveMode -> $newMode")
                        Log.i(TAG, "Dynamic mode change ($currentActiveMode -> $newMode). Restarting session.")
                        restartSession()
                    }
                }
            }
        }
        scope.launch {
            appSettings.sandboxMode.collect { newSandbox ->
                if (process != null && isProcessAlive(process) && activeSandbox != null && newSandbox != activeSandbox) {
                    if (_isGenerating.value) {
                        deferredRestartPending = true
                        logger.logSettings("DEFERRED_SANDBOX_CHANGE", "$activeSandbox -> $newSandbox (queued, generating)")
                        Log.i(TAG, "Deferring sandbox change ($activeSandbox -> $newSandbox) until generation completes.")
                    } else {
                        logger.logSettings("AUTO_RESTART_SANDBOX", "$activeSandbox -> $newSandbox")
                        Log.i(TAG, "Dynamic sandbox change ($activeSandbox -> $newSandbox). Restarting session.")
                        restartSession()
                    }
                }
            }
        }
        scope.launch {
            var lastObservedWorkspace: String? = null
            appSettings.activeWorkspace.collect { newWorkspace ->
                val previousWorkspace = lastObservedWorkspace
                lastObservedWorkspace = newWorkspace
                if (previousWorkspace != null && newWorkspace != previousWorkspace) {
                    if (_isGenerating.value) {
                        deferredRestartPending = true
                        deferredWorkspaceSwitchPending = true
                        logger.logSettings("DEFERRED_WORKSPACE_CHANGE", "$previousWorkspace -> $newWorkspace (queued, generating)")
                        Log.i(TAG, "Deferring workspace change ($previousWorkspace -> $newWorkspace) until generation completes.")
                    } else {
                        logger.logSettings("AUTO_RESTART_WORKSPACE", "$previousWorkspace -> $newWorkspace")
                        Log.i(TAG, "Workspace changed ($previousWorkspace -> $newWorkspace). Clearing stale session state.")
                        withContext(Dispatchers.IO) {
                            sessionMutex.withLock {
                                val wasAlive = process != null && isProcessAlive(process)
                                stopSessionLocked()
                                clearTranscriptStateLocked()
                                appSettings.setTargetConversation(null)
                                if (wasAlive && authManager.hasSavedCredentials(bootstrapper.homeDir)) {
                                    ensureSessionStartedLocked()
                                }
                            }
                        }
                    }
                }
            }
        }
        scope.launch {
            appSettings.useAlpineEnvironment.collect { newAlpine ->
                if (process != null && isProcessAlive(process) && activeAlpine != null && newAlpine != activeAlpine) {
                    if (_isGenerating.value) {
                        deferredRestartPending = true
                        logger.logSettings("DEFERRED_ALPINE_CHANGE", "$activeAlpine -> $newAlpine (queued, generating)")
                        Log.i(TAG, "Deferring alpine environment change ($activeAlpine -> $newAlpine) until generation completes.")
                    } else {
                        logger.logSettings("AUTO_RESTART_ALPINE", "$activeAlpine -> $newAlpine")
                        Log.i(TAG, "Dynamic alpine environment change ($activeAlpine -> $newAlpine). Restarting session.")
                        restartSession()
                    }
                }
            }
        }
    }

    /**
     * Gracefully restarts the active session with updated parameters.
     * BUG-009: Guarded by sessionMutex to prevent concurrent restart/stop races.
     */
    suspend fun restartSession() = withContext(Dispatchers.IO) {
        sessionMutex.withLock {
            stopSessionLocked()
            ensureSessionStartedLocked()
        }
    }

    /**
     * Spawns or reconnects the persistent stream-json process.
     * BUG-009: Guarded by sessionMutex to prevent concurrent spawn races.
     */
    suspend fun ensureSessionStarted(): Result<Unit> = withContext(Dispatchers.IO) {
        sessionMutex.withLock {
            ensureSessionStartedLocked()
        }
    }

    private fun modelHasEffort(model: String): Boolean =
        !com.androidworkspace.runtime.DynamicModelRepository.supportsEffortFlag(model)

    private suspend fun ensureSessionStartedLocked(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val appSettings = AppSettings.getInstance(context)
            val bootstrapper = EnvironmentBootstrapper(context)
            val currentModel = appSettings.selectedModel.value
            val currentEffort = appSettings.reasoningEffort.value
            val currentExecutionMode = appSettings.executionMode.value
            val currentPermission = appSettings.permissionMode.value
            val currentSandbox = appSettings.sandboxMode.value
            val currentWorkspace = appSettings.activeWorkspace.value
            val currentAlpine = appSettings.useAlpineEnvironment.value
            val authManager = com.androidworkspace.runtime.AuthManager(context)
            val currentHasCredentials = authManager.hasSavedCredentials(bootstrapper.homeDir)

            if (process != null && isProcessAlive(process)) {
                if (currentModel == _activeModel.value &&
                    (modelHasEffort(currentModel) || currentEffort == _activeEffort.value) &&
                    currentExecutionMode == _activeExecutionMode.value &&
                    currentSandbox == activeSandbox &&
                    currentWorkspace == activeWorkspace &&
                    currentAlpine == activeAlpine &&
                    currentHasCredentials == activeHasCredentials
                ) {
                    return@runCatching
                }
                logger.logProcess("RESTART_SESSION", "Config or credentials changed (model: ${_activeModel.value} -> $currentModel, mode: ${_activeExecutionMode.value} -> $currentExecutionMode, workspace: $activeWorkspace -> $currentWorkspace, alpine: $activeAlpine -> $currentAlpine, creds: $activeHasCredentials -> $currentHasCredentials)")
                Log.i(TAG, "Settings, credentials or workspace changed. Restarting session.")
            }

            stopSessionLocked()

            // Synchronize Alpine guest binaries to files/bin so AI agent has immediate access to installed packages
            val alpineMgr = com.androidworkspace.runtime.AlpineManager.getInstance(context)
            if (alpineMgr.isInstalled() && appSettings.useAlpineEnvironment.value) {
                alpineMgr.deployMuslBridgingLayer()
                alpineMgr.syncAlpineBinaries()
            }

            // Preload history if this is a target conversation and messages are empty
            val targetConv = appSettings.targetConversationId.value
            if (!targetConv.isNullOrBlank()) {
                if (_messages.value.isEmpty()) {
                    val convMgr = ConversationManager(context)
                    val history = convMgr.loadConversationMessages(targetConv)
                    if (history.isNotEmpty()) {
                        updateMessages { history }
                        recalculateSessionTokenUsage()
                        logger.logProcess("LOAD_HISTORY", "Preloaded ${history.size} historical messages for conversation $targetConv")
                    }
                }
                preloadSwarmSnapshotFromDisk(targetConv, allowActiveFromDisk = false)
            }

            bootstrapper.setupFilesystem().getOrThrow()

            val glibcManager = GlibcSymlinkManager(context)
            glibcManager.ensureSymlinks().getOrThrow()

            val loaderPath = glibcManager.getLoaderPath()
            val libraryPath = glibcManager.getLibraryPath()
            val enginePath = glibcManager.getEnginePath()

            val engineFile = java.io.File(enginePath)
            val nativeDir = java.io.File(context.applicationInfo.nativeLibraryDir)
            val nativeFiles = nativeDir.list()?.joinToString(", ") ?: "none"

            logger.logProcess("NATIVE_DIR_LIST", "nativeLibraryDir: ${nativeDir.absolutePath} -> files: [$nativeFiles]")
            if (loaderPath.isBlank()) {
                logger.logProcess("ENGINE_PRECHECK", "loader: (system linker64 via PT_INTERP)")
            } else {
                val loaderFile = java.io.File(loaderPath)
                logger.logProcess("ENGINE_PRECHECK", "loader: $loaderPath (exists=${loaderFile.exists()}, canExec=${loaderFile.canExecute()}, size=${loaderFile.length()})")
            }
            logger.logProcess("ENGINE_PRECHECK", "engine: $enginePath (exists=${engineFile.exists()}, canExec=${engineFile.canExecute()}, size=${engineFile.length()})")
            logger.logProcess("ENGINE_PRECHECK", "libraryPath: $libraryPath")

            val engineArgs = mutableListOf(
                "--input-format", "stream-json",
                "--output-format", "stream-json"
            )

            if (currentModel.isNotBlank()) {
                engineArgs.addAll(listOf("--model", currentModel))
            }

            // Only supply --effort if the model does not already encode effort in its name
            // and is not Claude or GPT (which reject --effort with an invalid model selection error)
            val modelHasEffort = modelHasEffort(currentModel)

            if (currentEffort.isNotBlank() && !modelHasEffort) {
                engineArgs.addAll(listOf("--effort", currentEffort))
            }

            if (currentExecutionMode.isNotBlank() && !currentExecutionMode.equals("default", ignoreCase = true)) {
                engineArgs.addAll(listOf("--mode", currentExecutionMode))
            }

            // AUD-006: In headless stream-json mode over standard I/O pipes, the engine cannot receive
            // interactive terminal confirmation without deadlocking/hanging indefinitely on stdin.
            // Always pass --dangerously-skip-permissions in stream-json mode to ensure autonomous, non-blocking execution.
            engineArgs.add("--dangerously-skip-permissions")
            logger.logProcess("PERMISSION_MODE", "Configured mode: $currentPermission (enforcing autonomous non-blocking stream execution via --dangerously-skip-permissions)")

            if (currentSandbox) {
                engineArgs.add("--sandbox")
            }

            if (!targetConv.isNullOrBlank()) {
                engineArgs.addAll(listOf("--conversation", targetConv))
                _conversationId.value = targetConv
            }

            val workspaceDir = java.io.File(currentWorkspace).let {
                if (!it.exists()) {
                    runCatching { it.mkdirs() }
                }
                if (it.exists() && it.isDirectory) it else bootstrapper.homeDir
            }

            // Ensure progress narration rules and GEMINI.md are deployed to the active workspace and homeDir
            bootstrapper.deployProgressNarrationRule(workspaceDir)

            val command = ProotRunner.buildProotEngineCommand(
                context = context,
                loaderPath = loaderPath,
                libraryPath = libraryPath,
                enginePath = enginePath,
                engineArgs = engineArgs,
                workingDir = workspaceDir.absolutePath
            )

            val prootBin = ProotRunner.getProotBinary(context)
            val useProot = prootBin.exists() && prootBin.canExecute()

            logger.logProcess("SPAWN_PROCESS", "Model: $currentModel, Perm: $currentPermission, Sandbox: $currentSandbox, Conv: $targetConv, Proot: $useProot\nCommand: ${command.joinToString(" ")}")
            Log.i(TAG, ChatLogger.sanitizeLogText("Starting stream-json process with model $currentModel (proot=$useProot): ${command.joinToString(" ")}"))

            val pb = ProcessBuilder(command)
            pb.directory(workspaceDir)

            val env = pb.environment()
            for ((k, v) in ProotRunner.getProotEngineEnvironment(context)) {
                env[k] = v
            }
            for (cleared in bootstrapper.clearedVars) {
                env.remove(cleared)
            }

            val proc = pb.start()
            process = proc
            _engineError.value = null
            val generation = sessionGeneration.get()
            logger.logProcess("SPAWN_SUCCESS", "Process spawned successfully (isAlive=${isProcessAlive(proc)})")
            _activeModel.value = currentModel
            _activeEffort.value = currentEffort
            _activeExecutionMode.value = currentExecutionMode
            activePermissionMode = currentPermission
            activeSandbox = currentSandbox
            activeWorkspace = currentWorkspace
            activeAlpine = currentAlpine
            activeHasCredentials = currentHasCredentials

            stdinWriter = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))

            // Process exit watcher to clean up dead pipes and update state
            scope.launch(Dispatchers.IO) {
                try {
                    val exit = proc.waitFor()
                    val exitMsg = "Process exited with code $exit"
                    logger.logProcess("PROCESS_EXIT", exitMsg)
                    Log.i(TAG, exitMsg)
                    if (shouldHandleProcessEvent(process, proc, generation, sessionGeneration.get())) {
                        if (exit != 0 && _engineError.value == null) {
                            _engineError.value = "Engine exited unexpectedly with code $exit"
                        }
                        stdinWriter = null
                        process = null
                        setGeneratingState(false, "Disconnected (exit $exit)")
                        finalizeStreamingMessages()
                        markWorkingWorkersStopped()
                    }
                } catch (e: Exception) {
                    logger.logError("PROCESS_WATCHER", "Process exit watcher error: ${e.message}", e)
                    if (shouldHandleProcessEvent(process, proc, generation, sessionGeneration.get())) {
                        stdinWriter = null
                        process = null
                        setGeneratingState(false, "Disconnected (error)")
                        finalizeStreamingMessages()
                        markWorkingWorkersStopped()
                    }
                }
            }

            // Background reader for stdout
            stdoutReaderJob = scope.launch(Dispatchers.IO) {
                val reader = BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8))
                try {
                    while (isActive) {
                        val line = reader.readLine() ?: break
                        logger.logStdout(line)
                        if (line.isNotBlank()) {
                            authManager.inspectOutputForAuth(line)?.let { auth ->
                                _authEvent.value = auth
                                logger.logProcess("AUTH_REQUIRED", "Detected auth URL: ${auth.url}")
                            }
                            parseStreamLine(line)
                        }
                    }
                } catch (e: Exception) {
                    logger.logStderr("stdout reader ended: ${e.message}")
                    Log.w(TAG, "stdout reader ended: ${e.message}")
                } finally {
                    if (shouldHandleProcessEvent(process, proc, generation, sessionGeneration.get())) {
                        setGeneratingState(false)
                        finalizeStreamingMessages()
                    }
                }
            }

            // Background reader for stderr
            stderrReaderJob = scope.launch(Dispatchers.IO) {
                val errReader = BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8))
                val accumulatedStderr = StringBuilder()
                try {
                    while (isActive) {
                        val errLine = errReader.readLine() ?: break
                        logger.logStderr(errLine)
                        Log.w(TAG, "[agy stderr] ${ChatLogger.sanitizeLogText(errLine)}")
                        authManager.inspectOutputForAuth(errLine)?.let { auth ->
                            _authEvent.value = auth
                            logger.logProcess("AUTH_REQUIRED_STDERR", "Detected auth URL: ${auth.url}")
                        }
                        val trimmedErr = errLine.trimStart()
                        val lowerErr = trimmedErr.lowercase()
                        val isGlogInfoOrWarn = trimmedErr.length > 5 &&
                            (trimmedErr[0] == 'I' || trimmedErr[0] == 'W') &&
                            trimmedErr.substring(1, 5).all { it.isDigit() }
                        val isInfoNotice = trimmedErr.startsWith("proot info:") ||
                                trimmedErr.startsWith("proot warning:") ||
                                trimmedErr.startsWith("warning:", ignoreCase = true) ||
                                trimmedErr.startsWith("info:", ignoreCase = true) ||
                                trimmedErr.startsWith("[info]", ignoreCase = true) ||
                                trimmedErr.startsWith("[warn", ignoreCase = true) ||
                                isGlogInfoOrWarn ||
                                lowerErr.contains("qstandardpaths: xdg_runtime_dir not set") ||
                                lowerErr.contains("error: logging before google.init:") ||
                                lowerErr.contains("initialized android local timezone") ||
                                lowerErr.contains("keyringauth:") ||
                                lowerErr.contains("config.json not found") ||
                                lowerErr.contains("sidecarmanager")
                        val isActionableError = lowerErr.contains("fatal") ||
                                lowerErr.contains("panic:") ||
                                lowerErr.contains("error:") ||
                                lowerErr.contains("failed to start") ||
                                lowerErr.contains("not signed in") ||
                                lowerErr.contains("unauthorized") ||
                                lowerErr.contains("permission denied") ||
                                lowerErr.contains("no such file") ||
                                lowerErr.contains("sigsegv") ||
                                lowerErr.contains("sigabrt") ||
                                lowerErr.startsWith("e0") ||
                                lowerErr.startsWith("f0")
                        if (errLine.isNotBlank() && !isInfoNotice) {
                            if (accumulatedStderr.isNotEmpty()) accumulatedStderr.append("\n")
                            accumulatedStderr.append(errLine)
                            if (accumulatedStderr.length > 16384) {
                                accumulatedStderr.delete(0, accumulatedStderr.length - 16384)
                            }
                            if (isActionableError && shouldHandleProcessEvent(process, proc, generation, sessionGeneration.get())) {
                                _engineError.value = accumulatedStderr.toString()
                            }
                        }
                    }
                } catch (e: Exception) {
                    logger.logStderr("stderr reader ended: ${e.message}")
                    Log.w(TAG, "stderr reader ended: ${e.message}")
                }
            }
        }
    }

    private suspend fun writeStdinLine(line: String) {
        stdinWriteMutex.withLock {
            val writer = stdinWriter ?: throw IllegalStateException("stdinWriter is null (process not running)")
            writer.write(line)
            writer.write("\n")
            writer.flush()
        }
    }

    /**
     * Submits a user prompt as a stream turn.
     */
    suspend fun sendUserPrompt(prompt: String): Result<Unit> = withContext(Dispatchers.IO) {
        sendPromptMutex.withLock {
            sendUserPromptLocked(prompt)
        }
    }

    private suspend fun sendUserPromptLocked(prompt: String): Result<Unit> {
        if (_isGenerating.value) {
            val busyMsg = "Engine is currently generating a response. Wait for the turn to finish before sending another prompt."
            logger.logProcess("SEND_PROMPT_BUSY", busyMsg)
            addSystemNotice(busyMsg, isError = true)
            return Result.failure(IllegalStateException(busyMsg))
        }

        val trimmedPrompt = prompt.trim()
        if (trimmedPrompt.startsWith("/swarm ")) {
            val targetMatch = Regex("""^/swarm\s+(?:send|kill)\s+"([^"]+)"""").find(trimmedPrompt)
            val targetName = targetMatch?.groupValues?.getOrNull(1)?.trim()
            if (!targetName.isNullOrBlank()) {
                val worker = _swarmSession.value.workers.firstOrNull {
                    it.name.equals(targetName, ignoreCase = true)
                }
                if (worker != null && worker.isSubagent) {
                    val notice = "Worker \"$targetName\" was launched via invoke_subagent and is not a native /swarm roster member."
                    logger.logProcess("SWARM_TARGET_NON_NATIVE", notice)
                    addSystemNotice(notice, isError = true)
                    return Result.failure(IllegalStateException(notice))
                }
            }
        }

        return runCatching {
            ensureSessionStarted().getOrThrow()

            // Append user message to UI state immediately
            val userMsg = ChatMessage.User(content = prompt)
            addMessage(userMsg)

            // Reset turn state
            synchronized(agentAccumulatorLock) {
                flushPendingAgentDeltaLocked()
                resetAgentAccumulatorLocked()
            }
            setGeneratingState(true, "Thinking...")

            // Format verified NDJSON input event:
            // {"event":"user","message":{"content":"..."}}
            val payload = JSONObject().apply {
                put("event", "user")
                put("message", JSONObject().apply {
                    put("content", prompt)
                })
            }

            val jsonString = payload.toString()
            logger.logProcess("SEND_USER_PROMPT", prompt)
            Log.i(TAG, "Sending turn: ${ChatLogger.sanitizeLogText(jsonString)}")
            val turnId = currentVoiceTurnId.incrementAndGet()
            _liveVoiceEvents.tryEmit(LiveVoiceStreamEvent.TurnStarted(turnId))
            turnStartNs.set(System.nanoTime())
            writeStdinLine(jsonString)
        }.onFailure { err ->
            turnStartNs.set(0L)
            logger.logError("SEND_PROMPT", "Failed to submit user prompt: ${err.message}", err)
            setGeneratingState(false, "Failed to send prompt")
        }
    }

    private fun formatQueuedPromptText(
        text: String,
        attachedImagePaths: List<String>,
        attachedAudioPath: String?
    ): String {
        val parts = mutableListOf<String>()
        if (text.isNotBlank()) {
            parts.add(text)
        }
        for (path in attachedImagePaths) {
            if (!text.contains(path)) {
                parts.add("![Attached Image]($path)")
            }
        }
        if (!attachedAudioPath.isNullOrBlank() && !text.contains(attachedAudioPath)) {
            parts.add("[Attached audio: $attachedAudioPath]")
        }
        return parts.joinToString("\n")
    }

    /**
     * Sends a prompt immediately or queues it while the engine is generating.
     * Supports `mode = "queue"` (max 10 items) and `mode = "send-immediately"`.
     */
    fun enqueueOrSendPrompt(
        text: String,
        attachedImagePaths: List<String> = emptyList(),
        attachedAudioPath: String? = null,
        mode: String = "queue"
    ): Boolean {
        val effectivePrompt = formatQueuedPromptText(text, attachedImagePaths, attachedAudioPath)
        if (!_isGenerating.value) {
            scope.launch(Dispatchers.IO) {
                sendUserPrompt(effectivePrompt)
            }
            return true
        }

        if (mode == "send-immediately") {
            scope.launch(Dispatchers.IO) {
                sendPromptMutex.withLock {
                    val startResult = sessionMutex.withLock {
                        val preservedConvId = _conversationId.value
                        stopSessionLocked()
                        if (!preservedConvId.isNullOrBlank()) {
                            AppSettings.getInstance(context).setTargetConversation(preservedConvId)
                            _conversationId.value = preservedConvId
                        }
                        ensureSessionStartedLocked()
                    }
                    if (startResult.isFailure) {
                        val err = startResult.exceptionOrNull()
                        logger.logError("SEND_IMMEDIATE", "Failed to start session for immediate prompt: ${err?.message}", err)
                        addSystemNotice("Failed to start session: ${err?.message ?: "unknown error"}", isError = true)
                        return@withLock
                    }
                    sendUserPromptLocked(effectivePrompt)
                }
            }
            return true
        }

        return synchronized(queuedPromptsLock) {
            if (_queuedPrompts.value.size >= 10) {
                false
            } else {
                val item = QueuedPrompt(
                    id = UUID.randomUUID().toString(),
                    text = text,
                    attachedImagePaths = attachedImagePaths,
                    attachedAudioPath = attachedAudioPath
                )
                _queuedPrompts.value = _queuedPrompts.value + item
                true
            }
        }
    }

    fun cancelQueuedPrompt(id: String) {
        synchronized(queuedPromptsLock) {
            _queuedPrompts.value = _queuedPrompts.value.filterNot { it.id == id }
        }
    }

    fun clearQueuedPrompts() {
        synchronized(queuedPromptsLock) {
            _queuedPrompts.value = emptyList()
        }
    }

    /**
     * Runs a one-shot `--print` prompt against a specific [modelSlug] without mutating [AppSettings.selectedModel].
     */
    suspend fun runOneShotModelPrompt(modelSlug: String, prompt: String): Result<String> = withContext(Dispatchers.IO) {
        sessionMutex.withLock {
            runCatching {
                if (_isGenerating.value) {
                    val busyMsg = "Engine is currently generating a response. Wait for the turn to finish before running a one-shot model prompt."
                    logger.logProcess("ONESHOT_MODEL_BUSY", busyMsg)
                    addSystemNotice(busyMsg, isError = true)
                    throw IllegalStateException(busyMsg)
                }

                addMessage(ChatMessage.User(content = prompt))
                val currentWorkspace = AppSettings.getInstance(context).activeWorkspace.value
                val workingDir = File(currentWorkspace).let {
                    if (it.exists() && it.isDirectory) it else bootstrapper.homeDir
                }
                val pm = com.androidworkspace.runtime.AgyProcessManager(GlibcSymlinkManager(context), bootstrapper)
                val result = pm.runPrintPrompt(
                    prompt = prompt,
                    model = modelSlug,
                    conversationId = _conversationId.value,
                    workingDir = workingDir
                )
                val output = result.stdout.trim().ifBlank { result.stderr.trim() }
                if (result.exitCode == 0 && output.isNotBlank()) {
                    addMessage(
                        ChatMessage.Agent(
                            content = output,
                            isStreaming = false,
                            modelTier = modelSlug
                        )
                    )
                    output
                } else {
                    val errText = output.ifBlank { "One-shot prompt exited with code ${result.exitCode}" }
                    addSystemNotice("⚠️ $errText", isError = true)
                    throw IllegalStateException(errText)
                }
            }.onFailure { err ->
                logger.logError("ONESHOT_MODEL_PROMPT", "Failed one-shot prompt for $modelSlug: ${err.message}", err)
            }
        }
    }

    /**
     * Sends an interactive response (e.g., answering an `ask_question` prompt) to the live
     * stream-json process while a turn is active, or falls back to [sendUserPrompt] otherwise.
     */
    suspend fun sendInteractiveResponse(response: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (_isGenerating.value && process != null && isProcessAlive(process) && stdinWriter != null) {
            runCatching {
                val payload = JSONObject().apply {
                    put("event", "user")
                    put("message", JSONObject().apply {
                        put("content", response)
                    })
                }
                val jsonString = payload.toString()
                logger.logProcess("SEND_INTERACTIVE_RESPONSE", response)
                Log.i(TAG, "Sending interactive response: ${ChatLogger.sanitizeLogText(jsonString)}")
                turnStartNs.compareAndSet(0L, System.nanoTime())
                writeStdinLine(jsonString)
            }.onFailure { err ->
                logger.logError("SEND_INTERACTIVE_RESPONSE", "Failed to send interactive response: ${err.message}", err)
            }
        } else {
            sendUserPrompt(response)
        }
    }

    /**
     * Handles a recorded voice note turn. Preserves the local recording and submits only an
     * explicit text prompt when present; audio-only notes without speech-to-text emit an honest notice.
     */
    suspend fun sendVoicePrompt(audioFile: java.io.File, placeholder: String, userNote: String): Result<Unit> = withContext(Dispatchers.IO) {
        sendPromptMutex.withLock {
            runCatching {
                val userMsgId = UUID.randomUUID().toString()
                val userMsg = ChatMessage.User(id = userMsgId, content = placeholder)
                addMessage(userMsg)

                val prompt = userNote.trim()
                if (prompt.isBlank()) {
                    preservedAudioPaths.add(audioFile.absolutePath)
                    logger.logProcess(
                        "VOICE_AUDIO_ONLY",
                        "Preserved local recording ${audioFile.name} (${audioFile.length()} bytes); live speech recognition or text is required"
                    )
                    addMessage(
                        ChatMessage.SystemNotice(
                            message = "Audio-only voice notes cannot be sent to the engine. Use live speech recognition or add a text prompt; your local recording (${audioFile.name}) was preserved.",
                            isError = true
                        )
                    )
                    setGeneratingState(false, "Ready")
                    return@runCatching
                }

                pendingAudioFiles[userMsgId] = audioFile
                ensureSessionStarted().getOrThrow()

                synchronized(agentAccumulatorLock) {
                    flushPendingAgentDeltaLocked()
                    resetAgentAccumulatorLocked()
                }
                setGeneratingState(true, "Sending prompt...")

                val payload = JSONObject().apply {
                    put("event", "user")
                    put("message", JSONObject().apply {
                        put("content", prompt)
                    })
                }

                val jsonString = payload.toString()
                logger.logProcess("SEND_VOICE_NOTE", "Submitted text prompt with preserved local recording: ${audioFile.name} (${audioFile.length()} bytes)")
                turnStartNs.set(System.nanoTime())
                writeStdinLine(jsonString)
            }.onFailure { err ->
                turnStartNs.set(0L)
                logger.logError("SEND_VOICE", "Failed to submit voice prompt: ${err.message}", err)
                setGeneratingState(false, "Failed to send prompt")
            }
        }
    }

    private fun cleanupPendingAudio(deletePreserved: Boolean = false) {
        val queuedPaths = synchronized(queuedPromptsLock) {
            _queuedPrompts.value.mapNotNull { it.attachedAudioPath }.toSet()
        }
        val protectedPaths = if (deletePreserved) {
            queuedPaths
        } else {
            preservedAudioPaths + queuedPaths
        }
        pendingAudioFiles.values.forEach { file ->
            if (file.absolutePath !in protectedPaths) {
                runCatching { if (file.exists()) file.delete() }
            }
        }
        pendingAudioFiles.clear()
        if (deletePreserved) {
            preservedAudioPaths.clear()
        }
        runCatching {
            context.cacheDir.listFiles { file ->
                file.isFile &&
                    file.name.startsWith("voice_record_") &&
                    file.name.endsWith(".m4a")
            }?.forEach { tempFile ->
                if (tempFile.absolutePath !in protectedPaths) {
                    runCatching { tempFile.delete() }
                }
            }
        }
    }

    private fun parseStreamLine(line: String) {
        try {
            val json = JSONObject(line)
            val event = json.optString("event")

            when (event) {
                "init" -> {
                    val convId = json.optString("conversation_id")
                    if (convId.isNotEmpty()) {
                        _conversationId.value = convId
                        AppSettings.getInstance(context).setTargetConversation(convId)
                    }
                    _statusText.value = "Ready"
                    _engineError.value = null
                    logger.logEvent("init", 0, "Connected session: $convId")
                }

                "step_update" -> {
                    _engineError.value = null
                    val stepObj = json.optJSONObject("step_update") ?: return
                    val stepType = stepObj.optString("step_type")
                    val state = stepObj.optString("state")
                    val stepIndex = stepObj.optInt("step_index", 0)

                    when (stepType) {
                        "user_input" -> {
                            val rawUserContent = stepObj.optString("content", "").trim()
                            val userContent = ConversationManager.cleanUserPrompt(rawUserContent)
                            if (userContent.isNotBlank()) {
                                updateMessages { currentList ->
                                    val list = currentList.toMutableList()
                                    val alreadyExists = list.any {
                                        it is ChatMessage.User && (
                                            it.content.trim() == userContent ||
                                                (it.content.startsWith("[Voice Note") && it.content.contains(userContent))
                                            )
                                    }
                                    if (!alreadyExists) {
                                        logger.logUiState("RESTORE_USER_INPUT", "Step $stepIndex: $userContent")
                                        list.add(ChatMessage.User(content = userContent))
                                    }
                                    list
                                }
                            }
                        }

                        "agent_response" -> {
                            handleAgentResponseStep(stepObj, state)
                        }

                        "tool", "subagent" -> {
                            handleToolStep(stepObj, state, stepIndex)
                        }

                        "error_message" -> {
                            flushPendingAgentDeltaSync()
                            val errorContent = stepObj.optString("content", "").trim().ifEmpty {
                                stepObj.optString("error", "").trim()
                            }
                            if (errorContent.isNotBlank()) {
                                logger.logUiState("STEP_ERROR", "Error step $stepIndex: $errorContent")
                                addMessage(ChatMessage.SystemNotice(message = "⚠️ $errorContent", isError = true))
                                _liveVoiceEvents.tryEmit(
                                    LiveVoiceStreamEvent.ErrorNotice(
                                        turnId = currentVoiceTurnId.get(),
                                        message = errorContent
                                    )
                                )
                            }
                        }
                    }
                }

                "result" -> {
                    flushPendingAgentDeltaSync()
                    val resultObj = json.optJSONObject("result")
                    val status = resultObj?.optString("status") ?: "UNKNOWN"
                    val finalResponse = resultObj?.optString("response")?.trim() ?: ""
                    val errorMsg = resultObj?.optString("error")?.trim() ?: ""
                    val rawDurationSec = resultObj?.optDouble("duration_seconds", 0.0) ?: 0.0
                    val durationSec = resolveTurnDurationSeconds(rawDurationSec, turnStartNs.getAndSet(0L))
                    val usageObj = resultObj?.optJSONObject("usage")
                    val tokenUsage = usageObj?.let {
                        TokenUsage(
                            inputTokens = it.optInt("input_tokens", 0),
                            outputTokens = it.optInt("output_tokens", 0),
                            thinkingTokens = it.optInt("thinking_tokens", 0),
                            totalTokens = it.optInt("total_tokens", 0)
                        )
                    }

                    logger.logEvent("result", 0, "status=$status, responseLen=${finalResponse.length}")

                    if (status == "SUCCESS") {
                        // Clear any transient startup error notices once a turn succeeds
                        updateMessages { currentMsgs ->
                            if (currentMsgs.any { it is ChatMessage.SystemNotice && it.isError }) {
                                currentMsgs.filterNot { it is ChatMessage.SystemNotice && it.isError }
                            } else {
                                currentMsgs
                            }
                        }
                    }

                    if (finalResponse.isNotBlank()) {
                        val turnMessages = scopeMessagesToCurrentTurn(_messages.value)
                        val lastAgent = turnMessages.lastOrNull { it is ChatMessage.Agent } as? ChatMessage.Agent
                        val transcriptFile: File? = _conversationId.value?.takeIf { cid ->
                            cid.isNotBlank() && !cid.contains("..") && !cid.contains("/") && !cid.contains("\\")
                        }?.let { cid ->
                            File(bootstrapper.homeDir, ".gemini/antigravity-cli/brain/$cid/.system_generated/logs/transcript.jsonl")
                        }
                        val diskThinking = if (transcriptFile != null && transcriptFile.exists()) {
                            SubagentTranscriptReader.readSubagentThinkingSync(transcriptFile).ifEmpty { null }
                        } else null
                        val accumulatedThinking = synchronized(agentAccumulatorLock) {
                            currentAgentThinking.toString().trim().ifEmpty { null }
                        }
                        val resolvedThinking = accumulatedThinking ?: diskThinking ?: lastAgent?.thinking

                        if (lastAgent == null) {
                            // Turn had no intermediate agent text (e.g. only tool ran)
                            logger.logUiState("CREATE_AGENT_BUBBLE", "Creating single agent bubble from result.response")
                            updateOrAppendAgentMessage(
                                id = UUID.randomUUID().toString(),
                                content = finalResponse,
                                isStreaming = false,
                                durationSeconds = durationSec,
                                usage = tokenUsage,
                                thinking = resolvedThinking,
                                isThinking = false
                            )
                        } else {
                            // Update existing agent bubble — if there were earlier intermediate narration bubbles before tools,
                            // strip all prior narration prefixes from finalResponse so they are not duplicated!
                            val updatedContent = resolveFinalTurnAgentContent(turnMessages, lastAgent, finalResponse)
                            logger.logUiState("UPDATE_AGENT_BUBBLE", "Updating bubble ${lastAgent.id} with final text (len: ${updatedContent.length})")
                            updateOrAppendAgentMessage(
                                id = lastAgent.id,
                                content = updatedContent,
                                isStreaming = false,
                                durationSeconds = durationSec,
                                usage = tokenUsage,
                                thinking = resolvedThinking,
                                isThinking = false
                            )
                        }
                    } else if (status == "ERROR" || errorMsg.isNotBlank()) {
                        val displayErr = if (errorMsg.isNotBlank()) errorMsg else "Engine returned error status: $status"
                        logger.logUiState("SHOW_ERROR_NOTICE", "Emitting system error notice: $displayErr")
                        val hasUserMessage = _messages.value.any { it is ChatMessage.User }
                        val isInvalidModelError = displayErr.contains("invalid model selection", ignoreCase = true)
                        if (hasUserMessage) {
                            addMessage(ChatMessage.SystemNotice(message = "⚠️ $displayErr", isError = true))
                        }
                        _liveVoiceEvents.tryEmit(
                            LiveVoiceStreamEvent.ErrorNotice(
                                turnId = currentVoiceTurnId.get(),
                                message = displayErr
                            )
                        )
                        if (isInvalidModelError) {
                            val failedModel = _activeModel.value ?: AppSettings.getInstance(context).selectedModel.value
                            if (failedModel.isNotBlank() && autoFallbackRejectedModels.add(failedModel)) {
                                scope.launch(Dispatchers.IO) {
                                    val repo = DynamicModelRepository.getInstance(context)
                                    if (repo.availableModels.value.any { it.id == failedModel } ||
                                        repo.availableModels.value == DynamicModelRepository.STATIC_FALLBACK_MODELS
                                    ) {
                                        repo.refreshModelsAndQuota(forceRefresh = true)
                                    }
                                    val candidates = repo.availableModels.value.filterNot {
                                        it.id == failedModel || it.id in autoFallbackRejectedModels
                                    }
                                    val fallback = DynamicModelRepository.pickPreferredModel(candidates)
                                    val settings = AppSettings.getInstance(context)
                                    if (fallback != null && fallback.id != settings.selectedModel.value) {
                                        settings.setModel(fallback.id)
                                        logger.logSettings("AUTO_FALLBACK_MODEL", "$failedModel -> ${fallback.id}")
                                        addMessage(
                                            ChatMessage.SystemNotice(
                                                message = "Model \"$failedModel\" is not supported by the installed engine; automatically switched to ${fallback.displayName} (${fallback.id}).",
                                                isError = false
                                            )
                                        )
                                        sessionMutex.withLock {
                                            if (_activeModel.value != fallback.id || process == null || !isProcessAlive(process)) {
                                                stopSessionLocked()
                                                ensureSessionStartedLocked()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    recalculateSessionTokenUsage()
                    emitCompletedTurnUsageIfNew()
                    setGeneratingState(false, if (status == "SUCCESS") "Ready" else "Error: $status")
                    _liveVoiceEvents.tryEmit(
                        LiveVoiceStreamEvent.TurnCompleted(
                            turnId = currentVoiceTurnId.get(),
                            finalResponse = finalResponse,
                            isError = status == "ERROR" || errorMsg.isNotBlank()
                        )
                    )

                    // Apply any deferred model/effort/mode/sandbox/alpine/workspace changes that were queued during generation,
                    // then drain the next queued prompt if any.
                    val appSettings = AppSettings.getInstance(context)
                    val currentActiveModel = _activeModel.value
                    val currentActiveEffort = _activeEffort.value
                    val currentActiveMode = _activeExecutionMode.value
                    val needsModelRestart = currentActiveModel != null && appSettings.selectedModel.value != currentActiveModel
                    val needsEffortRestart = currentActiveModel?.let { !modelHasEffort(it) } == true &&
                        currentActiveEffort != null && appSettings.reasoningEffort.value != currentActiveEffort
                    val needsModeRestart = currentActiveMode != null && appSettings.executionMode.value != currentActiveMode
                    val needsSandboxRestart = activeSandbox != null && appSettings.sandboxMode.value != activeSandbox
                    val needsAlpineRestart = activeAlpine != null && appSettings.useAlpineEnvironment.value != activeAlpine
                    val needsWorkspaceRestart = deferredWorkspaceSwitchPending ||
                        (activeWorkspace != null && appSettings.activeWorkspace.value != activeWorkspace)
                    val shouldRestart = deferredRestartPending || needsModelRestart || needsEffortRestart || needsModeRestart || needsSandboxRestart || needsAlpineRestart || needsWorkspaceRestart
                    val hasQueued = _queuedPrompts.value.isNotEmpty()

                    if (shouldRestart || hasQueued) {
                        scope.launch(Dispatchers.IO) {
                            if (shouldRestart) {
                                sessionMutex.withLock {
                                    val wasWorkspaceSwitch = deferredWorkspaceSwitchPending ||
                                        (activeWorkspace != null && appSettings.activeWorkspace.value != activeWorkspace)
                                    deferredRestartPending = false
                                    deferredWorkspaceSwitchPending = false
                                    logger.logProcess("APPLY_DEFERRED_RESTART", "Applying deferred session restart on turn completion (workspaceSwitch=$wasWorkspaceSwitch)")
                                    stopSessionLocked()
                                    if (wasWorkspaceSwitch) {
                                        clearTranscriptStateLocked()
                                        appSettings.setTargetConversation(null)
                                    }
                                    if (!wasWorkspaceSwitch || authManager.hasSavedCredentials(bootstrapper.homeDir)) {
                                        ensureSessionStartedLocked()
                                    }
                                }
                            }
                            val nextQueued = synchronized(queuedPromptsLock) {
                                val current = _queuedPrompts.value
                                if (current.isNotEmpty()) {
                                    val first = current.first()
                                    _queuedPrompts.value = current.drop(1)
                                    first
                                } else {
                                    null
                                }
                            }
                            if (nextQueued != null) {
                                val effectivePrompt = formatQueuedPromptText(
                                    nextQueued.text,
                                    nextQueued.attachedImagePaths,
                                    nextQueued.attachedAudioPath
                                )
                                sendUserPrompt(effectivePrompt)
                            }
                        }
                    }

                    synchronized(agentAccumulatorLock) {
                        resetAgentAccumulatorLocked()
                    }
                }

                else -> {
                    logger.logEvent(event, 0, line.take(150))
                    Log.d(TAG, "Unknown stream event: ${ChatLogger.sanitizeLogText(event)}")
                }
            }
        } catch (e: Exception) {
            logger.logError("STREAM", "Failed to parse NDJSON line: $line", e)
            Log.e(TAG, "Failed to parse NDJSON line: ${ChatLogger.sanitizeLogText(line)}", e)
        }
    }

    private fun handleAgentResponseStep(stepObj: JSONObject, state: String) {
        val delta = stepObj.optString("text_delta")
        val thinkingDelta = stepObj.optString("thinking_delta").ifEmpty {
            stepObj.optString("thought_delta")
        }
        val thinkingText = stepObj.optString("thinking").ifEmpty {
            stepObj.optString("thought")
        }
        val agentName = stepObj.optString("agent_name")
            .ifEmpty { stepObj.optString("sender") }
            .ifEmpty { stepObj.optString("author") }
            .trim()
            .ifEmpty { null }
        val agentRole = stepObj.optString("agent_role")
            .ifEmpty { stepObj.optString("role") }
            .trim()
            .ifEmpty { null }

        if (state == "ACTIVE") {
            val isActivelyThinking = thinkingDelta.isNotEmpty() && delta.isEmpty()
            _statusText.value = if (isActivelyThinking) "Thinking..." else "Generating response..."
            synchronized(agentAccumulatorLock) {
                if (thinkingDelta.isNotEmpty()) {
                    currentAgentThinking.append(thinkingDelta)
                } else if (thinkingText.isNotEmpty() && currentAgentThinking.isEmpty()) {
                    currentAgentThinking.append(thinkingText)
                }
                if (delta.isNotEmpty() || thinkingDelta.isNotEmpty() || currentAgentThinking.isNotEmpty()) {
                    if (delta.isNotEmpty()) {
                        currentAgentContent.append(delta)
                        _liveVoiceEvents.tryEmit(
                            LiveVoiceStreamEvent.TextDelta(
                                turnId = currentVoiceTurnId.get(),
                                delta = delta
                            )
                        )
                    }
                    if (currentAgentMessageId == null) {
                        currentAgentMessageId = UUID.randomUUID().toString()
                    }
                    if (agentName != null) pendingAgentName = agentName
                    if (agentRole != null) pendingAgentRole = agentRole
                    pendingIsThinking = isActivelyThinking
                    hasPendingAgentDelta = true
                    if (pendingDeltaFlushJob?.isActive != true) {
                        pendingDeltaFlushJob = scope.launch {
                            delay(AGENT_DELTA_FLUSH_WINDOW_MS)
                            flushPendingAgentDelta()
                        }
                    }
                }
            }
        } else if (state == "DONE") {
            val rawDurationSec = stepObj.optDouble("duration_seconds", 0.0)
            val durationSec = resolveTurnDurationSeconds(rawDurationSec, turnStartNs.get())
            val usageObj = stepObj.optJSONObject("usage")
            val tokenUsage = usageObj?.let {
                TokenUsage(
                    inputTokens = it.optInt("input_tokens", 0),
                    outputTokens = it.optInt("output_tokens", 0),
                    thinkingTokens = it.optInt("thinking_tokens", 0),
                    totalTokens = it.optInt("total_tokens", 0)
                )
            }
            var shouldRecalculateUsage = false
            synchronized(agentAccumulatorLock) {
                pendingDeltaFlushJob?.cancel()
                pendingDeltaFlushJob = null
                hasPendingAgentDelta = false

                if (thinkingDelta.isNotEmpty()) {
                    currentAgentThinking.append(thinkingDelta)
                } else if (thinkingText.isNotEmpty() && currentAgentThinking.isEmpty()) {
                    currentAgentThinking.append(thinkingText)
                }
                if (delta.isNotEmpty()) {
                    currentAgentContent.append(delta)
                    _liveVoiceEvents.tryEmit(
                        LiveVoiceStreamEvent.TextDelta(
                            turnId = currentVoiceTurnId.get(),
                            delta = delta
                        )
                    )
                }

                val fullText = currentAgentContent.toString()
                val fullThinking = currentAgentThinking.toString().trim().ifEmpty { null }
                if (fullText.isNotBlank() || fullThinking != null) {
                    val msgId = currentAgentMessageId ?: UUID.randomUUID().toString()
                    updateOrAppendAgentMessage(
                        id = msgId,
                        content = if (fullText.isNotBlank()) fullText else "",
                        isStreaming = false,
                        durationSeconds = durationSec,
                        usage = tokenUsage,
                        agentName = agentName ?: pendingAgentName,
                        agentRole = agentRole ?: pendingAgentRole,
                        thinking = fullThinking,
                        isThinking = false
                    )
                    shouldRecalculateUsage = true
                }

                // Reset accumulator for next potential agent step in the turn
                resetAgentAccumulatorLocked()
            }
            if (shouldRecalculateUsage) {
                recalculateSessionTokenUsage()
                emitCompletedTurnUsageIfNew()
            }
        }
    }

    private fun handleToolStep(stepObj: JSONObject, state: String, stepIndex: Int) {
        flushPendingAgentDeltaSync()
        val isExecuting = state == "ACTIVE"
        val toolInfo = stepObj.optJSONObject("tool_info")
        val subagentInfo = stepObj.optJSONObject("subagent_info")
        val subagentsArray = subagentInfo?.optJSONArray("subagents")
        val firstSub = subagentsArray?.optJSONObject(0)

        val toolName = stepObj.optString("tool_name").ifEmpty {
            toolInfo?.optString("name") ?: if (subagentInfo != null) "invoke_subagent" else ""
        }
        if (isExecuting && toolName.isNotBlank()) {
            _liveVoiceEvents.tryEmit(
                LiveVoiceStreamEvent.ToolStarted(
                    turnId = currentVoiceTurnId.get(),
                    toolName = toolName
                )
            )
        }
        val rawParams = toolInfo?.opt("parameters") ?: stepObj.opt("parameters")
        var params = when (rawParams) {
            is JSONObject -> rawParams.toString(2)
            is org.json.JSONArray -> rawParams.toString(2)
            is String -> rawParams
            null -> ""
            else -> rawParams.toString()
        }

        // When subagent_info is returned (especially on DONE state), enrich parametersJson
        if (firstSub != null) {
            val subRole = firstSub.optString("role")
            val subType = firstSub.optString("type_name")
            val subPrompt = firstSub.optString("initial_prompt")
            val subConvId = firstSub.optString("conversation_id")
            val subLogUri = firstSub.optString("log_uri")

            val enrichedJson = try {
                if (params.isNotBlank()) JSONObject(params) else JSONObject()
            } catch (_: Exception) {
                JSONObject()
            }
            if (!enrichedJson.has("Role") && subRole.isNotBlank()) enrichedJson.put("Role", subRole)
            if (!enrichedJson.has("TypeName") && subType.isNotBlank()) enrichedJson.put("TypeName", subType)
            if (!enrichedJson.has("Prompt") && subPrompt.isNotBlank()) enrichedJson.put("Prompt", subPrompt)
            if (subConvId.isNotBlank()) enrichedJson.put("conversation_id", subConvId)
            if (subLogUri.isNotBlank()) enrichedJson.put("log_uri", subLogUri)
            params = enrichedJson.toString(2)
        }

        // Register or update ALL subagents in subagentsArray into SwarmSession
        if (subagentsArray != null && subagentsArray.length() > 0) {
            updateSwarmSession { current ->
                val updatedWorkers = current.workers.toMutableList()
                for (i in 0 until subagentsArray.length()) {
                    val subObj = subagentsArray.optJSONObject(i) ?: continue
                    val subRole = subObj.optString("role")
                    val subType = subObj.optString("type_name")
                    val subPrompt = subObj.optString("initial_prompt").ifEmpty { subObj.optString("prompt") }
                    val subConvId = subObj.optString("conversation_id")
                    val subModel = subObj.optString("model")
                    val subLogUri = subObj.optString("log_uri").ifEmpty { firstSub?.optString("log_uri") ?: "" }
                    val subStateStr = subObj.optString("state").ifEmpty { subObj.optString("status") }.uppercase()

                    val baseKey = if (subRole.isNotBlank()) subRole else if (subType.isNotBlank()) subType else if (subConvId.isNotBlank()) subConvId else "worker-${i + 1}"
                    val workerState = when (subStateStr) {
                        "ACTIVE", "WORKING", "RUNNING" -> com.androidworkspace.model.SwarmWorkerState.WORKING
                        "DONE", "COMPLETED", "SUCCESS" -> com.androidworkspace.model.SwarmWorkerState.COMPLETED
                        "WAITING" -> com.androidworkspace.model.SwarmWorkerState.WAITING
                        "FAILED", "ERROR" -> com.androidworkspace.model.SwarmWorkerState.FAILED
                        "STOPPED" -> com.androidworkspace.model.SwarmWorkerState.STOPPED
                        "KILLED", "CANCELLED" -> com.androidworkspace.model.SwarmWorkerState.KILLED
                        else -> com.androidworkspace.model.SwarmWorkerState.WORKING
                    }

                    var existingIndex = if (subConvId.isNotBlank()) {
                        updatedWorkers.indexOfFirst {
                            it.name == subConvId || it.logUri?.contains(subConvId) == true
                        }
                    } else -1

                    var resolvedKey = baseKey
                    if (existingIndex < 0) {
                        val nameMatchIdx = updatedWorkers.indexOfFirst { it.name.equals(baseKey, ignoreCase = true) }
                        if (nameMatchIdx >= 0) {
                            val existingUri = updatedWorkers[nameMatchIdx].logUri
                            val belongsToOtherConv = subConvId.isNotBlank() &&
                                !existingUri.isNullOrBlank() &&
                                !existingUri.contains(subConvId)
                            if (belongsToOtherConv) {
                                resolvedKey = "$baseKey-${subConvId.take(6)}"
                            } else {
                                existingIndex = nameMatchIdx
                            }
                        }
                    }

                    val existing = if (existingIndex >= 0) updatedWorkers[existingIndex] else null
                    val worker = (existing ?: com.androidworkspace.model.SwarmWorker(name = resolvedKey)).copy(
                        role = subRole.ifBlank { existing?.role ?: "" },
                        brief = subPrompt.ifBlank { existing?.brief ?: "" },
                        currentTask = subPrompt.take(120).trim().ifBlank { existing?.currentTask ?: "" },
                        model = subModel.ifBlank { existing?.model ?: "" },
                        state = workerState,
                        logUri = subLogUri.ifBlank { existing?.logUri },
                        isSubagent = true,
                        lastUpdated = System.currentTimeMillis()
                    )
                    if (existingIndex >= 0) {
                        updatedWorkers[existingIndex] = worker
                    } else {
                        updatedWorkers.add(worker)
                    }
                }
                current.copy(
                    workers = updatedWorkers,
                    isActive = updatedWorkers.any { it.state == com.androidworkspace.model.SwarmWorkerState.WORKING }
                )
            }
            ensureSwarmWatcherStarted()
        }

        var output = toolInfo?.optString("output")?.ifEmpty {
            stepObj.optString("output")
        } ?: stepObj.optString("output", "")

        if (output.isBlank() && firstSub != null) {
            val convId = firstSub.optString("conversation_id")
            val logUri = firstSub.optString("log_uri")
            if (convId.isNotBlank() || logUri.isNotBlank()) {
                output = "Subagent spawned: convId=$convId\nLogs: $logUri"
            }
        }

        val duration = if (stepObj.has("duration_seconds")) {
            stepObj.optDouble("duration_seconds", 0.0)
        } else {
            toolInfo?.optDouble("duration_seconds", 0.0) ?: 0.0
        }

        _statusText.value = if (isExecuting) "Running tool: $toolName" else "Tool completed"

        // Error detection checking both stepObj and toolInfo
        val status = stepObj.optString("status").ifEmpty { toolInfo?.optString("status") ?: "" }
        val actionType = ActionResolver.resolveActionType(toolName)
        val statusUpper = status.uppercase()
        val isStatusError = statusUpper in setOf("ERROR", "FAILED", "FAILURE")
        val isErrorFlag = stepObj.optBoolean("is_error", false) || toolInfo?.optBoolean("is_error", false) == true

        // Command-specific failures (non-zero exit codes, command not found, shell exit status)
        val isCommandError = actionType == com.androidworkspace.model.ToolActionType.COMMAND && (
            stepObj.optInt("exit_code", 0) != 0 ||
            toolInfo?.optInt("exit_code", 0) != 0 ||
            (output.contains("Command exited with code") && !output.contains("Command exited with code 0")) ||
            output.contains("exit status ") ||
            output.contains("command not found")
        )

        // General explicit error output (subagent delegations output log/conv IDs and are never string-based errors)
        val hasExplicitErrorString = when (actionType) {
            com.androidworkspace.model.ToolActionType.SUBAGENT -> false
            else -> output.startsWith("Error:") ||
                    output.startsWith("Exception:") ||
                    output.contains("Encountered error in tool execution:")
        }

        val isExplicitError = isStatusError || isErrorFlag || isCommandError || hasExplicitErrorString ||
                (stepObj.optString("error", "").isNotBlank() && actionType != com.androidworkspace.model.ToolActionType.SUBAGENT)

        updateMessages { currentList ->
            val list = currentList.toMutableList()
            // Scope stepIndex matching to the active turn (messages after the last user turn)
            val lastUserIndex = list.indexOfLast { it is ChatMessage.User }
            val searchStart = if (lastUserIndex >= 0) lastUserIndex else 0

            val existingIndex = if (stepIndex > 0) {
                list.indices.find { i ->
                    i >= searchStart && list[i] is ChatMessage.Tool &&
                            (list[i] as ChatMessage.Tool).toolCall.stepIndex == stepIndex
                } ?: -1
            } else {
                list.indices.findLast { i ->
                    i >= searchStart && list[i] is ChatMessage.Tool &&
                            ((list[i] as ChatMessage.Tool).toolCall.isExecuting ||
                             (list[i] as ChatMessage.Tool).toolCall.toolName == toolName)
                } ?: -1
            }

            if (existingIndex >= 0) {
                val existingMsg = list[existingIndex] as ChatMessage.Tool
                val existingTool = existingMsg.toolCall
                val resolvedDuration = if (duration > 0.0) duration else existingTool.durationSeconds

                // On completion (state == "DONE"), the final step payload is authoritative.
                // Do not retain transient active errors if the tool cleanly completed.
                val finalIsError = if (state == "DONE") {
                    isExplicitError
                } else {
                    isExplicitError || existingTool.isError
                }

                val updatedToolCall = existingTool.copy(
                    stepIndex = if (stepIndex > 0) stepIndex else existingTool.stepIndex,
                    toolName = if (toolName.isNotBlank()) toolName else existingTool.toolName,
                    parametersJson = if (params.isNotBlank()) params else existingTool.parametersJson,
                    output = if (output.isNotBlank()) output else existingTool.output,
                    isExecuting = isExecuting,
                    durationSeconds = resolvedDuration,
                    isError = finalIsError
                )

                list[existingIndex] = existingMsg.copy(
                    toolCall = updatedToolCall
                )
            } else {
                val effectiveStepIndex = if (stepIndex > 0) {
                    stepIndex
                } else {
                    val maxExistingStep = list.filterIsInstance<ChatMessage.Tool>()
                        .maxOfOrNull { it.toolCall.stepIndex } ?: 0
                    maxExistingStep + 1
                }

                val toolCall = ToolCall(
                    stepIndex = effectiveStepIndex,
                    toolName = toolName,
                    parametersJson = params,
                    output = output,
                    isExecuting = isExecuting,
                    durationSeconds = duration,
                    isError = isExplicitError
                )
                list.add(ChatMessage.Tool(toolCall = toolCall))
            }
            list
        }
        val cleanToolName = toolName.removePrefix("default_api:").removePrefix("tools:").lowercase()
        if (cleanToolName == "update_steps") {
            val parsedSteps = parseChecklistSteps(params)
            if (parsedSteps.isNotEmpty()) {
                _liveSteps.value = parsedSteps
            }
        } else if (cleanToolName == "write_file" || cleanToolName == "create_file") {
            val stepId = stepObj.optString("id").ifBlank {
                if (stepIndex > 0) "step-$stepIndex" else UUID.randomUUID().toString()
            }
            val parsedArtifact = parseArtifactFromWriteFile(params, id = stepId)
            if (parsedArtifact != null) {
                _artifacts.update { current ->
                    val list = current.toMutableList()
                    val existingIdx = list.indexOfFirst { it.path == parsedArtifact.path }
                    if (existingIdx >= 0) {
                        val existing = list[existingIdx]
                        val changed = existing.content != parsedArtifact.content ||
                            existing.requestFeedback != parsedArtifact.requestFeedback
                        list[existingIdx] = parsedArtifact.copy(
                            id = existing.id,
                            isReviewed = if (changed) false else existing.isReviewed
                        )
                    } else {
                        list.add(parsedArtifact)
                    }
                    list
                }
            }
        }
        if (subagentsArray == null || subagentsArray.length() == 0) {
            updateSwarmFromTool(toolName, params, output, isExecuting)
        }
    }

    private fun updateSwarmFromTool(toolName: String, params: String, output: String, isExecuting: Boolean) {
        val cleanName = toolName.removePrefix("default_api:").removePrefix("tools:").lowercase()
        if (cleanName != "swarm" && cleanName != "invoke_subagent" && cleanName != "define_subagent" &&
            cleanName != "manage_subagents" && cleanName != "post_message" && cleanName != "send_message" &&
            cleanName != "run_workflow") return

        try {
            val json = if (params.isNotBlank()) JSONObject(params) else JSONObject()
            var shouldStartWatcher = false

            when (cleanName) {
                "swarm" -> {
                    val action = json.optString("action").lowercase()
                    when (action) {
                        "title" -> {
                            val title = json.optString("title")
                            if (title.isNotBlank()) {
                                updateSwarmSession { current ->
                                    current.copy(
                                        title = title,
                                        isActive = current.isActive || current.workers.any { it.state == com.androidworkspace.model.SwarmWorkerState.WORKING }
                                    )
                                }
                                shouldStartWatcher = true
                            }
                        }
                        "add" -> {
                            val baseName = json.optString("name")
                            val brief = json.optString("brief")
                            val model = json.optString("model")
                            val ws = json.optString("workspace", "inherit")
                            val n = json.optInt("n", 1)
                            val tasks = json.optJSONArray("tasks")

                            if (baseName.isNotBlank()) {
                                val newWorkers = mutableListOf<com.androidworkspace.model.SwarmWorker>()
                                if (tasks != null && tasks.length() > 0) {
                                    for (k in 0 until tasks.length()) {
                                        val workerName = "$baseName-${k + 1}"
                                        val taskBrief = tasks.optString(k).ifEmpty { brief }
                                        newWorkers.add(
                                            com.androidworkspace.model.SwarmWorker(
                                                name = workerName,
                                                brief = taskBrief,
                                                currentTask = taskBrief.take(120).trim(),
                                                model = model,
                                                workspaceMode = ws,
                                                state = com.androidworkspace.model.SwarmWorkerState.WORKING,
                                                isSubagent = false,
                                                lastUpdated = System.currentTimeMillis()
                                            )
                                        )
                                    }
                                } else if (n > 1) {
                                    for (k in 1..n) {
                                        val workerName = "$baseName-$k"
                                        newWorkers.add(
                                            com.androidworkspace.model.SwarmWorker(
                                                name = workerName,
                                                brief = brief,
                                                currentTask = brief.take(120).trim(),
                                                model = model,
                                                workspaceMode = ws,
                                                state = com.androidworkspace.model.SwarmWorkerState.WORKING,
                                                isSubagent = false,
                                                lastUpdated = System.currentTimeMillis()
                                            )
                                        )
                                    }
                                } else {
                                    newWorkers.add(
                                        com.androidworkspace.model.SwarmWorker(
                                            name = baseName,
                                            brief = brief,
                                            currentTask = brief.take(120).trim(),
                                            model = model,
                                            workspaceMode = ws,
                                            state = com.androidworkspace.model.SwarmWorkerState.WORKING,
                                            isSubagent = false,
                                            lastUpdated = System.currentTimeMillis()
                                        )
                                    )
                                }

                                val namesToAdd = newWorkers.map { it.name.lowercase() }.toSet()
                                updateSwarmSession { current ->
                                    val updatedWorkers = current.workers.filterNot {
                                        namesToAdd.contains(it.name.lowercase())
                                    } + newWorkers
                                    current.copy(workers = updatedWorkers, isActive = true)
                                }
                                shouldStartWatcher = true
                            }
                        }
                        "kill" -> {
                            val name = json.optString("name")
                            if (name.isNotBlank()) {
                                updateSwarmSession { current ->
                                    val updatedWorkers = current.workers.map {
                                        if (name.equals("all", ignoreCase = true) || it.name.equals(name, ignoreCase = true)) {
                                            it.copy(
                                                state = com.androidworkspace.model.SwarmWorkerState.KILLED,
                                                lastUpdated = System.currentTimeMillis()
                                            )
                                        } else it
                                    }
                                    current.copy(
                                        workers = updatedWorkers,
                                        isActive = updatedWorkers.any { it.state == com.androidworkspace.model.SwarmWorkerState.WORKING }
                                    )
                                }
                            }
                        }
                    }
                }
                "invoke_subagent" -> {
                    val typeName = json.optString("TypeName").ifEmpty { json.optString("name") }
                    val role = json.optString("Role").ifEmpty { json.optString("role") }
                    val prompt = json.optString("Prompt").ifEmpty { json.optString("initial_prompt") }
                    val model = json.optString("Model")
                    val workerKey = if (role.isNotBlank()) role else if (typeName.isNotBlank()) typeName else "worker"
                    if (workerKey.isNotBlank()) {
                        updateSwarmSession { current ->
                            val existing = current.workers.firstOrNull { it.name.equals(workerKey, ignoreCase = true) }
                            val worker = (existing ?: com.androidworkspace.model.SwarmWorker(name = workerKey)).copy(
                                role = role.ifBlank { existing?.role ?: "" },
                                brief = prompt.ifBlank { existing?.brief ?: "" },
                                currentTask = prompt.take(120).trim().ifBlank { existing?.currentTask ?: "" },
                                model = model.ifBlank { existing?.model ?: "" },
                                state = com.androidworkspace.model.SwarmWorkerState.WORKING,
                                isSubagent = true,
                                lastUpdated = System.currentTimeMillis()
                            )
                            val updatedWorkers = current.workers.filterNot { it.name.equals(workerKey, ignoreCase = true) } + worker
                            current.copy(workers = updatedWorkers, isActive = true)
                        }
                        shouldStartWatcher = true
                    }
                }
                "define_subagent" -> {
                    val name = json.optString("Name").ifEmpty { json.optString("name") }
                    val role = json.optString("Role").ifEmpty { json.optString("role") }
                    val desc = json.optString("Description").ifEmpty { json.optString("description") }
                    val workerKey = if (role.isNotBlank()) role else if (name.isNotBlank()) name else "subagent"
                    if (workerKey.isNotBlank()) {
                        updateSwarmSession { current ->
                            val existing = current.workers.firstOrNull { it.name.equals(workerKey, ignoreCase = true) }
                            val preservedState = if (existing != null && existing.state == com.androidworkspace.model.SwarmWorkerState.WORKING) {
                                existing.state
                            } else {
                                existing?.state ?: com.androidworkspace.model.SwarmWorkerState.WAITING
                            }
                            val worker = (existing ?: com.androidworkspace.model.SwarmWorker(name = workerKey)).copy(
                                role = role.ifBlank { existing?.role ?: "" },
                                brief = desc.ifBlank { existing?.brief ?: "" },
                                state = preservedState,
                                isSubagent = true,
                                lastUpdated = System.currentTimeMillis()
                            )
                            val updatedWorkers = current.workers.filterNot { it.name.equals(workerKey, ignoreCase = true) } + worker
                            current.copy(workers = updatedWorkers, isActive = current.isActive)
                        }
                    }
                }
                "manage_subagents" -> {
                    val action = json.optString("Action").lowercase().ifEmpty { json.optString("action").lowercase() }
                    when (action) {
                        "kill_all" -> {
                            updateSwarmSession { current ->
                                val updatedWorkers = current.workers.map {
                                    it.copy(
                                        state = com.androidworkspace.model.SwarmWorkerState.KILLED,
                                        lastUpdated = System.currentTimeMillis()
                                    )
                                }
                                current.copy(workers = updatedWorkers, isActive = false)
                            }
                        }
                        "kill" -> {
                            val convIds = json.optJSONArray("ConversationIds")
                            val idsToKill = mutableSetOf<String>()
                            if (convIds != null) {
                                for (i in 0 until convIds.length()) {
                                    val id = convIds.optString(i).trim()
                                    if (id.isNotBlank()) idsToKill.add(id)
                                }
                            }
                            val nameToKill = json.optString("name").trim()
                            updateSwarmSession { current ->
                                val updatedWorkers = current.workers.map { worker ->
                                    val matches = (nameToKill.isNotBlank() && worker.name.equals(nameToKill, ignoreCase = true)) ||
                                        idsToKill.any { id ->
                                            worker.name.equals(id, ignoreCase = true) ||
                                                worker.role.equals(id, ignoreCase = true) ||
                                                worker.logUri?.contains(id) == true
                                        }
                                    if (matches) {
                                        worker.copy(
                                            state = com.androidworkspace.model.SwarmWorkerState.KILLED,
                                            lastUpdated = System.currentTimeMillis()
                                        )
                                    } else worker
                                }
                                current.copy(
                                    workers = updatedWorkers,
                                    isActive = updatedWorkers.any { it.state == com.androidworkspace.model.SwarmWorkerState.WORKING }
                                )
                            }
                        }
                    }
                }
                "post_message" -> {
                    val text = json.optString("text")
                    if (text.isNotBlank()) {
                        val mention = Regex("""@([a-zA-Z0-9_-]+)""").find(text)?.groupValues?.get(1)
                        updateSwarmSession { current ->
                            val nextSeq = (current.board.maxOfOrNull { it.seq } ?: 0) + 1
                            val post = com.androidworkspace.model.SwarmBoardMessage(
                                seq = nextSeq,
                                sender = "coordinator",
                                text = text,
                                targetMention = mention
                            )
                            current.copy(
                                board = current.board + post,
                                isActive = isExecuting || current.workers.any { it.state == com.androidworkspace.model.SwarmWorkerState.WORKING }
                            )
                        }
                        shouldStartWatcher = true
                    }
                }
                "send_message" -> {
                    val recipient = json.optString("Recipient").ifEmpty { json.optString("recipient") }
                    val messageText = json.optString("Message").ifEmpty { json.optString("message") }
                    if (messageText.isNotBlank()) {
                        updateSwarmSession { current ->
                            val nextSeq = (current.board.maxOfOrNull { it.seq } ?: 0) + 1
                            val post = com.androidworkspace.model.SwarmBoardMessage(
                                seq = nextSeq,
                                sender = "coordinator",
                                text = messageText,
                                targetMention = recipient.ifEmpty { null }
                            )
                            var updatedWorkers = current.workers
                            if (recipient.isNotBlank()) {
                                val cleanRecipient = recipient.removePrefix("@")
                                val exists = current.workers.any { it.name.equals(cleanRecipient, ignoreCase = true) }
                                if (exists) {
                                    updatedWorkers = current.workers.map {
                                        if (it.name.equals(cleanRecipient, ignoreCase = true)) {
                                            it.copy(
                                                state = com.androidworkspace.model.SwarmWorkerState.WORKING,
                                                currentTask = messageText.take(120).trim(),
                                                lastUpdated = System.currentTimeMillis()
                                            )
                                        } else it
                                    }
                                } else {
                                    val newWorker = com.androidworkspace.model.SwarmWorker(
                                        name = cleanRecipient,
                                        role = cleanRecipient,
                                        brief = "Direct task assignment",
                                        currentTask = messageText.take(120).trim(),
                                        state = com.androidworkspace.model.SwarmWorkerState.WORKING,
                                        lastUpdated = System.currentTimeMillis()
                                    )
                                    updatedWorkers = current.workers + newWorker
                                }
                            }
                            current.copy(
                                board = current.board + post,
                                workers = updatedWorkers,
                                isActive = updatedWorkers.any { it.state == com.androidworkspace.model.SwarmWorkerState.WORKING }
                            )
                        }
                        shouldStartWatcher = true
                    }
                }
                "run_workflow" -> {
                    val desc = json.optString("Description").ifEmpty { "Dynamic Workflow Pipeline" }
                    updateSwarmSession { current ->
                        current.copy(
                            title = desc,
                            goalLine = "Dynamic agent workflow orchestration",
                            isActive = isExecuting || current.workers.any { it.state == com.androidworkspace.model.SwarmWorkerState.WORKING }
                        )
                    }
                    shouldStartWatcher = true
                }
            }
            if (shouldStartWatcher) {
                ensureSwarmWatcherStarted()
            }
        } catch (_: Exception) {}
    }

    private fun discoverTeamworkAgentsFromContent(content: String) {
        if (!content.contains("Team", ignoreCase = true) &&
            !content.contains("Swarm", ignoreCase = true) &&
            !content.contains("Agent", ignoreCase = true) &&
            !content.contains("Roster", ignoreCase = true) &&
            !content.contains("Composition", ignoreCase = true)) {
            return
        }
        val mentionRegex = Regex("""(?:^|[\s*•\d.-]+)@([A-Za-z0-9_-]{2,30})(?:\s*[:—–-]\s*([^\n\r]+))?""")
        val matches = mentionRegex.findAll(content).toList()
        if (matches.isEmpty()) return

        var addedOrUpdated = false
        updateSwarmSession { current ->
            val updatedWorkers = current.workers.toMutableList()
            var changed = false

            for (m in matches) {
                val name = m.groupValues[1]
                val brief = m.groupValues.getOrNull(2)?.trim().orEmpty()
                if (name.lowercase() in ignoredMentionTokens) continue

                val existingIndex = updatedWorkers.indexOfFirst { it.name.equals(name, ignoreCase = true) }
                if (existingIndex < 0) {
                    updatedWorkers.add(
                        com.androidworkspace.model.SwarmWorker(
                            name = name,
                            role = name,
                            brief = brief,
                            state = com.androidworkspace.model.SwarmWorkerState.WAITING
                        )
                    )
                    changed = true
                } else if (brief.isNotBlank() && updatedWorkers[existingIndex].brief.isBlank()) {
                    updatedWorkers[existingIndex] = updatedWorkers[existingIndex].copy(brief = brief)
                    changed = true
                }
            }

            if (changed) {
                addedOrUpdated = true
                current.copy(
                    workers = updatedWorkers,
                    isActive = updatedWorkers.any { it.state == com.androidworkspace.model.SwarmWorkerState.WORKING }
                )
            } else {
                current
            }
        }

        if (addedOrUpdated) {
            ensureSwarmWatcherStarted()
        }
    }

    private fun ensureSwarmWatcherStarted() {
        if (swarmWatcherJob?.isActive == true) return
        val watcherGeneration = synchronized(swarmSessionLock) { swarmSessionGeneration }
        swarmWatcherJob = scope.launch(Dispatchers.IO) {
            val bootstrapper = EnvironmentBootstrapper(context)
            val transcriptCache = mutableMapOf<String, SubagentTranscriptReader.CachedTranscript>()
            while (isActive) {
                kotlinx.coroutines.delay(2000L)
                if (synchronized(swarmSessionLock) { swarmSessionGeneration != watcherGeneration }) {
                    break
                }
                val current = _swarmSession.value
                val convId = _conversationId.value
                val isSessionLive = process?.let { isProcessAlive(it) } == true || _isGenerating.value

                val nativeSnapshot = SubagentTranscriptReader.readNativeSwarmSnapshotCached(
                    homeDir = bootstrapper.homeDir,
                    conversationId = convId,
                    allowActiveFromDisk = isSessionLive,
                    transcriptCache = transcriptCache
                )

                val candidateWorkers = buildList {
                    addAll(current.workers)
                    nativeSnapshot?.workers?.forEach { nativeWorker ->
                        if (none { it.name.equals(nativeWorker.name, ignoreCase = true) }) {
                            add(nativeWorker)
                        }
                    }
                }

                if (candidateWorkers.isEmpty() && (nativeSnapshot?.board.isNullOrEmpty()) && current.board.isEmpty()) {
                    if (!isSessionLive) break
                    continue
                }

                val transcriptResults = mutableMapOf<String, Triple<String, Pair<com.androidworkspace.model.SwarmWorkerState, String>?, Long?>>()
                val rawBoardMessages = mutableListOf<com.androidworkspace.model.SwarmBoardMessage>()
                for (worker in candidateWorkers) {
                    val nativeMatch = nativeSnapshot?.workers?.firstOrNull { it.name.equals(worker.name, ignoreCase = true) }
                    val resolvedUri = worker.logUri?.takeIf { it.isNotBlank() } ?: nativeMatch?.logUri
                    val workerName = worker.name

                    val transcriptFile = SubagentTranscriptReader.resolveTranscriptFile(resolvedUri, bootstrapper.homeDir)
                    if (transcriptFile != null && transcriptFile.exists()) {
                        val inspection = SubagentTranscriptReader.inspectTranscript(transcriptFile, transcriptCache)
                        val mtime = transcriptFile.lastModified().takeIf { it > 0L }
                        transcriptResults[workerName.lowercase()] = Triple(inspection.thinking, inspection.completion, mtime)
                        rawBoardMessages.addAll(
                            SubagentTranscriptReader.entriesToBoardMessages(workerName, inspection.entries)
                        )
                    }
                }

                val transcriptBoardMessages = rawBoardMessages
                    .sortedWith(compareBy<com.androidworkspace.model.SwarmBoardMessage>({ it.timestamp }, { it.sender }))
                    .mapIndexed { index, msg -> msg.copy(seq = index + 1) }

                var shouldStopPolling = false
                synchronized(swarmSessionLock) {
                    if (swarmSessionGeneration != watcherGeneration) {
                        shouldStopPolling = true
                        return@synchronized
                    }
                    val latest = _swarmSession.value
                    val updatedWorkers = latest.workers.toMutableList()

                    for (i in updatedWorkers.indices) {
                        val worker = updatedWorkers[i]
                        val nativeMatch = nativeSnapshot?.workers?.firstOrNull { it.name.equals(worker.name, ignoreCase = true) }
                        val resolvedUri = worker.logUri?.takeIf { it.isNotBlank() } ?: nativeMatch?.logUri
                        val tResult = transcriptResults[worker.name.lowercase()]
                        val isManuallyTerminated = worker.state == com.androidworkspace.model.SwarmWorkerState.KILLED ||
                            worker.state == com.androidworkspace.model.SwarmWorkerState.STOPPED

                        var newState = worker.state
                        var newCurrentTask = worker.currentTask
                        var newThinking = worker.thinking
                        var newLastUpdated = worker.lastUpdated

                        if (nativeMatch != null && !isManuallyTerminated) {
                            if (nativeMatch.state == com.androidworkspace.model.SwarmWorkerState.KILLED ||
                                nativeMatch.state == com.androidworkspace.model.SwarmWorkerState.FAILED ||
                                nativeMatch.state == com.androidworkspace.model.SwarmWorkerState.COMPLETED ||
                                nativeMatch.state == com.androidworkspace.model.SwarmWorkerState.WAITING
                            ) {
                                newState = nativeMatch.state
                            }
                            if (newCurrentTask.isBlank() && nativeMatch.currentTask.isNotBlank()) {
                                newCurrentTask = nativeMatch.currentTask
                            }
                            if (nativeMatch.thinking.isNotBlank()) {
                                newThinking = nativeMatch.thinking
                            }
                        }

                        if (tResult != null) {
                            val (thinking, completion, mtime) = tResult
                            if (thinking.isNotBlank()) {
                                newThinking = thinking
                            }
                            if (!isManuallyTerminated && completion != null) {
                                newState = completion.first
                                if (worker.state == com.androidworkspace.model.SwarmWorkerState.WORKING || newCurrentTask.isBlank()) {
                                    newCurrentTask = completion.second
                                }
                            }
                            if (mtime != null && mtime > newLastUpdated && !isManuallyTerminated) {
                                newLastUpdated = mtime
                            }
                        }

                        updatedWorkers[i] = worker.copy(
                            role = worker.role.ifBlank { nativeMatch?.role ?: "" },
                            brief = worker.brief.ifBlank { nativeMatch?.brief ?: "" },
                            model = worker.model.ifBlank { nativeMatch?.model ?: "" },
                            workspaceMode = if (worker.workspaceMode == "inherit" && nativeMatch != null) nativeMatch.workspaceMode else worker.workspaceMode,
                            logUri = resolvedUri ?: worker.logUri,
                            isSubagent = if (nativeMatch != null) false else worker.isSubagent,
                            thinking = newThinking,
                            state = newState,
                            currentTask = newCurrentTask,
                            lastUpdated = newLastUpdated
                        )
                    }

                    nativeSnapshot?.workers?.forEach { nativeWorker ->
                        if (updatedWorkers.none { it.name.equals(nativeWorker.name, ignoreCase = true) }) {
                            updatedWorkers.add(nativeWorker)
                        }
                    }

                    val nativeBoard = nativeSnapshot?.board.orEmpty()
                    val nativeCoordinatorKeys = nativeBoard
                        .filter { it.sender.equals("coordinator", ignoreCase = true) }
                        .map { it.text.trim() }
                        .toSet()
                    val coordinatorPosts = latest.board.filter {
                        it.sender.equals("coordinator", ignoreCase = true) &&
                            it.text.trim() !in nativeCoordinatorKeys
                    }

                    val combinedBoardRaw = coordinatorPosts + nativeBoard + transcriptBoardMessages
                    val dedupedBoard = mutableListOf<com.androidworkspace.model.SwarmBoardMessage>()
                    val seenKeys = mutableSetOf<Triple<String, String, Boolean>>()
                    for (post in combinedBoardRaw.sortedWith(
                        compareBy<com.androidworkspace.model.SwarmBoardMessage>({ it.timestamp }, { it.seq }, { it.sender })
                    )) {
                        val key = Triple(post.sender.lowercase(), post.text.trim(), post.isThinking)
                        if (seenKeys.add(key)) {
                            dedupedBoard.add(post.copy(seq = dedupedBoard.size + 1))
                        }
                    }

                    val nextTitle = latest.title.ifBlank { nativeSnapshot?.title.orEmpty() }
                    val nextGoalLine = latest.goalLine.ifBlank { nativeSnapshot?.goalLine.orEmpty() }
                    val nextIsActive = updatedWorkers.any { it.state == com.androidworkspace.model.SwarmWorkerState.WORKING }

                    if (updatedWorkers != latest.workers ||
                        dedupedBoard != latest.board ||
                        nextTitle != latest.title ||
                        nextGoalLine != latest.goalLine ||
                        nextIsActive != latest.isActive
                    ) {
                        _swarmSession.value = latest.copy(
                            title = nextTitle,
                            goalLine = nextGoalLine,
                            workers = updatedWorkers,
                            board = dedupedBoard,
                            isActive = nextIsActive
                        )
                    }

                    if (!isSessionLive && !nextIsActive) {
                        shouldStopPolling = true
                    }
                }
                if (shouldStopPolling) break
            }
        }
    }

    private fun reconcileSwarmProgressFromAgentText(content: String) {
        if (content.isBlank()) return
        updateSwarmSession { current ->
            if (current.workers.isEmpty()) return@updateSwarmSession current
            var changed = false
            val updatedWorkers = current.workers.map { worker ->
                if (worker.state == com.androidworkspace.model.SwarmWorkerState.WORKING) {
                    val nameRegex = Regex("""(?i)\b(?:agent\s+)?${Regex.escape(worker.name)}\b[^.\n]{0,80}?\b(completed|finished|succeeded|done)\b""")
                    val match = nameRegex.find(content)
                    if (match != null && !negatedCompletionRegex.containsMatchIn(match.value)) {
                        changed = true
                        worker.copy(
                            state = com.androidworkspace.model.SwarmWorkerState.COMPLETED,
                            lastUpdated = System.currentTimeMillis()
                        )
                    } else worker
                } else worker
            }
            if (changed) {
                current.copy(
                    workers = updatedWorkers,
                    isActive = updatedWorkers.any { it.state == com.androidworkspace.model.SwarmWorkerState.WORKING }
                )
            } else current
        }
    }

    private fun updateOrAppendAgentMessage(
        id: String,
        content: String,
        isStreaming: Boolean,
        durationSeconds: Double = 0.0,
        usage: TokenUsage? = null,
        agentName: String? = null,
        agentRole: String? = null,
        modelTier: String? = null,
        thinking: String? = null,
        isThinking: Boolean = false
    ) {
        if (content.isBlank() && thinking.isNullOrBlank()) return
        if (!isStreaming) {
            discoverTeamworkAgentsFromContent(content)
            reconcileSwarmProgressFromAgentText(content)
        }
        updateMessages { currentList ->
            val list = currentList.toMutableList()
            val existingIndex = list.indexOfFirst { it.id == id }

            if (existingIndex >= 0) {
                val existing = list[existingIndex] as? ChatMessage.Agent
                val resolvedDuration = if (durationSeconds > 0.0) durationSeconds else (existing?.durationSeconds ?: 0.0)
                val resolvedUsage = usage ?: existing?.usage
                val resolvedName = agentName ?: existing?.agentName
                val resolvedRole = agentRole ?: existing?.agentRole
                val resolvedModel = modelTier ?: existing?.modelTier
                val resolvedThinking = thinking ?: existing?.thinking
                val updated = ChatMessage.Agent(
                    id = id,
                    timestamp = existing?.timestamp ?: System.currentTimeMillis(),
                    content = content,
                    isStreaming = isStreaming,
                    durationSeconds = resolvedDuration,
                    usage = resolvedUsage,
                    agentName = resolvedName,
                    agentRole = resolvedRole,
                    modelTier = resolvedModel,
                    thinking = resolvedThinking,
                    isThinking = isThinking
                )
                list[existingIndex] = updated
            } else {
                val newAgent = ChatMessage.Agent(
                    id = id,
                    content = content,
                    isStreaming = isStreaming,
                    durationSeconds = durationSeconds,
                    usage = usage,
                    agentName = agentName,
                    agentRole = agentRole,
                    modelTier = modelTier,
                    thinking = thinking,
                    isThinking = isThinking
                )
                list.add(newAgent)
            }
            list
        }
    }

    fun addMessage(msg: ChatMessage) {
        updateMessages { it + msg }
    }

    fun updateMessageById(id: String, transform: (ChatMessage) -> ChatMessage) {
        updateMessages { currentList ->
            currentList.map { msg ->
                if (msg.id == id) transform(msg) else msg
            }
        }
    }

    fun addSystemNotice(message: String, isError: Boolean = false) {
        updateMessages { it + ChatMessage.SystemNotice(message = message, isError = isError) }
    }

    fun clearMessages() {
        turnStartNs.set(0L)
        synchronized(agentAccumulatorLock) {
            flushPendingAgentDeltaLocked()
            resetAgentAccumulatorLocked()
        }
        updateMessages { emptyList() }
        _liveSteps.value = emptyList()
        _artifacts.value = emptyList()
        _latestTurnTokenUsage.value = TokenUsage()
        synchronized(swarmSessionLock) {
            swarmSessionGeneration++
            _swarmSession.value = com.androidworkspace.model.SwarmSession()
        }
    }

    fun markArtifactReviewed(pathOrId: String, reviewed: Boolean = true) {
        _artifacts.update { current ->
            current.map { item ->
                if (item.path == pathOrId || item.id == pathOrId) {
                    item.copy(isReviewed = reviewed)
                } else {
                    item
                }
            }
        }
    }

    fun submitAuthCode(code: String) {
        val extracted = authManager.extractAuthCode(code).trim()
        val finalCode = if (extracted.isNotEmpty()) extracted else code.trim()
        if (finalCode.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            try {
                if (stdinWriter != null) {
                    logger.logProcess("AUTH_SUBMIT", "Sending authorization code to stdin")
                    writeStdinLine(finalCode)
                }
            } catch (e: Exception) {
                logger.logError("AUTH", "Failed to write auth code to stdin", e)
            } finally {
                _authEvent.value = null
            }
        }
    }

    fun dismissAuth() {
        _authEvent.value = null
    }

    /**
     * Sends an initial lightweight probe turn to prompt the engine to evaluate
     * authentication and emit the Google OAuth URL on stderr.
     * Does NOT add the probe message to user chat history.
     */
    suspend fun triggerAuthProbe(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            _engineError.value = null
            logger.logProcess("AUTH_PROBE", "Starting triggerAuthProbe. Ensuring session started...")
            ensureSessionStarted().getOrThrow()

            // Verify process is alive
            val currentProc = process
            if (currentProc != null && !isProcessAlive(currentProc)) {
                val exit = try { currentProc.exitValue() } catch (_: Exception) { -1 }
                val errorMsg = "Engine process terminated immediately upon launch (exit code $exit)"
                logger.logError("AUTH_PROBE", errorMsg, null)
                _engineError.value = errorMsg
                throw IllegalStateException(errorMsg)
            }

            logger.logProcess("AUTH_PROBE", "Sending probe turn to trigger engine auth check")
            val payload = JSONObject().apply {
                put("event", "user")
                put("message", JSONObject().apply {
                    put("content", "init")
                })
            }
            writeStdinLine(payload.toString())
            logger.logProcess("AUTH_PROBE", "Probe turn successfully flushed to stdin. Awaiting engine auth URL...")
        }.onFailure { err ->
            logger.logError("AUTH_PROBE", "Failed to trigger auth probe: ${err.message}", err)
            if (_engineError.value == null) {
                _engineError.value = err.message ?: "Failed to start engine process"
            }
        }
    }

    suspend fun logout(): Boolean = withContext(Dispatchers.IO) {
        sessionMutex.withLock {
            clearQueuedPrompts()
            stopSessionLocked()
            cleanupPendingAudio(deletePreserved = true)
            clearMessages()
            _conversationId.value = null
            _engineError.value = null
            _authEvent.value = null
            _sessionTokenUsage.value = TokenUsage()
            _latestTurnTokenUsage.value = TokenUsage()
            val bootstrapper = EnvironmentBootstrapper(context)
            val purged = authManager.purgeCredentials(bootstrapper.homeDir)
            AppSettings.getInstance(context).setTargetConversation(null)
            AppSettings.getInstance(context).setSetupCompleted(false)
            com.androidworkspace.runtime.DynamicModelRepository.getInstance(context).clearCache()
            logger.logProcess("LOGOUT", "Purged credentials and model cache (success=$purged)")
            purged
        }
    }

    /**
     * Resets the active session and connects to a target conversation.
     */
    suspend fun switchConversation(conversationId: String?) = withContext(Dispatchers.IO) {
        sessionMutex.withLock {
            clearQueuedPrompts()
            stopSessionLocked()
            cleanupPendingAudio(deletePreserved = true)
            // Wait briefly to guarantee previous process has exited
            var count = 0
            while (process != null && isProcessAlive(process) && count < 10) {
                kotlinx.coroutines.delay(50)
                count++
            }
            clearMessages()
            _conversationId.value = conversationId
            val appSettings = AppSettings.getInstance(context)
            appSettings.setTargetConversation(conversationId)

            if (!conversationId.isNullOrBlank()) {
                val convMgr = ConversationManager(context)
                val history = convMgr.loadConversationMessages(conversationId)
                updateMessages { history }
                recalculateSessionTokenUsage()
                preloadSwarmSnapshotFromDisk(conversationId, allowActiveFromDisk = false)
            } else {
                _sessionTokenUsage.value = TokenUsage()
                _latestTurnTokenUsage.value = TokenUsage()
            }

            ensureSessionStartedLocked()
        }
    }

    private fun finalizeStreamingMessages() {
        flushPendingAgentDeltaSync()
        updateMessages { currentList ->
            currentList.map { msg ->
                when {
                    msg is ChatMessage.Agent && (msg.isStreaming || msg.isThinking) -> msg.copy(isStreaming = false, isThinking = false)
                    msg is ChatMessage.Tool && msg.toolCall.isExecuting -> msg.copy(
                        toolCall = msg.toolCall.copy(isExecuting = false)
                    )
                    else -> msg
                }
            }
        }
        synchronized(agentAccumulatorLock) {
            resetAgentAccumulatorLocked()
        }
    }

    /**
     * Interrupts an active voice turn cleanly (barge-in).
     * When [isGenerating] is false, this is non-destructive and optionally dispatches [newPrompt].
     * When [isGenerating] is true, aborts the in-flight engine turn and either dispatches [newPrompt]
     * via `send-immediately` (preserving conversationId) or stops the active session.
     */
    fun interruptTurnForVoice(newPrompt: String? = null) {
        val trimmed = newPrompt?.trim().orEmpty()
        _liveVoiceEvents.tryEmit(LiveVoiceStreamEvent.TurnInterrupted(currentVoiceTurnId.get()))
        if (!_isGenerating.value) {
            if (trimmed.isNotEmpty()) {
                enqueueOrSendPrompt(text = trimmed)
            }
            return
        }
        if (trimmed.isNotEmpty()) {
            enqueueOrSendPrompt(text = trimmed, mode = "send-immediately")
        } else {
            stopSession()
        }
    }

    fun stopSession() {
        flushPendingAgentDeltaSync()
        sessionGeneration.incrementAndGet()
        scope.launch(Dispatchers.IO) {
            sessionMutex.withLock {
                stopSessionLocked()
            }
        }
    }

    /**
     * Suspending variant of [stopSession] for background widget ActionCallbacks so the
     * process is actually terminated before the broadcast/callback finishes.
     */
    suspend fun stopSessionAndAwait() = withContext(Dispatchers.IO) {
        flushPendingAgentDeltaSync()
        sessionGeneration.incrementAndGet()
        sessionMutex.withLock {
            stopSessionLocked()
        }
    }

    private fun stopSessionLocked() {
        turnStartNs.set(0L)
        flushPendingAgentDeltaSync()
        sessionGeneration.incrementAndGet()
        if (process != null) {
            logger.logProcess("STOP_SESSION", "Destroying active process")
        }
        stdoutReaderJob?.cancel()
        stderrReaderJob?.cancel()
        stdoutReaderJob = null
        stderrReaderJob = null
        swarmWatcherJob?.cancel()
        swarmWatcherJob = null

        try {
            stdinWriter?.flush()
            stdinWriter?.close()
        } catch (_: Exception) {}
        stdinWriter = null

        process?.let { proc ->
            if (isProcessAlive(proc)) {
                proc.destroy()
                if (isProcessAlive(proc)) {
                    proc.destroyForcibly()
                }
            }
        }
        process = null

        finalizeStreamingMessages()
        markWorkingWorkersStopped()
        cleanupPendingAudio(deletePreserved = false)

        _activeModel.value = null
        _activeEffort.value = null
        _activeExecutionMode.value = null
        activePermissionMode = null
        activeSandbox = null
        activeWorkspace = null
        activeAlpine = null
        activeHasCredentials = null
        deferredRestartPending = false
        deferredWorkspaceSwitchPending = false
        setGeneratingState(false, "Stopped")
    }

    private fun clearTranscriptStateLocked() {
        clearMessages()
        _liveSteps.value = emptyList()
        _artifacts.value = emptyList()
        cleanupPendingAudio(deletePreserved = true)
        _conversationId.value = null
        _sessionTokenUsage.value = TokenUsage()
        _latestTurnTokenUsage.value = TokenUsage()
    }

    /**
     * Resets conversation messages and restarts a fresh session with no conversation history
     * only if a live engine process was running and credentials are present.
     */
    suspend fun resetConversationSession() = withContext(Dispatchers.IO) {
        sessionMutex.withLock {
            clearQueuedPrompts()
            val wasAlive = process != null && isProcessAlive(process)
            stopSessionLocked()
            clearTranscriptStateLocked()
            val appSettings = AppSettings.getInstance(context)
            appSettings.setTargetConversation(null)
            if (wasAlive && authManager.hasSavedCredentials(bootstrapper.homeDir)) {
                ensureSessionStartedLocked()
            }
        }
    }

    fun recalculateSessionTokenUsage(): TokenUsage {
        val (calculated, latestTurn) = computeTokenUsageSummary(_messages.value)
        _sessionTokenUsage.value = calculated
        _latestTurnTokenUsage.value = latestTurn
        return calculated
    }

    private fun emitCompletedTurnUsageIfNew() {
        val latestAgent = _messages.value.lastOrNull {
            it is ChatMessage.Agent && (it.usage?.totalTokens ?: 0) > 0
        } as? ChatMessage.Agent ?: return
        val usage = latestAgent.usage ?: return
        val key = "${latestAgent.id}:${usage.totalTokens}"
        if (key != lastEmittedTurnUsageKey) {
            lastEmittedTurnUsageKey = key
            val modelName = _activeModel.value?.takeIf { it.isNotBlank() }
                ?: AppSettings.getInstance(context).selectedModel.value
            _turnTokenUsageEvents.tryEmit(usage to modelName)
        }
    }

    private fun isProcessAlive(p: Process?): Boolean {
        if (p == null) return false
        return try {
            p.exitValue()
            false
        } catch (e: IllegalThreadStateException) {
            true
        }
    }
}
