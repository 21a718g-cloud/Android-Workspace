package com.androidworkspace.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Pure JVM unit tests for AuthManager and PtyAuthManager internal helpers:
 * - AuthManager.extractAuthCode (+ preservation, %2F decoding, URL/raw code cases)
 * - AuthManager.inspectOutputForAuth (Google OAuth, generic auth, keyword gating)
 * - AuthManager.hasSavedCredentialsInFiles (credential discovery across candidate paths)
 * - PtyAuthManager.extractCompleteOAuthUrl / isCompleteOAuthUrl (OSC 8 & wrapped URL reassembly)
 */
class AuthManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // -------------------------------------------------------------------------
    // 1. AuthManager.extractAuthCode Tests
    // -------------------------------------------------------------------------

    @Test
    fun testExtractAuthCode_preservesPlusAndDecodesPercentEncoding() {
        val rawWithPlusAndSlash = "4%2F0AanRRrt+abc%2Bdef%2Fxyz"
        assertEquals("4/0AanRRrt+abc+def/xyz", AuthManager.extractAuthCode(rawWithPlusAndSlash))
    }

    @Test
    fun testExtractAuthCode_fromFullRedirectUrl() {
        val redirectUrl = "https://antigravity.google/auth/callback?state=xyz123&code=4%2F0AcvDMr+SampleCode%2F123&scope=openid"
        assertEquals("4/0AcvDMr+SampleCode/123", AuthManager.extractAuthCode(redirectUrl))
    }

    @Test
    fun testExtractAuthCode_fromBareCodeQueryParamAndStripsPunctuation() {
        val bareQuery = "code=4%2F0Test+CodeValue&prompt=consent"
        assertEquals("4/0Test+CodeValue", AuthManager.extractAuthCode(bareQuery))

        val quotedWithTrailingPeriods = "  \"`4%2F0Raw+Code.`\".. "
        assertEquals("4/0Raw+Code", AuthManager.extractAuthCode(quotedWithTrailingPeriods))
    }

    @Test
    fun testExtractAuthCode_emptyOrBlankReturnsEmpty() {
        assertEquals("", AuthManager.extractAuthCode(""))
        assertEquals("", AuthManager.extractAuthCode("   \t\n  "))
    }

    // -------------------------------------------------------------------------
    // 2. AuthManager.inspectOutputForAuth Tests
    // -------------------------------------------------------------------------

    @Test
    fun testInspectOutputForAuth_detectsGoogleOAuthUrl() {
        val line = "Open this URL in your browser: https://accounts.google.com/o/oauth2/auth?client_id=123.apps.googleusercontent.com&state=abc"
        val event = AuthManager.inspectOutputForAuth(line)
        assertNotNull(event)
        assertTrue(event!!.isGoogleOAuth)
        assertTrue(event.url.startsWith("https://accounts.google.com/o/oauth2/auth"))
    }

    @Test
    fun testInspectOutputForAuth_detectsGenericAuthOnlyWithLoginKeywords() {
        val noKeywordLine = "Fetching metadata from https://example.com/oauth/token"
        assertNull(AuthManager.inspectOutputForAuth(noKeywordLine))

        val withKeywordLine = "Please sign in at https://example.com/oauth/device?code=ABCD-1234"
        val event = AuthManager.inspectOutputForAuth(withKeywordLine)
        assertNotNull(event)
        assertFalse(event!!.isGoogleOAuth)
        assertEquals("https://example.com/oauth/device?code=ABCD-1234", event.url)
    }

    // -------------------------------------------------------------------------
    // 3. AuthManager.hasSavedCredentialsInFiles Tests
    // -------------------------------------------------------------------------

    @Test
    fun testHasSavedCredentialsInFiles_emptyHomeReturnsFalse() {
        val homeDir = tempFolder.newFolder("empty_home")
        assertFalse(AuthManager.hasSavedCredentialsInFiles(homeDir))
    }

    @Test
    fun testHasSavedCredentialsInFiles_detectsPrimaryOAuthToken() {
        val homeDir = tempFolder.newFolder("primary_token_home")
        val tokenFile = File(homeDir, ".gemini/antigravity-cli/antigravity-oauth-token")
        tokenFile.parentFile?.mkdirs()
        tokenFile.writeText("""{"access_token":"ya29.test_token","auth_method":"oauth"}""")

        assertTrue(AuthManager.hasSavedCredentialsInFiles(homeDir))
    }

    @Test
    fun testHasSavedCredentialsInFiles_detectsCandidateJsonOrUserScope() {
        val homeDir = tempFolder.newFolder("candidate_home")
        val configFile = File(homeDir, ".config/agy/creds.json")
        configFile.parentFile?.mkdirs()
        configFile.writeText("""{"token":"secret-value"}""")

        assertTrue(AuthManager.hasSavedCredentialsInFiles(homeDir))
    }

    // -------------------------------------------------------------------------
    // 4. PtyAuthManager OAuth URL Extraction & Completeness Tests
    // -------------------------------------------------------------------------

    @Test
    fun testIsCompleteOAuthUrl_validatesRequiredQueryParameters() {
        val validUrl = "https://accounts.google.com/o/oauth2/auth" +
            "?client_id=999999.apps.googleusercontent.com" +
            "&redirect_uri=http://localhost:8080/callback" +
            "&code_challenge=xyzChallenge" +
            "&state=state_token_123"
        assertTrue(PtyAuthManager.isCompleteOAuthUrl(validUrl))

        val missingState = "https://accounts.google.com/o/oauth2/auth" +
            "?client_id=999999.apps.googleusercontent.com" +
            "&redirect_uri=http://localhost:8080/callback" +
            "&code_challenge=xyzChallenge"
        assertFalse(PtyAuthManager.isCompleteOAuthUrl(missingState))

        val wrongHost = "https://example.com/o/oauth2/auth?client_id=1.apps.googleusercontent.com&code_challenge=a&redirect_uri=b&state=c"
        assertFalse(PtyAuthManager.isCompleteOAuthUrl(wrongHost))
    }

    @Test
    fun testExtractCompleteOAuthUrl_reassemblesWrappedTerminalOutput() {
        val wrappedTerminalText = "\u001B[36mPlease visit:\u001B[0m\n" +
            "https://accounts.google.com/o/oauth2/auth?client_id=12345.apps.googl\n" +
            "eusercontent.com&redirect_uri=http%3A%2F%2Flocalhost%3A8085&code_chall\n" +
            "enge=abcDEF123&state=my_state_99\n" +
            "Waiting for code..."

        val extracted = PtyAuthManager.extractCompleteOAuthUrl(wrappedTerminalText)
        assertNotNull(extracted)
        assertTrue(PtyAuthManager.isCompleteOAuthUrl(extracted!!))
        assertTrue(extracted.contains("client_id=12345.apps.googleusercontent.com"))
        assertTrue(extracted.contains("state=my_state_99"))
    }

    @Test
    fun testExtractCompleteOAuthUrl_extractsOsc8Hyperlink() {
        val fullUrl = "https://accounts.google.com/o/oauth2/auth?client_id=777.apps.googleusercontent.com&code_challenge=ch1&redirect_uri=http://localhost&state=st1"
        val osc8Text = "\u001B]8;id=auth;$fullUrl\u0007Click here to login\u001B]8;;\u0007"

        val extracted = PtyAuthManager.extractCompleteOAuthUrl(osc8Text)
        assertEquals(fullUrl, extracted)
    }
}
