package com.androidworkspace.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Token usage statistics for a turn or response.
 */
data class TokenUsage(
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val thinkingTokens: Int = 0,
    val totalTokens: Int = 0
)

/**
 * Step item parsed from an `update_steps` tool call.
 */
data class ChecklistStep(
    val title: String,
    val status: String
)

/**
 * Question item parsed from an `ask_question` tool call.
 */
data class AskQuestionItem(
    val question: String,
    val options: List<String>,
    val isMultiSelect: Boolean = false
)

/**
 * Artifact item parsed from a `write_file` (or `create_file`) tool call with `ArtifactMetadata`.
 */
data class ArtifactItem(
    val id: String,
    val path: String,
    val title: String,
    val summary: String,
    val userFacing: Boolean,
    val requestFeedback: Boolean,
    val content: String = "",
    val extension: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val isReviewed: Boolean = false
)

/**
 * Detailed representation of a tool execution turn.
 */
data class ToolCall(
    val id: String = UUID.randomUUID().toString(),
    val stepIndex: Int = 0,
    val toolName: String = "",
    val parametersJson: String = "",
    val output: String = "",
    val isExecuting: Boolean = true,
    val durationSeconds: Double = 0.0,
    val isError: Boolean = false
)

/**
 * Sealed hierarchy of chat items rendered in the message timeline.
 */
sealed class ChatMessage {
    abstract val id: String
    abstract val timestamp: Long

    data class User(
        override val id: String = UUID.randomUUID().toString(),
        override val timestamp: Long = System.currentTimeMillis(),
        val content: String
    ) : ChatMessage()

    data class Agent(
        override val id: String = UUID.randomUUID().toString(),
        override val timestamp: Long = System.currentTimeMillis(),
        val content: String,
        val isStreaming: Boolean = false,
        val durationSeconds: Double = 0.0,
        val usage: TokenUsage? = null,
        val agentName: String? = null,
        val agentRole: String? = null,
        val modelTier: String? = null,
        val thinking: String? = null,
        val isThinking: Boolean = false
    ) : ChatMessage()

    data class Tool(
        override val id: String = UUID.randomUUID().toString(),
        override val timestamp: Long = System.currentTimeMillis(),
        val toolCall: ToolCall
    ) : ChatMessage()

    data class SystemNotice(
        override val id: String = UUID.randomUUID().toString(),
        override val timestamp: Long = System.currentTimeMillis(),
        val message: String,
        val isError: Boolean = false
    ) : ChatMessage()

    data class Btw(
        override val id: String = UUID.randomUUID().toString(),
        val question: String,
        val answer: String = "",
        val isLoading: Boolean = true,
        val isError: Boolean = false,
        override val timestamp: Long = System.currentTimeMillis()
    ) : ChatMessage()
}

/**
 * Prompt queued while the engine is actively generating a turn.
 */
data class QueuedPrompt(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val attachedImagePaths: List<String> = emptyList(),
    val attachedAudioPath: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * Diff summary item for a modified file in the active workspace.
 */
data class DiffFileItem(
    val path: String,
    val status: String,
    val unifiedDiff: String,
    val additions: Int = 0,
    val deletions: Int = 0
)

/**
 * Single code search match returned from workspace grep/search.
 */
data class CodeSearchMatch(
    val filePath: String,
    val lineNumber: Int,
    val lineContent: String
)

/**
 * Categorical type of tool action for styling, iconography, and verb resolution.
 */
enum class ToolActionType {
    READ,
    EDIT,
    WRITE,
    COMMAND,
    SEARCH,
    SUBAGENT,
    GENERIC
}

/**
 * Resolved human-readable representation of a tool action execution.
 */
data class ResolvedAction(
    val type: ToolActionType,
    val verb: String,
    val target: String,
    val detail: String = "",
    val isExecuting: Boolean = false,
    val isError: Boolean = false,
    val durationSeconds: Double = 0.0,
    val durationText: String = "",
    val toolName: String = ""
) {
    val headline: String
        get() = when {
            isExecuting -> if (target.isNotBlank()) "${activeVerb(verb)} $target..." else "${activeVerb(verb)}..."
            isError -> if (target.isNotBlank()) "$verb $target (Failed)" else "$verb (Failed)"
            else -> if (target.isNotBlank()) "$verb $target" else verb
        }

    companion object {
        fun activeVerb(verb: String): String = when (verb.lowercase()) {
            "read" -> "Reading"
            "edited", "edit" -> "Editing"
            "wrote", "write" -> "Writing"
            "ran", "run" -> "Running"
            "searched", "search" -> "Searching"
            "delegated", "delegate" -> "Delegating"
            else -> {
                val lower = verb.lowercase()
                when {
                    lower.endsWith("ed") && verb.length > 2 -> "${verb.dropLast(2)}ing"
                    lower.endsWith("e") && !lower.endsWith("ee") && verb.length > 1 -> "${verb.dropLast(1)}ing"
                    else -> "${verb}ing"
                }
            }
        }
    }
}

/**
 * Aggregated cluster of tool calls executed sequentially within an agent turn.
 */
data class ToolCluster(
    val id: String = UUID.randomUUID().toString(),
    val toolCalls: List<ToolCall> = emptyList(),
    val isExecuting: Boolean = false,
    val totalDurationSeconds: Double = 0.0,
    val errorCount: Int = 0
) {
    val hasError: Boolean get() = errorCount > 0 || toolCalls.any { it.isError }
    val count: Int get() = toolCalls.size
    val isSpamBatch: Boolean get() = toolCalls.size >= 3

    val readCount: Int get() = countMatchingTools(setOf("read_file", "readfile", "read", "view_file", "cat"))
    val writeCount: Int get() = countMatchingTools(setOf("write_file", "writefile", "write", "create_file", "save_file"))
    val editCount: Int get() = countMatchingTools(setOf("edit_file", "editfile", "edit", "modify_file", "patch_file", "apply_patch"))
    val commandCount: Int get() = countMatchingTools(setOf("run_command", "runcommand", "run", "execute_command", "bash", "sh", "terminal", "shell", "exec", "run_cmd"))
    val searchCount: Int get() = countMatchingTools(setOf("search_web", "searchweb", "web_search", "search", "google_search"))
    val subagentCount: Int get() = countMatchingTools(setOf("invoke_subagent", "invokesubagent", "define_subagent", "send_message", "swarm", "subagent", "delegate", "agent"))

    private fun countMatchingTools(matchingNames: Set<String>): Int {
        return toolCalls.count {
            val name = it.toolName.removePrefix("default_api:").removePrefix("tools:").lowercase()
            name in matchingNames
        }
    }
}

/**
 * Lifecycle states of an agent member in a collaborative native swarm.
 */
enum class SwarmWorkerState {
    WAITING,
    WORKING,
    COMPLETED,
    FAILED,
    STOPPED,
    KILLED
}

/**
 * Worker member in an active agent swarm.
 */
data class SwarmWorker(
    val name: String,
    val role: String = "",
    val brief: String = "",
    val model: String = "",
    val state: SwarmWorkerState = SwarmWorkerState.WORKING,
    val workspaceMode: String = "inherit",
    val lastPostSnippet: String = "",
    val activeTurnSeconds: Double = 0.0,
    val currentTask: String = "",
    val thinking: String = "",
    val logUri: String? = null,
    val isSubagent: Boolean = false,
    val lastUpdated: Long = System.currentTimeMillis()
)

/**
 * Structured transcript record from a subagent transcript.jsonl stream.
 */
sealed class SubagentTranscriptEntry {
    abstract val stepIndex: Int
    abstract val timestamp: Long

    data class Thought(
        override val stepIndex: Int,
        override val timestamp: Long,
        val thoughtText: String,
        val isFinished: Boolean = false
    ) : SubagentTranscriptEntry()

    data class ToolDispatch(
        override val stepIndex: Int,
        override val timestamp: Long,
        val toolName: String,
        val argsJson: String
    ) : SubagentTranscriptEntry()

    data class ToolExecutionResult(
        override val stepIndex: Int,
        override val timestamp: Long,
        val output: String,
        val isError: Boolean = false
    ) : SubagentTranscriptEntry()

    data class AgentNarration(
        override val stepIndex: Int,
        override val timestamp: Long,
        val text: String
    ) : SubagentTranscriptEntry()
}

/**
 * Inter-agent message broadcast on the shared swarm message board.
 */
data class SwarmBoardMessage(
    val seq: Int,
    val sender: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val targetMention: String? = null,
    val isThinking: Boolean = false,
    val isError: Boolean = false
)

/**
 * High-level swarm collaboration session state.
 */
data class SwarmSession(
    val title: String = "",
    val goalLine: String = "",
    val workers: List<SwarmWorker> = emptyList(),
    val board: List<SwarmBoardMessage> = emptyList(),
    val isActive: Boolean = false
) {
    val activeWorkerCount: Int get() = workers.count { it.state == SwarmWorkerState.WORKING }
}

/**
 * Staged pipeline phase descriptor for run_workflow orchestration.
 */
data class WorkflowPhase(
    val name: String,
    val isCurrent: Boolean = false,
    val isCompleted: Boolean = false,
    val activeAgents: Int = 0,
    val totalAgents: Int = 0
)

/**
 * Unified timeline items rendered in the message list.
 */
sealed class TimelineItem {
    abstract val id: String

    data class UserItem(
        val message: ChatMessage.User
    ) : TimelineItem() {
        override val id: String get() = message.id
    }

    data class AgentItem(
        val message: ChatMessage.Agent
    ) : TimelineItem() {
        override val id: String get() = message.id
    }

    data class ActionStepperItem(
        val cluster: ToolCluster
    ) : TimelineItem() {
        override val id: String get() = cluster.id
    }

    data class NoticeItem(
        val message: ChatMessage.SystemNotice
    ) : TimelineItem() {
        override val id: String get() = message.id
    }

    data class BtwItem(
        val message: ChatMessage.Btw
    ) : TimelineItem() {
        override val id: String get() = message.id
    }
}

/**
 * Collapses adjacent ChatMessage.Tool executions into a single ActionStepperItem,
 * and couples adjacent clusters to completely eliminate action box spam in the timeline.
 */
fun List<ChatMessage>.clusterAdjacentTools(): List<TimelineItem> {
    if (isEmpty()) return emptyList()
    val rawTimeline = mutableListOf<TimelineItem>()
    val currentToolBatch = mutableListOf<ToolCall>()
    val seenIds = HashSet<String>()

    fun uniqueTimelineId(baseId: String): String {
        if (seenIds.add(baseId)) return baseId
        var suffix = 2
        while (true) {
            val candidate = "$baseId#$suffix"
            if (seenIds.add(candidate)) return candidate
            suffix++
        }
    }

    fun flushTools() {
        if (currentToolBatch.isNotEmpty()) {
            val tools = currentToolBatch.toList()
            val isExecuting = tools.any { it.isExecuting }
            val totalDuration = tools.sumOf { it.durationSeconds }
            val errorCount = tools.count { it.isError }
            val clusterId = uniqueTimelineId(tools.firstOrNull()?.id ?: UUID.randomUUID().toString())
            rawTimeline.add(
                TimelineItem.ActionStepperItem(
                    cluster = ToolCluster(
                        id = clusterId,
                        toolCalls = tools,
                        isExecuting = isExecuting,
                        totalDurationSeconds = totalDuration,
                        errorCount = errorCount
                    )
                )
            )
            currentToolBatch.clear()
        }
    }

    for (msg in this) {
        when (msg) {
            is ChatMessage.Tool -> {
                val cleanName = msg.toolCall.toolName
                    .removePrefix("default_api:")
                    .removePrefix("tools:")
                    .lowercase()
                val isIsolatedTool = cleanName == "ask_question" ||
                    ((cleanName == "write_file" || cleanName == "create_file") &&
                        parseArtifactFromWriteFile(msg.toolCall.parametersJson) != null)
                if (isIsolatedTool) {
                    flushTools()
                    currentToolBatch.add(msg.toolCall)
                    flushTools()
                } else {
                    currentToolBatch.add(msg.toolCall)
                }
            }
            is ChatMessage.User -> {
                flushTools()
                val uid = uniqueTimelineId(msg.id)
                rawTimeline.add(TimelineItem.UserItem(if (uid == msg.id) msg else msg.copy(id = uid)))
            }
            is ChatMessage.Agent -> {
                flushTools()
                val uid = uniqueTimelineId(msg.id)
                rawTimeline.add(TimelineItem.AgentItem(if (uid == msg.id) msg else msg.copy(id = uid)))
            }
            is ChatMessage.SystemNotice -> {
                flushTools()
                val uid = uniqueTimelineId(msg.id)
                rawTimeline.add(TimelineItem.NoticeItem(if (uid == msg.id) msg else msg.copy(id = uid)))
            }
            is ChatMessage.Btw -> {
                flushTools()
                val uid = uniqueTimelineId(msg.id)
                rawTimeline.add(TimelineItem.BtwItem(if (uid == msg.id) msg else msg.copy(id = uid)))
            }
        }
    }
    flushTools()
    return rawTimeline
}

/**
 * Parses `questions` from an `ask_question` tool's parameters JSON.
 * Returns an empty list on blank or malformed JSON.
 */
fun parseAskQuestionItems(parametersJson: String): List<AskQuestionItem> {
    if (parametersJson.isBlank()) return emptyList()
    return try {
        val root = JSONObject(parametersJson)
        val questionsArray: JSONArray = root.optJSONArray("questions") ?: return emptyList()
        val result = mutableListOf<AskQuestionItem>()
        for (i in 0 until questionsArray.length()) {
            val qObj = questionsArray.optJSONObject(i) ?: continue
            val question = qObj.optString("question", "").trim()
            if (question.isEmpty()) continue
            val isMultiSelect = qObj.optBoolean("is_multi_select", false) ||
                qObj.optBoolean("isMultiSelect", false)
            val optionsArray = qObj.optJSONArray("options") ?: continue
            val options = mutableListOf<String>()
            for (j in 0 until optionsArray.length()) {
                when (val rawOpt = optionsArray.opt(j)) {
                    is String -> {
                        val trimmed = rawOpt.trim()
                        if (trimmed.isNotEmpty()) options.add(trimmed)
                    }
                    is JSONObject -> {
                        val label = rawOpt.optString("label", "")
                            .ifBlank { rawOpt.optString("title", "") }
                            .trim()
                        if (label.isNotEmpty()) options.add(label)
                    }
                }
            }
            if (options.isEmpty()) continue
            result.add(
                AskQuestionItem(
                    question = question,
                    options = options,
                    isMultiSelect = isMultiSelect
                )
            )
        }
        result
    } catch (_: Exception) {
        emptyList()
    }
}

/**
 * Parses `steps` from an `update_steps` tool's parameters JSON.
 * Returns an empty list on blank or malformed JSON.
 */
fun parseChecklistSteps(parametersJson: String): List<ChecklistStep> {
    if (parametersJson.isBlank()) return emptyList()
    return try {
        val root = JSONObject(parametersJson)
        val stepsArray: JSONArray = root.optJSONArray("steps") ?: return emptyList()
        val result = mutableListOf<ChecklistStep>()
        for (i in 0 until stepsArray.length()) {
            val stepObj = stepsArray.optJSONObject(i) ?: continue
            val title = stepObj.optString("title", "").trim()
            if (title.isEmpty()) continue
            val status = stepObj.optString("status", "pending").ifBlank { "pending" }
            result.add(ChecklistStep(title = title, status = status))
        }
        result
    } catch (_: Exception) {
        emptyList()
    }
}

/**
 * Parses an [ArtifactItem] from a `write_file` (or `create_file`) tool's parameters JSON.
 * Returns `null` if JSON is malformed, `Path` is blank, `ArtifactMetadata` is absent,
 * or both `UserFacing` and `RequestFeedback` are `false`.
 */
fun parseArtifactFromWriteFile(
    parametersJson: String,
    id: String = "",
    timestamp: Long = System.currentTimeMillis()
): ArtifactItem? {
    if (parametersJson.isBlank()) return null
    return try {
        val root = JSONObject(parametersJson)
        val metadata = root.optJSONObject("ArtifactMetadata")
            ?: root.optJSONObject("artifact_metadata")
            ?: return null

        val userFacing = if (metadata.has("UserFacing")) {
            metadata.optBoolean("UserFacing", false)
        } else {
            metadata.optBoolean("user_facing", false)
        }
        val requestFeedback = if (metadata.has("RequestFeedback")) {
            metadata.optBoolean("RequestFeedback", false)
        } else {
            metadata.optBoolean("request_feedback", false)
        }
        if (!userFacing && !requestFeedback) return null

        val path = root.optString("Path", "").ifBlank { root.optString("path", "") }.trim()
        if (path.isEmpty()) return null

        val content = root.optString("Content", "").ifEmpty { root.optString("content", "") }
        val summary = metadata.optString("Summary", "").ifBlank { metadata.optString("summary", "") }.trim()
        val fileName = path.substringAfterLast('/').substringAfterLast('\\')
        val title = fileName.ifBlank { path }
        val extension = if (fileName.contains('.')) {
            fileName.substringAfterLast('.', "").lowercase()
        } else {
            ""
        }
        ArtifactItem(
            id = id.ifBlank { path },
            path = path,
            title = title,
            summary = summary,
            userFacing = userFacing,
            requestFeedback = requestFeedback,
            content = content,
            extension = extension,
            timestamp = timestamp,
            isReviewed = false
        )
    } catch (_: Exception) {
        null
    }
}
