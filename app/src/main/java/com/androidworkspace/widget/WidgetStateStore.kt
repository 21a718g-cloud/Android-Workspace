package com.androidworkspace.widget

import android.content.Context
import android.util.Log
import com.androidworkspace.model.TokenUsage
import com.androidworkspace.runtime.QuotaInfo
import com.androidworkspace.runtime.QuotaWindow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate

enum class WidgetRefreshState {
    IDLE,
    SYNCING,
    SYNCED,
    ERROR
}

enum class QuotaWindowKind {
    FIVE_HOUR,
    WEEKLY,
    UNKNOWN
}

enum class WidgetModelFamily {
    GEMINI,
    CLAUDE_GPT
}

data class DailyTokenCounters(
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val thinkingTokens: Long = 0L,
    val totalTokens: Long = 0L,
    val turnCount: Int = 0
) {
    fun addTurn(usage: TokenUsage): DailyTokenCounters = copy(
        inputTokens = inputTokens + usage.inputTokens.coerceAtLeast(0),
        outputTokens = outputTokens + usage.outputTokens.coerceAtLeast(0),
        thinkingTokens = thinkingTokens + usage.thinkingTokens.coerceAtLeast(0),
        totalTokens = totalTokens + usage.totalTokens.coerceAtLeast(0),
        turnCount = turnCount + 1
    )
}

data class WidgetQuotaWindow(
    val label: String = "",
    val remainingFraction: Float = -1f,
    val resetsAtEpochMs: Long = 0L
) {
    val hasValidQuota: Boolean get() = remainingFraction >= 0f
    val remainingPercentInt: Int get() = (remainingFraction.coerceIn(0f, 1f) * 100f).toInt()
}

data class WidgetQuotaGroup(
    val groupName: String,
    val remainingFraction: Float = -1f,
    val resetsAtEpochMs: Long = 0L,
    val fiveHour: WidgetQuotaWindow? = null,
    val weekly: WidgetQuotaWindow? = null
) {
    val hasValidQuota: Boolean
        get() = (fiveHour?.hasValidQuota == true) ||
            (weekly?.hasValidQuota == true) ||
            remainingFraction >= 0f

    val effectiveFraction: Float
        get() = when {
            fiveHour?.hasValidQuota == true -> fiveHour.remainingFraction
            weekly?.hasValidQuota == true -> weekly.remainingFraction
            else -> remainingFraction
        }
}

/**
 * Persisted, process-death-safe snapshot for Gemini & Claude/GPT Quota + Daily Token widgets.
 * Uses org.json + atomic file replacement (zero reflection, R8-safe).
 */
data class WidgetStateSnapshot(
    val schemaVersion: Int = 4,
    val updatedAtMs: Long = 0L,
    val setupCompleted: Boolean = false,
    val hasCredentials: Boolean = false,
    val activeModel: String = "",
    val dailyDate: String = "",
    val dailyGemini: DailyTokenCounters = DailyTokenCounters(),
    val dailyClaude: DailyTokenCounters = DailyTokenCounters(),
    val quotaGroups: List<WidgetQuotaGroup> = emptyList(),
    val quotaRefreshedMs: Long = 0L,
    val refreshState: WidgetRefreshState = WidgetRefreshState.IDLE,
    val refreshStateUpdatedAtMs: Long = 0L
) {
    fun dailyCountersFor(family: WidgetModelFamily): DailyTokenCounters = when (family) {
        WidgetModelFamily.GEMINI -> dailyGemini
        WidgetModelFamily.CLAUDE_GPT -> dailyClaude
    }
}

object WidgetStateStore {
    private const val TAG = "WidgetStateStore"
    private const val FILE_NAME = "widget_state_store.json"
    private const val STALE_SYNCING_MS = 30_000L
    private const val STALE_TRANSIENT_MS = 6_000L
    private val fileLock = Any()
    private val _snapshotFlow = MutableStateFlow<WidgetStateSnapshot?>(null)
    val snapshotFlow: StateFlow<WidgetStateSnapshot?> = _snapshotFlow.asStateFlow()

    fun todayKey(): String = LocalDate.now().toString()

    fun readSnapshot(
        context: Context,
        today: String = todayKey(),
        nowMs: Long = System.currentTimeMillis()
    ): WidgetStateSnapshot {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return WidgetStateSnapshot(dailyDate = today)
        return try {
            val raw = synchronized(fileLock) { file.readText() }
            if (raw.isBlank()) return WidgetStateSnapshot(dailyDate = today)
            val parsed = fromJson(raw)
            val rolledOver = rolloverDailyIfNeeded(parsed, today)
            val reconciled = reconcileStaleRefreshState(rolledOver, nowMs)
            if (reconciled.refreshState != rolledOver.refreshState) {
                writeSnapshot(context, reconciled)
            } else {
                _snapshotFlow.value = reconciled
            }
            reconciled
        } catch (e: Exception) {
            Log.w(TAG, "Failed reading widget state snapshot: ${e.message}")
            WidgetStateSnapshot(dailyDate = today)
        }
    }

    fun writeSnapshot(context: Context, snapshot: WidgetStateSnapshot) {
        val target = File(context.filesDir, FILE_NAME)
        val temp = File(context.filesDir, "$FILE_NAME.tmp")
        try {
            val json = toJson(snapshot)
            synchronized(fileLock) {
                temp.writeText(json)
                try {
                    Files.move(
                        temp.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                } catch (_: Exception) {
                    Files.move(
                        temp.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
            }
            _snapshotFlow.value = snapshot
        } catch (e: Exception) {
            Log.w(TAG, "Failed writing widget state snapshot: ${e.message}")
            runCatching { temp.delete() }
        }
    }

    fun classifyModelFamily(modelName: String): WidgetModelFamily {
        val lower = modelName.lowercase()
        return if (
            lower.contains("claude") ||
            lower.contains("gpt") ||
            lower.contains("sonnet") ||
            lower.contains("opus") ||
            lower.contains("haiku") ||
            lower.contains("o1") ||
            lower.contains("o3")
        ) {
            WidgetModelFamily.CLAUDE_GPT
        } else {
            WidgetModelFamily.GEMINI
        }
    }

    internal fun reconcileStaleRefreshState(
        snapshot: WidgetStateSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): WidgetStateSnapshot {
        val ageMs = nowMs - snapshot.refreshStateUpdatedAtMs
        val stale = when (snapshot.refreshState) {
            WidgetRefreshState.IDLE -> false
            WidgetRefreshState.SYNCING -> snapshot.refreshStateUpdatedAtMs <= 0L || ageMs < 0L || ageMs > STALE_SYNCING_MS
            WidgetRefreshState.SYNCED, WidgetRefreshState.ERROR ->
                snapshot.refreshStateUpdatedAtMs <= 0L || ageMs < 0L || ageMs > STALE_TRANSIENT_MS
        }
        return if (stale) {
            snapshot.copy(refreshState = WidgetRefreshState.IDLE, refreshStateUpdatedAtMs = 0L)
        } else {
            snapshot
        }
    }

    internal fun accumulateDailyTurn(
        current: WidgetStateSnapshot,
        turnUsage: TokenUsage,
        modelName: String,
        today: String = todayKey(),
        nowMs: Long = System.currentTimeMillis()
    ): WidgetStateSnapshot {
        val base = rolloverDailyIfNeeded(current, today)
        if (turnUsage.totalTokens <= 0) return base
        return when (classifyModelFamily(modelName)) {
            WidgetModelFamily.GEMINI -> base.copy(
                updatedAtMs = nowMs,
                dailyDate = today,
                dailyGemini = base.dailyGemini.addTurn(turnUsage)
            )
            WidgetModelFamily.CLAUDE_GPT -> base.copy(
                updatedAtMs = nowMs,
                dailyDate = today,
                dailyClaude = base.dailyClaude.addTurn(turnUsage)
            )
        }
    }

    internal fun rolloverDailyIfNeeded(
        snapshot: WidgetStateSnapshot,
        today: String = todayKey()
    ): WidgetStateSnapshot {
        if (snapshot.dailyDate == today) return snapshot
        return snapshot.copy(
            dailyDate = today,
            dailyGemini = DailyTokenCounters(),
            dailyClaude = DailyTokenCounters()
        )
    }

    fun selectQuotaGroupForFamily(
        groups: List<WidgetQuotaGroup>,
        family: WidgetModelFamily
    ): WidgetQuotaGroup? {
        if (groups.isEmpty()) return null
        return when (family) {
            WidgetModelFamily.GEMINI -> groups.firstOrNull {
                val g = it.groupName.lowercase()
                g.contains("gemini") || g.contains("hydrogen")
            }
            WidgetModelFamily.CLAUDE_GPT -> groups.firstOrNull {
                val g = it.groupName.lowercase()
                g.contains("claude") || g.contains("gpt")
            }
        }
    }

    internal fun classifyQuotaWindow(
        window: QuotaWindow,
        allWindowsInGroup: List<QuotaWindow>,
        nowMs: Long = System.currentTimeMillis()
    ): QuotaWindowKind {
        val key = window.windowName.trim().lowercase()
        if (key == "5h" || key == "5_hour" || key == "5-hour" || key == "5hour" || key == "5hr" || key == "five_hour") {
            return QuotaWindowKind.FIVE_HOUR
        }
        if (key == "weekly" || key == "7d" || key == "7_day" || key == "7-day" || key == "7day" || key == "1w" || key == "week") {
            return QuotaWindowKind.WEEKLY
        }

        val combinedText = "${window.windowName} ${window.label} ${window.description}".lowercase()
        if (combinedText.contains("5-hour") || combinedText.contains("5 hour") ||
            combinedText.contains("5hr") || combinedText.contains("five hour") ||
            Regex("""\b5h\b""").containsMatchIn(combinedText)
        ) {
            return QuotaWindowKind.FIVE_HOUR
        }
        if (combinedText.contains("weekly") || combinedText.contains("7-day") ||
            combinedText.contains("7 day") || Regex("""\b(7d|1w|week)\b""").containsMatchIn(combinedText)
        ) {
            return QuotaWindowKind.WEEKLY
        }

        if (window.resetsAtEpochMs > nowMs) {
            val distinctResetTimes = allWindowsInGroup
                .map { it.resetsAtEpochMs }
                .filter { it > nowMs }
                .distinct()
                .sorted()
            if (distinctResetTimes.size >= 2) {
                return when (window.resetsAtEpochMs) {
                    distinctResetTimes.first() -> QuotaWindowKind.FIVE_HOUR
                    distinctResetTimes.last() -> QuotaWindowKind.WEEKLY
                    else -> QuotaWindowKind.UNKNOWN
                }
            }
            val remainingMs = window.resetsAtEpochMs - nowMs
            if (remainingMs > 6L * 3_600_000L) {
                return QuotaWindowKind.WEEKLY
            }
        }
        return QuotaWindowKind.UNKNOWN
    }

    fun mapQuotaGroups(
        quotaInfo: QuotaInfo,
        nowMs: Long = System.currentTimeMillis()
    ): List<WidgetQuotaGroup> = quotaInfo.groups.take(3).map { group ->
        var fiveHour: WidgetQuotaWindow? = null
        var weekly: WidgetQuotaWindow? = null
        var fallback: WidgetQuotaWindow? = null

        group.windows.forEach { w ->
            val mapped = WidgetQuotaWindow(
                label = w.label.ifBlank { w.windowName },
                remainingFraction = w.remainingFraction,
                resetsAtEpochMs = w.resetsAtEpochMs
            )
            when (classifyQuotaWindow(w, group.windows, nowMs)) {
                QuotaWindowKind.FIVE_HOUR -> {
                    if (fiveHour == null || (!fiveHour!!.hasValidQuota && mapped.hasValidQuota)) {
                        fiveHour = mapped
                    }
                }
                QuotaWindowKind.WEEKLY -> {
                    if (weekly == null || (!weekly!!.hasValidQuota && mapped.hasValidQuota)) {
                        weekly = mapped
                    }
                }
                QuotaWindowKind.UNKNOWN -> {
                    if (fallback == null || (!fallback!!.hasValidQuota && mapped.hasValidQuota)) {
                        fallback = mapped
                    }
                }
            }
        }

        val primary = fiveHour?.takeIf { it.hasValidQuota }
            ?: weekly?.takeIf { it.hasValidQuota }
            ?: fallback
            ?: group.windows.firstOrNull()?.let {
                WidgetQuotaWindow(it.label.ifBlank { it.windowName }, it.remainingFraction, it.resetsAtEpochMs)
            }

        WidgetQuotaGroup(
            groupName = group.groupName,
            remainingFraction = primary?.remainingFraction ?: -1f,
            resetsAtEpochMs = primary?.resetsAtEpochMs ?: 0L,
            fiveHour = fiveHour ?: if (weekly == null) fallback else null,
            weekly = weekly
        )
    }

    private fun countersToJson(c: DailyTokenCounters): JSONObject = JSONObject().apply {
        put("inputTokens", c.inputTokens)
        put("outputTokens", c.outputTokens)
        put("thinkingTokens", c.thinkingTokens)
        put("totalTokens", c.totalTokens)
        put("turnCount", c.turnCount)
    }

    private fun countersFromJson(obj: JSONObject?): DailyTokenCounters {
        if (obj == null) return DailyTokenCounters()
        return DailyTokenCounters(
            inputTokens = obj.optLong("inputTokens", 0L),
            outputTokens = obj.optLong("outputTokens", 0L),
            thinkingTokens = obj.optLong("thinkingTokens", 0L),
            totalTokens = obj.optLong("totalTokens", 0L),
            turnCount = obj.optInt("turnCount", 0)
        )
    }

    internal fun toJson(s: WidgetStateSnapshot): String {
        val root = JSONObject().apply {
            put("schemaVersion", s.schemaVersion)
            put("updatedAtMs", s.updatedAtMs)
            put("setupCompleted", s.setupCompleted)
            put("hasCredentials", s.hasCredentials)
            put("activeModel", s.activeModel)
            put("dailyDate", s.dailyDate)
            put("dailyGemini", countersToJson(s.dailyGemini))
            put("dailyClaude", countersToJson(s.dailyClaude))
            put("quotaRefreshedMs", s.quotaRefreshedMs)
            put("refreshState", s.refreshState.name)
            put("refreshStateUpdatedAtMs", s.refreshStateUpdatedAtMs)
            put("quotaGroups", JSONArray().apply {
                s.quotaGroups.forEach { g ->
                    put(JSONObject().apply {
                        put("groupName", g.groupName)
                        put("remainingFraction", (g.remainingFraction.takeIf { it.isFinite() } ?: -1f).toDouble())
                        put("resetsAtEpochMs", g.resetsAtEpochMs)
                        g.fiveHour?.let { put("fiveHour", windowToJson(it)) }
                        g.weekly?.let { put("weekly", windowToJson(it)) }
                    })
                }
            })
        }
        return root.toString()
    }

    private fun windowToJson(w: WidgetQuotaWindow): JSONObject = JSONObject().apply {
        put("label", w.label)
        put("remainingFraction", (w.remainingFraction.takeIf { it.isFinite() } ?: -1f).toDouble())
        put("resetsAtEpochMs", w.resetsAtEpochMs)
    }

    private fun windowFromJson(obj: JSONObject?): WidgetQuotaWindow? {
        if (obj == null) return null
        return WidgetQuotaWindow(
            label = obj.optString("label", ""),
            remainingFraction = obj.optDouble("remainingFraction", -1.0).toFloat(),
            resetsAtEpochMs = obj.optLong("resetsAtEpochMs", 0L)
        )
    }

    internal fun fromJson(raw: String): WidgetStateSnapshot {
        val obj = JSONObject(raw)
        val quotaArr = obj.optJSONArray("quotaGroups") ?: JSONArray()
        val quotaGroups = buildList(quotaArr.length()) {
            for (i in 0 until quotaArr.length()) {
                val item = quotaArr.optJSONObject(i) ?: continue
                add(
                    WidgetQuotaGroup(
                        groupName = item.optString("groupName", ""),
                        remainingFraction = item.optDouble("remainingFraction", -1.0).toFloat(),
                        resetsAtEpochMs = item.optLong("resetsAtEpochMs", 0L),
                        fiveHour = windowFromJson(item.optJSONObject("fiveHour")),
                        weekly = windowFromJson(item.optJSONObject("weekly"))
                    )
                )
            }
        }
        val refreshState = runCatching {
            WidgetRefreshState.valueOf(obj.optString("refreshState", WidgetRefreshState.IDLE.name))
        }.getOrDefault(WidgetRefreshState.IDLE)

        return WidgetStateSnapshot(
            schemaVersion = obj.optInt("schemaVersion", 4),
            updatedAtMs = obj.optLong("updatedAtMs", 0L),
            setupCompleted = obj.optBoolean("setupCompleted", false),
            hasCredentials = obj.optBoolean("hasCredentials", false),
            activeModel = obj.optString("activeModel", ""),
            dailyDate = obj.optString("dailyDate", ""),
            dailyGemini = countersFromJson(obj.optJSONObject("dailyGemini")),
            dailyClaude = countersFromJson(obj.optJSONObject("dailyClaude")),
            quotaGroups = quotaGroups,
            quotaRefreshedMs = obj.optLong("quotaRefreshedMs", 0L),
            refreshState = refreshState,
            refreshStateUpdatedAtMs = obj.optLong("refreshStateUpdatedAtMs", 0L)
        )
    }
}
