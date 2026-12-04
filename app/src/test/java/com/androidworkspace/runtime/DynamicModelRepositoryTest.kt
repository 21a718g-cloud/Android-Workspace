package com.androidworkspace.runtime

import com.androidworkspace.model.ModelOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicModelRepositoryTest {

    @Test
    fun `parseModelsOutput ignores spinner noise and parses tab-separated models`() {
        val sampleStdout = buildString {
            append("\r⠋ Fetching available models...")
            append("\r⠙ Fetching available models...\n")
            append("Fetching available models...\n")
            append("gemini-4-hydrogen-high\tGemini 4 Hydrogen (High)\n")
            append("gemini-4-hydrogen-xhigh\tGemini 4 Hydrogen (XHigh)\n")
            append("claude-sonnet-4-6\tClaude Sonnet 4.6 (Thinking)\n")
            append("legacy-model\tLegacy Model\tDeprecated\tunavailable\n")
        }

        val parsed = DynamicModelRepository.parseModelsOutput(sampleStdout)
        assertEquals(4, parsed.size)
        assertEquals("gemini-4-hydrogen-high", parsed[0].id)
        assertEquals("Gemini 4 Hydrogen (High)", parsed[0].displayName)
        assertEquals("gemini-4-hydrogen-xhigh", parsed[1].id)
        assertEquals("claude-sonnet-4-6", parsed[2].id)
        assertEquals("disabled", parsed[3].defaultEffort)
        assertFalse(parsed.any { it.id.equals("Fetching", ignoreCase = true) })
    }

    @Test
    fun `supportsEffortFlag disables flag for preset-suffixed, claude, and gpt models`() {
        assertFalse(DynamicModelRepository.supportsEffortFlag("gemini-4-hydrogen-high"))
        assertFalse(DynamicModelRepository.supportsEffortFlag("gemini-4-hydrogen-xhigh"))
        assertFalse(DynamicModelRepository.supportsEffortFlag("gemini-3.8-flash-medium"))
        assertFalse(DynamicModelRepository.supportsEffortFlag("gemini-3.8-flash-low"))
        assertFalse(DynamicModelRepository.supportsEffortFlag("claude-sonnet-4-6"))
        assertFalse(DynamicModelRepository.supportsEffortFlag("gpt-oss-120b-medium"))
        assertTrue(DynamicModelRepository.supportsEffortFlag("gemini-3.8-pro"))
    }

    @Test
    fun `parseQuotaOutput parses live agy usage json schema`() {
        val sampleJson = """
            {
              "conversation_id": "",
              "status": "SUCCESS",
              "command": {
                "name": "usage",
                "data": {
                  "groups": [
                    {
                      "name": "Gemini Models",
                      "description": "Models within this group: Gemini 4 Hydrogen, Gemini 3.8 Flash",
                      "buckets": [
                        {
                          "id": "gemini-weekly",
                          "name": "Weekly Limit Remaining",
                          "description": "You have used some of your weekly limit.",
                          "window": "weekly",
                          "remaining_fraction": 0.7260199785232544,
                          "reset_time": "2026-12-02T13:37:06Z"
                        }
                      ]
                    },
                    {
                      "name": "Claude and GPT models",
                      "buckets": [
                        {
                          "id": "3p-weekly",
                          "name": "Weekly Limit Remaining",
                          "window": "weekly",
                          "remaining_fraction": 0.1581529974937439,
                          "reset_time": "2026-11-30T17:11:38Z"
                        }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val quota = DynamicModelRepository.parseQuotaOutput(sampleJson, nowMs = 1_700_000_000_000L)
        assertNotNull(quota)
        assertEquals(2, quota!!.groups.size)
        assertEquals("Gemini Models", quota.groups[0].groupName)
        assertEquals(1, quota.groups[0].windows.size)

        val geminiWeekly = quota.groups[0].windows[0]
        assertEquals("weekly", geminiWeekly.windowName)
        assertEquals("Weekly Limit Remaining", geminiWeekly.label)
        assertEquals(0.72602f, geminiWeekly.remainingFraction, 0.001f)
        assertEquals(27.398f, geminiWeekly.usagePercent, 0.05f)
        assertTrue(geminiWeekly.resetsAtEpochMs > 0L)
        assertFalse(geminiWeekly.isExhausted)
    }

    @Test
    fun `resolveFallbackModelIfStale replaces legacy gemini-3_8 model with live available model`() {
        val liveAvailable = listOf(
            ModelOption("gemini-4-hydrogen-low", "Gemini 4 Hydrogen (Low)", "Low"),
            ModelOption("gemini-4-hydrogen-high", "Gemini 4 Hydrogen (High)", "High"),
            ModelOption("gemini-4-hydrogen-xhigh", "Gemini 4 Hydrogen (XHigh)", "XHigh")
        )

        assertEquals(
            "gemini-4-hydrogen-high",
            DynamicModelRepository.resolveFallbackModelIfStale("gemini-3.8-flash-high", liveAvailable)
        )
        assertNull(
            DynamicModelRepository.resolveFallbackModelIfStale("gemini-4-hydrogen-xhigh", liveAvailable)
        )
        assertNull(
            DynamicModelRepository.resolveFallbackModelIfStale("my-custom-model", liveAvailable)
        )
    }

    @Test
    fun `resolveFallbackModelIfStale replaces unavailable model when available list is non-empty`() {
        val liveAvailable = listOf(
            ModelOption("gemini-4-hydrogen-medium", "Gemini 4 Hydrogen (Medium)", "Medium"),
            ModelOption("gemini-4-hydrogen-high", "Gemini 4 Hydrogen (High)", "High")
        )
        val liveUnavailable = listOf(
            ModelOption("deprecated-custom", "Deprecated Custom", "Disabled", defaultEffort = "disabled")
        )

        assertEquals(
            "gemini-4-hydrogen-high",
            DynamicModelRepository.resolveFallbackModelIfStale("deprecated-custom", liveAvailable, liveUnavailable)
        )
    }
}
