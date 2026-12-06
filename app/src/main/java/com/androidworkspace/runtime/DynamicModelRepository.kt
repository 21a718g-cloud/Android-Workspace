package com.androidworkspace.runtime

import android.content.Context
import android.util.Log
import com.androidworkspace.model.ModelOption
import com.androidworkspace.service.AppSettings
import com.androidworkspace.service.ChatLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicLong

/**
 * Quota usage window for a quota group (5-hour or weekly).
 * Supports both the live `agy -p "/usage" --output-format json` bucket schema
 * (`remaining_fraction`, `reset_time`, `name`, `description`) and legacy request counts.
 */
data class QuotaWindow(
    val windowName: String,  // "5h" or "weekly"
    val label: String = "",
    val description: String = "",
    val remainingFraction: Float = -1f, // 0.0..1.0 when provided by CLI; -1f if unset
    val usedRequests: Int = 0,
    val maxRequests: Int = 0,
    val usedInputTokens: Long = 0,
    val maxInputTokens: Long = 0,
    val usedOutputTokens: Long = 0,
    val maxOutputTokens: Long = 0,
    val resetsAtEpochMs: Long = 0
) {
    val usagePercent: Float
        get() = when {
            remainingFraction >= 0f -> ((1f - remainingFraction) * 100f).coerceIn(0f, 100f)
            maxRequests > 0 -> (usedRequests.toFloat() / maxRequests * 100f).coerceIn(0f, 100f)
            else -> 0f
        }

    val remainingPercent: Float
        get() = when {
            remainingFraction >= 0f -> (remainingFraction * 100f).coerceIn(0f, 100f)
            maxRequests > 0 -> (100f - usagePercent).coerceIn(0f, 100f)
            else -> 100f
        }

    val isExhausted: Boolean
        get() = when {
            remainingFraction >= 0f -> remainingFraction <= 0f
            maxRequests > 0 -> usedRequests >= maxRequests
            else -> false
        }
}

/**
 * Quota info for a single quota group (e.g., "Gemini Models", "Claude and GPT models").
 */
data class QuotaGroup(
    val groupName: String,
    val description: String = "",
    val windows: List<QuotaWindow> = emptyList()
)

/**
 * Full quota info aggregated from /usage.
 */
data class QuotaInfo(
    val groups: List<QuotaGroup> = emptyList(),
    val lastRefreshedMs: Long = 0
)

/**
 * DynamicModelRepository fetches the real-time model list and usage quota
 * from the Antigravity CLI (`agy models` and `agy -p "/usage" --output-format json`).
 */
class DynamicModelRepository private constructor(private val context: Context) {

    companion object {
        private const val TAG = "DynamicModelRepo"
        private const val CACHE_FILE_NAME = "dynamic_models_quota_cache.json"
        private const val MODELS_TTL_MS = 30 * 60_000L          // 30 minutes
        private const val QUOTA_TTL_MS = 5 * 60_000L            // 5 minutes (idle)
        private const val ACTIVE_AGENT_QUOTA_TTL_MS = 60_000L   // 1 minute (active agent)
        private const val CLI_TIMEOUT_MS = 30_000L

        private val ANSI_CSI_REGEX = Regex("\\x1B\\[[0-9;?]*[A-Za-z]")
        private val SPINNER_GLYPH_REGEX = Regex("[⠋⠙⠹⠸⠼⠴⠦⠧⠇⠏]")
        private val MODEL_ID_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{2,}$")
        private val AUTH_BEARER_REGEX = Regex("""Bearer\s+[a-zA-Z0-9_\-\.=]+""", RegexOption.IGNORE_CASE)
        private val OAUTH_TOKEN_REGEX = Regex("""ya29\.[a-zA-Z0-9_\-\.]+""")
        private val OPENAI_KEY_REGEX = Regex("""sk-[a-zA-Z0-9_\-]{10,}""")
        private val GOOGLE_KEY_REGEX = Regex("""AIza[0-9A-Za-z\-_]{20,}""")
        private val SECRET_PARAM_REGEX = Regex(
            """\b(code|client_secret|access_token|refresh_token|id_token|api_key|apikey|token|secret|password|auth)=([^\s&"']+)""",
            RegexOption.IGNORE_CASE
        )

        /** Redacts credentials/tokens/control chars from CLI stderr or exception messages before logging. */
        internal fun sanitizeErrorText(raw: String, maxLen: Int = 160): String {
            if (raw.isBlank()) return ""
            var s = raw
                .replace(ANSI_CSI_REGEX, "")
                .replace(SPINNER_GLYPH_REGEX, "")
                .replace(Regex("[\\r\\n\\t]+"), " ")
                .trim()
            s = s.replace(AUTH_BEARER_REGEX, "Bearer [REDACTED]")
            s = s.replace(OAUTH_TOKEN_REGEX, "ya29.[REDACTED]")
            s = s.replace(OPENAI_KEY_REGEX, "sk-[REDACTED]")
            s = s.replace(GOOGLE_KEY_REGEX, "AIza[REDACTED]")
            s = s.replace(SECRET_PARAM_REGEX) { match -> "${match.groupValues[1]}=[REDACTED]" }
            return if (s.length > maxLen) s.take(maxLen) + "..." else s
        }

        @Volatile
        private var INSTANCE: DynamicModelRepository? = null

        fun getInstance(context: Context): DynamicModelRepository =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: DynamicModelRepository(context.applicationContext).also { INSTANCE = it }
            }

        /** Static fallback models when CLI is unavailable */
        val STATIC_FALLBACK_MODELS = listOf(
            ModelOption(
                id = "gemini-4-hydrogen-high",
                displayName = "Gemini 4 Hydrogen (High)",
                description = "Recommended • Next-gen Gemini model with high reasoning effort"
            ),
            ModelOption(
                id = "gemini-4-hydrogen-xhigh",
                displayName = "Gemini 4 Hydrogen (XHigh)",
                description = "Next-gen Gemini model with extra-high reasoning effort"
            ),
            ModelOption(
                id = "gemini-4-hydrogen-medium",
                displayName = "Gemini 4 Hydrogen (Medium)",
                description = "Next-gen Gemini model with balanced speed & reasoning"
            ),
            ModelOption(
                id = "gemini-4-hydrogen-low",
                displayName = "Gemini 4 Hydrogen (Low)",
                description = "Next-gen Gemini model for low-latency tasks"
            ),
            ModelOption(
                id = "claude-sonnet-4-6",
                displayName = "Claude Sonnet 4.6 (Thinking)",
                description = "Extended context thinking for complex codebases"
            ),
            ModelOption(
                id = "claude-opus-4-6-thinking",
                displayName = "Claude Opus 4.6 (Thinking)",
                description = "Maximum reasoning depth"
            ),
            ModelOption(
                id = "gpt-oss-120b-medium",
                displayName = "GPT-OSS 120B (Medium)",
                description = "Open-weights powerhouse for code & tool orchestration"
            )
        )

        private val LEGACY_UNSUPPORTED_MODEL_IDS = setOf(
            "gemini-3.8-flash-high",
            "gemini-3.8-flash-medium",
            "gemini-3.8-flash-low"
        )

        private val STATIC_FALLBACK_IDS: Set<String> by lazy {
            STATIC_FALLBACK_MODELS.mapTo(HashSet()) { it.id } + LEGACY_UNSUPPORTED_MODEL_IDS
        }

        internal fun pickPreferredModel(available: List<ModelOption>): ModelOption? {
            if (available.isEmpty()) return null
            return available.firstOrNull { it.id == AppSettings.DEFAULT_MODEL }
                ?: available.firstOrNull {
                    it.id.contains("high", ignoreCase = true) && !it.id.contains("xhigh", ignoreCase = true)
                }
                ?: available.firstOrNull()
        }

        /**
         * Returns a valid replacement model ID when [currentSelected] is stale/unrecognized
         * relative to the live [available] models from CLI, or null if [currentSelected] is valid
         * or appears to be a user-configured custom model.
         */
        internal fun resolveFallbackModelIfStale(
            currentSelected: String,
            available: List<ModelOption>,
            unavailable: List<ModelOption> = emptyList()
        ): String? {
            if (available.isEmpty()) return null
            if (currentSelected.isNotBlank() && available.any { it.id == currentSelected }) {
                return null
            }
            val isKnownStaleOrBuiltIn = currentSelected.isBlank() ||
                currentSelected.startsWith("gemini-3.8", ignoreCase = true) ||
                currentSelected in STATIC_FALLBACK_IDS ||
                unavailable.any { it.id == currentSelected }
            if (!isKnownStaleOrBuiltIn) return null
            return pickPreferredModel(available)?.id
        }

        /** Check if a model ID supports the --effort flag */
        fun supportsEffortFlag(modelId: String): Boolean {
            val lower = modelId.lowercase()
            // Models that already encode effort in their name, or non-Gemini / orchestrator models, don't take --effort
            return !(lower.endsWith("-xhigh") ||
                lower.endsWith("-high") ||
                lower.endsWith("-medium") ||
                lower.endsWith("-low") ||
                lower.contains("claude") ||
                lower.contains("gpt") ||
                lower.contains("orchestrator"))
        }

        /** Return the supported effort tiers for a given model ID */
        fun supportedEffortTiers(modelId: String): List<String> {
            if (supportsEffortFlag(modelId)) {
                return listOf("low", "medium", "high", "xhigh", "max")
            }
            val lower = modelId.lowercase()
            return when {
                lower.endsWith("-xhigh") -> listOf("xhigh")
                lower.endsWith("-high") -> listOf("high")
                lower.endsWith("-medium") -> listOf("medium")
                lower.endsWith("-low") -> listOf("low")
                else -> emptyList()
            }
        }

        /**
         * Pure-JVM parser for `agy models` stdout.
         * Real CLI emits spinner lines (`Fetching available models...`) followed by
         * tab-separated (or multi-space padded) `<model-id>\t<Display Name>[\t<Description>[\t<Status>]]`.
         */
        fun parseModelsOutput(stdout: String): List<ModelOption> {
            val models = mutableListOf<ModelOption>()
            val seenIds = HashSet<String>()
            val lines = stdout
                .replace("\r", "\n")
                .lines()
                .map { raw ->
                    raw.replace(ANSI_CSI_REGEX, "")
                        .replace(SPINNER_GLYPH_REGEX, "")
                        .trim()
                }
                .filter { line ->
                    line.isNotBlank() &&
                        !line.startsWith("Model", ignoreCase = true) &&
                        !line.startsWith("---") &&
                        !line.startsWith("Available", ignoreCase = true) &&
                        !line.startsWith("[agy-termux]", ignoreCase = true) &&
                        !line.contains("Fetching available models", ignoreCase = true) &&
                        !line.contains("Would you like to update", ignoreCase = true) &&
                        !line.endsWith("...")
                }

            for (line in lines) {
                val parts = if (line.contains("\t")) {
                    line.split("\t")
                } else {
                    line.split(Regex("\\s{2,}"))
                }

                if (parts.size >= 2) {
                    val id = parts[0].trim()
                    if (!MODEL_ID_REGEX.matches(id) || !seenIds.add(id)) continue

                    val displayName = parts[1].trim()
                    val thirdCol = if (parts.size >= 3) parts[2].trim() else ""
                    val fourthCol = if (parts.size >= 4) parts[3].trim() else ""

                    val status = (if (fourthCol.isNotBlank()) fourthCol else thirdCol).lowercase()
                    val isDisabled = status == "disabled" || status == "unavailable" ||
                        status.contains("unavailable") || status.contains("disabled")
                    val description = if (fourthCol.isNotBlank()) thirdCol else if (!isDisabled) thirdCol else ""

                    models.add(
                        ModelOption(
                            id = id,
                            displayName = displayName.ifBlank { formatDisplayName(id) },
                            description = description.ifBlank { generateDescription(id) },
                            defaultEffort = if (isDisabled) "disabled" else guessDefaultEffort(id)
                        )
                    )
                } else {
                    val id = line.split(Regex("\\s+")).firstOrNull()?.trim() ?: continue
                    if (MODEL_ID_REGEX.matches(id) && (id.contains("-") || id.contains(".")) && seenIds.add(id)) {
                        models.add(
                            ModelOption(
                                id = id,
                                displayName = formatDisplayName(id),
                                description = generateDescription(id),
                                defaultEffort = guessDefaultEffort(id)
                            )
                        )
                    }
                }
            }

            return models
        }

        /**
         * Pure-JVM parser for `agy -p "/usage" --output-format json`.
         * Supports the live `command.data.groups[].buckets[]` schema as well as legacy `quota` object shapes.
         */
        fun parseQuotaOutput(stdout: String, nowMs: Long = System.currentTimeMillis()): QuotaInfo? {
            return try {
                val jsonStart = stdout.indexOfFirst { it == '{' }
                if (jsonStart < 0) return null
                val jsonStr = stdout.substring(jsonStart).trim()

                val root = JSONObject(jsonStr)
                val groups = mutableListOf<QuotaGroup>()

                // 1. Live CLI schema: root.command.data.groups[] -> buckets[]
                val dataGroups = root.optJSONObject("command")
                    ?.optJSONObject("data")
                    ?.optJSONArray("groups")
                    ?: root.optJSONObject("data")?.optJSONArray("groups")
                    ?: root.optJSONArray("groups")

                if (dataGroups != null) {
                    for (i in 0 until dataGroups.length()) {
                        val groupObj = dataGroups.optJSONObject(i) ?: continue
                        val groupName = optStringSafe(groupObj, "name").ifBlank { "Quota" }
                        val groupDesc = optStringSafe(groupObj, "description")
                        val buckets = groupObj.optJSONArray("buckets") ?: continue
                        val windows = mutableListOf<QuotaWindow>()

                        for (j in 0 until buckets.length()) {
                            val b = buckets.optJSONObject(j) ?: continue
                            val windowKey = optStringSafe(b, "window").ifBlank {
                                optStringSafe(b, "id").ifBlank { "quota" }
                            }
                            val label = optStringSafe(b, "name")
                            val desc = optStringSafe(b, "description")
                            val remFrac = if (!b.isNull("remaining_fraction")) {
                                b.optDouble("remaining_fraction", -1.0).toFloat()
                            } else {
                                -1f
                            }
                            val resetStr = optStringSafe(b, "reset_time").ifBlank {
                                optStringSafe(b, "resets_at")
                            }
                            val resetsAtMs = if (!b.isNull("resets_at_epoch_ms")) {
                                b.optLong("resets_at_epoch_ms", 0L)
                            } else {
                                parseIso8601ToMs(resetStr)
                            }

                            windows.add(
                                QuotaWindow(
                                    windowName = windowKey,
                                    label = label,
                                    description = desc,
                                    remainingFraction = remFrac,
                                    resetsAtEpochMs = resetsAtMs
                                )
                            )
                        }

                        if (windows.isNotEmpty()) {
                            groups.add(QuotaGroup(groupName = groupName, description = groupDesc, windows = windows))
                        }
                    }

                    if (groups.isNotEmpty()) {
                        return QuotaInfo(groups = groups, lastRefreshedMs = nowMs)
                    }
                }

                // 2. Fallback: nested quota/usage object schema
                val quotaObj = root.optJSONObject("quota")
                    ?: root.optJSONObject("usage")
                    ?: root.optJSONObject("result")?.optJSONObject("quota")
                    ?: return null

                for (groupKey in quotaObj.keys()) {
                    val groupObj = quotaObj.optJSONObject(groupKey) ?: continue
                    val windows = mutableListOf<QuotaWindow>()
                    for (windowKey in groupObj.keys()) {
                        val wObj = groupObj.optJSONObject(windowKey) ?: continue
                        val remFrac = if (!wObj.isNull("remaining_fraction")) {
                            wObj.optDouble("remaining_fraction", -1.0).toFloat()
                        } else {
                            -1f
                        }
                        val resetStr = optStringSafe(wObj, "resets_at").ifBlank { optStringSafe(wObj, "reset_time") }
                        val resetsAtMs = if (!wObj.isNull("resets_at_epoch_ms")) {
                            wObj.optLong("resets_at_epoch_ms", 0L)
                        } else {
                            parseIso8601ToMs(resetStr)
                        }
                        windows.add(
                            QuotaWindow(
                                windowName = windowKey,
                                label = optStringSafe(wObj, "name"),
                                description = optStringSafe(wObj, "description"),
                                remainingFraction = remFrac,
                                usedRequests = wObj.optInt("used_requests", wObj.optInt("requests_used", 0)),
                                maxRequests = wObj.optInt("max_requests", wObj.optInt("requests_limit", 0)),
                                usedInputTokens = wObj.optLong("used_input_tokens", wObj.optLong("input_tokens_used", 0)),
                                maxInputTokens = wObj.optLong("max_input_tokens", wObj.optLong("input_tokens_limit", 0)),
                                usedOutputTokens = wObj.optLong("used_output_tokens", wObj.optLong("output_tokens_used", 0)),
                                maxOutputTokens = wObj.optLong("max_output_tokens", wObj.optLong("output_tokens_limit", 0)),
                                resetsAtEpochMs = resetsAtMs
                            )
                        )
                    }
                    if (windows.isNotEmpty()) {
                        groups.add(QuotaGroup(groupName = groupKey, windows = windows))
                    }
                }

                if (groups.isEmpty()) null else QuotaInfo(groups = groups, lastRefreshedMs = nowMs)
            } catch (_: Exception) {
                null
            }
        }

        private fun optStringSafe(obj: JSONObject, key: String): String {
            return if (obj.has(key) && !obj.isNull(key)) obj.optString(key, "") else ""
        }

        internal fun parseIso8601ToMs(isoStr: String): Long {
            if (isoStr.isBlank()) return 0L
            return try {
                Instant.parse(isoStr).toEpochMilli()
            } catch (_: Exception) {
                try {
                    OffsetDateTime.parse(isoStr).toInstant().toEpochMilli()
                } catch (_: Exception) {
                    0L
                }
            }
        }

        private fun formatDisplayName(id: String): String {
            return id.split("-", "_")
                .joinToString(" ") { word ->
                    when (word.lowercase()) {
                        "gpt" -> "GPT"
                        "oss" -> "OSS"
                        "xhigh" -> "(XHigh)"
                        "120b", "70b", "8b" -> word.uppercase()
                        else -> word.replaceFirstChar { it.uppercase() }
                    }
                }
        }

        private fun generateDescription(id: String): String {
            val lower = id.lowercase()
            return when {
                lower.contains("hydrogen") && lower.contains("xhigh") -> "Next-gen Gemini with maximum reasoning effort"
                lower.contains("hydrogen") && lower.contains("high") -> "Next-gen Gemini with high reasoning effort"
                lower.contains("hydrogen") && lower.contains("medium") -> "Next-gen Gemini with balanced speed & reasoning"
                lower.contains("hydrogen") && lower.contains("low") -> "Next-gen Gemini for low-latency tasks"
                lower.contains("hydrogen") -> "Next-gen experimental Gemini model"
                lower.contains("flash") && lower.contains("high") -> "Ultra-fast with deep reasoning"
                lower.contains("flash") && lower.contains("medium") -> "Balanced speed & reasoning"
                lower.contains("flash") && lower.contains("low") -> "Lowest latency for simple tasks"
                lower.contains("flash") -> "Fast Gemini model"
                lower.contains("pro") -> "Advanced Gemini model"
                lower.contains("opus") -> "Maximum reasoning depth"
                lower.contains("sonnet") -> "Extended thinking for complex codebases"
                lower.contains("claude") -> "Anthropic Claude model"
                lower.contains("gpt") -> "Open-weights GPT model"
                else -> "AI model"
            }
        }

        private fun guessDefaultEffort(id: String): String {
            val lower = id.lowercase()
            return when {
                lower.endsWith("-xhigh") -> "xhigh"
                lower.endsWith("-high") -> "high"
                lower.endsWith("-medium") -> "medium"
                lower.endsWith("-low") -> "low"
                lower.contains("opus") || lower.contains("thinking") -> "high"
                else -> "high"
            }
        }
    }

    private val logger = ChatLogger.getInstance(context)
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshMutex = Mutex()
    private val fileLock = Any()
    private val cacheGeneration = AtomicLong(0)

    private val _availableModels = MutableStateFlow<List<ModelOption>>(STATIC_FALLBACK_MODELS)
    val availableModels: StateFlow<List<ModelOption>> = _availableModels.asStateFlow()

    private val _unavailableModels = MutableStateFlow<List<ModelOption>>(emptyList())
    val unavailableModels: StateFlow<List<ModelOption>> = _unavailableModels.asStateFlow()

    private val _quotaInfo = MutableStateFlow(QuotaInfo())
    val quotaInfo: StateFlow<QuotaInfo> = _quotaInfo.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile
    private var lastModelsRefreshMs = 0L

    @Volatile
    private var lastQuotaRefreshMs = 0L

    @Volatile
    private var cacheDirty = false

    private val cacheFile: File
        get() = File(context.filesDir, CACHE_FILE_NAME)

    private val tmpCacheFile: File
        get() = File(context.filesDir, "${CACHE_FILE_NAME}.tmp")

    init {
        repoScope.launch {
            loadFromCache()
        }
    }

    /**
     * Refreshes both models and quota from CLI when stale or forced.
     * Single-flight: concurrent calls are coalesced.
     */
    suspend fun refreshModelsAndQuota(
        forceRefresh: Boolean = false,
        isAgentRunning: Boolean = false
    ) {
        refreshInternal(
            includeModels = true,
            forceRefresh = forceRefresh,
            isAgentRunning = isAgentRunning
        )
    }

    /**
     * Refreshes only usage quota from CLI (`/usage`) without spawning `agy models`.
     * Single-flight: concurrent calls are coalesced.
     */
    suspend fun refreshQuotaOnly(
        forceRefresh: Boolean = false,
        isAgentRunning: Boolean = false
    ) {
        refreshInternal(
            includeModels = false,
            forceRefresh = forceRefresh,
            isAgentRunning = isAgentRunning
        )
    }

    private fun isQuotaStale(now: Long, isAgentRunning: Boolean): Boolean {
        val ttl = if (isAgentRunning) ACTIVE_AGENT_QUOTA_TTL_MS else QUOTA_TTL_MS
        if (now - lastQuotaRefreshMs > ttl) return true
        return _quotaInfo.value.groups.any { group ->
            group.windows.any { window -> window.resetsAtEpochMs in 1L..now }
        }
    }

    private suspend fun refreshInternal(
        includeModels: Boolean,
        forceRefresh: Boolean,
        isAgentRunning: Boolean
    ) = withContext(Dispatchers.IO) {
        if (refreshMutex.isLocked && !forceRefresh) {
            Log.d(TAG, "Refresh already in progress, skipping")
            return@withContext
        }

        refreshMutex.withLock {
            val appSettings = AppSettings.getInstance(context)
            val bootstrapper = EnvironmentBootstrapper(context)
            val authManager = AuthManager(context)
            if (!appSettings.setupCompleted.value || !authManager.hasSavedCredentials(bootstrapper.homeDir)) {
                Log.d(TAG, "Skipping CLI refresh (setup or auth incomplete)")
                return@withContext
            }

            val now = System.currentTimeMillis()
            val needModels = includeModels && (forceRefresh || (now - lastModelsRefreshMs > MODELS_TTL_MS))
            val needQuota = forceRefresh || isQuotaStale(now, isAgentRunning)

            if (!needModels && !needQuota) {
                Log.d(TAG, "Cache still valid, skipping refresh")
                return@withContext
            }

            val gen = cacheGeneration.get()
            _isRefreshing.value = true
            _lastError.value = null

            try {
                val glibcManager = GlibcSymlinkManager(context)
                val processManager = AgyProcessManager(glibcManager, bootstrapper)

                var modelsUpdated = false
                var quotaUpdated = false

                if (needModels && needQuota) {
                    supervisorScope {
                        val modelsDeferred = async { refreshModelsFromCli(processManager, gen) }
                        val quotaDeferred = async { refreshQuotaFromCli(processManager, gen) }
                        modelsUpdated = modelsDeferred.await()
                        quotaUpdated = quotaDeferred.await()
                    }
                } else if (needModels) {
                    modelsUpdated = refreshModelsFromCli(processManager, gen)
                } else {
                    quotaUpdated = refreshQuotaFromCli(processManager, gen)
                }

                // Persist to cache atomically only if data changed and generation was not invalidated
                if ((modelsUpdated || quotaUpdated) && cacheGeneration.get() == gen) {
                    saveToCacheAtomically(gen)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cacheGeneration.get() == gen) {
                    val safeMsg = sanitizeErrorText(e.message ?: "Unknown error refreshing models", maxLen = 140)
                        .ifBlank { "Unknown error refreshing models" }
                    Log.e(TAG, "Failed to refresh: $safeMsg", e)
                    _lastError.value = safeMsg
                    logger.logError("DYNAMIC_MODELS", "Refresh failed: $safeMsg", e)
                }
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    private suspend fun refreshModelsFromCli(pm: AgyProcessManager, gen: Long): Boolean {
        return try {
            val result = pm.executeWithTimeout(CLI_TIMEOUT_MS, "models")
            if (cacheGeneration.get() != gen) return false
            if (result.exitCode != 0) {
                val safeStderr = sanitizeErrorText(result.stderr)
                if (safeStderr.isNotEmpty()) {
                    Log.w(TAG, "agy models exited ${result.exitCode}: $safeStderr")
                } else {
                    Log.w(TAG, "agy models exited ${result.exitCode}")
                }
                _lastError.value = "Models refresh failed (exit ${result.exitCode})"
                return false
            }

            val models = parseModelsOutput(result.stdout)
            if (models.isEmpty()) return false

            val available = models.filter { it.defaultEffort != "disabled" }
            val unavailable = models.filter { it.defaultEffort == "disabled" }

            val updated = synchronized(fileLock) {
                if (cacheGeneration.get() != gen) {
                    false
                } else {
                    if (available.isNotEmpty()) {
                        _availableModels.value = available
                    }
                    _unavailableModels.value = unavailable
                    lastModelsRefreshMs = System.currentTimeMillis()
                    cacheDirty = true
                    true
                }
            }
            if (updated) {
                logger.logProcess(
                    "DYNAMIC_MODELS",
                    "Refreshed ${available.size} available, ${unavailable.size} unavailable models from CLI"
                )
                reconcileSelectedModel(available, unavailable, source = "cli")
            }
            updated
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to refresh models from CLI: ${sanitizeErrorText(e.message ?: "Unknown error")}", e)
            false
        }
    }

    private suspend fun refreshQuotaFromCli(pm: AgyProcessManager, gen: Long): Boolean {
        return try {
            val result = pm.executeWithTimeout(CLI_TIMEOUT_MS, "-p", "/usage", "--output-format", "json")
            if (cacheGeneration.get() != gen) return false
            if (result.exitCode != 0) {
                val safeStderr = sanitizeErrorText(result.stderr)
                val errMsg = if (safeStderr.isNotEmpty()) {
                    "agy /usage exited ${result.exitCode}: $safeStderr"
                } else {
                    "agy /usage exited ${result.exitCode}"
                }
                Log.w(TAG, errMsg)
                _lastError.value = errMsg
                return false
            }

            val quota = parseQuotaOutput(result.stdout) ?: run {
                _lastError.value = "Failed to parse quota response from agy /usage"
                return false
            }

            val updated = synchronized(fileLock) {
                if (cacheGeneration.get() != gen) {
                    false
                } else {
                    _quotaInfo.value = quota
                    lastQuotaRefreshMs = System.currentTimeMillis()
                    cacheDirty = true
                    _lastError.value = null
                    true
                }
            }
            if (updated) {
                logger.logProcess("DYNAMIC_MODELS", "Refreshed quota info: ${quota.groups.size} groups")
            }
            updated
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val safeErr = sanitizeErrorText(e.message ?: "Unknown error")
            Log.e(TAG, "Failed to refresh quota from CLI: $safeErr", e)
            _lastError.value = safeErr
            false
        }
    }

    /** Check if a model ID supports the --effort flag */
    fun supportsEffortFlag(modelId: String): Boolean = Companion.supportsEffortFlag(modelId)

    private fun reconcileSelectedModel(
        available: List<ModelOption>,
        unavailable: List<ModelOption>,
        source: String
    ) {
        val appSettings = AppSettings.getInstance(context)
        val current = appSettings.selectedModel.value
        val replacement = resolveFallbackModelIfStale(current, available, unavailable) ?: return
        if (replacement != current) {
            appSettings.setModel(replacement)
            logger.logProcess(
                "DYNAMIC_MODELS",
                "Auto-updated stale model ($source): ${current.ifBlank { "<empty>" }} -> $replacement"
            )
        }
    }

    private fun saveToCacheAtomically(expectedGen: Long) {
        synchronized(fileLock) {
            if (!cacheDirty) return
            if (cacheGeneration.get() != expectedGen) return
            try {
                val json = JSONObject().apply {
                    put("generation", expectedGen)
                    put("models_refreshed_ms", lastModelsRefreshMs)
                    put("quota_refreshed_ms", lastQuotaRefreshMs)

                    val modelsArray = JSONArray()
                    for (m in _availableModels.value + _unavailableModels.value) {
                        modelsArray.put(JSONObject().apply {
                            put("id", m.id)
                            put("displayName", m.displayName)
                            put("description", m.description)
                            put("defaultEffort", m.defaultEffort)
                        })
                    }
                    put("models", modelsArray)

                    val quotaGroupsArray = JSONArray()
                    for (g in _quotaInfo.value.groups) {
                        val bucketsArray = JSONArray()
                        for (w in g.windows) {
                            bucketsArray.put(JSONObject().apply {
                                put("window", w.windowName)
                                put("label", w.label)
                                put("description", w.description)
                                put("remaining_fraction", w.remainingFraction.toDouble())
                                put("used_requests", w.usedRequests)
                                put("max_requests", w.maxRequests)
                                put("used_input_tokens", w.usedInputTokens)
                                put("max_input_tokens", w.maxInputTokens)
                                put("used_output_tokens", w.usedOutputTokens)
                                put("max_output_tokens", w.maxOutputTokens)
                                put("resets_at_epoch_ms", w.resetsAtEpochMs)
                            })
                        }
                        quotaGroupsArray.put(JSONObject().apply {
                            put("name", g.groupName)
                            put("description", g.description)
                            put("buckets", bucketsArray)
                        })
                    }
                    put("quota_groups", quotaGroupsArray)
                }

                if (cacheGeneration.get() != expectedGen) return

                val tmp = tmpCacheFile
                tmp.writeText(json.toString())
                tmp.setReadable(true, true)
                tmp.setWritable(true, true)

                if (cacheGeneration.get() != expectedGen) {
                    runCatching { tmp.delete() }
                    return
                }

                try {
                    Files.move(
                        tmp.toPath(),
                        cacheFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                } catch (_: Exception) {
                    if (!tmp.renameTo(cacheFile)) {
                        Files.move(tmp.toPath(), cacheFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                }
                cacheFile.setReadable(true, true)
                cacheFile.setWritable(true, true)
                cacheDirty = false
            } catch (e: Exception) {
                runCatching { tmpCacheFile.delete() }
                Log.e(TAG, "Failed to save cache: ${sanitizeErrorText(e.message ?: "Unknown error")}", e)
            }
        }
    }

    private fun loadFromCache() {
        try {
            val genAtStart = cacheGeneration.get()
            val authManager = AuthManager(context)
            val bootstrapper = EnvironmentBootstrapper(context)
            val hasCreds = authManager.hasSavedCredentials(bootstrapper.homeDir)

            val rawText: String? = synchronized(fileLock) {
                runCatching {
                    if (tmpCacheFile.exists()) {
                        tmpCacheFile.delete()
                    }
                }
                if (!hasCreds || !cacheFile.exists()) {
                    null
                } else {
                    cacheFile.readText()
                }
            }

            if (rawText.isNullOrBlank()) return
            if (cacheGeneration.get() != genAtStart) return

            val json = JSONObject(rawText)
            val cachedModelsMs = json.optLong("models_refreshed_ms", 0L)
            val cachedQuotaMs = json.optLong("quota_refreshed_ms", 0L)

            val parsedModels = mutableListOf<ModelOption>()
            val modelsArray = json.optJSONArray("models")
            if (modelsArray != null && modelsArray.length() > 0) {
                for (i in 0 until modelsArray.length()) {
                    val obj = modelsArray.optJSONObject(i) ?: continue
                    val id = optStringSafe(obj, "id")
                    if (id.isBlank()) continue
                    parsedModels.add(
                        ModelOption(
                            id = id,
                            displayName = optStringSafe(obj, "displayName").ifBlank { formatDisplayName(id) },
                            description = optStringSafe(obj, "description").ifBlank { generateDescription(id) },
                            defaultEffort = optStringSafe(obj, "defaultEffort").ifBlank { "high" }
                        )
                    )
                }
            }

            val parsedQuota = json.optJSONArray("quota_groups")?.let { quotaGroupsArray ->
                parseQuotaGroupsFromCacheJson(quotaGroupsArray, cachedQuotaMs)
            }

            if (cacheGeneration.get() != genAtStart) return

            var loadedAvailable: List<ModelOption> = emptyList()
            var loadedUnavailable: List<ModelOption> = emptyList()
            val loadedCount = synchronized(fileLock) {
                if (cacheGeneration.get() != genAtStart) {
                    return
                }
                if (parsedModels.isNotEmpty() && (lastModelsRefreshMs == 0L || cachedModelsMs > lastModelsRefreshMs)) {
                    val available = parsedModels.filter { it.defaultEffort != "disabled" }
                    val unavailable = parsedModels.filter { it.defaultEffort == "disabled" }
                    if (available.isNotEmpty()) {
                        _availableModels.value = available
                        loadedAvailable = available
                    }
                    _unavailableModels.value = unavailable
                    loadedUnavailable = unavailable
                    if (cachedModelsMs > 0L) {
                        lastModelsRefreshMs = cachedModelsMs
                    }
                }
                if (parsedQuota != null && (lastQuotaRefreshMs == 0L || cachedQuotaMs > lastQuotaRefreshMs)) {
                    _quotaInfo.value = parsedQuota
                    if (cachedQuotaMs > 0L) {
                        lastQuotaRefreshMs = cachedQuotaMs
                    }
                }
                _availableModels.value.size
            }

            if (loadedAvailable.isNotEmpty()) {
                reconcileSelectedModel(loadedAvailable, loadedUnavailable, source = "cache")
            }
            Log.d(TAG, "Loaded $loadedCount models from cache")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load cache: ${sanitizeErrorText(e.message ?: "Unknown error")}")
        }
    }

    private fun parseQuotaGroupsFromCacheJson(groupsArray: JSONArray, refreshedMs: Long): QuotaInfo {
        val groups = mutableListOf<QuotaGroup>()
        for (i in 0 until groupsArray.length()) {
            val gObj = groupsArray.optJSONObject(i) ?: continue
            val groupName = optStringSafe(gObj, "name")
            if (groupName.isBlank()) continue
            val groupDesc = optStringSafe(gObj, "description")
            val buckets = gObj.optJSONArray("buckets") ?: continue
            val windows = mutableListOf<QuotaWindow>()
            for (j in 0 until buckets.length()) {
                val wObj = buckets.optJSONObject(j) ?: continue
                windows.add(
                    QuotaWindow(
                        windowName = optStringSafe(wObj, "window").ifBlank { "quota" },
                        label = optStringSafe(wObj, "label"),
                        description = optStringSafe(wObj, "description"),
                        remainingFraction = wObj.optDouble("remaining_fraction", -1.0).toFloat(),
                        usedRequests = wObj.optInt("used_requests", 0),
                        maxRequests = wObj.optInt("max_requests", 0),
                        usedInputTokens = wObj.optLong("used_input_tokens", 0),
                        maxInputTokens = wObj.optLong("max_input_tokens", 0),
                        usedOutputTokens = wObj.optLong("used_output_tokens", 0),
                        maxOutputTokens = wObj.optLong("max_output_tokens", 0),
                        resetsAtEpochMs = wObj.optLong("resets_at_epoch_ms", 0)
                    )
                )
            }
            if (windows.isNotEmpty()) {
                groups.add(QuotaGroup(groupName = groupName, description = groupDesc, windows = windows))
            }
        }
        return QuotaInfo(groups = groups, lastRefreshedMs = refreshedMs)
    }

    /**
     * Clears cached data non-blockingly with generation bump to prevent stale resurrection.
     */
    fun clearCache() {
        val newGen = synchronized(fileLock) {
            val gen = cacheGeneration.incrementAndGet()
            _availableModels.value = STATIC_FALLBACK_MODELS
            _unavailableModels.value = emptyList()
            _quotaInfo.value = QuotaInfo()
            _lastError.value = null
            lastModelsRefreshMs = 0L
            lastQuotaRefreshMs = 0L
            cacheDirty = false
            runCatching { cacheFile.delete() }
            runCatching { tmpCacheFile.delete() }
            gen
        }
        Log.d(TAG, "Cache cleared, generation=$newGen")
    }
}
