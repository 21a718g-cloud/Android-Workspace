package com.androidworkspace.ui.diagnostics

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.androidworkspace.runtime.AgyProcessManager
import com.androidworkspace.runtime.CommandResult
import com.androidworkspace.runtime.DiagnosticsCollector
import com.androidworkspace.runtime.DiagnosticsInfo
import com.androidworkspace.runtime.EnvironmentBootstrapper
import com.androidworkspace.runtime.GlibcSymlinkManager
import com.androidworkspace.runtime.PtySession
import com.androidworkspace.service.AgySessionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

data class DiagnosticsUiState(
    val diagnostics: DiagnosticsInfo = DiagnosticsInfo(
        primaryAbi = "",
        kernelRelease = "",
        vaBits = 0,
        hasLseAtomics = false,
        androidSdk = 0,
        cpuFeatures = "",
        isSupported = true
    ),
    val isRunning: Boolean = false,
    val result: CommandResult? = null,
    val errorMessage: String? = null,
    // Phase 2 PTY Session state
    val ptyPid: Int? = null,
    val ptyFd: Int? = null,
    val isPtyRunning: Boolean = false,
    val ptyOutput: String = "",
    val ptyExitCode: Int? = null,
    val clipboardNotice: String? = null
)

class DiagnosticsViewModel(application: Application) : AndroidViewModel(application) {

    private val glibcManager = GlibcSymlinkManager(application)
    private val bootstrapper = EnvironmentBootstrapper(application)
    private val processManager = AgyProcessManager(glibcManager, bootstrapper)

    private val _uiState = MutableStateFlow(DiagnosticsUiState())
    val uiState: StateFlow<DiagnosticsUiState> = _uiState.asStateFlow()

    private var sessionService: AgySessionService? = null
    private var currentPtySession: PtySession? = null
    private var ptyJob: Job? = null
    private var isStartingPty: Boolean = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val sessionBinder = binder as? AgySessionService.SessionBinder
            sessionService = sessionBinder?.getService()
            if (sessionService != null) {
                _uiState.update { state ->
                    if (state.errorMessage == "Diagnostics service is connecting. Please retry in a moment.") {
                        state.copy(errorMessage = null)
                    } else {
                        state
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            sessionService = null
        }
    }

    init {
        refreshDiagnostics()
        bindSessionService()
    }

    private fun bindSessionService() {
        val app = getApplication<Application>()
        AgySessionService.startService(app)
        val intent = Intent(app, AgySessionService::class.java)
        app.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    fun refreshDiagnostics() {
        viewModelScope.launch {
            val info = withContext(Dispatchers.IO) {
                DiagnosticsCollector.collect(getApplication())
            }
            _uiState.update { it.copy(diagnostics = info) }
        }
    }

    fun runVersionCommand() {
        if (_uiState.value.isRunning) return

        viewModelScope.launch {
            _uiState.update { it.copy(isRunning = true, errorMessage = null) }
            try {
                val commandResult = processManager.execute("--version")
                _uiState.update {
                    it.copy(
                        isRunning = false,
                        result = commandResult,
                        errorMessage = null
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isRunning = false,
                        errorMessage = e.message ?: "Execution failed unexpectedly"
                    )
                }
            }
        }
    }

    // --- Phase 2: Interactive PTY Controls ---

    fun startPtySession(args: List<String> = listOf("--help")) {
        // BUG-023: Provide actionable user feedback when background service is not yet bound
        val service = sessionService
        if (service == null) {
            _uiState.update { it.copy(errorMessage = "Diagnostics service is connecting. Please retry in a moment.") }
            return
        }
        if (isStartingPty || currentPtySession?.isAlive == true) return

        isStartingPty = true
        ptyJob?.cancel()
        currentPtySession?.terminate()
        currentPtySession = null
        _uiState.update { it.copy(errorMessage = null) }

        ptyJob = viewModelScope.launch {
            val sessionResult = try {
                withContext(Dispatchers.IO) {
                    service.spawnAgySession(args = args, rows = 30, cols = 90)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "PTY spawn exception: ${e.message}") }
                return@launch
            } finally {
                isStartingPty = false
            }

            sessionResult.onSuccess { session ->
                currentPtySession = session
                _uiState.update {
                    it.copy(
                        ptyPid = session.pid,
                        ptyFd = session.masterFd,
                        isPtyRunning = true,
                        ptyOutput = "",
                        ptyExitCode = null,
                        errorMessage = null
                    )
                }

                // BUG-023: Collect streamed terminal output with bounded memory capping
                launch {
                    session.outputFlow.collect { textDelta ->
                        _uiState.update { current ->
                            val combined = current.ptyOutput + textDelta
                            val bounded = if (combined.length > 65536) combined.takeLast(32768) else combined
                            current.copy(ptyOutput = bounded)
                        }
                    }
                }

                // Collect exit code
                launch {
                    session.exitCode.collect { exitCode ->
                        if (exitCode != null) {
                            _uiState.update {
                                it.copy(isPtyRunning = false, ptyExitCode = exitCode)
                            }
                        }
                    }
                }
            }.onFailure { error ->
                _uiState.update { it.copy(errorMessage = "Failed spawning PTY: ${error.message}") }
            }
        }
    }

    fun sendPtyInput(input: String) {
        currentPtySession?.write(input + "\n")
    }

    fun sendPtyInterrupt() {
        currentPtySession?.sendInterrupt()
    }

    fun terminatePty() {
        ptyJob?.cancel()
        ptyJob = null
        currentPtySession?.terminate()
        currentPtySession = null
        isStartingPty = false
        _uiState.update {
            it.copy(
                isPtyRunning = false,
                ptyPid = null,
                ptyFd = null
            )
        }
    }

    // --- Copy to Clipboard Support (User requested) ---

    fun copyToClipboard(text: String, label: String = "Agya Output") {
        val clipboard = getApplication<Application>().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, text)
        clipboard.setPrimaryClip(clip)
        _uiState.update { it.copy(clipboardNotice = "Copied to clipboard!") }
    }

    fun dismissClipboardNotice() {
        _uiState.update { it.copy(clipboardNotice = null) }
    }

    override fun onCleared() {
        ptyJob?.cancel()
        ptyJob = null
        currentPtySession?.terminate()
        currentPtySession = null
        isStartingPty = false
        super.onCleared()
        try {
            getApplication<Application>().unbindService(serviceConnection)
        } catch (_: Exception) {}
    }
}
