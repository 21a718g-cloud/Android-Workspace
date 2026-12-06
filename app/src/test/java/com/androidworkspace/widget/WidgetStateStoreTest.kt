package com.androidworkspace.widget

import com.androidworkspace.model.TokenUsage
import com.androidworkspace.runtime.QuotaGroup
import com.androidworkspace.runtime.QuotaInfo
import com.androidworkspace.runtime.QuotaWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetStateStoreTest {

    @Test
    fun `accumulateDailyTurn tracks Gemini and Claude separately and rolls over at midnight`() {
        val initial = WidgetStateSnapshot(dailyDate = "2026-12-06")
        val gemTurn = TokenUsage(inputTokens = 1000, outputTokens = 500, thinkingTokens = 200, totalTokens = 1700)
        val claudeTurn = TokenUsage(inputTokens = 300, outputTokens = 200, thinkingTokens = 100, totalTokens = 600)

        val afterGem = WidgetStateStore.accumulateDailyTurn(initial, gemTurn, "gemini-4-hydrogen-medium", today = "2026-12-06")
        val afterBoth = WidgetStateStore.accumulateDailyTurn(afterGem, claudeTurn, "claude-3.7-sonnet", today = "2026-12-06")

        assertEquals(1700L, afterBoth.dailyGemini.totalTokens)
        assertEquals(1, afterBoth.dailyGemini.turnCount)
        assertEquals(600L, afterBoth.dailyClaude.totalTokens)
        assertEquals(1, afterBoth.dailyClaude.turnCount)

        // Midnight rollover resets both families
        val nextDay = WidgetStateStore.accumulateDailyTurn(afterBoth, claudeTurn, "claude-3.7-sonnet", today = "2026-12-07")
        assertEquals("2026-12-07", nextDay.dailyDate)
        assertEquals(0L, nextDay.dailyGemini.totalTokens)
        assertEquals(600L, nextDay.dailyClaude.totalTokens)
        assertEquals(1, nextDay.dailyClaude.turnCount)
    }

    @Test
    fun `mapQuotaGroups classifies both 5h and weekly windows accurately`() {
        val now = 1_700_000_000_000L
        val quotaInfo = QuotaInfo(
            groups = listOf(
                QuotaGroup(
                    groupName = "Gemini Models",
                    windows = listOf(
                        QuotaWindow(windowName = "weekly", label = "Weekly", remainingFraction = 0.64f, resetsAtEpochMs = now + 86_400_000L),
                        QuotaWindow(windowName = "5h", label = "5-hour", remainingFraction = 0.82f, resetsAtEpochMs = now + 3_600_000L)
                    )
                ),
                QuotaGroup(
                    groupName = "Claude and GPT models",
                    windows = listOf(
                        QuotaWindow(windowName = "claude-weekly", label = "7-day limit", remainingFraction = 0.50f, resetsAtEpochMs = now + 172_800_000L)
                    )
                )
            ),
            lastRefreshedMs = now
        )

        val mapped = WidgetStateStore.mapQuotaGroups(quotaInfo, nowMs = now)
        assertEquals(2, mapped.size)

        val gemini = WidgetStateStore.selectQuotaGroupForFamily(mapped, WidgetModelFamily.GEMINI)
        assertNotNull(gemini?.fiveHour)
        assertNotNull(gemini?.weekly)
        assertEquals(82, gemini?.fiveHour?.remainingPercentInt)
        assertEquals(64, gemini?.weekly?.remainingPercentInt)

        val claude = WidgetStateStore.selectQuotaGroupForFamily(mapped, WidgetModelFamily.CLAUDE_GPT)
        assertNull(claude?.fiveHour)
        assertNotNull(claude?.weekly)
        assertEquals(50, claude?.weekly?.remainingPercentInt)
        assertTrue(claude?.hasValidQuota == true)
    }

    @Test
    fun `reconcileStaleRefreshState resets expired SYNCING and SYNCED states`() {
        val now = 100_000L
        val staleSyncing = WidgetStateSnapshot(
            refreshState = WidgetRefreshState.SYNCING,
            refreshStateUpdatedAtMs = now - 50_000L
        )
        assertEquals(WidgetRefreshState.IDLE, WidgetStateStore.reconcileStaleRefreshState(staleSyncing, now).refreshState)

        val freshSynced = WidgetStateSnapshot(
            refreshState = WidgetRefreshState.SYNCED,
            refreshStateUpdatedAtMs = now - 2_000L
        )
        assertEquals(WidgetRefreshState.SYNCED, WidgetStateStore.reconcileStaleRefreshState(freshSynced, now).refreshState)

        val staleSynced = WidgetStateSnapshot(
            refreshState = WidgetRefreshState.SYNCED,
            refreshStateUpdatedAtMs = now - 8_000L
        )
        assertEquals(WidgetRefreshState.IDLE, WidgetStateStore.reconcileStaleRefreshState(staleSynced, now).refreshState)
    }

    @Test
    fun `json roundtrip preserves Gemini and Claude daily counters and quota groups`() {
        val original = WidgetStateSnapshot(
            schemaVersion = 4,
            updatedAtMs = 9999L,
            setupCompleted = true,
            hasCredentials = true,
            activeModel = "gemini-4-hydrogen-medium",
            dailyDate = "2026-12-06",
            dailyGemini = DailyTokenCounters(12000L, 4400L, 2000L, 18400L, 5),
            dailyClaude = DailyTokenCounters(6000L, 2200L, 1000L, 9200L, 3),
            quotaGroups = listOf(
                WidgetQuotaGroup(
                    groupName = "Gemini Models",
                    remainingFraction = 0.85f,
                    resetsAtEpochMs = 50000L,
                    fiveHour = WidgetQuotaWindow("5h", 0.85f, 50000L),
                    weekly = WidgetQuotaWindow("Weekly", 0.64f, 250000L)
                )
            ),
            quotaRefreshedMs = 8888L,
            refreshState = WidgetRefreshState.SYNCED,
            refreshStateUpdatedAtMs = 9900L
        )

        val decoded = WidgetStateStore.fromJson(WidgetStateStore.toJson(original))
        assertEquals(original, decoded)
    }

    @Test
    fun `formatCompactCount avoids 1000k rollover and handles negative values`() {
        assertEquals("0", formatCompactCount(-10L))
        assertEquals("999", formatCompactCount(999L))
        assertEquals("1.0k", formatCompactCount(1_000L))
        assertEquals("1.0M", formatCompactCount(999_999L))
        assertEquals("1.0B", formatCompactCount(999_999_999L))
    }

    @Test
    fun `toJson sanitizes non-finite remainingFraction and clock rollback resets SYNCING`() {
        val nonFinite = WidgetStateSnapshot(
            quotaGroups = listOf(
                WidgetQuotaGroup(
                    groupName = "Gemini Models",
                    remainingFraction = Float.NaN,
                    fiveHour = WidgetQuotaWindow("5h", Float.POSITIVE_INFINITY, 1000L)
                )
            )
        )
        val decoded = WidgetStateStore.fromJson(WidgetStateStore.toJson(nonFinite))
        assertEquals(-1f, decoded.quotaGroups.first().remainingFraction)
        assertEquals(-1f, decoded.quotaGroups.first().fiveHour?.remainingFraction)

        val futureTimestamp = WidgetStateSnapshot(
            refreshState = WidgetRefreshState.SYNCING,
            refreshStateUpdatedAtMs = 200_000L
        )
        assertEquals(
            WidgetRefreshState.IDLE,
            WidgetStateStore.reconcileStaleRefreshState(futureTimestamp, nowMs = 100_000L).refreshState
        )
    }
}
