package com.androidworkspace.ui.settings

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.androidworkspace.model.ModelOption
import com.androidworkspace.chat.StreamJsonManager
import com.androidworkspace.runtime.AgyProcessManager
import com.androidworkspace.runtime.AlpineInstallState
import com.androidworkspace.runtime.AlpineManager
import com.androidworkspace.runtime.AuthManager
import com.androidworkspace.runtime.EnvironmentBootstrapper
import com.androidworkspace.runtime.GlibcSymlinkManager
import com.androidworkspace.service.AppSettings
import com.androidworkspace.service.ChatLogger
import com.androidworkspace.service.ConversationManager
import com.androidworkspace.service.EngineUpdateManager
import com.androidworkspace.service.UpdateInfo
import com.androidworkspace.ui.terminal.TerminalSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.nio.file.Files

data class StorageBreakdown(
    val appBinariesMb: Long = 0L,
    val engineUpdatesMb: Long = 0L,
    val alpineMb: Long = 0L,
    val conversationsMb: Long = 0L,
    val workspacesMb: Long = 0L,
    val cacheMb: Long = 0L,
    val totalMb: Long = 0L
)

data class McpServerItem(
    val name: String,
    val transport: String = "stdio",
    val target: String = "",
    val enabled: Boolean = true,
    val statusText: String = ""
)

data class PluginItem(
    val name: String,
    val marketplace: String = "",
    val version: String = "",
    val description: String = "",
    val enabled: Boolean = true
)

enum class EcosystemConfigCategory {
    SKILL,
    RULE,
    HOOK
}

data class EcosystemConfigItem(
    val name: String,
    val path: String,
    val scope: String,
    val category: EcosystemConfigCategory,
    val isManaged: Boolean = false
)

internal fun isValidEcosystemName(name: String): Boolean {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed.startsWith("-")) return false
    if (trimmed.any { it.isWhitespace() || it == '\u0000' }) return false
    return true
}

internal fun isSafeOAuthUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return false
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    val host = uri.host?.lowercase() ?: return false
    return when (scheme) {
        "https" -> host.isNotBlank()
        "http" -> host == "localhost" || host == "127.0.0.1"
        else -> false
    }
}

internal fun validateHooksJson(content: String): String? {
    val trimmed = content.trim()
    if (trimmed.isEmpty()) return "hooks.json cannot be empty"
    return try {
        when {
            trimmed.startsWith("{") -> {
                JSONObject(trimmed)
                null
            }
            trimmed.startsWith("[") -> {
                JSONArray(trimmed)
                null
            }
            else -> "hooks.json must be a valid JSON object or array"
        }
    } catch (e: Exception) {
        e.message ?: "Invalid JSON syntax"
    }
}

internal fun resolveSafeChildFile(baseDir: File, relativeName: String): File? {
    val trimmed = relativeName.trim()
    if (trimmed.isEmpty() ||
        trimmed.contains("..") ||
        trimmed.contains("/") ||
        trimmed.contains("\\") ||
        trimmed.contains('\u0000')
    ) {
        return null
    }
    val baseCanonical = runCatching { baseDir.canonicalFile }.getOrNull() ?: return null
    val target = File(baseCanonical, trimmed)
    val targetCanonical = runCatching { target.canonicalPath }.getOrNull() ?: return null
    val prefix = baseCanonical.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
    return if (targetCanonical.startsWith(prefix)) File(targetCanonical) else null
}

internal fun parseMcpListOutput(output: String): List<McpServerItem> {
    val trimmed = output.trim()
    if (trimmed.isEmpty() || trimmed.contains("No MCP servers configured", ignoreCase = true)) {
        return emptyList()
    }
    if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
        runCatching {
            val array = if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                JSONObject(trimmed).optJSONArray("servers") ?: JSONArray()
            }
            val parsed = mutableListOf<McpServerItem>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                if (name.isBlank()) continue
                val url = obj.optString("url", "").trim()
                val command = obj.optString("command", "").trim()
                val transport = obj.optString("type", obj.optString("transport", if (url.isNotBlank()) "http" else "stdio"))
                val enabled = if (obj.has("enabled")) obj.optBoolean("enabled", true) else !obj.optBoolean("disabled", false)
                parsed += McpServerItem(
                    name = name,
                    transport = transport,
                    target = url.ifBlank { command },
                    enabled = enabled,
                    statusText = obj.optString("status", "")
                )
            }
            return parsed
        }
    }

    val urlRegex = Regex("""https?://[^\s)\]]+""", RegexOption.IGNORE_CASE)
    val results = mutableListOf<McpServerItem>()
    for (rawLine in trimmed.lines()) {
        val line = rawLine.trim()
        if (line.isEmpty() ||
            line.startsWith("---") ||
            line.startsWith("===") ||
            line.startsWith("Configured MCP", ignoreCase = true) ||
            line.startsWith("Name", ignoreCase = true) && line.contains("Type", ignoreCase = true)
        ) {
            continue
        }
        val cleaned = line.trimStart('✓', '✔', '✗', '×', '•', '-', '*', ' ')
        if (cleaned.isBlank()) continue

        val isDisabled = line.startsWith("✗") ||
            line.startsWith("×") ||
            Regex("""\bdisabled\b""", RegexOption.IGNORE_CASE).containsMatchIn(line)

        val namePart = cleaned.substringBefore(":").substringBefore("|").substringBefore("(").trim()
            .split(Regex("""\s+""")).firstOrNull().orEmpty()
        if (namePart.isBlank()) continue

        val matchedUrl = urlRegex.find(cleaned)?.value
        val isHttp = matchedUrl != null || Regex("""\bhttp\b""", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)
        val transport = if (isHttp) "http" else "stdio"
        val target = matchedUrl ?: cleaned.substringAfter(":", "").trim()

        results += McpServerItem(
            name = namePart,
            transport = transport,
            target = target,
            enabled = !isDisabled,
            statusText = if (isDisabled) "disabled" else "enabled"
        )
    }
    return results
}

internal fun parseCommandArgs(rawArgs: String): List<String> {
    val result = mutableListOf<String>()
    val current = StringBuilder()
    var inSingleQuote = false
    var inDoubleQuote = false
    var escaping = false
    var tokenStarted = false

    for (ch in rawArgs) {
        if (escaping) {
            current.append(ch)
            escaping = false
            tokenStarted = true
            continue
        }

        when {
            inSingleQuote -> {
                if (ch == '\'') {
                    inSingleQuote = false
                } else {
                    current.append(ch)
                }
                tokenStarted = true
            }
            inDoubleQuote -> {
                when (ch) {
                    '"' -> inDoubleQuote = false
                    '\\' -> escaping = true
                    else -> current.append(ch)
                }
                tokenStarted = true
            }
            else -> {
                when {
                    ch.isWhitespace() -> {
                        if (tokenStarted) {
                            result.add(current.toString())
                            current.setLength(0)
                            tokenStarted = false
                        }
                    }
                    ch == '\'' -> {
                        inSingleQuote = true
                        tokenStarted = true
                    }
                    ch == '"' -> {
                        inDoubleQuote = true
                        tokenStarted = true
                    }
                    ch == '\\' -> {
                        escaping = true
                        tokenStarted = true
                    }
                    else -> {
                        current.append(ch)
                        tokenStarted = true
                    }
                }
            }
        }
    }

    if (escaping) {
        throw IllegalArgumentException("Trailing escape character in arguments")
    }
    if (inSingleQuote || inDoubleQuote) {
        throw IllegalArgumentException("Unclosed quote in arguments")
    }
    if (tokenStarted) {
        result.add(current.toString())
    }
    return result
}

internal fun parsePluginListJson(jsonStr: String): List<PluginItem> {
    val trimmed = jsonStr.trim()
    if (trimmed.isEmpty() || trimmed == "[]") return emptyList()
    return runCatching {
        val array = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val obj = JSONObject(trimmed)
                obj.optJSONArray("plugins") ?: obj.optJSONArray("items") ?: JSONArray()
            }
            else -> return emptyList()
        }
        val list = mutableListOf<PluginItem>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val name = obj.optString("name", obj.optString("id", "")).trim()
            if (name.isBlank()) continue
            val marketplace = obj.optString("marketplace", obj.optString("source", "")).trim()
            val version = obj.optString("version", "").trim()
            val description = obj.optString("description", "").trim()
            val enabled = if (obj.has("enabled")) {
                obj.optBoolean("enabled", true)
            } else {
                !obj.optBoolean("disabled", false)
            }
            list += PluginItem(
                name = name,
                marketplace = marketplace,
                version = version,
                description = description,
                enabled = enabled
            )
        }
        list
    }.getOrDefault(emptyList())
}

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val appSettings = AppSettings.getInstance(application)
    private val conversationManager = ConversationManager(application)
    private val updateManager = EngineUpdateManager.getInstance(application)
    private val alpineManager = AlpineManager.getInstance(application)
    private val processManager by lazy {
        AgyProcessManager(GlibcSymlinkManager(getApplication()), EnvironmentBootstrapper(getApplication()))
    }

    val activeWorkspace: StateFlow<String> = appSettings.activeWorkspace
    val selectedModel: StateFlow<String> = appSettings.selectedModel
    val reasoningEffort: StateFlow<String> = appSettings.reasoningEffort
    val permissionMode: StateFlow<String> = appSettings.permissionMode
    val executionMode: StateFlow<String> = appSettings.executionMode
    val queuedMessagesMode: StateFlow<String> = appSettings.queuedMessagesMode
    val sandboxMode: StateFlow<Boolean> = appSettings.sandboxMode
    val cachedEngineVersion: StateFlow<String> = appSettings.cachedEngineVersion
    val showLoggerButton: StateFlow<Boolean> = appSettings.showLoggerButton
    val showTerminalButton: StateFlow<Boolean> = appSettings.showTerminalButton
    val showThinking: StateFlow<Boolean> = appSettings.showThinking
    val terminalFontSizeSp: StateFlow<Int> = appSettings.terminalFontSizeSp
    val themeMode: StateFlow<String> = appSettings.themeMode
    val voiceAutoReadAloud: StateFlow<Boolean> = appSettings.voiceAutoReadAloud
    val voiceNarrateToolSteps: StateFlow<Boolean> = appSettings.voiceNarrateToolSteps
    val voiceTtsSpeechRate: StateFlow<Float> = appSettings.voiceTtsSpeechRate
    val voiceHandsFreeDuplex: StateFlow<Boolean> = appSettings.voiceHandsFreeDuplex

    private val _hasGoogleCredentials = MutableStateFlow(false)
    val hasGoogleCredentials: StateFlow<Boolean> = _hasGoogleCredentials.asStateFlow()

    val useAlpineEnvironment: StateFlow<Boolean> = appSettings.useAlpineEnvironment
    val alpineInstallState: StateFlow<AlpineInstallState> = alpineManager.installState

    private val _isAlpineInstalled = MutableStateFlow(false)
    val isAlpineInstalled: StateFlow<Boolean> = _isAlpineInstalled.asStateFlow()

    private val _isBatteryOptimizationIgnored = MutableStateFlow(checkBatteryOptimizationIgnored())
    val isBatteryOptimizationIgnored: StateFlow<Boolean> = _isBatteryOptimizationIgnored.asStateFlow()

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
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            try {
                val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallbackIntent)
            } catch (fallbackEx: Exception) {
                try {
                    val appDetailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(appDetailsIntent)
                } catch (ignored: Exception) {}
            }
        }
    }

    val isCheckingUpdate: StateFlow<Boolean> = updateManager.isChecking
    val isDownloadingUpdate: StateFlow<Boolean> = updateManager.isDownloading
    val downloadProgress: StateFlow<Float> = updateManager.downloadProgress
    val latestUpdateInfo: StateFlow<UpdateInfo?> = updateManager.latestUpdateInfo

    private val dynamicModelRepo = com.androidworkspace.runtime.DynamicModelRepository.getInstance(application)

    val availableModels: StateFlow<List<ModelOption>> = dynamicModelRepo.availableModels
    val unavailableModels: StateFlow<List<ModelOption>> = dynamicModelRepo.unavailableModels
    val quotaInfo: StateFlow<com.androidworkspace.runtime.QuotaInfo> = dynamicModelRepo.quotaInfo
    val isRefreshingModels: StateFlow<Boolean> = dynamicModelRepo.isRefreshing
    val modelRefreshError: StateFlow<String?> = dynamicModelRepo.lastError

    private val _storageBreakdown = MutableStateFlow(StorageBreakdown())
    val storageBreakdown: StateFlow<StorageBreakdown> = _storageBreakdown.asStateFlow()

    private val maintenanceMutex = Mutex()
    private val _isMaintenanceInProgress = MutableStateFlow(false)
    val isMaintenanceInProgress: StateFlow<Boolean> = _isMaintenanceInProgress.asStateFlow()

    // --- Ecosystem: MCP Servers ---
    private val _mcpServers = MutableStateFlow<List<McpServerItem>>(emptyList())
    val mcpServers: StateFlow<List<McpServerItem>> = _mcpServers.asStateFlow()

    private val _isLoadingMcp = MutableStateFlow(false)
    val isLoadingMcp: StateFlow<Boolean> = _isLoadingMcp.asStateFlow()

    private val _mcpActionInProgress = MutableStateFlow(false)
    val mcpActionInProgress: StateFlow<Boolean> = _mcpActionInProgress.asStateFlow()

    private val _mcpStatusMessage = MutableStateFlow<String?>(null)
    val mcpStatusMessage: StateFlow<String?> = _mcpStatusMessage.asStateFlow()

    // --- Ecosystem: Plugins ---
    private val _plugins = MutableStateFlow<List<PluginItem>>(emptyList())
    val plugins: StateFlow<List<PluginItem>> = _plugins.asStateFlow()

    private val _isLoadingPlugins = MutableStateFlow(false)
    val isLoadingPlugins: StateFlow<Boolean> = _isLoadingPlugins.asStateFlow()

    private val _pluginActionInProgress = MutableStateFlow(false)
    val pluginActionInProgress: StateFlow<Boolean> = _pluginActionInProgress.asStateFlow()

    private val _pluginStatusMessage = MutableStateFlow<String?>(null)
    val pluginStatusMessage: StateFlow<String?> = _pluginStatusMessage.asStateFlow()

    // --- Ecosystem: Skills, Rules & Hooks ---
    private val _ecosystemConfigs = MutableStateFlow<List<EcosystemConfigItem>>(emptyList())
    val ecosystemConfigs: StateFlow<List<EcosystemConfigItem>> = _ecosystemConfigs.asStateFlow()

    private val _isLoadingConfigs = MutableStateFlow(false)
    val isLoadingConfigs: StateFlow<Boolean> = _isLoadingConfigs.asStateFlow()

    private val _configStatusMessage = MutableStateFlow<String?>(null)
    val configStatusMessage: StateFlow<String?> = _configStatusMessage.asStateFlow()

    init {
        refreshStorageInfo()
        refreshInstallStatus()
        refreshAuthStatus()
        // Auto-refresh dynamic models on init
        viewModelScope.launch {
            dynamicModelRepo.refreshModelsAndQuota()
        }
        viewModelScope.launch {
            alpineInstallState.collect { state ->
                if (state is AlpineInstallState.Ready || state is AlpineInstallState.NotInstalled) {
                    refreshInstallStatus()
                }
            }
        }
    }

    fun refreshModels() {
        viewModelScope.launch {
            dynamicModelRepo.refreshModelsAndQuota(forceRefresh = true)
        }
    }

    fun selectModel(modelId: String) {
        appSettings.setModel(modelId)
    }

    fun selectEffort(effort: String) {
        appSettings.setReasoningEffort(effort)
    }

    fun selectPermissionMode(mode: String) {
        appSettings.setPermissionMode(mode)
    }

    fun setExecutionMode(mode: String) {
        appSettings.setExecutionMode(mode)
    }

    fun setQueuedMessagesMode(mode: String) {
        appSettings.setQueuedMessagesMode(mode)
    }

    fun setSandboxMode(enabled: Boolean) {
        appSettings.setSandboxMode(enabled)
    }

    fun setShowLoggerButton(show: Boolean) {
        appSettings.setShowLoggerButton(show)
    }

    fun setShowTerminalButton(show: Boolean) {
        appSettings.setShowTerminalButton(show)
    }

    fun setShowThinking(show: Boolean) {
        appSettings.setShowThinking(show)
    }

    fun setTerminalFontSizeSp(sizeSp: Int) {
        appSettings.setTerminalFontSizeSp(sizeSp.coerceIn(8, 28))
    }

    fun setThemeMode(mode: String) {
        appSettings.setThemeMode(mode)
    }

    fun setVoiceAutoReadAloud(enabled: Boolean) {
        appSettings.setVoiceAutoReadAloud(enabled)
    }

    fun setVoiceNarrateToolSteps(enabled: Boolean) {
        appSettings.setVoiceNarrateToolSteps(enabled)
    }

    fun setVoiceTtsSpeechRate(rate: Float) {
        appSettings.setVoiceTtsSpeechRate(rate)
    }

    fun setVoiceHandsFreeDuplex(enabled: Boolean) {
        appSettings.setVoiceHandsFreeDuplex(enabled)
    }

    fun refreshAuthStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val homeDir = File(app.filesDir, "home")
            val hasCreds = runCatching {
                AuthManager(app).hasSavedCredentials(homeDir)
            }.getOrDefault(false)
            _hasGoogleCredentials.value = hasCreds
        }
    }

    fun setUseAlpineEnvironment(enabled: Boolean) {
        appSettings.setUseAlpineEnvironment(enabled)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                EnvironmentBootstrapper(getApplication()).setupFilesystem()
            }
        }
    }

    fun refreshInstallStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val installed = alpineManager.isInstalled()
            _isAlpineInstalled.value = installed
            if (appSettings.alpineInstalled.value != installed) {
                appSettings.setAlpineInstalled(installed)
            }
        }
    }

    fun installAlpine(onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val res = alpineManager.install()
            if (res.isSuccess) {
                appSettings.setAlpineInstalled(true)
                appSettings.setUseAlpineEnvironment(true)
                _isAlpineInstalled.value = true
                withContext(Dispatchers.IO) {
                    runCatching {
                        EnvironmentBootstrapper(getApplication()).setupFilesystem()
                    }
                }
            } else {
                val installed = withContext(Dispatchers.IO) { alpineManager.isInstalled() }
                _isAlpineInstalled.value = installed
                appSettings.setAlpineInstalled(installed)
            }
            refreshStorageInfo()
            onDone(res.isSuccess)
        }
    }

    fun uninstallAlpine(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            alpineManager.uninstall()
            appSettings.setAlpineInstalled(false)
            appSettings.setUseAlpineEnvironment(false)
            _isAlpineInstalled.value = false
            withContext(Dispatchers.IO) {
                runCatching {
                    EnvironmentBootstrapper(getApplication()).setupFilesystem()
                }
            }
            refreshStorageInfo()
            onDone()
        }
    }

    fun checkForUpdates(onResult: (UpdateInfo?) -> Unit = {}) {
        viewModelScope.launch {
            val result = updateManager.checkForUpdates()
            onResult(result.getOrNull())
        }
    }

    fun downloadAndInstallUpdate(downloadUrl: String, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val res = updateManager.downloadAndInstall(downloadUrl)
            val success = res.isSuccess
            if (success) {
                refreshStorageInfo()
            }
            onComplete(success)
        }
    }

    fun revertToBundledEngine(onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                updateManager.revertToBundledEngine()
            }
            refreshStorageInfo()
            onDone(success)
        }
    }

    fun reinstallEngine(onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val res = updateManager.ensureEngineInstalled(forceReinstall = true)
            if (res.isSuccess) {
                refreshStorageInfo()
            }
            onDone(res.isSuccess)
        }
    }

    fun openUpdateInBrowser() {
        updateManager.openUpdateInBrowser()
    }

    fun refreshStorageInfo() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val nativeLibDir = File(app.applicationInfo.nativeLibraryDir)
            val updatesDir = File(app.filesDir, "updates")
            val alpineDir = File(app.filesDir, "alpine")
            val brainDir = File(app.filesDir, "home/.gemini/antigravity-cli/brain")
            val workspacesDir = File(app.filesDir, "home/workspaces")
            val cacheDir = app.cacheDir

            val binariesBytes = calculateDirSize(nativeLibDir, maxDepth = 2)
            val updatesBytes = calculateDirSize(updatesDir, maxDepth = 3)
            val alpineBytes = calculateDirSize(alpineDir, maxDepth = 4)
            val brainBytes = calculateDirSize(brainDir, maxDepth = 5)
            val workspacesBytes = calculateDirSize(workspacesDir, maxDepth = 4)
            val cacheBytes = calculateDirSize(cacheDir, maxDepth = 4)

            val totalBytes = binariesBytes + updatesBytes + alpineBytes + brainBytes + workspacesBytes + cacheBytes

            val breakdown = StorageBreakdown(
                appBinariesMb = binariesBytes / (1024 * 1024),
                engineUpdatesMb = updatesBytes / (1024 * 1024),
                alpineMb = alpineBytes / (1024 * 1024),
                conversationsMb = brainBytes / (1024 * 1024),
                workspacesMb = workspacesBytes / (1024 * 1024),
                cacheMb = cacheBytes / (1024 * 1024),
                totalMb = totalBytes / (1024 * 1024)
            )
            _storageBreakdown.value = breakdown
        }
    }

    fun clearBrainCache(onDone: () -> Unit) {
        if (!maintenanceMutex.tryLock()) return
        _isMaintenanceInProgress.value = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val brainDir = File(getApplication<Application>().filesDir, "home/.gemini/antigravity-cli/brain")
                    if (brainDir.exists()) {
                        brainDir.deleteRecursively()
                        brainDir.mkdirs()
                    }
                    val cacheDir = getApplication<Application>().cacheDir
                    if (cacheDir.exists()) {
                        cacheDir.deleteRecursively()
                        cacheDir.mkdirs()
                    }
                }
                appSettings.setTargetConversation(null)
                refreshStorageInfo()
                onDone()
            } finally {
                _isMaintenanceInProgress.value = false
                maintenanceMutex.unlock()
            }
        }
    }

    fun resetAllData(onDone: () -> Unit) {
        if (!maintenanceMutex.tryLock()) return
        _isMaintenanceInProgress.value = true
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                // Stop active chat and terminal sessions cleanly before wiping directories
                runCatching {
                    StreamJsonManager.getInstance(app).logout()
                }
                runCatching {
                    TerminalSessionManager.killAllSessions()
                }

                withContext(Dispatchers.IO) {
                    val homeDir = File(app.filesDir, "home")
                    // Purge credentials across all candidate directories
                    AuthManager(app).purgeCredentials(homeDir)

                    if (homeDir.exists()) {
                        homeDir.deleteRecursively()
                    }
                    homeDir.mkdirs()

                    val updatesDir = File(app.filesDir, "updates")
                    if (updatesDir.exists()) {
                        updatesDir.deleteRecursively()
                    }
                    val alpineDir = File(app.filesDir, "alpine")
                    if (alpineDir.exists()) {
                        alpineDir.deleteRecursively()
                    }
                    val logsDir = File(app.filesDir, "logs")
                    if (logsDir.exists()) {
                        logsDir.deleteRecursively()
                    }
                    val savedWorkspaces = File(app.filesDir, "saved_workspaces.json")
                    if (savedWorkspaces.exists()) {
                        savedWorkspaces.delete()
                    }
                    val cacheDir = app.cacheDir
                    if (cacheDir.exists()) {
                        cacheDir.deleteRecursively()
                    }
                    cacheDir.mkdirs()

                    appSettings.setActiveWorkspace(homeDir.absolutePath)
                    appSettings.setTargetConversation(null)
                    appSettings.setAlpineInstalled(false)
                    appSettings.setUseAlpineEnvironment(true)
                    appSettings.setCachedEngineVersion(EngineUpdateManager.CURRENT_ENGINE_VERSION)
                    _isAlpineInstalled.value = false

                    ChatLogger.getInstance(app).clear()
                    updateManager.clearUpdateState()

                    EnvironmentBootstrapper(app).setupFilesystem()
                    GlibcSymlinkManager(app).ensureSymlinks()
                }
                dynamicModelRepo.clearCache()
                refreshStorageInfo()
                appSettings.setSetupCompleted(false)
                onDone()
            } finally {
                _isMaintenanceInProgress.value = false
                maintenanceMutex.unlock()
            }
        }
    }

    // =========================================================================
    // Antigravity Ecosystem: MCP Servers (ULT-B2-01)
    // =========================================================================

    fun clearMcpStatus() {
        _mcpStatusMessage.update { null }
    }

    fun loadMcpServers() {
        if (_isLoadingMcp.value) return
        viewModelScope.launch {
            _isLoadingMcp.update { true }
            _mcpStatusMessage.update { null }
            try {
                val result = processManager.executeWithTimeout(30_000L, "mcp", "list")
                if (result.exitCode == 0) {
                    _mcpServers.update { parseMcpListOutput(result.stdout) }
                } else {
                    val err = result.stderr.ifBlank { result.stdout }.ifBlank { "Failed to list MCP servers (exit ${result.exitCode})" }
                    _mcpStatusMessage.update { err }
                }
            } catch (e: Exception) {
                _mcpStatusMessage.update { e.message ?: "Failed to list MCP servers" }
            } finally {
                _isLoadingMcp.update { false }
            }
        }
    }

    fun addMcpServer(
        name: String,
        transport: String,
        commandOrUrl: String,
        extraArgs: String,
        envOrHeaders: List<Pair<String, String>>,
        onComplete: (Boolean) -> Unit = {}
    ) {
        val trimmedName = name.trim()
        val trimmedTarget = commandOrUrl.trim()
        val normalizedTransport = if (transport.equals("http", ignoreCase = true)) "http" else "stdio"

        if (!isValidEcosystemName(trimmedName)) {
            _mcpStatusMessage.update { "Invalid server name: must be non-empty, have no spaces, and not start with '-'" }
            onComplete(false)
            return
        }
        if (trimmedTarget.isEmpty()) {
            _mcpStatusMessage.update { if (normalizedTransport == "http") "URL cannot be empty" else "Command cannot be empty" }
            onComplete(false)
            return
        }
        if (normalizedTransport == "http" && !isSafeOAuthUrl(trimmedTarget)) {
            _mcpStatusMessage.update { "HTTP MCP URL must use https:// or http://localhost / http://127.0.0.1" }
            onComplete(false)
            return
        }
        val parsedExtraArgs = if (normalizedTransport == "stdio" && extraArgs.isNotBlank()) {
            try {
                parseCommandArgs(extraArgs)
            } catch (e: IllegalArgumentException) {
                _mcpStatusMessage.update { e.message ?: "Invalid command arguments" }
                onComplete(false)
                return
            }
        } else {
            emptyList()
        }

        viewModelScope.launch {
            _mcpActionInProgress.update { true }
            _mcpStatusMessage.update { null }
            var success = false
            try {
                val cmdArgs = mutableListOf("mcp", "add", "-t", normalizedTransport)
                for ((k, v) in envOrHeaders) {
                    val key = k.trim()
                    val value = v.trim()
                    if (key.isEmpty()) continue
                    if (normalizedTransport == "http") {
                        cmdArgs.add("-H")
                        cmdArgs.add("$key: $value")
                    } else {
                        cmdArgs.add("-e")
                        cmdArgs.add("$key=$value")
                    }
                }
                cmdArgs.add(trimmedName)
                if (normalizedTransport == "stdio") {
                    cmdArgs.add("--")
                }
                cmdArgs.add(trimmedTarget)
                if (parsedExtraArgs.isNotEmpty()) {
                    cmdArgs.addAll(parsedExtraArgs)
                }

                val result = processManager.executeWithTimeout(30_000L, *cmdArgs.toTypedArray())
                if (result.exitCode == 0) {
                    success = true
                    _mcpStatusMessage.update { "Saved MCP server '$trimmedName'" }
                } else {
                    _mcpStatusMessage.update {
                        result.stderr.ifBlank { result.stdout }.ifBlank { "Failed to add MCP server (exit ${result.exitCode})" }
                    }
                }
            } catch (e: Exception) {
                _mcpStatusMessage.update { e.message ?: "Failed to add MCP server" }
            } finally {
                _mcpActionInProgress.update { false }
            }
            if (success) {
                loadMcpServers()
            }
            onComplete(success)
        }
    }

    fun toggleMcpServer(name: String, enable: Boolean) {
        val trimmedName = name.trim()
        if (!isValidEcosystemName(trimmedName)) {
            _mcpStatusMessage.update { "Invalid server name" }
            return
        }
        viewModelScope.launch {
            _mcpActionInProgress.update { true }
            _mcpStatusMessage.update { null }
            var success = false
            try {
                val subcommand = if (enable) "enable" else "disable"
                val result = processManager.executeWithTimeout(20_000L, "mcp", subcommand, trimmedName)
                if (result.exitCode == 0) {
                    success = true
                    _mcpServers.update { list ->
                        list.map { if (it.name == trimmedName) it.copy(enabled = enable) else it }
                    }
                } else {
                    _mcpStatusMessage.update {
                        result.stderr.ifBlank { result.stdout }.ifBlank { "Failed to $subcommand '$trimmedName'" }
                    }
                }
            } catch (e: Exception) {
                _mcpStatusMessage.update { e.message ?: "Failed to update MCP server" }
            } finally {
                _mcpActionInProgress.update { false }
            }
            if (success) {
                loadMcpServers()
            }
        }
    }

    fun removeMcpServer(name: String) {
        val trimmedName = name.trim()
        if (!isValidEcosystemName(trimmedName)) {
            _mcpStatusMessage.update { "Invalid server name" }
            return
        }
        viewModelScope.launch {
            _mcpActionInProgress.update { true }
            _mcpStatusMessage.update { null }
            var success = false
            try {
                val result = processManager.executeWithTimeout(20_000L, "mcp", "remove", trimmedName)
                if (result.exitCode == 0) {
                    success = true
                    _mcpStatusMessage.update { "Removed MCP server '$trimmedName'" }
                } else {
                    _mcpStatusMessage.update {
                        result.stderr.ifBlank { result.stdout }.ifBlank { "Failed to remove '$trimmedName'" }
                    }
                }
            } catch (e: Exception) {
                _mcpStatusMessage.update { e.message ?: "Failed to remove MCP server" }
            } finally {
                _mcpActionInProgress.update { false }
            }
            if (success) {
                loadMcpServers()
            }
        }
    }

    fun signInMcpServer(server: McpServerItem) {
        val candidateUrl = server.target.trim()
        if (isSafeOAuthUrl(candidateUrl)) {
            AuthManager(getApplication()).launchCustomTab(candidateUrl)
            _mcpStatusMessage.update { "Opened browser for '${server.name}'. If the server requires a Bearer token, add it via Authorization header." }
        } else {
            _mcpStatusMessage.update {
                "No valid HTTPS/localhost OAuth URL found for '${server.name}'. Edit the server to add an Authorization header, or run 'agy mcp' in Terminal."
            }
        }
    }

    // =========================================================================
    // Antigravity Ecosystem: Plugins & Marketplaces (ULT-B2-02)
    // =========================================================================

    fun clearPluginStatus() {
        _pluginStatusMessage.update { null }
    }

    fun loadPlugins() {
        if (_isLoadingPlugins.value) return
        viewModelScope.launch {
            _isLoadingPlugins.update { true }
            _pluginStatusMessage.update { null }
            try {
                val result = processManager.executeWithTimeout(30_000L, "plugin", "list", "--json")
                if (result.exitCode == 0) {
                    _plugins.update { parsePluginListJson(result.stdout) }
                } else {
                    _pluginStatusMessage.update {
                        result.stderr.ifBlank { result.stdout }.ifBlank { "Failed to list plugins (exit ${result.exitCode})" }
                    }
                }
            } catch (e: Exception) {
                _pluginStatusMessage.update { e.message ?: "Failed to list plugins" }
            } finally {
                _isLoadingPlugins.update { false }
            }
        }
    }

    fun installPlugin(target: String, onComplete: (Boolean) -> Unit = {}) {
        val trimmedTarget = target.trim()
        if (!isValidEcosystemName(trimmedTarget)) {
            _pluginStatusMessage.update { "Invalid plugin target: must be non-empty, have no spaces, and not start with '-'" }
            onComplete(false)
            return
        }
        viewModelScope.launch {
            _pluginActionInProgress.update { true }
            _pluginStatusMessage.update { null }
            var success = false
            try {
                val result = processManager.executeWithTimeout(60_000L, "plugin", "install", trimmedTarget)
                if (result.exitCode == 0) {
                    success = true
                    _pluginStatusMessage.update { "Installed plugin '$trimmedTarget'" }
                } else {
                    _pluginStatusMessage.update {
                        result.stderr.ifBlank { result.stdout }.ifBlank { "Failed to install '$trimmedTarget'" }
                    }
                }
            } catch (e: Exception) {
                _pluginStatusMessage.update { e.message ?: "Failed to install plugin" }
            } finally {
                _pluginActionInProgress.update { false }
            }
            if (success) {
                loadPlugins()
            }
            onComplete(success)
        }
    }

    fun togglePlugin(name: String, enable: Boolean) {
        val trimmedName = name.trim()
        if (!isValidEcosystemName(trimmedName)) {
            _pluginStatusMessage.update { "Invalid plugin name" }
            return
        }
        viewModelScope.launch {
            _pluginActionInProgress.update { true }
            _pluginStatusMessage.update { null }
            var success = false
            try {
                val subcommand = if (enable) "enable" else "disable"
                val result = processManager.executeWithTimeout(20_000L, "plugin", subcommand, trimmedName)
                if (result.exitCode == 0) {
                    success = true
                    _plugins.update { list ->
                        list.map { if (it.name == trimmedName) it.copy(enabled = enable) else it }
                    }
                } else {
                    _pluginStatusMessage.update {
                        result.stderr.ifBlank { result.stdout }.ifBlank { "Failed to $subcommand '$trimmedName'" }
                    }
                }
            } catch (e: Exception) {
                _pluginStatusMessage.update { e.message ?: "Failed to update plugin" }
            } finally {
                _pluginActionInProgress.update { false }
            }
            if (success) {
                loadPlugins()
            }
        }
    }

    fun uninstallPlugin(name: String) {
        val trimmedName = name.trim()
        if (!isValidEcosystemName(trimmedName)) {
            _pluginStatusMessage.update { "Invalid plugin name" }
            return
        }
        viewModelScope.launch {
            _pluginActionInProgress.update { true }
            _pluginStatusMessage.update { null }
            var success = false
            try {
                val result = processManager.executeWithTimeout(30_000L, "plugin", "uninstall", trimmedName)
                if (result.exitCode == 0) {
                    success = true
                    _pluginStatusMessage.update { "Uninstalled plugin '$trimmedName'" }
                } else {
                    _pluginStatusMessage.update {
                        result.stderr.ifBlank { result.stdout }.ifBlank { "Failed to uninstall '$trimmedName'" }
                    }
                }
            } catch (e: Exception) {
                _pluginStatusMessage.update { e.message ?: "Failed to uninstall plugin" }
            } finally {
                _pluginActionInProgress.update { false }
            }
            if (success) {
                loadPlugins()
            }
        }
    }

    // =========================================================================
    // Antigravity Ecosystem: Skills, Rules & Hooks Viewer/Editor (ULT-B2-03)
    // =========================================================================

    fun clearConfigStatus() {
        _configStatusMessage.update { null }
    }

    fun hasDistinctWorkspace(): Boolean {
        val ws = activeWorkspace.value
        if (ws.isBlank()) return false
        val homeDir = File(getApplication<Application>().filesDir, "home")
        val homeCanonical = runCatching { homeDir.canonicalPath }.getOrElse { homeDir.absolutePath }
        val wsCanonical = runCatching { File(ws).canonicalPath }.getOrElse { ws }
        return wsCanonical != homeCanonical
    }

    fun loadEcosystemConfigs() {
        if (_isLoadingConfigs.value) return
        viewModelScope.launch {
            _isLoadingConfigs.update { true }
            _configStatusMessage.update { null }
            try {
                val items = withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    val homeDir = File(app.filesDir, "home")
                    val workspacePath = activeWorkspace.value
                    val workspaceDir = if (workspacePath.isNotBlank()) File(workspacePath) else null
                    val homeCanonical = runCatching { homeDir.canonicalPath }.getOrElse { homeDir.absolutePath }
                    val workspaceCanonical = workspaceDir?.let { dir ->
                        runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
                    }
                    val scanWorkspace = workspaceDir != null && workspaceCanonical != homeCanonical

                    val seenPaths = HashSet<String>()
                    val collected = mutableListOf<EcosystemConfigItem>()

                    fun addIfUnique(
                        file: File,
                        displayName: String,
                        scope: String,
                        category: EcosystemConfigCategory
                    ) {
                        if (!file.exists() || !file.isFile) return
                        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return
                        if (!seenPaths.add(canonical)) return
                        val isManaged = category == EcosystemConfigCategory.RULE &&
                            (file.name == "progress-narration.md" || file.name == "alpine-environment.md")
                        collected += EcosystemConfigItem(
                            name = displayName,
                            path = canonical,
                            scope = scope,
                            category = category,
                            isManaged = isManaged
                        )
                    }

                    fun scanSkillsDir(dir: File, scope: String) {
                        if (!dir.exists() || !dir.isDirectory) return
                        dir.listFiles()?.sortedBy { it.name }?.forEach { child ->
                            if (child.isDirectory) {
                                val skillMd = File(child, "SKILL.md")
                                addIfUnique(skillMd, "${child.name}/SKILL.md", scope, EcosystemConfigCategory.SKILL)
                            } else if (child.isFile && child.name.endsWith(".md", ignoreCase = true)) {
                                addIfUnique(child, child.name, scope, EcosystemConfigCategory.SKILL)
                            }
                        }
                    }

                    fun scanRulesDir(dir: File, scope: String) {
                        if (!dir.exists() || !dir.isDirectory) return
                        dir.listFiles()?.sortedBy { it.name }?.forEach { child ->
                            if (child.isFile && child.name.endsWith(".md", ignoreCase = true)) {
                                addIfUnique(child, child.name, scope, EcosystemConfigCategory.RULE)
                            }
                        }
                    }

                    if (scanWorkspace && workspaceDir != null) {
                        scanSkillsDir(File(workspaceDir, ".gemini/skills"), "Workspace")
                        scanSkillsDir(File(workspaceDir, ".agents/skills"), "Workspace")
                        addIfUnique(File(workspaceDir, "GEMINI.md"), "GEMINI.md", "Workspace", EcosystemConfigCategory.RULE)
                        addIfUnique(File(workspaceDir, "AGENTS.md"), "AGENTS.md", "Workspace", EcosystemConfigCategory.RULE)
                        scanRulesDir(File(workspaceDir, ".gemini/rules"), "Workspace")
                        scanRulesDir(File(workspaceDir, ".agents/rules"), "Workspace")
                        addIfUnique(File(workspaceDir, ".gemini/hooks.json"), ".gemini/hooks.json", "Workspace", EcosystemConfigCategory.HOOK)
                        addIfUnique(File(workspaceDir, ".agents/hooks.json"), ".agents/hooks.json", "Workspace", EcosystemConfigCategory.HOOK)
                    }

                    // Global paths
                    scanSkillsDir(File(homeDir, ".gemini/config/skills"), "Global")
                    scanSkillsDir(File(homeDir, ".gemini/antigravity-cli/skills"), "Global")
                    scanSkillsDir(File(homeDir, ".gemini/skills"), "Global")
                    scanSkillsDir(File(homeDir, ".agents/skills"), "Global")
                    addIfUnique(File(homeDir, ".gemini/config/GEMINI.md"), "GEMINI.md", "Global", EcosystemConfigCategory.RULE)
                    addIfUnique(File(homeDir, ".gemini/config/AGENTS.md"), "AGENTS.md", "Global", EcosystemConfigCategory.RULE)
                    addIfUnique(File(homeDir, ".gemini/GEMINI.md"), "GEMINI.md", "Global", EcosystemConfigCategory.RULE)
                    scanRulesDir(File(homeDir, ".gemini/config/rules"), "Global")
                    scanRulesDir(File(homeDir, ".gemini/rules"), "Global")
                    scanRulesDir(File(homeDir, ".agents/rules"), "Global")
                    scanRulesDir(File(homeDir, ".gemini/antigravity-cli/rules"), "Global")
                    addIfUnique(File(homeDir, ".gemini/config/hooks.json"), ".gemini/config/hooks.json", "Global", EcosystemConfigCategory.HOOK)
                    addIfUnique(File(homeDir, ".gemini/hooks.json"), ".gemini/hooks.json", "Global", EcosystemConfigCategory.HOOK)
                    addIfUnique(File(homeDir, ".gemini/antigravity-cli/hooks.json"), "antigravity-cli/hooks.json", "Global", EcosystemConfigCategory.HOOK)
                    addIfUnique(File(homeDir, ".agents/hooks.json"), ".agents/hooks.json", "Global", EcosystemConfigCategory.HOOK)

                    collected
                }
                _ecosystemConfigs.update { items }
            } catch (e: Exception) {
                _configStatusMessage.update { e.message ?: "Failed to scan configuration files" }
            } finally {
                _isLoadingConfigs.update { false }
            }
        }
    }

    suspend fun readEcosystemConfigContent(item: EcosystemConfigItem): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(item.path)
            val allowedRoots = allowedConfigRoots()
            val canonical = file.canonicalPath
            val isAllowed = allowedRoots.any { root ->
                val rootPrefix = root.canonicalPath.let { if (it.endsWith(File.separator)) it else it + File.separator }
                canonical.startsWith(rootPrefix)
            }
            require(isAllowed) { "Access denied outside workspace/home configuration directories" }
            file.readText()
        }
    }

    fun saveEcosystemConfigContent(
        item: EcosystemConfigItem,
        content: String,
        onComplete: (Boolean, String?) -> Unit
    ) {
        if (item.category == EcosystemConfigCategory.HOOK) {
            val jsonError = validateHooksJson(content)
            if (jsonError != null) {
                onComplete(false, jsonError)
                return
            }
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(item.path)
                    val allowedRoots = allowedConfigRoots()
                    val canonical = file.canonicalPath
                    val isAllowed = allowedRoots.any { root ->
                        val rootPrefix = root.canonicalPath.let { if (it.endsWith(File.separator)) it else it + File.separator }
                        canonical.startsWith(rootPrefix)
                    }
                    require(isAllowed) { "Path traversal rejected" }
                    file.parentFile?.mkdirs()
                    file.writeText(content)
                }
            }
            if (result.isSuccess) {
                _configStatusMessage.update { "Saved ${item.name}" }
                loadEcosystemConfigs()
                onComplete(true, null)
            } else {
                val msg = result.exceptionOrNull()?.message ?: "Failed to save file"
                _configStatusMessage.update { msg }
                onComplete(false, msg)
            }
        }
    }

    fun createEcosystemConfig(
        category: EcosystemConfigCategory,
        rawName: String,
        useWorkspaceScope: Boolean,
        initialContent: String,
        onComplete: (Boolean, EcosystemConfigItem?, String?) -> Unit
    ) {
        val workspacePath = activeWorkspace.value
        if (useWorkspaceScope && workspacePath.isBlank()) {
            onComplete(false, null, "No active workspace selected")
            return
        }
        if (category == EcosystemConfigCategory.HOOK) {
            val jsonError = validateHooksJson(initialContent)
            if (jsonError != null) {
                onComplete(false, null, jsonError)
                return
            }
        }

        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val homeDir = File(getApplication<Application>().filesDir, "home")
                    val homeCanonical = runCatching { homeDir.canonicalPath }.getOrElse { homeDir.absolutePath }
                    val workspaceCanonical = if (workspacePath.isNotBlank()) {
                        runCatching { File(workspacePath).canonicalPath }.getOrElse { workspacePath }
                    } else {
                        null
                    }
                    val effectiveWorkspaceScope =
                        useWorkspaceScope && workspaceCanonical != null && workspaceCanonical != homeCanonical
                    val rootDir = if (effectiveWorkspaceScope) File(workspacePath) else homeDir
                    val scopeLabel = if (effectiveWorkspaceScope) "Workspace" else "Global"

                    val targetFile: File
                    val displayName: String

                    when (category) {
                        EcosystemConfigCategory.SKILL -> {
                            val baseDir = if (effectiveWorkspaceScope) {
                                File(rootDir, ".agents/skills")
                            } else {
                                File(rootDir, ".gemini/config/skills")
                            }
                            baseDir.mkdirs()
                            val skillDir = resolveSafeChildFile(baseDir, rawName)
                                ?: throw IllegalArgumentException("Invalid skill name")
                            val skillFile = resolveSafeChildFile(skillDir, "SKILL.md")
                                ?: throw IllegalArgumentException("Invalid skill file path")
                            skillFile.parentFile?.mkdirs()
                            targetFile = skillFile
                            displayName = "${skillDir.name}/SKILL.md"
                        }
                        EcosystemConfigCategory.RULE -> {
                            val baseDir = if (effectiveWorkspaceScope) {
                                File(rootDir, ".agents/rules")
                            } else {
                                File(rootDir, ".gemini/config/rules")
                            }
                            baseDir.mkdirs()
                            val fileName = rawName.trim().let {
                                if (it.endsWith(".md", ignoreCase = true)) it else "$it.md"
                            }
                            targetFile = resolveSafeChildFile(baseDir, fileName)
                                ?: throw IllegalArgumentException("Invalid rule name")
                            targetFile.parentFile?.mkdirs()
                            displayName = targetFile.name
                        }
                        EcosystemConfigCategory.HOOK -> {
                            val baseDir = if (effectiveWorkspaceScope) {
                                File(rootDir, ".agents")
                            } else {
                                File(rootDir, ".gemini/config")
                            }
                            baseDir.mkdirs()
                            targetFile = resolveSafeChildFile(baseDir, "hooks.json")
                                ?: throw IllegalArgumentException("Invalid hooks file path")
                            targetFile.parentFile?.mkdirs()
                            displayName = if (effectiveWorkspaceScope) ".agents/hooks.json" else ".gemini/config/hooks.json"
                        }
                    }

                    targetFile.writeText(initialContent)
                    val isManaged = category == EcosystemConfigCategory.RULE &&
                        (targetFile.name == "progress-narration.md" || targetFile.name == "alpine-environment.md")
                    EcosystemConfigItem(
                        name = displayName,
                        path = targetFile.canonicalPath,
                        scope = scopeLabel,
                        category = category,
                        isManaged = isManaged
                    )
                }
            }

            if (result.isSuccess) {
                val created = result.getOrThrow()
                _configStatusMessage.update { "Created ${created.name}" }
                loadEcosystemConfigs()
                onComplete(true, created, null)
            } else {
                val msg = result.exceptionOrNull()?.message ?: "Failed to create file"
                _configStatusMessage.update { msg }
                onComplete(false, null, msg)
            }
        }
    }

    fun deleteEcosystemConfig(
        item: EcosystemConfigItem,
        onComplete: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(item.path)
                    val allowedRoots = allowedConfigRoots()
                    val canonical = file.canonicalPath
                    val isAllowed = allowedRoots.any { root ->
                        val rootPrefix = root.canonicalPath.let { if (it.endsWith(File.separator)) it else it + File.separator }
                        canonical.startsWith(rootPrefix)
                    }
                    require(isAllowed) { "Path traversal rejected" }
                    if (file.exists() && !file.delete()) {
                        throw IllegalStateException("Could not delete ${item.name}")
                    }
                    if (item.category == EcosystemConfigCategory.SKILL && file.name == "SKILL.md") {
                        val parent = file.parentFile
                        if (parent != null && parent.isDirectory && parent.listFiles().isNullOrEmpty()) {
                            parent.delete()
                        }
                    }
                }
            }
            if (result.isSuccess) {
                _configStatusMessage.update { "Deleted ${item.name}" }
                loadEcosystemConfigs()
                onComplete(true, null)
            } else {
                val msg = result.exceptionOrNull()?.message ?: "Failed to delete file"
                _configStatusMessage.update { msg }
                onComplete(false, msg)
            }
        }
    }

    private fun allowedConfigRoots(): List<File> {
        val roots = mutableListOf(File(getApplication<Application>().filesDir, "home"))
        val ws = activeWorkspace.value
        if (ws.isNotBlank()) {
            roots.add(File(ws))
        }
        return roots
    }

    private fun calculateDirSize(dir: File, maxDepth: Int = 4): Long {
        if (!dir.exists()) return 0L
        return try {
            dir.walkTopDown()
                .maxDepth(maxDepth)
                .onEnter { file ->
                    // Guard against recursive symlink loops: do not follow symbolic link directories
                    try {
                        !Files.isSymbolicLink(file.toPath())
                    } catch (_: Exception) {
                        false
                    }
                }
                .filter { file ->
                    try {
                        !Files.isSymbolicLink(file.toPath()) && file.isFile
                    } catch (_: Exception) {
                        false
                    }
                }
                .sumOf { it.length() }
        } catch (_: Exception) {
            0L
        }
    }
}
