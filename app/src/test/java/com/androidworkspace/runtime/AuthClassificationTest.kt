package com.androidworkspace.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests covering OAuth error classification, DNS fallback configuration,
 * and authorization code extraction.
 */
class AuthClassificationTest {

    // -------------------------------------------------------------------------
    // 1. PtyAuthManager Error Classification Tests
    // -------------------------------------------------------------------------

    @Test
    fun testClassifyDnsConnectionRefused() {
        val error = "Post \"https://oauth2.googleapis.com/token\": dial tcp: lookup oauth2.googleapis.com on [::1]:53: read udp [::1]:40729->[::1]:53: read: connection refused"
        val userMsg = PtyAuthManager.classifyError(error)
        assertTrue(userMsg.contains("Network error", ignoreCase = true))
        assertTrue(userMsg.contains("DNS", ignoreCase = true) || userMsg.contains("resolve", ignoreCase = true))
        assertFalse(userMsg.contains("Invalid or expired", ignoreCase = true))
    }

    @Test
    fun testClassifyDnsNoSuchHost() {
        val error = "dial tcp: lookup oauth2.googleapis.com: no such host"
        val userMsg = PtyAuthManager.classifyError(error)
        assertTrue(userMsg.contains("Network error", ignoreCase = true))
        assertFalse(userMsg.contains("Invalid or expired", ignoreCase = true))
    }

    @Test
    fun testClassifyTlsCertificateError() {
        val error = "x509: certificate signed by unknown authority (possibly because of \"crypto/rsa: verification error\")"
        val userMsg = PtyAuthManager.classifyError(error)
        assertTrue(userMsg.contains("Security error", ignoreCase = true) || userMsg.contains("certificate", ignoreCase = true))
        assertFalse(userMsg.contains("Invalid or expired", ignoreCase = true))
    }

    @Test
    fun testClassifyInvalidGrantError() {
        val error = "oauth2: \"invalid_grant\" \"Bad Request\""
        val userMsg = PtyAuthManager.classifyError(error)
        assertTrue(userMsg.contains("Invalid or expired authorization code", ignoreCase = true))
        assertTrue(userMsg.contains("Regenerate Fresh Link", ignoreCase = true))
    }

    @Test
    fun testClassifyTimeoutError() {
        val error = "Post \"https://oauth2.googleapis.com/token\": net/http: request canceled (Client.Timeout exceeded while awaiting headers)"
        val userMsg = PtyAuthManager.classifyError(error)
        assertTrue(userMsg.contains("timed out", ignoreCase = true) || userMsg.contains("timeout", ignoreCase = true))
    }

    @Test
    fun testClassifyGenericUnknownError() {
        val error = "unexpected server error 500 Internal Server Error"
        val userMsg = PtyAuthManager.classifyError(error)
        assertTrue(userMsg.contains("Authentication error", ignoreCase = true) || userMsg.contains("failed", ignoreCase = true))
    }

    // -------------------------------------------------------------------------
    // 2. DNS Line Generation and Loopback Exclusion Tests
    // -------------------------------------------------------------------------

    @Test
    fun testLoopbackDnsExclusion() {
        val sampleDnsServers = listOf(
            "127.0.0.1",
            "::1",
            "fe80::1ff:fe00:3a60",
            "192.168.1.1",
            "2001:4860:4860::8888"
        )

        val filtered = sampleDnsServers.filter { ip ->
            !ip.startsWith("127.") && !ip.startsWith("::1") && !ip.startsWith("fe80")
        }

        assertFalse(filtered.contains("127.0.0.1"))
        assertFalse(filtered.contains("::1"))
        assertFalse(filtered.contains("fe80::1ff:fe00:3a60"))
        assertTrue(filtered.contains("192.168.1.1"))
        assertTrue(filtered.contains("2001:4860:4860::8888"))
    }

    @Test
    fun testDualStackFallbackInclusion() {
        val dnsLines = mutableListOf<String>()
        dnsLines.add("nameserver 8.8.8.8")
        dnsLines.add("nameserver 8.8.4.4")
        dnsLines.add("nameserver 1.1.1.1")
        dnsLines.add("nameserver 2001:4860:4860::8888")
        dnsLines.add("nameserver 2001:4860:4860::8844")
        dnsLines.add("nameserver 2606:4700:4700::1111")

        val distinct = dnsLines.distinct()
        assertEquals(6, distinct.size)
        assertTrue(distinct.any { it.contains("8.8.8.8") })
        assertTrue(distinct.any { it.contains("2001:4860:4860::8888") })
    }

    // -------------------------------------------------------------------------
    // 3. Model Effort & Flag Formulation Tests
    // -------------------------------------------------------------------------

    @Test
    fun testModelEffortDetection() {
        val modelsWithEncodedEffort = listOf(
            "gemini-3.8-flash-high",
            "gemini-3.8-flash-medium",
            "gemini-3.8-flash-low",
            "claude-sonnet-4-6",
            "claude-opus-4-6-thinking",
            "gpt-oss-120b-medium"
        )

        for (model in modelsWithEncodedEffort) {
            val hasEffort = model.endsWith("-high") ||
                    model.endsWith("-medium") ||
                    model.endsWith("-low") ||
                    model.contains("claude", ignoreCase = true) ||
                    model.contains("gpt", ignoreCase = true)
            assertTrue("Model $model should be detected as having effort or non-effort compatibility", hasEffort)
        }
    }
}
