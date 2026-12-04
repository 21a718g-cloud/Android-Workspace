package com.androidworkspace.runtime

import android.content.Context
import android.util.Log
import com.androidworkspace.service.ChatLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Manages headless pseudo-terminal (PTY) lifecycle for Antigravity engine OAuth sign-in.
 *
 * Spawns libagy_engine.so inside a POSIX PTY via forkpty, intercepts the interactive
 * login menu, automatically selects option 1 (Google OAuth), extracts the generated auth URL,
 * and streams the user authorization code back into the PTY session.
 */
class PtyAuthManager(private val context: Context) {

    companion object {
        private const val TAG = "PtyAuthManager"
        private val OSC8_URL_REGEX = Regex("""\x1b\]8;[^\x07;]*;([^\x07\x1b]+)\x07""")
        private val OSC8_STRIP_REGEX = Regex("""\x1b\]8;[^\x07\x1b]*(\x07|\x1b\\)""")
        private val ANSI_CSI_REGEX = Regex("""\x1b(?:[@-Z\\-_]|\[[0-9;?]*[ -/]*[@-~])""")
        private val WRAPPED_URL_BLOCK_REGEX = Regex(
            """https://accounts\.google\.com/o/oauth2/auth.*?(?:s[\r\n]*t[\r\n]*a[\r\n]*t[\r\n]*e[\r\n]*=[\r\n]*[a-zA-Z0-9_~.%+-]+(?:[\r\n]+[a-zA-Z0-9_~.%+-]+(?=(?:&|[\r\n]|$)))*)""",
            RegexOption.DOT_MATCHES_ALL
        )
        private val WHITESPACE_REGEX = Regex("""[\r\n\s]+""")

        private fun sanitizeErrorDetails(text: String): String {
            return text
                .replace(Regex("""https://accounts\.google\.com/[^\s"'<>]+""", RegexOption.IGNORE_CASE), "https://accounts.google.com/[REDACTED]")
                .replace(Regex("""([?&](?:code|state|client_secret|access_token|refresh_token|id_token)=)[^&\s"'<>]+""", RegexOption.IGNORE_CASE), "$1[REDACTED]")
                .replace(Regex("""Bearer\s+[a-zA-Z0-9_\-.]+""", RegexOption.IGNORE_CASE), "Bearer [REDACTED]")
                .replace(Regex("""ya29\.[a-zA-Z0-9_\-]+"""), "ya29.[REDACTED]")
        }

        /**
         * Accurately categorizes errors emitted by the Antigravity engine
         * during OAuth token exchange rather than misclassifying network/DNS outages as bad codes.
         */
        fun classifyError(rawDetails: String): String {
            val lower = rawDetails.lowercase()
            return when {
                lower.contains("lookup ") || lower.contains(":53") || lower.contains("connection refused") ||
                lower.contains("no such host") || lower.contains("temporary failure in name resolution") -> {
                    "Network error: Unable to resolve authentication server. Please verify your internet connection and DNS settings."
                }
                lower.contains("x509") || lower.contains("certificate") || lower.contains("tls") || lower.contains("handshake") -> {
                    "Security error: SSL/TLS certificate verification failed. Please check device system clock and network."
                }
                lower.contains("invalid_grant") || lower.contains("bad request") ||
                lower.contains("code already redeemed") || lower.contains("expired") -> {
                    "Invalid or expired authorization code. Each code can only be used once with the exact link generated above. Tap 'Regenerate Fresh Link'."
                }
                lower.contains("timeout") || lower.contains("timed out") || lower.contains("deadline exceeded") -> {
                    "Connection timed out while communicating with Google OAuth servers. Tap 'Regenerate Fresh Link'."
                }
                else -> {
                    val preview = rawDetails.take(120).trim()
                    if (preview.isNotBlank()) "Authentication error: $preview. Tap 'Regenerate Fresh Link'."
                    else "Authentication failed during token exchange. Tap 'Regenerate Fresh Link'."
                }
            }
        }

        internal fun extractCompleteOAuthUrl(rawText: String): String? {
            // Strategy 1: Extract from OSC 8 hyperlink escape sequence: \x1b]8;id=...;<FULL_URL>\x07
            OSC8_URL_REGEX.findAll(rawText).forEach { match ->
                val candidate = match.groupValues.getOrNull(1)?.trim() ?: ""
                if (isCompleteOAuthUrl(candidate)) {
                    return candidate
                }
            }

            // Strategy 2: Reassemble multi-line wrapped terminal text
            val noCsi = ANSI_CSI_REGEX.replace(rawText, "")
            val noOsc8 = OSC8_STRIP_REGEX.replace(noCsi, "")
            val pos = noOsc8.indexOf("https://accounts.google.com/o/oauth2/auth")
            if (pos != -1) {
                val candidateWindow = noOsc8.substring(pos, minOf(pos + 2000, noOsc8.length))
                WRAPPED_URL_BLOCK_REGEX.find(candidateWindow)?.let { match ->
                    val assembled = WHITESPACE_REGEX.replace(match.value, "")
                    if (isCompleteOAuthUrl(assembled)) {
                        return assembled
                    }
                }
            }

            return null
        }

        internal fun isCompleteOAuthUrl(url: String): Boolean {
            return url.startsWith("https://accounts.google.com/o/oauth2/auth") &&
                   url.contains("client_id=") &&
                   url.contains(".apps.googleusercontent.com") &&
                   url.contains("code_challenge=") &&
                   url.contains("redirect_uri=") &&
                   url.contains("state=")
        }
    }

    private val logger = ChatLogger.getInstance(context)
    private val authManager = AuthManager(context)
    private val bootstrapper = EnvironmentBootstrapper(context)
    private val glibcManager = GlibcSymlinkManager(context)
    private val homeDir = File(context.filesDir, "home")

    private var activeSession: PtySession? = null
    private var launchJob: Job? = null
    private var submitJob: Job? = null
    private var outputJob: Job? = null
    private var fallbackJob: Job? = null
    private val sessionMutex = Mutex()
    private val sessionGeneration = AtomicLong(0)
    private var optionSelected = false
    private val outputBuffer = StringBuilder()
    private val bufferLock = Any()

    private val _authEvent = MutableStateFlow<AuthEvent?>(null)
    val authEvent: StateFlow<AuthEvent?> = _authEvent.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _isSubmitting = MutableStateFlow(false)
    val isSubmitting: StateFlow<Boolean> = _isSubmitting.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    fun isAlreadyAuthenticated(): Boolean {
        return authManager.hasSavedCredentials(homeDir)
    }

    fun startAuthSession(scope: CoroutineScope, force: Boolean = false) {
        if (!force && isAlreadyAuthenticated()) {
            logger.logProcess("PTY_AUTH", "Already authenticated with existing credentials on disk.")
            return
        }

        terminate()

        val generation = sessionGeneration.incrementAndGet()
        _isGenerating.value = true
        _isSubmitting.value = false
        _authError.value = null
        _authEvent.value = null
        optionSelected = false
        synchronized(bufferLock) {
            outputBuffer.clear()
        }

        launchJob = scope.launch(Dispatchers.IO) {
            sessionMutex.withLock {
                try {
                    if (!isActive || sessionGeneration.get() != generation) return@withLock

                    logger.logProcess("PTY_AUTH", "Setting up filesystem and symlinks for interactive login...")
                    bootstrapper.setupFilesystem().getOrThrow()
                    glibcManager.ensureSymlinks().getOrThrow()

                    if (!isActive || sessionGeneration.get() != generation) return@withLock

                    val prootBin = ProotRunner.getProotBinary(context).absolutePath
                    val loaderPath = glibcManager.getLoaderPath()
                    val libPath = glibcManager.getLibraryPath()
                    val enginePath = glibcManager.getEnginePath()

                    logger.logProcess("PTY_AUTH", "Spawning engine in PRoot PTY: proot=$prootBin, loader=$loaderPath, engine=$enginePath")

                    // Route through ProotRunner to mount resolv.conf, hosts, certs, glibc-rt, and isolate boundaries
                    val commandList = ProotRunner.buildProotEngineCommand(
                        context = context,
                        loaderPath = loaderPath,
                        libraryPath = libPath,
                        enginePath = enginePath,
                        engineArgs = emptyList(),
                        workingDir = homeDir.absolutePath
                    )

                    val prootCmd = commandList.firstOrNull() ?: prootBin
                    val prootArgv = if (commandList.size > 1) commandList.drop(1).toTypedArray() else emptyArray()

                    val envMap = ProotRunner.getProotEngineEnvironment(context).toMutableMap()
                    envMap.remove("LD_PRELOAD")
                    envMap.remove("TERMUX_VERSION")
                    envMap["HOME"] = homeDir.absolutePath
                    envMap["TERM"] = "xterm-256color"
                    envMap["COLORTERM"] = "truecolor"
                    envMap["GODEBUG"] = "netdns=go"
                    val envList = envMap.map { "${it.key}=${it.value}" }.toTypedArray()

                    val sessionId = UUID.randomUUID().toString()
                    val ptyResult = PtyNative.forkPty(
                        rows = 60,
                        cols = 120,
                        command = prootCmd,
                        argv = prootArgv,
                        envp = envList,
                        cwd = homeDir.absolutePath
                    ) ?: throw IllegalStateException("PtyNative.forkPty returned null (allocation failure)")

                    val masterFd = ptyResult[0]
                    val childPid = ptyResult[1]

                    val session = PtySession(
                        sessionId = sessionId,
                        masterFd = masterFd,
                        pid = childPid,
                        scope = scope,
                        onExit = { code ->
                            logger.logProcess("PTY_AUTH", "PTY auth process exited with code $code")
                            if (sessionGeneration.get() == generation) {
                                _isGenerating.value = false
                                _isSubmitting.value = false
                                if (!isAlreadyAuthenticated() && _authError.value == null) {
                                    _authError.value = if (code != 0) {
                                        "Engine auth process exited ($code)"
                                    } else {
                                        "Auth session ended before sign-in completed. Tap 'Regenerate Fresh Link'."
                                    }
                                }
                            }
                        }
                    )

                    if (!isActive || sessionGeneration.get() != generation) {
                        session.terminate(gracePeriodMs = 500)
                        return@withLock
                    }

                    activeSession = session

                    // Start observing PTY output
                    outputJob = scope.launch(Dispatchers.IO) {
                        session.outputFlow.collect { chunk ->
                            handlePtyOutput(chunk, generation)
                        }
                    }

                    // Fallback auto-select Option 1 (Google OAuth): send Enter if still on menu after 2.5s (BUG-011: tracked job)
                    fallbackJob?.cancel()
                    fallbackJob = scope.launch(Dispatchers.IO) {
                        delay(2500)
                        if (isActive && sessionGeneration.get() == generation && session.isAlive && _authEvent.value == null) {
                            logger.logProcess("PTY_AUTH", "Menu fallback timer: sending Enter for default Google OAuth option.")
                            session.write("\r")
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    logger.logError("PTY_AUTH", "Failed to start PTY auth session: ${e.message}", e)
                    if (sessionGeneration.get() == generation) {
                        _authError.value = "Failed to launch login engine: ${e.message}"
                        _isGenerating.value = false
                    }
                }
            }
        }
    }

    private fun handlePtyOutput(chunk: String, generation: Long) {
        if (sessionGeneration.get() != generation) return

        val raw: String
        synchronized(bufferLock) {
            if (sessionGeneration.get() != generation) return
            outputBuffer.append(chunk)
            raw = outputBuffer.toString()
            if (outputBuffer.length > 32768) {
                outputBuffer.delete(0, 16384)
            }
        }
        val cleaned = cleanAnsi(raw)

        if (sessionGeneration.get() != generation) return

        // Step 1: Detect login menu prompt and select Google OAuth (Option 1)
        if (!optionSelected && (cleaned.contains("Select login method:") || cleaned.contains("Google OAuth") || cleaned.contains("1. Google"))) {
            optionSelected = true
            logger.logProcess("PTY_AUTH", "Detected login prompt menu. Sending Enter for Option 1 (Google OAuth).")
            activeSession?.write("\r")
        }

        // Step 2: Detect and extract the complete Google OAuth URL
        if (sessionGeneration.get() == generation && _authEvent.value == null && raw.contains("accounts.google.com/o/oauth2/auth")) {
            val extractedUrl = extractCompleteOAuthUrl(raw)
            if (extractedUrl != null && sessionGeneration.get() == generation) {
                // BUG-007: Redact sensitive OAuth URL parameters (state, client_id, code_challenge) from release logs
                logger.logProcess("PTY_AUTH", "Successfully extracted Google OAuth URL (${extractedUrl.length} chars, accounts.google.com)")
                _authEvent.value = AuthEvent(url = extractedUrl, isGoogleOAuth = true)
                _isGenerating.value = false
                synchronized(bufferLock) {
                    outputBuffer.clear()
                }
            }
        }

        // Step 3: Detect token exchange errors
        if (sessionGeneration.get() == generation && _isSubmitting.value) {
            if (cleaned.contains("invalid_grant") || cleaned.contains("token exchange failed") || cleaned.contains("invalid request") || cleaned.contains("Got an error:")) {
                val errorDetails = cleaned.substringAfter("Got an error:", "").substringBefore("Press any key", "").trim()
                val safeErrorDetails = sanitizeErrorDetails(errorDetails)
                val safeFallback = sanitizeErrorDetails(cleaned)
                logger.logError(
                    "PTY_AUTH",
                    "Token exchange failed: ${if (safeErrorDetails.isNotBlank()) safeErrorDetails else "invalid_grant / bad request"}",
                    null
                )
                if (sessionGeneration.get() == generation) {
                    _authError.value = classifyError(if (safeErrorDetails.isNotBlank()) safeErrorDetails else safeFallback)
                    _isSubmitting.value = false
                }
            }
        }
    }

    private fun extractCompleteOAuthUrl(rawText: String): String? =
        Companion.extractCompleteOAuthUrl(rawText)

    fun submitAuthCode(code: String, scope: CoroutineScope, onResult: (Boolean) -> Unit) {
        val extracted = authManager.extractAuthCode(code).trim()
        if (extracted.isEmpty()) {
            _authError.value = "Authorization code cannot be empty"
            onResult(false)
            return
        }

        val session = activeSession
        if (session == null || !session.isAlive) {
            _authError.value = "Auth session has expired. Tap 'Regenerate Fresh Link' to start a fresh sign-in."
            onResult(false)
            return
        }

        _isSubmitting.value = true
        _authError.value = null
        // BUG-007: Redact authorization code from release logs
        logger.logProcess("PTY_AUTH", "Writing authorization code (${extracted.length} chars, [REDACTED]) to PTY session...")

        session.write("$extracted\r")

        // Wait & poll for token file generation
        val generation = sessionGeneration.get()
        submitJob?.cancel()
        submitJob = scope.launch(Dispatchers.IO) {
            var authenticated = false
            val startTime = System.currentTimeMillis()
            val timeoutMs = 25000L // 25 seconds timeout

            while (isActive && sessionGeneration.get() == generation && System.currentTimeMillis() - startTime < timeoutMs) {
                delay(350)
                if (isAlreadyAuthenticated()) {
                    authenticated = true
                    break
                }
                if (_authError.value != null || !session.isAlive) {
                    if (isAlreadyAuthenticated()) {
                        authenticated = true
                    }
                    break
                }
            }

            if (!isActive || sessionGeneration.get() != generation) return@launch

            _isSubmitting.value = false
            synchronized(bufferLock) {
                outputBuffer.clear()
            }

            if (authenticated) {
                logger.logProcess("PTY_AUTH", "Authentication succeeded! Credentials verified on disk.")
                submitJob = null
                terminate(cancelSubmitJob = false)
                withContext(Dispatchers.Main) {
                    onResult(true)
                }
            } else {
                if (_authError.value == null) {
                    _authError.value = "Authentication timed out or code rejected. Tap 'Regenerate Fresh Link'."
                }
                withContext(Dispatchers.Main) {
                    onResult(false)
                }
            }
        }
    }

    private fun cleanAnsi(text: String): String {
        val noOsc8 = OSC8_STRIP_REGEX.replace(text, "")
        return ANSI_CSI_REGEX.replace(noOsc8, "")
    }

    fun terminate(cancelSubmitJob: Boolean = true) {
        sessionGeneration.incrementAndGet()
        launchJob?.cancel()
        launchJob = null
        if (cancelSubmitJob) {
            submitJob?.cancel()
        }
        submitJob = null
        fallbackJob?.cancel()
        fallbackJob = null
        outputJob?.cancel()
        outputJob = null
        activeSession?.terminate(gracePeriodMs = 1000)
        activeSession = null
        _isGenerating.value = false
        _isSubmitting.value = false
        _authEvent.value = null
        optionSelected = false
        synchronized(bufferLock) {
            outputBuffer.clear()
        }
    }
}
