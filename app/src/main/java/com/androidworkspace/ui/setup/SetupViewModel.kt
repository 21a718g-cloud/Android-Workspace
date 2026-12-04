package com.androidworkspace.ui.setup

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.androidworkspace.runtime.AlpineInstallState
import com.androidworkspace.runtime.AlpineManager
import com.androidworkspace.runtime.AuthEvent
import com.androidworkspace.runtime.AuthManager
import com.androidworkspace.runtime.GlibcSymlinkManager
import com.androidworkspace.runtime.PtyAuthManager
import com.androidworkspace.service.AppSettings
import com.androidworkspace.service.ChatLogger
import com.androidworkspace.service.EngineUpdateManager
import com.androidworkspace.service.LogEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

enum class SetupStage {
    ENGINE_DOWNLOAD,
    AUTH_LOGIN,
    ALPINE_SETUP,
    BATTERY_OPTIMIZATION,
    COMPLETED
}

class SetupViewModel(application: Application) : AndroidViewModel(application) {

    private val appSettings = AppSettings.getInstance(application)
    private val alpineManager = AlpineManager.getInstance(application)
    private val authManager = AuthManager(application)
    private val ptyAuthManager = PtyAuthManager(application)
    private val glibcManager = GlibcSymlinkManager(application)
    private val engineUpdateManager = EngineUpdateManager.getInstance(application)
    private val logger = ChatLogger.getInstance(application)
    private val homeDir = File(application.filesDir, "home")

    val alpineInstallState: StateFlow<AlpineInstallState> = alpineManager.installState
    val authEvent: StateFlow<AuthEvent?> = ptyAuthManager.authEvent
    val isGeneratingAuth: StateFlow<Boolean> = ptyAuthManager.isGenerating
    val isSubmittingCode: StateFlow<Boolean> = ptyAuthManager.isSubmitting
    val loginError: StateFlow<String?> = ptyAuthManager.authError
    val logs: StateFlow<List<LogEntry>> = logger.logs

    val isCheckingEngine: StateFlow<Boolean> = engineUpdateManager.isChecking
    val isDownloadingEngine: StateFlow<Boolean> = combine(
        engineUpdateManager.isChecking,
        engineUpdateManager.isDownloading
    ) { checking, downloading -> checking || downloading }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val engineDownloadProgress: StateFlow<Float> = engineUpdateManager.downloadProgress
    private val _engineDownloadError = MutableStateFlow<String?>(null)
    val engineDownloadError: StateFlow<String?> = _engineDownloadError.asStateFlow()

    private val _isBatteryOptimizationIgnored = MutableStateFlow(checkBatteryOptimizationIgnored())
    val isBatteryOptimizationIgnored: StateFlow<Boolean> = _isBatteryOptimizationIgnored.asStateFlow()

    val useAlpineEnvironment: StateFlow<Boolean> = appSettings.useAlpineEnvironment
    val isAlpineInstalled: StateFlow<Boolean> = appSettings.alpineInstalled

    private val _currentStage = MutableStateFlow(SetupStage.ENGINE_DOWNLOAD)
    val currentStage: StateFlow<SetupStage> = _currentStage.asStateFlow()

    private var credentialMonitorJob: Job? = null
    private val isStartingAuthSession = AtomicBoolean(false)
    private val stageSyncMutex = Mutex()

    private val initJob: Job = viewModelScope.launch {
        val (engineInstalled, hasCreds, alpineInstalled) = withContext(Dispatchers.IO) {
            Triple(
                glibcManager.isEngineInstalled(),
                authManager.hasSavedCredentials(homeDir),
                alpineManager.isInstalled()
            )
        }
        val initialStage = when {
            !engineInstalled -> SetupStage.ENGINE_DOWNLOAD
            !hasCreds -> SetupStage.AUTH_LOGIN
            appSettings.setupCompleted.value && (alpineInstalled || !appSettings.useAlpineEnvironment.value) -> SetupStage.COMPLETED
            !alpineInstalled && appSettings.useAlpineEnvironment.value -> SetupStage.ALPINE_SETUP
            else -> SetupStage.BATTERY_OPTIMIZATION
        }
        _currentStage.value = initialStage
        logger.logProcess(
            "SETUP_INIT",
            "SetupViewModel initialized. Stage: $initialStage, EngineInstalled: $engineInstalled, AuthSaved: $hasCreds, AlpineInstalled: $alpineInstalled"
        )
        when (initialStage) {
            SetupStage.ENGINE_DOWNLOAD -> startEngineDownload()
            SetupStage.AUTH_LOGIN -> {
                triggerAuthSession()
                startCredentialMonitor()
            }
            else -> Unit
        }
    }

    /**
     * Re-synchronizes setup stage when SetupScreen enters composition (e.g. after /logout,
     * Thin-APK upgrade, or returning from Terminal login).
     */
    suspend fun syncStageOnEntry() {
        initJob.join()
        stageSyncMutex.withLock {
            refreshBatteryOptimizationStatus()
            val (engineInstalled, hasCreds, alpineInstalled) = withContext(Dispatchers.IO) {
                Triple(
                    glibcManager.isEngineInstalled(),
                    authManager.hasSavedCredentials(homeDir),
                    alpineManager.isInstalled()
                )
            }
            if (!engineInstalled) {
                if (_currentStage.value != SetupStage.ENGINE_DOWNLOAD) {
                    logger.logProcess("SETUP_REENTRY", "Engine binary missing; setting stage to ENGINE_DOWNLOAD.")
                    ptyAuthManager.terminate()
                    _currentStage.value = SetupStage.ENGINE_DOWNLOAD
                }
                if (!isDownloadingEngine.value && _engineDownloadError.value == null) {
                    startEngineDownload()
                }
            } else if (!hasCreds) {
                if (_currentStage.value != SetupStage.AUTH_LOGIN) {
                    logger.logProcess("SETUP_REENTRY", "No saved credentials found on entry; resetting stage to AUTH_LOGIN.")
                    ptyAuthManager.terminate()
                    _currentStage.value = SetupStage.AUTH_LOGIN
                }
                if (authEvent.value == null && !isGeneratingAuth.value && !isStartingAuthSession.get()) {
                    triggerAuthSession()
                }
                startCredentialMonitor()
            } else if (appSettings.setupCompleted.value && (alpineInstalled || !appSettings.useAlpineEnvironment.value)) {
                credentialMonitorJob?.cancel()
                credentialMonitorJob = null
                ptyAuthManager.terminate()
                _currentStage.value = SetupStage.COMPLETED
            } else if (_currentStage.value == SetupStage.COMPLETED ||
                _currentStage.value == SetupStage.ENGINE_DOWNLOAD ||
                _currentStage.value == SetupStage.AUTH_LOGIN
            ) {
                credentialMonitorJob?.cancel()
                credentialMonitorJob = null
                ptyAuthManager.terminate()
                _currentStage.value = if (!alpineInstalled && appSettings.useAlpineEnvironment.value) {
                    SetupStage.ALPINE_SETUP
                } else {
                    SetupStage.BATTERY_OPTIMIZATION
                }
            }
        }
    }

    fun startEngineDownload() {
        if (isCheckingEngine.value || isDownloadingEngine.value) return
        viewModelScope.launch {
            _engineDownloadError.value = null
            logger.logProcess("SETUP_ENGINE", "Starting Thin-APK engine download...")
            val result = engineUpdateManager.ensureEngineInstalled()
            result.onSuccess { file ->
                logger.logProcess("SETUP_ENGINE", "Engine downloaded successfully (${file.length()} bytes).")
                val (hasCreds, alpineInstalled) = withContext(Dispatchers.IO) {
                    authManager.hasSavedCredentials(homeDir) to alpineManager.isInstalled()
                }
                when {
                    !hasCreds -> {
                        _currentStage.value = SetupStage.AUTH_LOGIN
                        triggerAuthSession()
                        startCredentialMonitor()
                    }
                    appSettings.setupCompleted.value && (alpineInstalled || !appSettings.useAlpineEnvironment.value) -> {
                        _currentStage.value = SetupStage.COMPLETED
                    }
                    !alpineInstalled && appSettings.useAlpineEnvironment.value -> {
                        _currentStage.value = SetupStage.ALPINE_SETUP
                    }
                    else -> {
                        _currentStage.value = SetupStage.BATTERY_OPTIMIZATION
                    }
                }
            }.onFailure { err ->
                val msg = err.message ?: "Failed to download Antigravity engine binary"
                logger.logError("SETUP_ENGINE", "Engine download failed: $msg", err)
                _engineDownloadError.value = msg
            }
        }
    }

    private fun startCredentialMonitor() {
        if (credentialMonitorJob?.isActive == true) return
        credentialMonitorJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(1000)
                if (_currentStage.value == SetupStage.AUTH_LOGIN && authManager.hasSavedCredentials(homeDir)) {
                    logger.logProcess("SETUP_AUTH", "Credentials detected on disk.")
                    ptyAuthManager.terminate()
                    if (!alpineManager.isInstalled() && appSettings.useAlpineEnvironment.value) {
                        logger.logProcess("SETUP_AUTH", "Advancing to Step 2: ALPINE_SETUP.")
                        _currentStage.value = SetupStage.ALPINE_SETUP
                    } else {
                        logger.logProcess("SETUP_AUTH", "Credentials verified. Advancing to Step 3: BATTERY_OPTIMIZATION.")
                        _currentStage.value = SetupStage.BATTERY_OPTIMIZATION
                    }
                    break
                }
            }
        }
    }

    fun checkBatteryOptimizationIgnored(): Boolean {
        val powerManager = getApplication<Application>().getSystemService(Context.POWER_SERVICE) as? PowerManager
        val packageName = getApplication<Application>().packageName
        return powerManager?.isIgnoringBatteryOptimizations(packageName) == true
    }

    fun refreshBatteryOptimizationStatus() {
        _isBatteryOptimizationIgnored.value = checkBatteryOptimizationIgnored()
    }

    fun requestIgnoreBatteryOptimization(context: Context) {
        val packageName = context.packageName
        logger.logProcess("BATTERY_OPT", "Requesting unrestricted battery optimization for $packageName")
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            logger.logError("BATTERY_OPT", "ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS failed: ${e.message}, falling back to settings", e)
            try {
                val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallbackIntent)
            } catch (fallbackEx: Exception) {
                logger.logError("BATTERY_OPT", "ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS failed: ${fallbackEx.message}", fallbackEx)
                try {
                    val appDetailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(appDetailsIntent)
                } catch (appEx: Exception) {
                    logger.logError("BATTERY_OPT", "ACTION_APPLICATION_DETAILS_SETTINGS failed: ${appEx.message}", appEx)
                }
            }
        }
    }

    fun completeSetup() {
        logger.logProcess("SETUP", "Completing setup from BATTERY_OPTIMIZATION stage")
        appSettings.setSetupCompleted(true)
        _currentStage.value = SetupStage.COMPLETED
    }

    fun startAlpineInstall() {
        viewModelScope.launch {
            logger.logProcess("SETUP_ALPINE", "startAlpineInstall invoked")
            if (alpineManager.isInstalled()) {
                logger.logProcess("SETUP_ALPINE", "Alpine is already installed. Moving to Step 3: BATTERY_OPTIMIZATION.")
                appSettings.setAlpineInstalled(true)
                appSettings.setUseAlpineEnvironment(true)
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    alpineManager.deployMuslBridgingLayer()
                    alpineManager.syncAlpineBinaries()
                }
                _currentStage.value = SetupStage.BATTERY_OPTIMIZATION
                return@launch
            }

            val result = alpineManager.install()
            if (result.isSuccess) {
                logger.logProcess("SETUP_ALPINE", "Alpine installation succeeded. Advancing to Step 3: BATTERY_OPTIMIZATION.")
                appSettings.setAlpineInstalled(true)
                appSettings.setUseAlpineEnvironment(true)
                _currentStage.value = SetupStage.BATTERY_OPTIMIZATION
            } else {
                val err = result.exceptionOrNull()?.message ?: "Installation failed"
                logger.logError("SETUP_ALPINE", "Alpine install error: $err", result.exceptionOrNull())
            }
        }
    }

    fun completeSetupFromAlpine() {
        appSettings.setAlpineInstalled(true)
        appSettings.setUseAlpineEnvironment(true)
        viewModelScope.launch(Dispatchers.IO) {
            alpineManager.deployMuslBridgingLayer()
            alpineManager.syncAlpineBinaries()
        }
        _currentStage.value = SetupStage.BATTERY_OPTIMIZATION
    }

    fun skipAlpineSetup() {
        logger.logProcess("SETUP_ALPINE", "User skipped Alpine Linux setup; using host environment.")
        appSettings.setUseAlpineEnvironment(false)
        _currentStage.value = SetupStage.BATTERY_OPTIMIZATION
    }

    fun triggerAuthSession() {
        if (!isStartingAuthSession.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                logger.logProcess("SETUP_AUTH", "triggerAuthSession invoked (homeDir: ${homeDir.absolutePath})")
                if (authManager.hasSavedCredentials(homeDir)) {
                    logger.logProcess("SETUP_AUTH", "User already authenticated with saved credentials.")
                    credentialMonitorJob?.cancel()
                    credentialMonitorJob = null
                    if (!alpineManager.isInstalled() && appSettings.useAlpineEnvironment.value) {
                        _currentStage.value = SetupStage.ALPINE_SETUP
                    } else {
                        _currentStage.value = SetupStage.BATTERY_OPTIMIZATION
                    }
                    return@launch
                }
                ptyAuthManager.startAuthSession(viewModelScope)
            } finally {
                isStartingAuthSession.set(false)
            }
        }
    }

    fun retryAuthGeneration() {
        viewModelScope.launch(Dispatchers.IO) {
            logger.logProcess("SETUP_AUTH", "User clicked retry/regenerate auth link")
            ptyAuthManager.startAuthSession(viewModelScope)
        }
    }

    fun copyDiagnosticLogs(): Boolean {
        return logger.copyToClipboard()
    }

    fun submitAuthCode(code: String, onComplete: (Boolean) -> Unit) {
        logger.logProcess("SETUP_AUTH", "submitAuthCode called with input length ${code.length}")
        credentialMonitorJob?.cancel()
        credentialMonitorJob = null
        ptyAuthManager.submitAuthCode(code, viewModelScope) { success ->
            if (success) {
                logger.logProcess("SETUP_AUTH", "Authentication successful! Credentials confirmed on disk.")
                // Reset any running chat session so the new credentials take effect immediately without requiring a manual new chat tab
                val streamManager = com.androidworkspace.chat.StreamJsonManager.getInstance(getApplication())
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    streamManager.resetConversationSession()
                }
                if (!alpineManager.isInstalled() && appSettings.useAlpineEnvironment.value) {
                    logger.logProcess("SETUP_AUTH", "Advancing to Step 2: ALPINE_SETUP.")
                    _currentStage.value = SetupStage.ALPINE_SETUP
                } else {
                    logger.logProcess("SETUP_AUTH", "Advancing to Step 3: BATTERY_OPTIMIZATION.")
                    _currentStage.value = SetupStage.BATTERY_OPTIMIZATION
                }
                onComplete(true)
            } else {
                logger.logError("SETUP_AUTH", "Authentication submission failed.", null)
                if (_currentStage.value == SetupStage.AUTH_LOGIN) {
                    startCredentialMonitor()
                }
                onComplete(false)
            }
        }
    }

    fun skipLoginAndComplete() {
        logger.logProcess("SETUP_AUTH", "User skipped login.")
        credentialMonitorJob?.cancel()
        credentialMonitorJob = null
        ptyAuthManager.terminate()
        if (!alpineManager.isInstalled() && appSettings.useAlpineEnvironment.value) {
            _currentStage.value = SetupStage.ALPINE_SETUP
        } else {
            _currentStage.value = SetupStage.BATTERY_OPTIMIZATION
        }
    }

    fun openBrowser(url: String) {
        val scheme = url.substringBefore("://", "https").ifBlank { "https" }
        val host = runCatching { java.net.URI(url).host }.getOrNull()
            ?: url.substringAfter("://", "").substringBefore("/").substringBefore("?").ifBlank { "unknown" }
        logger.logProcess("SETUP_AUTH", "Opening auth URL in browser: $scheme://$host (${url.length} chars)")
        authManager.launchCustomTab(url)
    }

    override fun onCleared() {
        super.onCleared()
        credentialMonitorJob?.cancel()
        ptyAuthManager.terminate()
    }
}
