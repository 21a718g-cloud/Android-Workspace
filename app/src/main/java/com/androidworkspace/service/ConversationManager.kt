package com.androidworkspace.service

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.text.format.DateUtils
import com.androidworkspace.model.ChatMessage
import com.androidworkspace.model.ConversationItem
import com.androidworkspace.model.ToolCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

internal data class ConversationSummaryMeta(
    val title: String = "",
    val agentName: String = "",
    val parentConversationId: String = "",
    val nestingDepth: Int = 0
)

/**
 * Discovers historical conversations on disk, extracts metadata,
 * generates Markdown export transcripts, and manages session deletion.
 */
class ConversationManager(private val context: Context) {

    private val homeDir = File(context.filesDir, "home")
    private val cliDir = File(homeDir, ".gemini/antigravity-cli")
    private val brainDir = File(cliDir, "brain")
    private val summariesDbFile = File(cliDir, "conversation_summaries.db")

    /**
     * Scans the brain directory and returns top-level user conversations ordered by most recent,
     * excluding subagent, swarm worker, and system-initiated internal conversations.
     */
    suspend fun getConversations(): List<ConversationItem> = withContext(Dispatchers.IO) {
        val summaries = readSummaryMetadata(summariesDbFile)
        loadConversationsFromDir(
            brainDir = brainDir,
            summaries = summaries,
            relativeTimeFormatter = { lastMod ->
                DateUtils.getRelativeTimeSpanString(
                    lastMod,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS
                )?.toString() ?: ""
            }
        )
    }

    private fun readSummaryMetadata(dbFile: File): Map<String, ConversationSummaryMeta> {
        if (!dbFile.exists() || !dbFile.isFile) return emptyMap()
        val result = mutableMapOf<String, ConversationSummaryMeta>()
        try {
            val db = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ) ?: return emptyMap()
            db.use { database ->
                database.rawQuery(
                    "SELECT conversation_id, title, agent_name, parent_conversation_id, nesting_depth FROM conversation_summaries",
                    null
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex("conversation_id")
                    val titleIdx = cursor.getColumnIndex("title")
                    val agentIdx = cursor.getColumnIndex("agent_name")
                    val parentIdx = cursor.getColumnIndex("parent_conversation_id")
                    val depthIdx = cursor.getColumnIndex("nesting_depth")
                    while (cursor.moveToNext()) {
                        val convId = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                        if (convId.isBlank()) continue
                        result[convId] = ConversationSummaryMeta(
                            title = if (titleIdx >= 0) cursor.getString(titleIdx).orEmpty() else "",
                            agentName = if (agentIdx >= 0) cursor.getString(agentIdx).orEmpty() else "",
                            parentConversationId = if (parentIdx >= 0) cursor.getString(parentIdx).orEmpty() else "",
                            nestingDepth = if (depthIdx >= 0) cursor.getInt(depthIdx) else 0
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            // DB may be locked by active CLI process or unavailable in JVM tests; fall back to filesystem checks.
        }
        return result
    }

    /**
     * Validates [conversationId] against traversal / path separator injection and
     * verifies canonical containment strictly inside [brainDir].
     */
    private fun resolveConversationDir(conversationId: String): File? {
        if (conversationId.isBlank() ||
            conversationId == "." ||
            conversationId == ".." ||
            conversationId.contains('/') ||
            conversationId.contains('\\') ||
            conversationId.contains('\u0000')
        ) {
            return null
        }
        val trimmed = conversationId.trim()
        if (trimmed == "." || trimmed == "..") {
            return null
        }
        return try {
            val canonicalBrain = brainDir.canonicalFile
            val dir = File(brainDir, conversationId)
            if (Files.isSymbolicLink(dir.toPath())) {
                return null
            }
            val canonicalDir = dir.canonicalFile
            val brainPath = canonicalBrain.toPath()
            val dirPath = canonicalDir.toPath()
            if (!dirPath.startsWith(brainPath) || canonicalDir == canonicalBrain || canonicalDir.parentFile != canonicalBrain) {
                return null
            }
            canonicalDir
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveTranscriptFile(conversationDir: File): File? {
        val nested = File(conversationDir, ".system_generated/logs/transcript.jsonl")
        val candidate = if (nested.exists()) nested else File(conversationDir, "transcript.jsonl")
        if (!candidate.exists() || !candidate.isFile || Files.isSymbolicLink(candidate.toPath())) {
            return null
        }
        return try {
            val canonicalCandidate = candidate.canonicalFile
            if (!canonicalCandidate.toPath().startsWith(conversationDir.toPath())) {
                return null
            }
            canonicalCandidate
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Converts a conversation transcript into formatted Markdown text for export or sharing.
     */
    suspend fun exportTranscriptMarkdown(conversationId: String): String = withContext(Dispatchers.IO) {
        val dir = resolveConversationDir(conversationId)
            ?: return@withContext "# Conversation\n\nNo transcript found."
        val transcriptFile = resolveTranscriptFile(dir)
            ?: return@withContext "# Conversation $conversationId\n\nNo transcript found."

        val sb = StringBuilder()
        sb.append("# Android Workspace Conversation Transcript\n")
        sb.append("**ID:** `$conversationId`  \n")
        sb.append("**Exported:** ${java.util.Date()}\n\n---\n\n")

        try {
            transcriptFile.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isBlank()) continue
                    try {
                        val obj = JSONObject(line)
                        val type = obj.optString("type")
                        val content = obj.optString("content")

                        when (type) {
                            "USER_INPUT" -> {
                                sb.append("### 👤 User\n\n")
                                sb.append(cleanUserPrompt(content))
                                sb.append("\n\n---\n\n")
                            }
                            "PLANNER_RESPONSE" -> {
                                sb.append("### 🤖 Android Workspace Agent\n\n")
                                sb.append(content.trim())
                                sb.append("\n\n---\n\n")
                            }
                        }
                    } catch (_: Exception) {
                        continue
                    }
                }
            }
        } catch (e: Exception) {
            sb.append("\n\n*Error reading full transcript: ${e.message}*")
        }

        sb.toString()
    }

    /**
     * Loads historical messages from disk for a specific conversation.
     */
    suspend fun loadConversationMessages(conversationId: String): List<ChatMessage> = withContext(Dispatchers.IO) {
        val dir = resolveConversationDir(conversationId) ?: return@withContext emptyList()
        val transcriptFile = resolveTranscriptFile(dir) ?: return@withContext emptyList()
        parseTranscriptMessages(transcriptFile)
    }

    /**
     * Recursively deletes a conversation and its artifacts from disk.
     */
    suspend fun deleteConversation(conversationId: String): Boolean = withContext(Dispatchers.IO) {
        val dir = resolveConversationDir(conversationId) ?: return@withContext false
        if (dir.exists()) {
            dir.deleteRecursively()
        } else false
    }

    /**
     * Computes total storage size occupied by conversation transcripts and scratch data.
     */
    suspend fun getStorageUsageBytes(): Long = withContext(Dispatchers.IO) {
        if (!brainDir.exists()) return@withContext 0L
        brainDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    companion object {
        internal fun parseTranscriptMessages(transcriptFile: File): List<ChatMessage> {
            if (!transcriptFile.exists() || transcriptFile.length() == 0L) {
                return emptyList()
            }

            val messages = mutableListOf<ChatMessage>()
            val usedIds = HashSet<String>()

            fun allocateUniqueId(baseId: String): String {
                if (usedIds.add(baseId)) return baseId
                var suffix = 2
                while (true) {
                    val candidate = "$baseId-$suffix"
                    if (usedIds.add(candidate)) return candidate
                    suffix++
                }
            }

            try {
                transcriptFile.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (line.isBlank()) continue
                        try {
                            val obj = JSONObject(line)
                            val type = obj.optString("type")
                            val content = obj.optString("content")
                            val stepIndex = obj.optInt("step_index", messages.size)

                            when (type) {
                                "USER_INPUT" -> {
                                    val cleanPrompt = cleanUserPrompt(content)
                                    if (cleanPrompt.isNotBlank()) {
                                        messages.add(
                                            ChatMessage.User(
                                                id = allocateUniqueId("user-$stepIndex"),
                                                content = cleanPrompt
                                            )
                                        )
                                    }
                                }
                                "PLANNER_RESPONSE" -> {
                                    val toolCalls = obj.optJSONArray("tool_calls")
                                    if (toolCalls != null && toolCalls.length() > 0) {
                                        for (t in 0 until toolCalls.length()) {
                                            val toolObj = toolCalls.optJSONObject(t) ?: continue
                                            val toolName = toolObj.optString("name", "tool")
                                            val args = toolObj.optJSONObject("args")?.toString(2) ?: ""
                                            messages.add(
                                                ChatMessage.Tool(
                                                    id = allocateUniqueId("tool-$stepIndex-$t"),
                                                    toolCall = ToolCall(
                                                        stepIndex = stepIndex,
                                                        toolName = toolName,
                                                        parametersJson = args,
                                                        output = "",
                                                        isExecuting = false,
                                                        durationSeconds = 0.0,
                                                        isError = false
                                                    )
                                                )
                                            )
                                        }
                                    }
                                    if (content.isNotBlank()) {
                                        val trimmedContent = content.trim()
                                        val lastMsg = messages.lastOrNull()

                                        if (lastMsg is ChatMessage.Agent) {
                                            val lastContent = lastMsg.content.trim()
                                            if (trimmedContent == lastContent || lastContent.contains(trimmedContent)) {
                                                // Already captured by previous agent message or superset
                                                continue
                                            } else if (trimmedContent.contains(lastContent)) {
                                                // New step is a superset / final consolidated response
                                                // Update the previous agent message rather than spawning a duplicate
                                                val lastIdx = messages.size - 1
                                                messages[lastIdx] = ChatMessage.Agent(
                                                    id = lastMsg.id,
                                                    content = trimmedContent,
                                                    isStreaming = false
                                                )
                                                continue
                                            }
                                        }

                                        messages.add(
                                            ChatMessage.Agent(
                                                id = allocateUniqueId("agent-$stepIndex"),
                                                content = trimmedContent,
                                                isStreaming = false
                                            )
                                        )
                                    }
                                }
                            }
                        } catch (_: Exception) {
                            continue
                        }
                    }
                }
            } catch (_: Exception) {}

            return messages
        }
        private val USER_REQUEST_REGEX = Regex("(?s)<USER_REQUEST>(.*?)</USER_REQUEST>", RegexOption.IGNORE_CASE)
        private val ADDITIONAL_METADATA_REGEX = Regex("(?s)<ADDITIONAL_METADATA>.*?(?:</ADDITIONAL_METADATA>|ADDITIONAL_METADATA>|$)", RegexOption.IGNORE_CASE)
        private val USER_SETTINGS_CHANGE_REGEX = Regex("(?s)<USER_SETTINGS_CHANGE>.*?(?:</USER_SETTINGS_CHANGE>|USER_SETTINGS_CHANGE>|$)", RegexOption.IGNORE_CASE)
        private val VOICE_INSTRUCTIONS_REGEX = Regex("(?s)<voice_instructions>.*?(?:</voice_instructions>|$)", RegexOption.IGNORE_CASE)
        private val TALKER_CONTEXT_REGEX = Regex("(?s)<talker_agent_context>(.*?)(?:</talker_agent_context>|$)", RegexOption.IGNORE_CASE)
        private val TALKER_USER_LINE_REGEX = Regex("""^\[[^\]]+\]\s+user:\s*"?(.*?)"?\s*$""")
        private val TAG_STRIP_REGEX = Regex("(?s)</?(?:USER_REQUEST|ADDITIONAL_METADATA|USER_SETTINGS_CHANGE|voice_instructions|talker_agent_context)>|USER_REQUEST>|ADDITIONAL_METADATA>|USER_SETTINGS_CHANGE>", RegexOption.IGNORE_CASE)

        /**
         * Cleans Antigravity system metadata tags (<USER_REQUEST>, <ADDITIONAL_METADATA>,
         * <USER_SETTINGS_CHANGE>, <voice_instructions>, <talker_agent_context>) from recorded
         * user input so only the actual human prompt is displayed.
         */
        fun cleanUserPrompt(raw: String): String {
            if (raw.isBlank()) return ""
            var cleaned = USER_REQUEST_REGEX.find(raw)
                ?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: raw
            cleaned = VOICE_INSTRUCTIONS_REGEX.replace(cleaned, "")
            cleaned = ADDITIONAL_METADATA_REGEX.replace(cleaned, "")
            cleaned = USER_SETTINGS_CHANGE_REGEX.replace(cleaned, "")
            val talkerMatch = TALKER_CONTEXT_REGEX.find(cleaned)
            if (talkerMatch != null) {
                val contextBody = talkerMatch.groupValues[1]
                val latestUserLine = contextBody.lines()
                    .mapNotNull { line ->
                        TALKER_USER_LINE_REGEX.matchEntire(line.trim())?.groupValues?.getOrNull(1)?.trim()
                    }
                    .lastOrNull { it.isNotEmpty() }
                val outsideText = TAG_STRIP_REGEX.replace(
                    TALKER_CONTEXT_REGEX.replace(cleaned, ""),
                    ""
                ).trim()
                return listOfNotNull(
                    latestUserLine?.takeIf { it.isNotEmpty() },
                    outsideText.takeIf { it.isNotEmpty() }
                ).joinToString("\n").trim()
            }
            cleaned = TAG_STRIP_REGEX.replace(cleaned, "")
            val trimmed = cleaned.trim()
            return if (trimmed.isNotEmpty()) trimmed else raw.trim()
        }

        internal fun collectSwarmWorkerIds(dirs: Array<File>): Set<String> {
            val workerIds = mutableSetOf<String>()
            for (dir in dirs) {
                val membersFile = File(dir, ".system_generated/swarm/members.json")
                if (!membersFile.exists() || !membersFile.isFile) continue
                try {
                    val root = JSONObject(membersFile.readText())
                    val membersObj = root.optJSONObject("members") ?: continue
                    val keys = membersObj.keys()
                    while (keys.hasNext()) {
                        val memberKey = keys.next()
                        val entry = membersObj.optJSONObject(memberKey) ?: continue
                        val role = entry.optString("role", "")
                        val workerConvId = entry.optString("conversation_id", "").trim()
                        if (workerConvId.isNotEmpty() &&
                            !memberKey.equals("coordinator", ignoreCase = true) &&
                            !role.equals("coordinator", ignoreCase = true)
                        ) {
                            workerIds.add(workerConvId)
                        }
                    }
                } catch (_: Throwable) {
                    // Ignore partial or malformed swarm/members.json during active writes
                }
            }
            return workerIds
        }

        internal fun loadConversationsFromDir(
            brainDir: File,
            summaries: Map<String, ConversationSummaryMeta> = emptyMap(),
            relativeTimeFormatter: (Long) -> String = { "" }
        ): List<ConversationItem> {
            if (!brainDir.exists() || !brainDir.isDirectory) {
                return emptyList()
            }

            val dirs = brainDir.listFiles { f -> f.isDirectory } ?: emptyArray()
            val swarmWorkerIds = collectSwarmWorkerIds(dirs)
            val items = mutableListOf<ConversationItem>()

            for (dir in dirs) {
                val convId = dir.name
                if (convId in swarmWorkerIds) continue

                val meta = summaries[convId]
                if (meta != null && (
                        meta.agentName.isNotBlank() ||
                            meta.parentConversationId.isNotBlank() ||
                            meta.nestingDepth > 0
                        )
                ) {
                    continue
                }

                val transcriptFile = File(dir, ".system_generated/logs/transcript.jsonl").let {
                    if (it.exists()) it else File(dir, "transcript.jsonl")
                }

                if (!transcriptFile.exists() || transcriptFile.length() == 0L) {
                    continue
                }

                var firstPrompt = ""
                var turnCount = 0
                var isSystemInitiatedSubagent = false
                var sawFirstEntry = false

                try {
                    transcriptFile.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            if (line.isBlank()) continue
                            try {
                                val obj = JSONObject(line)
                                val type = obj.optString("type")
                                if (!sawFirstEntry) {
                                    sawFirstEntry = true
                                    if (type == "SYSTEM_MESSAGE") {
                                        isSystemInitiatedSubagent = true
                                        break
                                    }
                                }
                                val content = obj.optString("content")
                                if (type == "USER_INPUT" && firstPrompt.isEmpty()) {
                                    firstPrompt = cleanUserPrompt(content)
                                }
                                if (type == "USER_INPUT" || type == "PLANNER_RESPONSE") {
                                    turnCount++
                                }
                            } catch (_: Exception) {
                                continue
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Skip or use fallback
                }

                if (isSystemInitiatedSubagent) continue

                val dbTitle = meta?.title?.trim().orEmpty()
                val rawTitle = when {
                    dbTitle.isNotEmpty() -> dbTitle
                    firstPrompt.isNotBlank() -> firstPrompt
                    else -> "Conversation ${convId.take(8)}"
                }
                val title = if (rawTitle.length > 60) rawTitle.take(57) + "..." else rawTitle

                val lastMod = transcriptFile.lastModified().let { if (it > 0) it else dir.lastModified() }
                val relTime = relativeTimeFormatter(lastMod)

                items.add(
                    ConversationItem(
                        id = convId,
                        title = title,
                        lastModified = lastMod,
                        relativeTime = relTime,
                        turnCount = turnCount,
                        firstUserPrompt = firstPrompt,
                        transcriptPath = transcriptFile.absolutePath
                    )
                )
            }

            return items.sortedByDescending { it.lastModified }
        }
    }
}
