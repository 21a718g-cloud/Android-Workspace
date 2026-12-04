package com.androidworkspace.chat

import com.androidworkspace.model.SubagentTranscriptEntry
import com.androidworkspace.model.SwarmBoardMessage
import com.androidworkspace.model.SwarmWorker
import com.androidworkspace.model.SwarmWorkerState
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Utility to parse and read subagent thinking process and transcripts directly from disk.
 * Supports the standard Antigravity brain layout:
 * <workspace>/.gemini/antigravity-cli/brain/<conversation_id>/.system_generated/logs/transcript.jsonl
 */
object SubagentTranscriptReader {
    private const val TAG = "TranscriptReader"
    private val SWARM_BOARD_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    data class NativeSwarmSnapshot(
        val title: String,
        val goalLine: String,
        val workers: List<SwarmWorker>,
        val board: List<SwarmBoardMessage>
    )

    data class TranscriptInspection(
        val thinking: String,
        val entries: List<SubagentTranscriptEntry>,
        val completion: Pair<SwarmWorkerState, String>?
    )

    internal data class CachedTranscript(
        val lastModified: Long,
        val length: Long,
        val inspection: TranscriptInspection
    )

    internal fun isValidConversationId(conversationId: String?): Boolean {
        if (conversationId.isNullOrBlank()) return false
        return !conversationId.contains("..") && !conversationId.contains("/") && !conversationId.contains("\\")
    }

    internal fun parseTimestampMillis(raw: String?, fallback: Long = 0L): Long {
        if (raw.isNullOrBlank()) return fallback
        val trimmed = raw.trim()
        runCatching {
            return Instant.parse(trimmed).toEpochMilli()
        }
        runCatching {
            return LocalDateTime.parse(trimmed, SWARM_BOARD_TIME_FORMAT)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        }
        return fallback
    }

    /**
     * Resolves a physical File from a file URI string or relative conversation ID.
     */
    fun resolveTranscriptFile(logUri: String?, homeDir: File): File? {
        if (!logUri.isNullOrBlank()) {
            try {
                val uri = URI(logUri)
                if (uri.scheme == "file") {
                    val file = File(uri.path)
                    if (file.exists()) return file
                }
            } catch (_: Exception) {}

            val rawFile = File(logUri.removePrefix("file://"))
            if (rawFile.exists()) return rawFile

            // Also check relative to homeDir
            val relativeFile = File(homeDir, logUri.removePrefix("file://"))
            if (relativeFile.exists()) return relativeFile

            // Also check standard Antigravity conversation brain path
            val convId = logUri.substringAfterLast("/").substringBefore(".jsonl")
            if (isValidConversationId(convId)) {
                val brainFile = File(homeDir, ".gemini/antigravity-cli/brain/$convId/.system_generated/logs/transcript.jsonl")
                if (brainFile.exists()) return brainFile
            }
        }
        return null
    }

    private fun evaluateCompletionFromJson(json: JSONObject): Pair<SwarmWorkerState, String>? {
        val type = json.optString("type")
        val status = json.optString("status")
        val errField = json.optString("error").trim()
        if (status.equals("ERROR", ignoreCase = true) || errField.isNotBlank()) {
            val errMsg = errField.ifBlank { "Execution error" }
            return Pair(SwarmWorkerState.FAILED, errMsg.take(64))
        }
        if (type == "AGENT_RESPONSE") {
            val content = json.optString("content").trim().ifBlank { "Completed" }
            return Pair(SwarmWorkerState.COMPLETED, content.take(64))
        }
        if (type == "PLANNER_RESPONSE" && status.equals("DONE", ignoreCase = true)) {
            val toolCalls = json.optJSONArray("tool_calls")
            val content = json.optString("content").trim()
            if ((toolCalls == null || toolCalls.length() == 0) && content.isNotBlank()) {
                return Pair(SwarmWorkerState.COMPLETED, content.take(64))
            }
            // Planner emitted tool_calls; still mid-execution awaiting results/next turn
            return null
        }
        // Latest entry is GENERIC tool output or ACTIVE turn -> still running
        return null
    }

    /**
     * Single-pass synchronous reader extracting thinking text, structured entries, and completion status.
     */
    internal fun inspectTranscriptSync(transcriptFile: File?): TranscriptInspection {
        if (transcriptFile == null || !transcriptFile.exists()) {
            return TranscriptInspection(thinking = "", entries = emptyList(), completion = null)
        }
        val thinkingBuilder = StringBuilder()
        val entries = mutableListOf<SubagentTranscriptEntry>()
        val fallbackBaseTs = transcriptFile.lastModified().takeIf { it > 0L } ?: 0L
        var latestMeaningfulCompletion: Pair<SwarmWorkerState, String>? = null
        var lastNonEmptyLineFailed = false

        try {
            var lineOrder = 0L
            transcriptFile.useLines { lines ->
                for (line in lines) {
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) continue
                    lineOrder++
                    val json = try {
                        JSONObject(trimmed)
                    } catch (_: Exception) {
                        lastNonEmptyLineFailed = true
                        latestMeaningfulCompletion = null
                        continue
                    }
                    lastNonEmptyLineFailed = false

                    val stepIndex = json.optInt("step_index", 0)
                    val type = json.optString("type")
                    val rawTs = json.optLong("timestamp", -1L)
                    val ts = if (rawTs > 0L) {
                        rawTs
                    } else {
                        parseTimestampMillis(json.optString("created_at"), fallbackBaseTs + lineOrder)
                    }

                    if (type != "SYSTEM_MESSAGE") {
                        latestMeaningfulCompletion = evaluateCompletionFromJson(json)
                    }

                    when (type) {
                        "PLANNER_RESPONSE", "AGENT_RESPONSE" -> {
                            val thinking = json.optString("thinking")
                                .ifBlank { json.optString("thought") }
                                .trim()
                            val content = json.optString("content").trim()
                            val toolCalls = json.optJSONArray("tool_calls")

                            if (thinking.isNotEmpty()) {
                                if (thinkingBuilder.isNotEmpty()) {
                                    thinkingBuilder.append("\n\n---\n\n")
                                }
                                thinkingBuilder.append(thinking)

                                entries.add(
                                    SubagentTranscriptEntry.Thought(
                                        stepIndex = stepIndex,
                                        timestamp = ts,
                                        thoughtText = thinking,
                                        isFinished = json.optString("status") == "DONE" || type == "AGENT_RESPONSE"
                                    )
                                )
                            }
                            if (toolCalls != null) {
                                for (i in 0 until toolCalls.length()) {
                                    val toolObj = toolCalls.optJSONObject(i) ?: continue
                                    entries.add(
                                        SubagentTranscriptEntry.ToolDispatch(
                                            stepIndex = stepIndex,
                                            timestamp = ts,
                                            toolName = toolObj.optString("name"),
                                            argsJson = toolObj.optJSONObject("args")?.toString(2) ?: "{}"
                                        )
                                    )
                                }
                            }
                            if (content.isNotEmpty()) {
                                entries.add(
                                    SubagentTranscriptEntry.AgentNarration(
                                        stepIndex = stepIndex,
                                        timestamp = ts,
                                        text = content
                                    )
                                )
                            }
                        }
                        "GENERIC" -> {
                            val content = json.optString("content").trim()
                            val error = json.optString("error").trim()
                            entries.add(
                                SubagentTranscriptEntry.ToolExecutionResult(
                                    stepIndex = stepIndex,
                                    timestamp = ts,
                                    output = if (error.isNotEmpty()) error else content,
                                    isError = error.isNotEmpty() || json.optString("status").equals("ERROR", ignoreCase = true)
                                )
                            )
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error inspecting transcript ${transcriptFile.path}: ${e.message}")
        }

        val resolvedCompletion = if (lastNonEmptyLineFailed) null else latestMeaningfulCompletion
        return TranscriptInspection(
            thinking = thinkingBuilder.toString(),
            entries = entries,
            completion = resolvedCompletion
        )
    }

    internal suspend fun inspectTranscript(
        transcriptFile: File?,
        cache: MutableMap<String, CachedTranscript>? = null
    ): TranscriptInspection = withContext(Dispatchers.IO) {
        if (transcriptFile == null || !transcriptFile.exists()) {
            return@withContext TranscriptInspection(thinking = "", entries = emptyList(), completion = null)
        }
        val path = transcriptFile.absolutePath
        val mtime = transcriptFile.lastModified()
        val length = transcriptFile.length()
        if (cache != null) {
            val cached = cache[path]
            if (cached != null && cached.lastModified == mtime && cached.length == length) {
                return@withContext cached.inspection
            }
        }
        val inspection = inspectTranscriptSync(transcriptFile)
        if (cache != null) {
            cache[path] = CachedTranscript(lastModified = mtime, length = length, inspection = inspection)
        }
        inspection
    }

    /**
     * Reads all thinking and deliberation text from a subagent transcript file synchronously.
     */
    fun readSubagentThinkingSync(transcriptFile: File?): String =
        inspectTranscriptSync(transcriptFile).thinking

    /**
     * Reads all thinking and deliberation text from a subagent transcript file.
     * Extracts "thinking" fields from PLANNER_RESPONSE/AGENT_RESPONSE entries ("Ctrl+O" mode).
     */
    suspend fun readSubagentThinking(transcriptFile: File?): String = withContext(Dispatchers.IO) {
        readSubagentThinkingSync(transcriptFile)
    }

    /**
     * Parses the complete structured list of transcript steps for deep inspection.
     */
    suspend fun readTranscriptEntries(transcriptFile: File?): List<SubagentTranscriptEntry> = withContext(Dispatchers.IO) {
        inspectTranscriptSync(transcriptFile).entries
    }

    /**
     * Inspects the latest meaningful entry of a subagent transcript to determine if it finished or failed.
     * Avoids falsely marking multi-step subagents COMPLETED on intermediate tool-call PLANNER_RESPONSE steps.
     * If the last non-empty line fails JSON parsing (truncated partial write), treats as in-progress (returns null).
     */
    suspend fun checkSubagentCompletion(transcriptFile: File?): Pair<SwarmWorkerState, String>? = withContext(Dispatchers.IO) {
        inspectTranscriptSync(transcriptFile).completion
    }

    /**
     * Reads native swarm metadata written by the engine under
     * `<home>/.gemini/antigravity-cli/brain/<convId>/.system_generated/swarm/`.
     */
    suspend fun readNativeSwarmSnapshot(
        homeDir: File,
        conversationId: String?,
        allowActiveFromDisk: Boolean = true
    ): NativeSwarmSnapshot? = readNativeSwarmSnapshotCached(
        homeDir = homeDir,
        conversationId = conversationId,
        allowActiveFromDisk = allowActiveFromDisk,
        transcriptCache = null
    )

    internal suspend fun readNativeSwarmSnapshotCached(
        homeDir: File,
        conversationId: String?,
        allowActiveFromDisk: Boolean = true,
        transcriptCache: MutableMap<String, CachedTranscript>? = null
    ): NativeSwarmSnapshot? = withContext(Dispatchers.IO) {
        if (!isValidConversationId(conversationId)) return@withContext null
        val swarmDir = File(homeDir, ".gemini/antigravity-cli/brain/$conversationId/.system_generated/swarm")
        if (!swarmDir.exists() || !swarmDir.isDirectory) return@withContext null

        var title = ""
        var goalLine = ""
        val taskBriefs = mutableMapOf<String, String>()
        val workers = mutableListOf<SwarmWorker>()
        val board = mutableListOf<SwarmBoardMessage>()

        // 1. plan.json (goal title, goal line, per-worker task brief)
        val planFile = File(swarmDir, "plan.json")
        if (planFile.exists()) {
            runCatching {
                val planJson = JSONObject(planFile.readText())
                val goalObj = planJson.optJSONObject("goal")
                if (goalObj != null) {
                    title = goalObj.optString("title").trim()
                    goalLine = goalObj.optString("line").trim()
                }
                val tasksObj = planJson.optJSONObject("tasks")
                if (tasksObj != null) {
                    val keys = tasksObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = tasksObj.optString(k).trim()
                        if (v.isNotBlank()) taskBriefs[k] = v
                    }
                }
            }
        }

        // 2. members.json (swarm title + member roster with conversation_id & live state)
        val membersFile = File(swarmDir, "members.json")
        if (membersFile.exists()) {
            runCatching {
                val membersJson = JSONObject(membersFile.readText())
                val membersTitle = membersJson.optString("title").trim()
                if (membersTitle.isNotBlank()) {
                    title = membersTitle
                }
                val membersObj = membersJson.optJSONObject("members")
                if (membersObj != null) {
                    val keys = membersObj.keys()
                    while (keys.hasNext()) {
                        val name = keys.next()
                        val m = membersObj.optJSONObject(name) ?: continue
                        val role = m.optString("role").trim()
                        if (role.equals("coordinator", ignoreCase = true) || name.equals("coordinator", ignoreCase = true)) {
                            continue
                        }

                        val convId = m.optString("conversation_id").trim()
                        val killed = m.optBoolean("killed", false)
                        val phase = m.optString("phase").trim().uppercase()
                        val desired = m.optString("desired_state").trim().uppercase()
                        val model = m.optString("applied_model").ifBlank { m.optString("model") }.trim()
                        val wsMode = m.optString("workspace_mode", "inherit").ifBlank { "inherit" }

                        val transcriptFile = if (isValidConversationId(convId)) {
                            File(homeDir, ".gemini/antigravity-cli/brain/$convId/.system_generated/logs/transcript.jsonl")
                        } else null

                        val inspection = if (transcriptFile != null && transcriptFile.exists()) {
                            inspectTranscript(transcriptFile, transcriptCache)
                        } else null
                        val completion = inspection?.completion
                        val thinking = inspection?.thinking.orEmpty()

                        val state = when {
                            killed || phase == "KILLED" || desired == "KILLED" -> SwarmWorkerState.KILLED
                            phase == "STOPPED" || desired == "STOPPED" -> SwarmWorkerState.STOPPED
                            phase == "FAILED" || phase == "ERROR" -> SwarmWorkerState.FAILED
                            phase == "WAITING" -> SwarmWorkerState.WAITING
                            completion != null -> completion.first
                            !allowActiveFromDisk -> SwarmWorkerState.STOPPED
                            else -> SwarmWorkerState.WORKING
                        }

                        val brief = taskBriefs[name].orEmpty()
                        val currentTask = completion?.second ?: brief.take(120).trim()
                        val lastUpdated = transcriptFile?.takeIf { it.exists() }?.lastModified()?.takeIf { it > 0L }
                            ?: membersFile.lastModified().takeIf { it > 0L }
                            ?: System.currentTimeMillis()

                        workers.add(
                            SwarmWorker(
                                name = name,
                                role = if (role.equals("worker", ignoreCase = true)) "" else role,
                                brief = brief,
                                model = model,
                                state = state,
                                workspaceMode = wsMode,
                                currentTask = currentTask,
                                thinking = thinking,
                                logUri = transcriptFile?.takeIf { it.exists() }?.toURI()?.toString(),
                                isSubagent = false,
                                lastUpdated = lastUpdated
                            )
                        )
                    }
                }
            }
        }

        // 3. board.jsonl (shared message board timeline)
        val boardFile = File(swarmDir, "board.jsonl")
        if (boardFile.exists()) {
            runCatching {
                val mentionRegex = Regex("""@([a-zA-Z0-9_-]+)""")
                boardFile.useLines { lines ->
                    var fallbackSeq = 1
                    for (line in lines) {
                        val trimmed = line.trim()
                        if (trimmed.isEmpty()) continue
                        runCatching {
                            val obj = JSONObject(trimmed)
                            val seq = obj.optInt("seq", fallbackSeq)
                            val sender = obj.optString("agent").ifBlank { obj.optString("sender", "coordinator") }
                            val text = obj.optString("text").trim()
                            if (text.isNotBlank()) {
                                val ts = parseTimestampMillis(obj.optString("time"), boardFile.lastModified())
                                val mention = mentionRegex.find(text)?.groupValues?.getOrNull(1)
                                board.add(
                                    SwarmBoardMessage(
                                        seq = seq,
                                        sender = sender,
                                        text = text,
                                        timestamp = ts,
                                        targetMention = mention,
                                        isError = obj.optBoolean("is_error", false)
                                    )
                                )
                                fallbackSeq = maxOf(fallbackSeq + 1, seq + 1)
                            }
                        }
                    }
                }
            }
        }

        if (title.isBlank() && goalLine.isBlank() && workers.isEmpty() && board.isEmpty()) {
            return@withContext null
        }

        NativeSwarmSnapshot(
            title = title,
            goalLine = goalLine,
            workers = workers,
            board = board.sortedBy { it.seq }
        )
    }

    internal fun entriesToBoardMessages(
        workerName: String,
        entries: List<SubagentTranscriptEntry>
    ): List<SwarmBoardMessage> {
        val messages = mutableListOf<SwarmBoardMessage>()
        for (entry in entries) {
            when (entry) {
                is SubagentTranscriptEntry.Thought -> {
                    messages.add(
                        SwarmBoardMessage(
                            seq = 0,
                            sender = workerName,
                            text = entry.thoughtText,
                            timestamp = entry.timestamp,
                            isThinking = true
                        )
                    )
                }
                is SubagentTranscriptEntry.AgentNarration -> {
                    messages.add(
                        SwarmBoardMessage(
                            seq = 0,
                            sender = workerName,
                            text = entry.text,
                            timestamp = entry.timestamp
                        )
                    )
                }
                is SubagentTranscriptEntry.ToolDispatch -> {
                    messages.add(
                        SwarmBoardMessage(
                            seq = 0,
                            sender = workerName,
                            text = "⚡ Executing ${entry.toolName}",
                            timestamp = entry.timestamp
                        )
                    )
                }
                is SubagentTranscriptEntry.ToolExecutionResult -> {
                    if (entry.isError) {
                        messages.add(
                            SwarmBoardMessage(
                                seq = 0,
                                sender = workerName,
                                text = "⚠️ Tool error: ${entry.output.take(120)}",
                                timestamp = entry.timestamp,
                                isError = true
                            )
                        )
                    }
                }
            }
        }
        return messages
    }

    /**
     * Aggregates transcript entries from all workers into real-time SwarmBoardMessage broadcasts for the Shared Board.
     */
    suspend fun readSwarmBoardMessages(homeDir: File, workers: List<SwarmWorker>): List<SwarmBoardMessage> = withContext(Dispatchers.IO) {
        val messages = mutableListOf<SwarmBoardMessage>()
        for (worker in workers) {
            val transcriptFile = resolveTranscriptFile(worker.logUri, homeDir) ?: continue
            val entries = readTranscriptEntries(transcriptFile)
            messages.addAll(entriesToBoardMessages(worker.name, entries))
        }
        messages
            .sortedWith(compareBy<SwarmBoardMessage>({ it.timestamp }, { it.sender }))
            .mapIndexed { index, msg -> msg.copy(seq = index + 1) }
    }
}
