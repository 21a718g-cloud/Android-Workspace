package com.androidworkspace.service

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.PersistableBundle
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class LogLevel {
    DEBUG, INFO, WARN, ERROR
}

data class LogEntry(
    val id: Long,
    val timestamp: String,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val details: String? = null
)

/**
 * High-performance, centralized in-memory and disk logger for Chat UI,
 * engine processes, stream-json protocol events, image parsing, and settings.
 */
class ChatLogger private constructor(private val context: Context) {

    companion object {
        private const val TAG = "ChatLogger"
        private const val MAX_LOG_ENTRIES = 2000
        private const val MAX_LOG_FILE_SIZE = 5 * 1024 * 1024L // 5 MB size cap
        private const val SHARED_EXPORT_MAX_AGE_MS = 3_600_000L // 1 hour
        const val MAX_ROTATED_FILES = 5

        /**
         * Sanitizes credentials, OAuth tokens, API keys, and secret parameters from logs (BUG-007, ULT-020).
         */
        fun sanitizeLogText(text: String): String {
            var s = text
            s = s.replace(Regex("""code=[a-zA-Z0-9_\-\.\/]+""", RegexOption.IGNORE_CASE), "code=[REDACTED]")
            s = s.replace(Regex("""Bearer\s+[a-zA-Z0-9_\-\.+\/=]+""", RegexOption.IGNORE_CASE), "Bearer [REDACTED]")
            s = s.replace(Regex("""ya29\.[a-zA-Z0-9_\-\.]+"""), "ya29.[REDACTED]")
            s = s.replace(Regex("""(?<![:\w])1//[a-zA-Z0-9_\-\.]{4,}"""), "1//[REDACTED]")
            s = s.replace(Regex("""\bAIza[0-9A-Za-z_\-]{6,}"""), "AIza[REDACTED]")
            s = s.replace(Regex("""\bsk-[a-zA-Z0-9_\-]{6,}"""), "sk-[REDACTED]")
            s = s.replace(Regex("""\bghp_[a-zA-Z0-9_]{6,}"""), "ghp_[REDACTED]")
            s = s.replace(Regex("""client_secret=[a-zA-Z0-9_\-]+""", RegexOption.IGNORE_CASE), "client_secret=[REDACTED]")
            s = s.replace(
                Regex("""(\\"(?:access_token|refresh_token|id_token|api_key|client_secret)\\"\s*:\s*\\")[^"\\]*(\\")""", RegexOption.IGNORE_CASE),
                "$1[REDACTED]$2"
            )
            s = s.replace(
                Regex("""("(?:access_token|refresh_token|id_token|api_key|client_secret)"\s*:\s*")[^"]*(")""", RegexOption.IGNORE_CASE),
                "$1[REDACTED]$2"
            )
            return s
        }

        @Volatile
        private var INSTANCE: ChatLogger? = null

        fun getInstance(context: Context): ChatLogger {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: ChatLogger(context.applicationContext).also { INSTANCE = it }
            }
        }

        fun formatEntry(entry: LogEntry): String {
            val base = "[${entry.timestamp}] [${entry.level}] [${entry.tag}] ${entry.message}"
            return if (!entry.details.isNullOrBlank()) "$base\n  ↳ DETAILS: ${entry.details}\n" else base
        }

        fun rotateLogs(logFile: File, maxRotatedFiles: Int = MAX_ROTATED_FILES) {
            if (!logFile.exists()) return
            val parent = logFile.parentFile ?: return
            val oldest = File(parent, "${logFile.name}.$maxRotatedFiles")
            if (oldest.exists()) {
                oldest.delete()
            }
            for (i in (maxRotatedFiles - 1) downTo 1) {
                val src = File(parent, "${logFile.name}.$i")
                if (src.exists()) {
                    val dst = File(parent, "${logFile.name}.${i + 1}")
                    src.renameTo(dst)
                }
            }
            val firstBackup = File(parent, "${logFile.name}.1")
            logFile.renameTo(firstBackup)
        }

        internal fun appendWithFifoCap(
            existing: List<LogEntry>,
            entry: LogEntry,
            maxEntries: Int = MAX_LOG_ENTRIES
        ): List<LogEntry> {
            if (maxEntries <= 0) return emptyList()
            val updated = ArrayList<LogEntry>(minOf(existing.size + 1, maxEntries))
            val startIndex = if (existing.size >= maxEntries) existing.size - maxEntries + 1 else 0
            for (i in startIndex until existing.size) {
                updated.add(existing[i])
            }
            updated.add(entry)
            return updated
        }
    }

    private val idCounter = AtomicLong(1)
    // BUG-016: Immutable, thread-safe DateTimeFormatter replacing non-thread-safe SimpleDateFormat
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US).withZone(ZoneId.systemDefault())
    private val exportDateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US).withZone(ZoneId.systemDefault())
    private val fileTimestampFormat = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US).withZone(ZoneId.systemDefault())

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    // BUG-016: Use SupervisorJob to prevent child coroutine failures from killing entire logging scope
    private val logScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val fileMutex = Mutex()
    private val logFile: File = File(context.filesDir, "logs/chat_processing.log").apply {
        parentFile?.mkdirs()
    }

    init {
        logScope.launch {
            fileMutex.withLock {
                rotateLogsIfNeededLocked()
            }
            cleanupStaleSharedFiles()
        }
        log(LogLevel.INFO, "LOGGER", "ChatLogger initialized. Ready to record engine & UI lifecycle.")
    }

    private fun cleanupStaleSharedFiles(sharedDir: File = File(context.cacheDir, "shared")) {
        try {
            if (!sharedDir.exists()) return
            val cutoff = System.currentTimeMillis() - SHARED_EXPORT_MAX_AGE_MS
            sharedDir.listFiles()?.forEach { entry ->
                if (entry.lastModified() < cutoff) {
                    entry.deleteRecursively()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed cleaning stale shared log files: ${e.message}")
        }
    }

    private fun rotateLogsIfNeededLocked() {
        if (!logFile.exists() || logFile.length() < MAX_LOG_FILE_SIZE) return
        try {
            rotateLogs(logFile, MAX_ROTATED_FILES)
        } catch (e: Exception) {
            Log.w(TAG, "Log rotation failed: ${e.message}")
        }
    }

    fun log(level: LogLevel, tag: String, message: String, details: String? = null) {
        val safeMessage = sanitizeLogText(message)
        val safeDetails = details?.let { sanitizeLogText(it) }

        val entry = LogEntry(
            id = idCounter.getAndIncrement(),
            timestamp = timeFormat.format(Instant.now()),
            level = level,
            tag = tag,
            message = safeMessage,
            details = safeDetails
        )

        // Write to Android Logcat
        when (level) {
            LogLevel.DEBUG -> Log.d("Agya::$tag", safeMessage)
            LogLevel.INFO -> Log.i("Agya::$tag", safeMessage)
            LogLevel.WARN -> Log.w("Agya::$tag", safeMessage)
            LogLevel.ERROR -> Log.e("Agya::$tag", "$safeMessage ${safeDetails ?: ""}")
        }

        // Thread-safe update of memory state
        synchronized(this) {
            _logs.value = appendWithFifoCap(_logs.value, entry, MAX_LOG_ENTRIES)
        }

        // Append to persistent disk log with Mutex concurrency protection and size capping
        logScope.launch {
            fileMutex.withLock {
                try {
                    rotateLogsIfNeededLocked()
                    FileWriter(logFile, true).use { fw ->
                        val formatted = formatEntry(entry)
                        fw.append(formatted)
                        if (!formatted.endsWith("\n")) {
                            fw.append("\n")
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed writing to log file", e)
                }
            }
        }
    }

    // Convenience logging hooks
    fun logProcess(action: String, details: String) {
        log(LogLevel.INFO, "PROCESS", action, details)
    }

    fun logStdout(rawLine: String) {
        log(LogLevel.DEBUG, "STDOUT", rawLine)
    }

    fun logStderr(rawLine: String) {
        log(LogLevel.WARN, "STDERR", rawLine)
    }

    fun logEvent(event: String, stepIndex: Int, details: String) {
        log(LogLevel.INFO, "EVENT", "[$event] (step $stepIndex)", details)
    }

    fun logUiState(action: String, details: String) {
        log(LogLevel.INFO, "UI-STATE", action, details)
    }

    fun logImageParser(action: String, details: String) {
        log(LogLevel.DEBUG, "IMG-PARSER", action, details)
    }

    fun logSettings(action: String, details: String) {
        log(LogLevel.INFO, "SETTINGS", action, details)
    }

    fun logVoice(action: String, details: String) {
        log(LogLevel.INFO, "VOICE", action, details)
    }

    fun logError(tag: String, message: String, error: Throwable?) {
        log(LogLevel.ERROR, tag, message, error?.stackTraceToString())
    }

    /**
     * Generates a fully formatted diagnostic report in plain text.
     */
    fun buildFormattedReport(): String {
        val appSettings = AppSettings.getInstance(context)
        val sb = StringBuilder()
        sb.append("================================================================\n")
        sb.append(" AGYA CONSOLE — COMPREHENSIVE CHAT & PROCESSING DIAGNOSTIC LOG \n")
        sb.append("================================================================\n")
        sb.append("Generated At     : ${exportDateFormat.format(Instant.now())}\n")
        sb.append("Device           : ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})\n")
        sb.append("Selected Model   : ${appSettings.selectedModel.value}\n")
        sb.append("Reasoning Effort : ${appSettings.reasoningEffort.value}\n")
        sb.append("Permission Mode  : ${appSettings.permissionMode.value}\n")
        sb.append("Active Workspace : ${appSettings.activeWorkspace.value}\n")
        sb.append("Conversation ID  : ${appSettings.targetConversationId.value ?: "None (New)"}\n")
        sb.append("Total Log Entries: ${_logs.value.size}\n")
        sb.append("================================================================\n\n")

        val entries = _logs.value
        for (e in entries) {
            sb.append("[${e.timestamp}] [${e.level.name.padEnd(5)}] [${e.tag.padEnd(10)}] ${e.message}\n")
            if (!e.details.isNullOrBlank()) {
                val indented = e.details.lines().joinToString("\n  │ ")
                sb.append("  │ ${indented}\n")
            }
        }

        sb.append("\n======================= END OF LOG =======================\n")
        return sb.toString()
    }

    /**
     * Copies the full formatted report to the system clipboard.
     */
    fun copyToClipboard(): Boolean {
        return try {
            val report = buildFormattedReport()
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("Android Workspace Chat Log", report).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val extras = description.extras ?: PersistableBundle()
                    extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    description.extras = extras
                }
            }
            clipboard.setPrimaryClip(clip)
            Toast.makeText(context, "Copied full chat log (${_logs.value.size} entries)", Toast.LENGTH_SHORT).show()
            true
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to copy logs: ${e.message}", Toast.LENGTH_SHORT).show()
            false
        }
    }

    /**
     * Exports the log to a readable .txt file in Downloads/AndroidWorkspace or Pictures/Agya,
     * and triggers a share chooser intent so the user can send or view it immediately.
     */
    fun exportAndShareTxt(): File? {
        val report = buildFormattedReport()
        val filename = "agya_chat_log_${fileTimestampFormat.format(Instant.now())}.txt"

        try {
            // Save to app internal cache/shared (matching FileProvider paths) for immediate sharing
            val sharedDir = File(context.cacheDir, "shared").apply { mkdirs() }
            cleanupStaleSharedFiles(sharedDir)
            val cacheFile = File(sharedDir, filename).apply {
                writeText(report, Charsets.UTF_8)
            }

            // Save to public Downloads / Pictures folder via MediaStore
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val contentValues = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, filename)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AndroidWorkspace")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }

                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(report.toByteArray(Charsets.UTF_8))
                    }
                    contentValues.clear()
                    contentValues.put(MediaStore.Downloads.IS_PENDING, 0)
                    context.contentResolver.update(uri, contentValues, null, null)
                }
            } else {
                val publicDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AndroidWorkspace")
                publicDir.mkdirs()
                File(publicDir, filename).writeText(report, Charsets.UTF_8)
            }

            // Obtain a FileProvider content URI for the cache file to share securely
            val fileUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                cacheFile
            )

            // Launch share sheet with concise summary and attached full log file URI
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Android Workspace Chat Diagnostic Log")
                putExtra(Intent.EXTRA_TEXT, "Attached Android Workspace diagnostic log (${_logs.value.size} entries).")
                putExtra(Intent.EXTRA_STREAM, fileUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            }

            val chooser = Intent.createChooser(shareIntent, "Export Android Workspace Chat Log (.txt)").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
            context.startActivity(chooser)

            Toast.makeText(context, "Exported to Downloads/AndroidWorkspace/$filename", Toast.LENGTH_LONG).show()
            return cacheFile
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to export: ${e.message}", Toast.LENGTH_SHORT).show()
            Log.e(TAG, "Export failed", e)
            return null
        }
    }

    fun clear() {
        synchronized(this) {
            _logs.value = emptyList()
        }
        logScope.launch {
            fileMutex.withLock {
                try {
                    if (logFile.exists()) {
                        logFile.writeText("")
                    }
                    val parent = logFile.parentFile
                    if (parent != null && parent.exists()) {
                        parent.listFiles { file ->
                            file.name.startsWith(logFile.name) && file.name != logFile.name
                        }?.forEach { it.delete() }
                    }
                } catch (_: Exception) {}
            }
        }
        log(LogLevel.INFO, "LOGGER", "Logs cleared by user.")
    }
}
