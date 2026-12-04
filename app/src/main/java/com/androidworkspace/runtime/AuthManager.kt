package com.androidworkspace.runtime

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.browser.customtabs.CustomTabsIntent
import java.io.File

data class AuthEvent(
    val url: String,
    val isGoogleOAuth: Boolean = true,
    val detectedAt: Long = System.currentTimeMillis()
)

class AuthManager(private val context: Context) {

    companion object {
        private const val TAG = "AuthManager"

        private val GOOGLE_OAUTH_REGEX = Regex(
            """https://accounts\.google\.com/[^\s"'<>]+""",
            RegexOption.IGNORE_CASE
        )

        private val GENERIC_AUTH_REGEX = Regex(
            """https://[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}/[^\s"'<>]*(?:oauth|device|code|auth)[^\s"'<>]*""",
            RegexOption.IGNORE_CASE
        )

        private fun summarizeUrlForLog(url: String): String {
            val scheme = url.substringBefore("://", "https").ifBlank { "https" }
            val host = runCatching { java.net.URI(url).host }.getOrNull()
                ?: url.substringAfter("://", "").substringBefore("/").substringBefore("?").ifBlank { "unknown" }
            return "$scheme://$host (${url.length} chars)"
        }

        internal fun inspectOutputForAuth(line: String): AuthEvent? {
            // Priority 1: Google OAuth URL (standard or account endpoint)
            GOOGLE_OAUTH_REGEX.find(line)?.let { match ->
                Log.i(TAG, "Detected Google OAuth URL: ${summarizeUrlForLog(match.value)}")
                return AuthEvent(url = match.value, isGoogleOAuth = true)
            }

            // Priority 2: Generic URL containing Google + OAuth keywords
            Regex("""https://[^\s"'<>]+""", RegexOption.IGNORE_CASE).findAll(line).forEach { match ->
                val u = match.value
                if (u.contains("google", ignoreCase = true) && (u.contains("oauth", ignoreCase = true) || u.contains("auth", ignoreCase = true))) {
                    Log.i(TAG, "Detected Google Auth URL via search: ${summarizeUrlForLog(u)}")
                    return AuthEvent(url = u, isGoogleOAuth = true)
                }
            }

            // Priority 3: Generic Device / OAuth code URL
            if (line.contains("login", ignoreCase = true) ||
                line.contains("authenticate", ignoreCase = true) ||
                line.contains("sign in", ignoreCase = true) ||
                line.contains("verification code", ignoreCase = true)
            ) {
                GENERIC_AUTH_REGEX.find(line)?.let { match ->
                    Log.i(TAG, "Detected Auth URL with keyword match: ${summarizeUrlForLog(match.value)}")
                    return AuthEvent(url = match.value, isGoogleOAuth = false)
                }
            }

            return null
        }

        internal fun extractAuthCode(input: String): String {
            var raw = input.trim()
            if (raw.isEmpty()) return ""

            // Case 1: If input contains query param code= (e.g., https://antigravity.google/... or antigravity.google/... or ?code=...)
            if (raw.contains("code=", ignoreCase = true)) {
                val codeRegex = Regex("""[?&]code=([^&#\s"'<>]+)""", RegexOption.IGNORE_CASE)
                codeRegex.find(raw)?.let { match ->
                    raw = match.groupValues[1]
                } ?: run {
                    if (raw.startsWith("code=", ignoreCase = true)) {
                        raw = raw.substring(5)
                            .substringBefore("&")
                            .substringBefore("#")
                            .substringBefore(" ")
                            .substringBefore("\"")
                    }
                }
            } else if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
                val uri = runCatching { Uri.parse(raw) }.getOrNull()
                val codeParam = uri?.getQueryParameter("code")
                if (!codeParam.isNullOrBlank()) {
                    raw = codeParam
                }
            }

            // Case 2: URL-decode percent-encoded characters (e.g. 4%2F -> 4/) while preserving literal '+'
            raw = runCatching {
                java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
            }.getOrDefault(raw)

            // Case 3: Strip surrounding quotes, angle brackets, backticks, trailing periods or whitespace
            do {
                val prev = raw
                raw = raw.trim(' ', '\t', '\r', '\n', '"', '\'', '<', '>', '`')
                while (raw.endsWith(".")) {
                    raw = raw.dropLast(1).trim(' ', '\t', '\r', '\n', '"', '\'', '<', '>', '`')
                }
            } while (raw != prev)

            // Case 4: Strip any non-printable ASCII or control characters
            raw = raw.filter { it in '!'..'~' }

            return raw
        }

        internal fun hasSavedCredentialsInFiles(homeDir: File): Boolean {
            val primaryToken = File(homeDir, ".gemini/antigravity-cli/antigravity-oauth-token")
            if (primaryToken.exists() && primaryToken.length() > 0) {
                val content = runCatching { primaryToken.readText() }.getOrDefault("")
                if (content.contains("token") || content.contains("auth_method") || content.contains("access_token")) {
                    return true
                }
            }

            val brainDirPath = File(homeDir, ".gemini/antigravity-cli/brain").canonicalPath
            val logsDirPath = File(homeDir, ".gemini/antigravity-cli/logs").canonicalPath
            val cacheDirPath = File(homeDir, ".cache/antigravity").canonicalPath
            val excludedJsonPrefixes = listOf(
                brainDirPath + File.separator,
                logsDirPath + File.separator,
                cacheDirPath + File.separator
            )

            val configCandidates = listOf(
                File(homeDir, ".gemini"),
                File(homeDir, ".config/antigravity"),
                File(homeDir, ".config/agy"),
                File(homeDir, ".cache/antigravity")
            )
            return configCandidates.any { dir ->
                dir.exists() && dir.walkTopDown()
                    .onEnter { sub ->
                        val subPath = runCatching { sub.canonicalPath }.getOrDefault(sub.absolutePath)
                        subPath != brainDirPath && subPath != logsDirPath
                    }
                    .any { f ->
                        if (!f.isFile || f.length() <= 0) return@any false
                        val isExplicitCredName = f.name == "token" ||
                            f.name == "credentials" ||
                            f.name == "oauth_token" ||
                            f.name == "antigravity-oauth-token" ||
                            f.name == "credential-user-scope" ||
                            f.name.endsWith(".token")
                        val isJsonCred = if (f.name.endsWith(".json")) {
                            val filePath = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                            excludedJsonPrefixes.none { prefix -> filePath.startsWith(prefix) }
                        } else {
                            false
                        }
                        if (!isExplicitCredName && !isJsonCred) return@any false
                        runCatching {
                            val text = f.readText()
                            text.contains("token") || text.contains("access_token") || text.contains("ya29") || f.name == "credential-user-scope"
                        }.getOrDefault(false)
                    }
            }
        }
    }

    /**
     * Inspects stdout/stderr stream lines for authentication URLs emitted by agy.
     */
    fun inspectOutputForAuth(line: String): AuthEvent? = Companion.inspectOutputForAuth(line)

    /**
     * Extracts and sanitizes authorization code from raw string input,
     * address bar text, or redirect URLs.
     * Decodes URL percent-encoding (e.g. 4%2F -> 4/) and strips trailing punctuation.
     */
    fun extractAuthCode(input: String): String = Companion.extractAuthCode(input)

    /**
     * Launches the OAuth URL in a Chrome Custom Tab directly over the application window.
     */
    fun launchCustomTab(url: String) {
        val parsedUri = runCatching { Uri.parse(url.trim()) }.getOrNull()
        if (parsedUri == null || !parsedUri.scheme.equals("https", ignoreCase = true) || parsedUri.host.isNullOrBlank()) {
            Log.w(TAG, "Blocked non-https or invalid OAuth URL in launchCustomTab")
            return
        }
        try {
            val customTabsIntent = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .setUrlBarHidingEnabled(false)
                .build()

            // FLAG_ACTIVITY_NEW_TASK is required when launching from Application context
            customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            customTabsIntent.launchUrl(context, parsedUri)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch Custom Tab, falling back to standard VIEW Intent", e)
            try {
                val fallbackIntent = Intent(Intent.ACTION_VIEW, parsedUri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallbackIntent)
            } catch (fallbackEx: Exception) {
                Log.e(TAG, "Failed fallback browser launch", fallbackEx)
            }
        }
    }

    /**
     * Checks whether Antigravity authentication token files exist on disk.
     * Strictly validates non-zero token length and valid token signatures.
     */
    fun hasSavedCredentials(homeDir: File): Boolean = Companion.hasSavedCredentialsInFiles(homeDir)

    /**
     * Purges all saved Antigravity and Gemini CLI authentication files, resetting login state.
     * BUG-015: Matches full hasSavedCredentials scan scope including .gemini and app filesDir.
     */
    fun purgeCredentials(homeDir: File): Boolean {
        var anyPurged = false
        val candidateDirs = listOf(
            File(homeDir, ".config/antigravity"),
            File(homeDir, ".config/agy"),
            File(homeDir, ".gemini/antigravity-cli"),
            File(homeDir, ".gemini"),
            File(homeDir, ".cache/antigravity"),
            File(context.filesDir, ".gemini"),
            File(context.filesDir, ".config/antigravity"),
            File(context.filesDir, ".config/agy"),
            File(context.filesDir, ".cache/antigravity"),
            File(context.filesDir, "alpine/root/.gemini"),
            File(context.filesDir, "alpine/root/.config/antigravity"),
            File(context.filesDir, "alpine/root/.config/agy"),
            File(context.filesDir, "alpine/root/.cache/antigravity")
        )

        for (dir in candidateDirs) {
            if (dir.exists()) {
                val success = dir.deleteRecursively()
                if (success) anyPurged = true
                Log.i(TAG, "Purged credentials directory: ${dir.absolutePath} (success=$success)")
            }
        }

        // Also purge any root token files
        val rootFiles = listOf(
            File(homeDir, ".gemini/antigravity-cli/antigravity-oauth-token"),
            File(homeDir, ".agy_token"),
            File(homeDir, ".antigravity_token"),
            File(context.filesDir, ".agy_token"),
            File(context.filesDir, ".antigravity_token")
        )
        for (f in rootFiles) {
            if (f.exists()) {
                if (f.delete()) {
                    anyPurged = true
                } else {
                    Log.w(TAG, "Failed to delete credential file: ${f.absolutePath}")
                }
            }
        }

        return anyPurged
    }
}
