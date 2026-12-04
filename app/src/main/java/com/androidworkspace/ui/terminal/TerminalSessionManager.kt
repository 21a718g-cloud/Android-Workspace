package com.androidworkspace.ui.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import com.androidworkspace.runtime.AlpineManager
import com.androidworkspace.runtime.EnvironmentBootstrapper
import com.androidworkspace.runtime.GlibcSymlinkManager
import com.androidworkspace.runtime.ProotRunner
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

enum class TerminalSessionType {
    AGY_CLI,
    ALPINE_SHELL
}

object TerminalSessionManager {
    private const val TAG = "TerminalSessionManager"

    private val _sessionFlow = MutableStateFlow<TerminalSession?>(null)
    val sessionFlow: StateFlow<TerminalSession?> = _sessionFlow.asStateFlow()

    private val _isRunningFlow = MutableStateFlow(false)
    val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()

    private val _currentSessionRunningFlow = MutableStateFlow(false)
    val currentSessionRunningFlow: StateFlow<Boolean> = _currentSessionRunningFlow.asStateFlow()

    private val _sessionTitleFlow = MutableStateFlow("Agya Terminal")
    val sessionTitleFlow: StateFlow<String> = _sessionTitleFlow.asStateFlow()

    private val _sessionTypeFlow = MutableStateFlow(TerminalSessionType.AGY_CLI)
    val sessionTypeFlow: StateFlow<TerminalSessionType> = _sessionTypeFlow.asStateFlow()

    private val _screenUpdates = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val screenUpdates: SharedFlow<Unit> = _screenUpdates.asSharedFlow()

    private val _feedbackEvents = MutableSharedFlow<TerminalFeedbackEvent>(
        replay = 0,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val feedbackEvents: SharedFlow<TerminalFeedbackEvent> = _feedbackEvents.asSharedFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val setupMutex = Mutex()
    private val pendingLock = Any()
    @Volatile
    private var pendingWorkingDir: String? = null
    private val sessions = ConcurrentHashMap<TerminalSessionType, TerminalSession>()
    private val sessionTitles = ConcurrentHashMap<TerminalSessionType, String>()

    private fun validateDirectory(path: String?): String? {
        val candidate = path?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val dir = File(candidate)
        return if (dir.exists() && dir.isDirectory && dir.canRead()) dir.absolutePath else null
    }

    private data class PreparedSessionConfig(
        val effectiveType: TerminalSessionType,
        val cmd: String,
        val args: Array<String>,
        val env: Array<String>,
        val workingDir: String,
        val defaultTitle: String
    )

    private fun defaultTitle(type: TerminalSessionType): String =
        if (type == TerminalSessionType.ALPINE_SHELL) "Alpine Linux Shell" else "Agya Terminal"

    private fun emitFeedback(
        message: String,
        actionLabel: String? = null,
        isRestartAction: Boolean = false
    ) {
        _feedbackEvents.tryEmit(
            TerminalFeedbackEvent(
                message = message,
                actionLabel = actionLabel,
                isRestartAction = isRestartAction
            )
        )
    }

    private fun selectExistingSession(type: TerminalSessionType, session: TerminalSession) {
        _sessionTypeFlow.value = type
        _sessionFlow.value = session
        _sessionTitleFlow.value = sessionTitles[type] ?: defaultTitle(type)
        _currentSessionRunningFlow.value = session.isRunning
        _isRunningFlow.value = sessions.values.any { it.isRunning }
        _screenUpdates.tryEmit(Unit)
    }

    fun getOrCreateSession(
        context: Context,
        sessionType: TerminalSessionType? = null,
        extraArgs: List<String> = emptyList(),
        workingDir: String? = null
    ): TerminalSession? {
        val appContext = context.applicationContext
        val requestedDir = workingDir?.takeIf { it.isNotBlank() }
        val activePendingDir = synchronized(pendingLock) {
            if (requestedDir != null) {
                pendingWorkingDir = requestedDir
                requestedDir
            } else {
                pendingWorkingDir
            }
        }
        val targetType = sessionType ?: if (sessions.isNotEmpty()) _sessionTypeFlow.value else null
        if (targetType != null) {
            sessions[targetType]?.let { existing ->
                if (existing.isRunning || activePendingDir == null) {
                    selectExistingSession(targetType, existing)
                    return existing
                }
            }
        }
        scope.launch {
            createNewSessionAsync(appContext, sessionType, extraArgs, forceRestart = false, workingDir = requestedDir)
        }
        return null
    }

    fun createNewSession(
        context: Context,
        sessionType: TerminalSessionType = _sessionTypeFlow.value,
        extraArgs: List<String> = emptyList(),
        workingDir: String? = null
    ) {
        val appContext = context.applicationContext
        val requestedDir = workingDir?.takeIf { it.isNotBlank() }
        if (requestedDir != null) {
            synchronized(pendingLock) {
                pendingWorkingDir = requestedDir
            }
        }
        scope.launch {
            createNewSessionAsync(appContext, sessionType, extraArgs, forceRestart = true, workingDir = requestedDir)
        }
    }

    private suspend fun createNewSessionAsync(
        appContext: Context,
        requestedType: TerminalSessionType?,
        extraArgs: List<String>,
        forceRestart: Boolean,
        workingDir: String? = null
    ) {
        setupMutex.withLock {
            val requestedWorkingDir = synchronized(pendingLock) {
                workingDir?.takeIf { it.isNotBlank() } ?: pendingWorkingDir
            }
            try {
                // Resolve default session type and validate Alpine installation on IO before touching existing sessions
                val (effectiveType, fellBackFromAlpine) = withContext(Dispatchers.IO) {
                    val appSettings = com.androidworkspace.service.AppSettings.getInstance(appContext)
                    val alpineManager = AlpineManager.getInstance(appContext)
                    val resolvedTarget = requestedType ?: if (
                        sessions.isEmpty() &&
                        appSettings.useAlpineEnvironment.value &&
                        alpineManager.isInstalled()
                    ) {
                        TerminalSessionType.ALPINE_SHELL
                    } else {
                        _sessionTypeFlow.value
                    }
                    if (resolvedTarget == TerminalSessionType.ALPINE_SHELL && !alpineManager.isInstalled()) {
                        TerminalSessionType.AGY_CLI to true
                    } else {
                        resolvedTarget to false
                    }
                }

                if (fellBackFromAlpine) {
                    emitFeedback("Alpine Linux not installed. Falling back to Agy CLI.")
                }

                if (!forceRestart) {
                    sessions[effectiveType]?.let { existing ->
                        if (existing.isRunning || requestedWorkingDir == null) {
                            withContext(Dispatchers.Main) {
                                selectExistingSession(effectiveType, existing)
                            }
                            return
                        }
                    }
                }

                val configResult = withContext(Dispatchers.IO) {
                    runCatching {
                        val bootstrapper = EnvironmentBootstrapper(appContext)
                        bootstrapper.setupFilesystem().getOrThrow()

                        val resolvedHostDir = validateDirectory(requestedWorkingDir)
                            ?: validateDirectory(com.androidworkspace.service.AppSettings.getInstance(appContext).activeWorkspace.value)

                        if (effectiveType == TerminalSessionType.ALPINE_SHELL) {
                            val alpineManager = AlpineManager.getInstance(appContext)
                            alpineManager.ensureRootfsConfigured()
                            val resolvedWorkingDir = resolvedHostDir ?: "/root"
                            val hostWorkingDir = resolvedHostDir ?: alpineManager.alpineDir.absolutePath
                            val prootBin = ProotRunner.getProotBinary(appContext).absolutePath
                            val ashFile = File(alpineManager.alpineDir, "bin/ash")
                            val shellExecutable = if (ashFile.exists() || java.nio.file.Files.isSymbolicLink(ashFile.toPath())) "/bin/ash" else "/bin/sh"
                            val prootCommand = mutableListOf(shellExecutable, "-l").apply { addAll(extraArgs) }
                            val rawArgs = ProotRunner.buildProotArgs(
                                context = appContext,
                                alpineDir = alpineManager.alpineDir,
                                command = prootCommand,
                                workingDir = resolvedWorkingDir
                            )

                            // termux.c passes argv[0] as args[0]. So args[0] must be "libproot.so"!
                            val cmd = prootBin
                            val argsList = mutableListOf("libproot.so")
                            argsList.addAll(rawArgs.drop(1))
                            val args = argsList.toTypedArray()

                            val prootEnv = ProotRunner.getProotEnvironment(appContext)
                            val envMap = linkedMapOf<String, String>().apply {
                                prootEnv.filterKeys { it != "LD_PRELOAD" && it != "TERMUX_VERSION" }
                                    .forEach { (k, v) -> put(k, v) }
                                put("COLORTERM", "truecolor")
                                put("SHELL", shellExecutable)
                                put("USER", "root")
                                put("LOGNAME", "root")
                                put("PROOT_NO_SECCOMP", "1")
                                put("PROOT_L2S_DIR", File(alpineManager.alpineDir, ".l2s").absolutePath)
                                put("AGYA_START_DIR", resolvedWorkingDir)
                            }
                            val envList = envMap.map { (k, v) -> "$k=$v" }

                            PreparedSessionConfig(
                                effectiveType = effectiveType,
                                cmd = cmd,
                                args = args,
                                env = envList.toTypedArray(),
                                workingDir = hostWorkingDir,
                                defaultTitle = "Alpine Linux Shell"
                            )
                        } else {
                            // Agy CLI Session (BUG-021: Launch via ProotRunner so resolv.conf, hosts, and TLS certificates are bound)
                            val envMap = ProotRunner.getProotEngineEnvironment(appContext)
                                .filterKeys { it !in bootstrapper.clearedVars }
                            val glibcManager = GlibcSymlinkManager(appContext)
                            glibcManager.ensureSymlinks().getOrThrow()
                            val libraryPath = glibcManager.getLibraryPath()
                            val loaderPath = glibcManager.getLoaderPath()
                            val enginePath = glibcManager.getEnginePath()
                            val homePath = bootstrapper.homeDir.absolutePath
                            val resolvedWorkingDir = resolvedHostDir ?: homePath

                            val fullCommand = ProotRunner.buildProotEngineCommand(
                                context = appContext,
                                loaderPath = loaderPath,
                                libraryPath = libraryPath,
                                enginePath = enginePath,
                                engineArgs = extraArgs,
                                workingDir = resolvedWorkingDir
                            )

                            val cmd = fullCommand.first()
                            val args = arrayOf(File(cmd).name, *fullCommand.drop(1).toTypedArray())

                            val finalEnvMap = linkedMapOf<String, String>().apply {
                                envMap.forEach { (k, v) ->
                                    if (v.isNotEmpty()) {
                                        put(k, v)
                                    }
                                }
                                put("COLORTERM", "truecolor")
                            }
                            val envList = finalEnvMap.map { (k, v) -> "$k=$v" }

                            PreparedSessionConfig(
                                effectiveType = effectiveType,
                                cmd = cmd,
                                args = args,
                                env = envList.toTypedArray(),
                                workingDir = resolvedWorkingDir,
                                defaultTitle = "Agya Terminal"
                            )
                        }
                    }
                }

                val config = configResult.getOrElse { error ->
                    Log.e(TAG, "Failed to initialize terminal session ($effectiveType)", error)
                    emitFeedback("Terminal setup failed: ${error.message ?: "Unknown error"}")
                    return
                }

                // Termux TerminalSession internally creates Handler() bound to caller Looper; construct strictly on Main.
                withContext(Dispatchers.Main) {
                    val existing = sessions[config.effectiveType]
                    if (forceRestart || (existing != null && !existing.isRunning && requestedWorkingDir != null)) {
                        existing?.finishIfRunning()
                    } else if (existing != null) {
                        selectExistingSession(config.effectiveType, existing)
                        return@withContext
                    }

                    _sessionTypeFlow.value = config.effectiveType
                    _sessionTitleFlow.value = config.defaultTitle
                    sessionTitles[config.effectiveType] = config.defaultTitle

                    Log.i(TAG, "Creating TerminalSession (${config.effectiveType}): cmd=${config.cmd}, args=${config.args.joinToString(" ")}")

                    val client = object : TerminalSessionClient {
                        override fun onTextChanged(changedSession: TerminalSession) {
                            _screenUpdates.tryEmit(Unit)
                        }

                        override fun onTitleChanged(changedSession: TerminalSession) {
                            val title = changedSession.title ?: if (config.effectiveType == TerminalSessionType.ALPINE_SHELL) "Alpine Linux" else "Agya Terminal"
                            sessionTitles[config.effectiveType] = title
                            if (_sessionTypeFlow.value == config.effectiveType) {
                                _sessionTitleFlow.value = title
                            }
                        }

                        override fun onSessionFinished(finishedSession: TerminalSession) {
                            Log.i(TAG, "Terminal session finished with exit status: ${finishedSession.exitStatus}")
                            _isRunningFlow.value = sessions.values.any { it.isRunning }
                            if (finishedSession == sessions[_sessionTypeFlow.value]) {
                                _currentSessionRunningFlow.value = false
                                _screenUpdates.tryEmit(Unit)
                                emitFeedback(
                                    message = "Session exited (${finishedSession.exitStatus})",
                                    actionLabel = "Restart",
                                    isRestartAction = true
                                )
                            }
                        }

                        override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
                            val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
                            val clip = ClipData.newPlainText("Agya Terminal", text)
                            clipboard.setPrimaryClip(clip)
                            emitFeedback("Copied to clipboard")
                        }

                        override fun onPasteTextFromClipboard(session: TerminalSession?) {
                            val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
                            if (clipboard.hasPrimaryClip() && (clipboard.primaryClip?.itemCount ?: 0) > 0) {
                                val item = clipboard.primaryClip?.getItemAt(0)
                                val text = item?.text?.toString() ?: item?.coerceToText(appContext)?.toString() ?: ""
                                if (text.isNotEmpty()) {
                                    session?.write(text)
                                }
                            }
                        }

                        override fun onBell(session: TerminalSession) {}

                        override fun onColorsChanged(session: TerminalSession) {}

                        override fun onTerminalCursorStateChange(state: Boolean) {}

                        override fun getTerminalCursorStyle(): Int? = null

                        override fun logError(tag: String, message: String) { Log.e(tag, message) }
                        override fun logWarn(tag: String, message: String) { Log.w(tag, message) }
                        override fun logInfo(tag: String, message: String) { Log.i(tag, message) }
                        override fun logDebug(tag: String, message: String) { Log.d(tag, message) }
                        override fun logVerbose(tag: String, message: String) { Log.v(tag, message) }
                        override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) { Log.e(tag, message, e) }
                        override fun logStackTrace(tag: String, e: Exception) { Log.e(tag, "Exception", e) }
                    }

                    val session = TerminalSession(
                        config.cmd,
                        config.workingDir,
                        config.args,
                        config.env,
                        2000,
                        client
                    )

                    sessions[config.effectiveType] = session
                    _sessionFlow.value = session
                    _currentSessionRunningFlow.value = true
                    _isRunningFlow.value = true
                    _screenUpdates.tryEmit(Unit)
                }
            } finally {
                synchronized(pendingLock) {
                    if (pendingWorkingDir == requestedWorkingDir) {
                        pendingWorkingDir = null
                    }
                }
            }
        }
    }

    fun restartSession(
        context: Context,
        sessionType: TerminalSessionType = _sessionTypeFlow.value,
        extraArgs: List<String> = emptyList(),
        workingDir: String? = null
    ) {
        createNewSession(context, sessionType, extraArgs, workingDir)
    }

    fun switchSession(context: Context, sessionType: TerminalSessionType) {
        val appContext = context.applicationContext
        if (sessionType != TerminalSessionType.ALPINE_SHELL) {
            sessions[sessionType]?.let { existing ->
                selectExistingSession(sessionType, existing)
                return
            }
            scope.launch {
                createNewSessionAsync(appContext, sessionType, emptyList(), forceRestart = false)
            }
            return
        }

        scope.launch {
            val isAlpineInstalled = withContext(Dispatchers.IO) {
                AlpineManager.getInstance(appContext).isInstalled()
            }
            if (!isAlpineInstalled) {
                emitFeedback("Alpine Linux not installed. Falling back to Agy CLI.")
                sessions[TerminalSessionType.AGY_CLI]?.let { existing ->
                    selectExistingSession(TerminalSessionType.AGY_CLI, existing)
                    return@launch
                }
                createNewSessionAsync(appContext, TerminalSessionType.AGY_CLI, emptyList(), forceRestart = false)
                return@launch
            }

            sessions[TerminalSessionType.ALPINE_SHELL]?.let { existing ->
                selectExistingSession(TerminalSessionType.ALPINE_SHELL, existing)
                return@launch
            }
            createNewSessionAsync(appContext, TerminalSessionType.ALPINE_SHELL, emptyList(), forceRestart = false)
        }
    }

    fun killCurrentSession() {
        val currentType = _sessionTypeFlow.value
        sessions[currentType]?.finishIfRunning()
        _currentSessionRunningFlow.value = false
        _isRunningFlow.value = sessions.values.any { it.isRunning }
        _screenUpdates.tryEmit(Unit)
    }

    fun killAllSessions() {
        sessions.values.forEach { it.finishIfRunning() }
        sessions.clear()
        sessionTitles.clear()
        _sessionFlow.value = null
        _currentSessionRunningFlow.value = false
        _isRunningFlow.value = false
        _screenUpdates.tryEmit(Unit)
    }
}
