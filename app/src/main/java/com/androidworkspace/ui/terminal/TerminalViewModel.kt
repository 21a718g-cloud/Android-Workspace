package com.androidworkspace.ui.terminal

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.androidworkspace.service.AppSettings
import com.termux.terminal.TerminalSession
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TerminalFeedbackEvent(
    val message: String,
    val actionLabel: String? = null,
    val isRestartAction: Boolean = false
)

enum class ModifierState {
    OFF,
    LATCHED,
    LOCKED
}

enum class SpecialKey(val sequence: String) {
    ESC("\u001b"),
    TAB("\t"),
    ENTER("\r"),
    ARROW_UP("\u001b[A"),
    ARROW_DOWN("\u001b[B"),
    ARROW_RIGHT("\u001b[C"),
    ARROW_LEFT("\u001b[D"),
    HOME("\u001b[H"),
    END("\u001b[F"),
    PAGE_UP("\u001b[5~"),
    PAGE_DOWN("\u001b[6~"),
    PIPE("|"),
    SLASH("/"),
    TILDE("~"),
    DASH("-"),
    CTRL_C("\u0003"),
    CTRL_D("\u0004"),
    CTRL_Z("\u001a"),
    CTRL_L("\u000c")
}

class TerminalViewModel(application: Application) : AndroidViewModel(application) {

    val sessionFlow: StateFlow<TerminalSession?> = TerminalSessionManager.sessionFlow
    val isRunningFlow: StateFlow<Boolean> = TerminalSessionManager.isRunningFlow
    val currentSessionRunningFlow: StateFlow<Boolean> = TerminalSessionManager.currentSessionRunningFlow
    val sessionTitleFlow: StateFlow<String> = TerminalSessionManager.sessionTitleFlow
    val sessionTypeFlow: StateFlow<TerminalSessionType> = TerminalSessionManager.sessionTypeFlow
    val screenUpdates: SharedFlow<Unit> = TerminalSessionManager.screenUpdates

    private val _feedbackEvents = MutableSharedFlow<TerminalFeedbackEvent>(
        replay = 0,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val feedbackEvents: SharedFlow<TerminalFeedbackEvent> = _feedbackEvents.asSharedFlow()

    init {
        viewModelScope.launch {
            TerminalSessionManager.feedbackEvents.collect { event ->
                _feedbackEvents.emit(event)
            }
        }
    }

    fun emitFeedback(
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

    private val appSettings = AppSettings.getInstance(application)

    private val _ctrlState = MutableStateFlow(ModifierState.OFF)
    val ctrlState: StateFlow<ModifierState> = _ctrlState.asStateFlow()

    private val _altState = MutableStateFlow(ModifierState.OFF)
    val altState: StateFlow<ModifierState> = _altState.asStateFlow()

    val isCtrlActive: StateFlow<Boolean> = _ctrlState
        .map { it != ModifierState.OFF }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val isAltActive: StateFlow<Boolean> = _altState
        .map { it != ModifierState.OFF }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val fontSizeSp: StateFlow<Int> = appSettings.terminalFontSizeSp

    private val _pendingDirectorySwitch = MutableStateFlow<String?>(null)
    val pendingDirectorySwitch: StateFlow<String?> = _pendingDirectorySwitch.asStateFlow()

    fun getOrCreateSession(
        extraArgs: List<String> = emptyList(),
        workingDir: String? = null
    ): TerminalSession? {
        return TerminalSessionManager.getOrCreateSession(
            context = getApplication(),
            extraArgs = extraArgs,
            workingDir = workingDir
        )
    }

    fun restartSession(
        extraArgs: List<String> = emptyList(),
        workingDir: String? = null
    ) {
        TerminalSessionManager.restartSession(
            context = getApplication(),
            extraArgs = extraArgs,
            workingDir = workingDir
        )
    }

    fun openInDirectory(path: String) {
        if (path.isBlank()) return
        if (currentSessionRunningFlow.value) {
            _pendingDirectorySwitch.value = path
            return
        }
        val targetType = if (sessionFlow.value == null) null else sessionTypeFlow.value
        TerminalSessionManager.getOrCreateSession(
            context = getApplication(),
            sessionType = targetType,
            workingDir = path
        )
    }

    fun confirmOpenInDirectory() {
        val targetPath = _pendingDirectorySwitch.value ?: return
        _pendingDirectorySwitch.value = null
        TerminalSessionManager.restartSession(
            context = getApplication(),
            sessionType = sessionTypeFlow.value,
            workingDir = targetPath
        )
    }

    fun dismissPendingDirectorySwitch() {
        _pendingDirectorySwitch.value = null
    }

    fun switchSession(type: TerminalSessionType) {
        TerminalSessionManager.switchSession(getApplication(), type)
    }

    fun killSession() {
        TerminalSessionManager.killCurrentSession()
    }

    fun toggleCtrl() {
        _ctrlState.value = when (_ctrlState.value) {
            ModifierState.OFF -> ModifierState.LATCHED
            ModifierState.LATCHED -> ModifierState.LOCKED
            ModifierState.LOCKED -> ModifierState.OFF
        }
    }

    fun unlatchCtrl() {
        if (_ctrlState.value == ModifierState.LATCHED) {
            _ctrlState.value = ModifierState.OFF
        }
    }

    fun toggleAlt() {
        _altState.value = when (_altState.value) {
            ModifierState.OFF -> ModifierState.LATCHED
            ModifierState.LATCHED -> ModifierState.LOCKED
            ModifierState.LOCKED -> ModifierState.OFF
        }
    }

    fun unlatchAlt() {
        if (_altState.value == ModifierState.LATCHED) {
            _altState.value = ModifierState.OFF
        }
    }

    fun sendSpecialKey(key: SpecialKey) {
        val session = sessionFlow.value ?: return
        val ctrl = _ctrlState.value != ModifierState.OFF
        val alt = _altState.value != ModifierState.OFF

        val sequence = if (ctrl || alt) {
            val mod = 1 + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
            when (key) {
                SpecialKey.ARROW_UP -> "\u001b[1;${mod}A"
                SpecialKey.ARROW_DOWN -> "\u001b[1;${mod}B"
                SpecialKey.ARROW_RIGHT -> "\u001b[1;${mod}C"
                SpecialKey.ARROW_LEFT -> "\u001b[1;${mod}D"
                SpecialKey.HOME -> "\u001b[1;${mod}H"
                SpecialKey.END -> "\u001b[1;${mod}F"
                SpecialKey.PAGE_UP -> "\u001b[5;${mod}~"
                SpecialKey.PAGE_DOWN -> "\u001b[6;${mod}~"
                SpecialKey.SLASH -> {
                    val base = if (ctrl) "\u001f" else key.sequence
                    if (alt) "\u001b$base" else base
                }
                SpecialKey.TAB,
                SpecialKey.ENTER,
                SpecialKey.PIPE,
                SpecialKey.TILDE,
                SpecialKey.DASH,
                SpecialKey.ESC,
                SpecialKey.CTRL_C,
                SpecialKey.CTRL_D,
                SpecialKey.CTRL_Z,
                SpecialKey.CTRL_L -> if (alt) "\u001b${key.sequence}" else key.sequence
            }
        } else {
            key.sequence
        }

        session.write(sequence)
        if (ctrl) unlatchCtrl()
        if (alt) unlatchAlt()
    }

    private val _pendingMultilinePaste = MutableStateFlow<String?>(null)
    val pendingMultilinePaste: StateFlow<String?> = _pendingMultilinePaste.asStateFlow()

    fun pasteFromClipboard(): Boolean {
        val session = sessionFlow.value ?: return false
        val clipboard = getApplication<Application>().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        if (!clipboard.hasPrimaryClip()) return false
        val clip = clipboard.primaryClip ?: return false
        if (clip.itemCount <= 0) return false
        val item = clip.getItemAt(0) ?: return false
        val rawText = item.text?.toString()
            ?: item.coerceToText(getApplication())?.toString()
            ?: ""
        // Strip bracketed paste markers so Alpine ash never prints raw "200~" / "201~"
        val text = rawText
            .replace("\u001b[200~", "")
            .replace("\u001b[201~", "")
        if (text.isEmpty()) return false
        if (text.contains('\n') || text.contains('\r')) {
            _pendingMultilinePaste.value = text
            return true
        }
        session.write(text)
        return true
    }

    fun confirmMultilinePaste(flattenNewlines: Boolean = false) {
        val text = _pendingMultilinePaste.value ?: return
        _pendingMultilinePaste.value = null
        val payload = if (flattenNewlines) {
            text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
        } else {
            text
        }
        sessionFlow.value?.write(payload)
    }

    fun dismissMultilinePaste() {
        _pendingMultilinePaste.value = null
    }

    fun sendText(text: String) {
        sessionFlow.value?.write(text)
    }

    fun increaseFontSize() {
        val current = fontSizeSp.value
        if (current < 28) {
            appSettings.setTerminalFontSizeSp(current + 1)
        }
    }

    fun decreaseFontSize() {
        val current = fontSizeSp.value
        if (current > 8) {
            appSettings.setTerminalFontSizeSp(current - 1)
        }
    }
}
