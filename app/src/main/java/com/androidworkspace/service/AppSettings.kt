package com.androidworkspace.service

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Manages user preferences, execution settings, model choice, and workspace location.
 */
class AppSettings(private val context: Context) {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _selectedModel = MutableStateFlow(prefs.getString(KEY_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL)
    val selectedModel: StateFlow<String> = _selectedModel.asStateFlow()

    private val _reasoningEffort = MutableStateFlow(prefs.getString(KEY_EFFORT, DEFAULT_EFFORT) ?: DEFAULT_EFFORT)
    val reasoningEffort: StateFlow<String> = _reasoningEffort.asStateFlow()

    private val _permissionMode = MutableStateFlow(prefs.getString(KEY_PERMISSION_MODE, DEFAULT_PERMISSION_MODE) ?: DEFAULT_PERMISSION_MODE)
    val permissionMode: StateFlow<String> = _permissionMode.asStateFlow()

    private val _executionMode = MutableStateFlow(prefs.getString(KEY_EXECUTION_MODE, DEFAULT_EXECUTION_MODE) ?: DEFAULT_EXECUTION_MODE)
    val executionMode: StateFlow<String> = _executionMode.asStateFlow()

    private val _queuedMessagesMode = MutableStateFlow(
        prefs.getString(KEY_QUEUED_MESSAGES, DEFAULT_QUEUED_MESSAGES_MODE)
            ?.takeIf { it in setOf("queue", "send-immediately") }
            ?: DEFAULT_QUEUED_MESSAGES_MODE
    )
    val queuedMessagesMode: StateFlow<String> = _queuedMessagesMode.asStateFlow()

    private val _sandboxMode = MutableStateFlow(prefs.getBoolean(KEY_SANDBOX_MODE, false))
    val sandboxMode: StateFlow<Boolean> = _sandboxMode.asStateFlow()

    private val _tosAccepted = MutableStateFlow(prefs.getBoolean(KEY_TOS_ACCEPTED, false))
    val tosAccepted: StateFlow<Boolean> = _tosAccepted.asStateFlow()

    private val _cachedEngineVersion = MutableStateFlow(
        prefs.getString(KEY_CACHED_ENGINE_VERSION, EngineUpdateManager.CURRENT_ENGINE_VERSION)
            ?: EngineUpdateManager.CURRENT_ENGINE_VERSION
    )
    val cachedEngineVersion: StateFlow<String> = _cachedEngineVersion.asStateFlow()

    private val defaultHome = File(context.filesDir, "home").absolutePath
    private val _activeWorkspace = MutableStateFlow(prefs.getString(KEY_WORKSPACE, defaultHome) ?: defaultHome)
    val activeWorkspace: StateFlow<String> = _activeWorkspace.asStateFlow()

    private val _targetConversationId = MutableStateFlow<String?>(
        prefs.getString(KEY_CONVERSATION, null)?.ifBlank { null }
    )
    val targetConversationId: StateFlow<String?> = _targetConversationId.asStateFlow()

    private val _showLoggerButton = MutableStateFlow(prefs.getBoolean(KEY_SHOW_LOGGER_BUTTON, false))
    val showLoggerButton: StateFlow<Boolean> = _showLoggerButton.asStateFlow()

    private val _showTerminalButton = MutableStateFlow(prefs.getBoolean(KEY_SHOW_TERMINAL_BUTTON, false))
    val showTerminalButton: StateFlow<Boolean> = _showTerminalButton.asStateFlow()

    private val _useAlpineEnvironment = MutableStateFlow(prefs.getBoolean(KEY_USE_ALPINE, true))
    val useAlpineEnvironment: StateFlow<Boolean> = _useAlpineEnvironment.asStateFlow()

    private val _alpineInstalled = MutableStateFlow(prefs.getBoolean(KEY_ALPINE_INSTALLED, false))
    val alpineInstalled: StateFlow<Boolean> = _alpineInstalled.asStateFlow()

    private val _setupCompleted = MutableStateFlow(prefs.getBoolean(KEY_SETUP_COMPLETED, false))
    val setupCompleted: StateFlow<Boolean> = _setupCompleted.asStateFlow()

    private val _showThinking = MutableStateFlow(prefs.getBoolean(KEY_SHOW_THINKING, false))
    val showThinking: StateFlow<Boolean> = _showThinking.asStateFlow()

    private val _terminalFontSizeSp = MutableStateFlow(
        prefs.getInt(KEY_TERMINAL_FONT_SIZE, DEFAULT_TERMINAL_FONT_SIZE).coerceIn(8, 28)
    )
    val terminalFontSizeSp: StateFlow<Int> = _terminalFontSizeSp.asStateFlow()

    private val _voiceAutoReadAloud = MutableStateFlow(prefs.getBoolean(KEY_VOICE_AUTO_READ_ALOUD, false))
    val voiceAutoReadAloud: StateFlow<Boolean> = _voiceAutoReadAloud.asStateFlow()

    private val _voiceNarrateToolSteps = MutableStateFlow(prefs.getBoolean(KEY_VOICE_NARRATE_TOOLS, true))
    val voiceNarrateToolSteps: StateFlow<Boolean> = _voiceNarrateToolSteps.asStateFlow()

    private val _voiceTtsSpeechRate = MutableStateFlow(
        prefs.getFloat(KEY_VOICE_TTS_RATE, DEFAULT_VOICE_TTS_RATE).coerceIn(0.6f, 1.8f)
    )
    val voiceTtsSpeechRate: StateFlow<Float> = _voiceTtsSpeechRate.asStateFlow()

    private val _voiceHandsFreeDuplex = MutableStateFlow(prefs.getBoolean(KEY_VOICE_HANDS_FREE_DUPLEX, true))
    val voiceHandsFreeDuplex: StateFlow<Boolean> = _voiceHandsFreeDuplex.asStateFlow()

    private val _themeMode = MutableStateFlow(
        prefs.getString(KEY_THEME_MODE, DEFAULT_THEME_MODE)
            ?.takeIf { it in setOf("system", "light", "dark") }
            ?: DEFAULT_THEME_MODE
    )
    val themeMode: StateFlow<String> = _themeMode.asStateFlow()

    private val _workspaceTreeViewEnabled = MutableStateFlow(prefs.getBoolean(KEY_WORKSPACE_TREE_VIEW, true))
    val workspaceTreeViewEnabled: StateFlow<Boolean> = _workspaceTreeViewEnabled.asStateFlow()

    private val _workspaceShowHiddenFiles = MutableStateFlow(prefs.getBoolean(KEY_WORKSPACE_SHOW_HIDDEN, false))
    val workspaceShowHiddenFiles: StateFlow<Boolean> = _workspaceShowHiddenFiles.asStateFlow()

    private val _codePreviewWordWrap = MutableStateFlow(prefs.getBoolean(KEY_CODE_PREVIEW_WORD_WRAP, true))
    val codePreviewWordWrap: StateFlow<Boolean> = _codePreviewWordWrap.asStateFlow()

    fun setModel(model: String) {
        val old = _selectedModel.value
        prefs.edit().putString(KEY_MODEL, model).apply()
        _selectedModel.value = model
        ChatLogger.getInstance(context).logSettings("SET_MODEL", "$old -> $model")
    }

    fun setReasoningEffort(effort: String) {
        val old = _reasoningEffort.value
        prefs.edit().putString(KEY_EFFORT, effort).apply()
        _reasoningEffort.value = effort
        ChatLogger.getInstance(context).logSettings("SET_EFFORT", "$old -> $effort")
    }

    fun setPermissionMode(mode: String) {
        val old = _permissionMode.value
        prefs.edit().putString(KEY_PERMISSION_MODE, mode).apply()
        _permissionMode.value = mode
        ChatLogger.getInstance(context).logSettings("SET_PERMISSION", "$old -> $mode")
    }

    fun setExecutionMode(mode: String) {
        val normalized = mode.trim().lowercase()
        if (normalized !in setOf("", "accept-edits", "auto", "plan")) return
        val old = _executionMode.value
        prefs.edit().putString(KEY_EXECUTION_MODE, normalized).apply()
        _executionMode.value = normalized
        val oldLabel = old.ifBlank { "default" }
        val newLabel = normalized.ifBlank { "default" }
        ChatLogger.getInstance(context).logSettings("SET_EXECUTION_MODE", "$oldLabel -> $newLabel")
    }

    fun setQueuedMessagesMode(mode: String) {
        val normalized = mode.trim().lowercase()
        if (normalized !in setOf("queue", "send-immediately")) return
        val old = _queuedMessagesMode.value
        prefs.edit().putString(KEY_QUEUED_MESSAGES, normalized).apply()
        _queuedMessagesMode.value = normalized
        ChatLogger.getInstance(context).logSettings("SET_QUEUED_MESSAGES_MODE", "$old -> $normalized")
    }

    fun setSandboxMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SANDBOX_MODE, enabled).apply()
        _sandboxMode.value = enabled
        ChatLogger.getInstance(context).logSettings("SET_SANDBOX", "enabled=$enabled")
    }

    fun setTosAccepted(accepted: Boolean) {
        prefs.edit().putBoolean(KEY_TOS_ACCEPTED, accepted).apply()
        _tosAccepted.value = accepted
        ChatLogger.getInstance(context).logSettings("SET_TOS", "accepted=$accepted")
    }

    fun setCachedEngineVersion(version: String) {
        prefs.edit().putString(KEY_CACHED_ENGINE_VERSION, version).apply()
        _cachedEngineVersion.value = version
    }

    fun setActiveWorkspace(path: String) {
        prefs.edit().putString(KEY_WORKSPACE, path).apply()
        _activeWorkspace.value = path
        ioScope.launch {
            runCatching {
                val target = File(path)
                if (target.exists() && target.isDirectory) {
                    com.androidworkspace.runtime.EnvironmentBootstrapper(context).deployProgressNarrationRule(target)
                }
            }
        }
    }

    fun setTargetConversation(id: String?) {
        prefs.edit().putString(KEY_CONVERSATION, id ?: "").apply()
        _targetConversationId.value = id
    }

    fun setShowLoggerButton(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_LOGGER_BUTTON, show).apply()
        _showLoggerButton.value = show
        ChatLogger.getInstance(context).logSettings("SET_SHOW_LOGGER_BTN", "enabled=$show")
    }

    fun setShowTerminalButton(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_TERMINAL_BUTTON, show).apply()
        _showTerminalButton.value = show
        ChatLogger.getInstance(context).logSettings("SET_SHOW_TERMINAL_BTN", "enabled=$show")
    }

    fun setUseAlpineEnvironment(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_USE_ALPINE, enabled).apply()
        _useAlpineEnvironment.value = enabled
        ChatLogger.getInstance(context).logSettings("SET_USE_ALPINE", "enabled=$enabled")
    }

    fun setAlpineInstalled(installed: Boolean) {
        prefs.edit().putBoolean(KEY_ALPINE_INSTALLED, installed).apply()
        _alpineInstalled.value = installed
        ChatLogger.getInstance(context).logSettings("SET_ALPINE_INSTALLED", "installed=$installed")
    }

    fun setSetupCompleted(completed: Boolean) {
        prefs.edit().putBoolean(KEY_SETUP_COMPLETED, completed).apply()
        _setupCompleted.value = completed
        ChatLogger.getInstance(context).logSettings("SET_SETUP_COMPLETED", "completed=$completed")
    }

    fun setShowThinking(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_THINKING, show).apply()
        _showThinking.value = show
        ChatLogger.getInstance(context).logSettings("SET_SHOW_THINKING", "enabled=$show")
    }

    fun setTerminalFontSizeSp(sizeSp: Int) {
        val clamped = sizeSp.coerceIn(8, 28)
        prefs.edit().putInt(KEY_TERMINAL_FONT_SIZE, clamped).apply()
        _terminalFontSizeSp.value = clamped
    }

    fun setVoiceAutoReadAloud(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_AUTO_READ_ALOUD, enabled).apply()
        _voiceAutoReadAloud.value = enabled
        ChatLogger.getInstance(context).logSettings("SET_VOICE_AUTO_READ", "enabled=$enabled")
    }

    fun setVoiceNarrateToolSteps(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_NARRATE_TOOLS, enabled).apply()
        _voiceNarrateToolSteps.value = enabled
    }

    fun setVoiceTtsSpeechRate(rate: Float) {
        val clamped = rate.coerceIn(0.6f, 1.8f)
        prefs.edit().putFloat(KEY_VOICE_TTS_RATE, clamped).apply()
        _voiceTtsSpeechRate.value = clamped
    }

    fun setVoiceHandsFreeDuplex(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_HANDS_FREE_DUPLEX, enabled).apply()
        _voiceHandsFreeDuplex.value = enabled
    }

    fun setThemeMode(mode: String) {
        val normalized = mode.trim().lowercase()
        if (normalized !in setOf("system", "light", "dark")) return
        prefs.edit().putString(KEY_THEME_MODE, normalized).apply()
        _themeMode.value = normalized
        ChatLogger.getInstance(context).logSettings("SET_THEME_MODE", normalized)
    }

    fun setWorkspaceTreeViewEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WORKSPACE_TREE_VIEW, enabled).apply()
        _workspaceTreeViewEnabled.value = enabled
    }

    fun setWorkspaceShowHiddenFiles(show: Boolean) {
        prefs.edit().putBoolean(KEY_WORKSPACE_SHOW_HIDDEN, show).apply()
        _workspaceShowHiddenFiles.value = show
    }

    fun setCodePreviewWordWrap(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CODE_PREVIEW_WORD_WRAP, enabled).apply()
        _codePreviewWordWrap.value = enabled
    }

    companion object {
        private const val PREFS_NAME = "agya_settings"
        private const val KEY_MODEL = "pref_model"
        private const val KEY_EFFORT = "pref_effort"
        private const val KEY_PERMISSION_MODE = "pref_permission_mode"
        private const val KEY_EXECUTION_MODE = "pref_execution_mode"
        private const val KEY_QUEUED_MESSAGES = "queued_messages_mode"
        private const val KEY_SANDBOX_MODE = "pref_sandbox_mode"
        private const val KEY_TOS_ACCEPTED = "pref_tos_accepted"
        private const val KEY_SETUP_COMPLETED = "pref_setup_completed"
        private const val KEY_SHOW_THINKING = "pref_show_thinking"
        private const val KEY_TERMINAL_FONT_SIZE = "pref_terminal_font_size"
        private const val KEY_CACHED_ENGINE_VERSION = "pref_engine_version"
        private const val KEY_WORKSPACE = "pref_active_workspace"
        private const val KEY_CONVERSATION = "pref_active_conversation"
        private const val KEY_SHOW_LOGGER_BUTTON = "pref_show_logger_button"
        private const val KEY_SHOW_TERMINAL_BUTTON = "pref_show_terminal_button"
        private const val KEY_USE_ALPINE = "pref_use_alpine"
        private const val KEY_ALPINE_INSTALLED = "pref_alpine_installed"
        private const val KEY_VOICE_AUTO_READ_ALOUD = "pref_voice_auto_read_aloud"
        private const val KEY_VOICE_NARRATE_TOOLS = "pref_voice_narrate_tools"
        private const val KEY_VOICE_TTS_RATE = "pref_voice_tts_rate"
        private const val KEY_VOICE_HANDS_FREE_DUPLEX = "pref_voice_hands_free_duplex"
        private const val KEY_THEME_MODE = "pref_theme_mode"
        private const val KEY_WORKSPACE_TREE_VIEW = "pref_workspace_tree_view"
        private const val KEY_WORKSPACE_SHOW_HIDDEN = "pref_workspace_show_hidden"
        private const val KEY_CODE_PREVIEW_WORD_WRAP = "pref_code_preview_word_wrap"

        const val DEFAULT_MODEL = "gemini-4-hydrogen-high"
        const val DEFAULT_EFFORT = "high"
        const val DEFAULT_PERMISSION_MODE = "auto-approve"
        const val DEFAULT_EXECUTION_MODE = "auto"
        const val DEFAULT_QUEUED_MESSAGES_MODE = "queue"
        const val DEFAULT_TERMINAL_FONT_SIZE = 13
        const val DEFAULT_VOICE_TTS_RATE = 1.05f
        const val DEFAULT_THEME_MODE = "system"

        @Volatile
        private var INSTANCE: AppSettings? = null

        fun getInstance(context: Context): AppSettings {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AppSettings(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
