package com.androidworkspace.ui.chat

import com.androidworkspace.model.ChatMessage
import com.androidworkspace.model.ResolvedAction
import com.androidworkspace.model.TimelineItem
import com.androidworkspace.model.ToolActionType
import com.androidworkspace.model.ToolCall
import com.androidworkspace.model.ToolCluster
import com.androidworkspace.model.clusterAdjacentTools
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * ActionResolver: Core engine for tool action parsing, verb resolution, target extraction,
 * and timeline clustering in AgyConsole.
 *
 * Implemented with 100% null-safety and malformed JSON resilience.
 */
object ActionResolver {

    private const val DEFAULT_MAX_TARGET_LENGTH = 40

    /**
     * Resolves a [ToolCall] domain object into a humanized [ResolvedAction].
     */
    fun resolve(toolCall: ToolCall?): ResolvedAction {
        if (toolCall == null) {
            return ResolvedAction(
                type = ToolActionType.GENERIC,
                verb = "Executed",
                target = "Action",
                detail = "",
                isExecuting = false,
                isError = false,
                durationSeconds = 0.0,
                durationText = "",
                toolName = ""
            )
        }

        return resolve(
            toolName = toolCall.toolName,
            parametersJson = toolCall.parametersJson,
            isExecuting = toolCall.isExecuting,
            isError = toolCall.isError,
            durationSeconds = toolCall.durationSeconds
        )
    }

    /**
     * Inspects [toolName] and [parametersJson] along with optional execution metadata
     * to produce a fully populated [ResolvedAction].
     */
    fun resolve(
        toolName: String?,
        parametersJson: String?,
        isExecuting: Boolean = false,
        isError: Boolean = false,
        durationSeconds: Double = 0.0
    ): ResolvedAction {
        val safeToolName = toolName?.trim().orEmpty()
        val safeParams = parametersJson?.trim().orEmpty()

        val actionType = resolveActionType(safeToolName)
        val verb = resolveVerb(actionType)
        val target = extractTarget(safeToolName, safeParams, actionType, DEFAULT_MAX_TARGET_LENGTH)
        val durationText = formatDuration(durationSeconds)

        return ResolvedAction(
            type = actionType,
            verb = verb,
            target = target,
            detail = safeParams,
            isExecuting = isExecuting,
            isError = isError,
            durationSeconds = durationSeconds,
            durationText = durationText,
            toolName = safeToolName
        )
    }

    /**
     * Overload for 2-parameter resolution matching standard architectural signature.
     */
    fun resolve(toolName: String?, parametersJson: String?): ResolvedAction {
        return resolve(
            toolName = toolName,
            parametersJson = parametersJson,
            isExecuting = false,
            isError = false,
            durationSeconds = 0.0
        )
    }

    /**
     * Resolves the [ToolActionType] from an arbitrary tool name, stripping default prefixes
     * and matching canonical CLI/API actions.
     */
    fun resolveActionType(toolName: String?): ToolActionType {
        if (toolName.isNullOrBlank()) return ToolActionType.GENERIC

        val cleanName = toolName.trim()
            .removePrefix("default_api:")
            .removePrefix("tools:")
            .lowercase(Locale.US)

        return when {
            // Read
            cleanName == "read_file" || cleanName == "readfile" || cleanName == "read" ||
                    cleanName == "view_file" || cleanName == "cat" -> ToolActionType.READ

            // Edit
            cleanName == "edit_file" || cleanName == "editfile" || cleanName == "edit" ||
                    cleanName == "modify_file" || cleanName == "patch_file" ||
                    cleanName == "apply_patch" || cleanName == "replace_file_content" ||
                    cleanName == "multi_replace_file_content" || cleanName == "sed_file" -> ToolActionType.EDIT

            // Write
            cleanName == "write_file" || cleanName == "writefile" || cleanName == "write" ||
                    cleanName == "create_file" || cleanName == "save_file" ||
                    cleanName == "write_to_file" -> ToolActionType.WRITE

            // Command / Run
            cleanName == "run_command" || cleanName == "runcommand" || cleanName == "run" ||
                    cleanName == "execute_command" || cleanName == "bash" || cleanName == "sh" ||
                    cleanName == "terminal" || cleanName == "shell" || cleanName == "exec" ||
                    cleanName == "run_cmd" -> ToolActionType.COMMAND

            // Search
            cleanName == "search_web" || cleanName == "searchweb" || cleanName == "web_search" ||
                    cleanName == "search" || cleanName == "google_search" ||
                    cleanName == "grep_search" || cleanName == "find_by_name" -> ToolActionType.SEARCH

            // Subagent / Delegation
            cleanName == "invoke_subagent" || cleanName == "invokesubagent" ||
                    cleanName == "define_subagent" || cleanName == "send_message" ||
                    cleanName == "post_message" ||
                    cleanName == "swarm" || cleanName == "subagent" || cleanName == "delegate" ||
                    cleanName == "agent" || cleanName == "run_workflow" ||
                    cleanName == "manage_subagents" || cleanName == "browser_subagent" -> ToolActionType.SUBAGENT

            else -> ToolActionType.GENERIC
        }
    }

    /**
     * Returns the humanized past-tense verb corresponding to an action type.
     */
    fun resolveVerb(actionType: ToolActionType): String = when (actionType) {
        ToolActionType.READ -> "Read"
        ToolActionType.EDIT -> "Edited"
        ToolActionType.WRITE -> "Wrote"
        ToolActionType.COMMAND -> "Ran"
        ToolActionType.SEARCH -> "Searched"
        ToolActionType.SUBAGENT -> "Delegated"
        ToolActionType.GENERIC -> "Executed"
    }

    /**
     * Returns the humanized verb for a given tool name and execution state.
     */
    fun resolveVerb(toolName: String?, isExecuting: Boolean = false): String {
        val actionType = resolveActionType(toolName)
        val pastVerb = resolveVerb(actionType)
        return if (isExecuting) ResolvedAction.activeVerb(pastVerb) else pastVerb
    }

    /**
     * Extracts a concise target label (filename, command, search query, subagent) from parameters.
     */
    fun extractTarget(
        toolName: String?,
        parametersJson: String?,
        maxLength: Int = DEFAULT_MAX_TARGET_LENGTH
    ): String {
        val actionType = resolveActionType(toolName)
        return extractTarget(toolName, parametersJson, actionType, maxLength)
    }

    /**
     * Alias for [extractTarget] matching naming conventions in UI components.
     */
    fun extractTargetLabel(
        toolName: String?,
        parametersJson: String?,
        maxLength: Int = DEFAULT_MAX_TARGET_LENGTH
    ): String = extractTarget(toolName, parametersJson, maxLength)

    /**
     * Extracts target with known [ToolActionType] optimization.
     */
    fun extractTarget(
        toolName: String?,
        parametersJson: String?,
        actionType: ToolActionType,
        maxLength: Int = DEFAULT_MAX_TARGET_LENGTH
    ): String {
        val safeToolName = toolName?.trim().orEmpty()
        val safeJson = parametersJson?.trim().orEmpty()

        if (safeJson.isBlank()) {
            return truncate(humanizeToolName(safeToolName), maxLength)
        }

        return when (actionType) {
            ToolActionType.READ,
            ToolActionType.EDIT,
            ToolActionType.WRITE -> {
                val rawPath = extractJsonStringField(safeJson, "Path", "path", "file_path", "filePath", "file", "filename")
                if (!rawPath.isNullOrBlank()) {
                    truncate(extractFileName(rawPath), maxLength)
                } else {
                    extractGenericTarget(safeToolName, safeJson, maxLength)
                }
            }

            ToolActionType.COMMAND -> {
                val summary = extractJsonStringField(safeJson, "toolSummary", "tool_summary", "summary")
                if (!summary.isNullOrBlank()) {
                    truncate(summary, maxLength)
                } else {
                    val cmd = extractJsonStringField(safeJson, "CommandLine", "commandLine", "command", "cmd")
                    if (!cmd.isNullOrBlank()) {
                        val firstLine = cmd.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: cmd.trim()
                        truncate(firstLine, maxLength)
                    } else {
                        extractGenericTarget(safeToolName, safeJson, maxLength)
                    }
                }
            }

            ToolActionType.SEARCH -> {
                val query = extractJsonStringField(safeJson, "query", "search_query", "Query", "q", "term", "pattern", "Pattern")
                if (!query.isNullOrBlank()) {
                    truncate(query, maxLength)
                } else {
                    extractGenericTarget(safeToolName, safeJson, maxLength)
                }
            }

            ToolActionType.SUBAGENT -> {
                val action = extractJsonStringField(safeJson, "action", "Action")
                val rawName = extractJsonStringField(safeJson, "name", "TypeName", "Name", "Recipient", "recipient", "subagent_name", "agent_name", "sender")
                val role = extractJsonStringField(safeJson, "Role", "role")
                val resolvedRoleAsName = rawName.equals("self", ignoreCase = true) && !role.isNullOrBlank()
                val name = if (resolvedRoleAsName) role else rawName
                val brief = if (resolvedRoleAsName) {
                    extractJsonStringField(safeJson, "brief", "task", "prompt", "Prompt", "Description", "description", "Message", "message", "text", "title", "model")
                } else {
                    extractJsonStringField(safeJson, "brief", "task", "prompt", "Prompt", "Role", "role", "Description", "description", "Message", "message", "text", "title", "model")
                }
                when {
                    !action.isNullOrBlank() && !name.isNullOrBlank() -> {
                        val combined = "$action $name"
                        truncate(combined, maxLength)
                    }
                    !action.isNullOrBlank() && !brief.isNullOrBlank() -> {
                        val combined = "$action ($brief)"
                        truncate(combined, maxLength)
                    }
                    !name.isNullOrBlank() && !brief.isNullOrBlank() -> {
                        val combined = "$name ($brief)"
                        truncate(combined, maxLength)
                    }
                    !name.isNullOrBlank() -> truncate(name, maxLength)
                    !brief.isNullOrBlank() -> truncate(brief, maxLength)
                    !action.isNullOrBlank() -> truncate(action, maxLength)
                    else -> extractGenericTarget(safeToolName, safeJson, maxLength)
                }
            }

            ToolActionType.GENERIC -> {
                extractGenericTarget(safeToolName, safeJson, maxLength)
            }
        }
    }

    /**
     * Fallback target extractor checking prioritized common keys.
     */
    private fun extractGenericTarget(
        toolName: String,
        json: String,
        maxLength: Int
    ): String {
        val candidate = extractJsonStringField(
            json,
            "toolSummary",
            "Description",
            "description",
            "Role",
            "role",
            "query",
            "Path",
            "path",
            "Prompt",
            "prompt",
            "CommandLine",
            "command",
            "cmd",
            "name",
            "message"
        )

        return if (!candidate.isNullOrBlank()) {
            if (candidate.contains('/') || candidate.contains('\\')) {
                val base = extractFileName(candidate)
                if (base.isNotBlank()) truncate(base, maxLength) else truncate(candidate, maxLength)
            } else {
                val firstLine = candidate.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: candidate.trim()
                truncate(firstLine, maxLength)
            }
        } else {
            truncate(humanizeToolName(toolName), maxLength)
        }
    }

    /**
     * Extracts a string field from JSON safely using JSONObject with fallback regex parsing
     * so that unit tests on local JVM pass even when Android SDK stubs return defaults.
     */
    internal fun extractJsonStringField(json: String, vararg keys: String): String? {
        if (json.isBlank()) return null

        // 1. Safe JSONObject parsing
        val fromJsonObj = runCatching {
            val obj = JSONObject(json)
            for (key in keys) {
                if (obj.has(key)) {
                    val value = obj.optString(key, "").trim()
                    if (value.isNotBlank() && value != "null") return@runCatching value
                }
            }
            null
        }.getOrNull()

        if (!fromJsonObj.isNullOrBlank()) return fromJsonObj

        // 2. Fallback regex parsing (defensive against SDK stub stubs & lightly malformed JSON)
        for (key in keys) {
            val pattern = Regex("\"$key\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"", RegexOption.IGNORE_CASE)
            val match = pattern.find(json)
            if (match != null) {
                val raw = match.groupValues[1]
                val unescaped = raw
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
                    .replace("\\n", "\n")
                    .replace("\\r", "\r")
                    .replace("\\t", "\t")
                    .trim()
                if (unescaped.isNotBlank() && unescaped != "null") return unescaped
            }
        }

        return null
    }

    /**
     * Extracts filename / basename from a Unix or Windows path.
     */
    fun extractFileName(path: String?): String {
        if (path.isNullOrBlank()) return ""
        val trimmed = path.trim().replace('\\', '/').trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return trimmed.substringAfterLast('/')
    }

    /**
     * Truncates text safely up to [maxLength] characters.
     */
    fun truncate(text: String?, maxLength: Int = DEFAULT_MAX_TARGET_LENGTH): String {
        if (text.isNullOrBlank()) return ""
        val trimmed = text.trim()
        return if (trimmed.length > maxLength) trimmed.take(maxLength) else trimmed
    }

    /**
     * Truncates text with an ellipsis if it exceeds [maxLength].
     */
    fun truncateWithEllipsis(text: String?, maxLength: Int = DEFAULT_MAX_TARGET_LENGTH): String {
        if (text.isNullOrBlank()) return ""
        val trimmed = text.trim()
        if (trimmed.length <= maxLength) return trimmed
        if (maxLength <= 3) return trimmed.take(maxLength)
        return "${trimmed.take(maxLength - 3)}..."
    }

    /**
     * Formats duration in seconds to Antigravity / Claude representation:
     * - <= 0.0 -> ""
     * - >= 60s -> "3m" or "3m 12s"
     * - >= 1s -> "15s"
     * - < 1s -> "0.5s"
     */
    fun formatDuration(seconds: Double): String {
        if (seconds.isNaN() || seconds.isInfinite() || seconds <= 0.0) return ""
        val totalSeconds = seconds.toLong()
        val minutes = totalSeconds / 60
        val remSecs = totalSeconds % 60
        return when {
            minutes > 0 && remSecs > 0 -> "${minutes}m ${remSecs}s"
            minutes > 0 -> "${minutes}m"
            totalSeconds >= 1 -> "${totalSeconds}s"
            else -> String.format(Locale.US, "%.1fs", seconds)
        }
    }

    /**
     * Backward-compatible alias for [formatDuration].
     */
    fun formatThoughtDuration(seconds: Double): String = formatDuration(seconds)

    /**
     * Backward-compatible alias for [extractTarget].
     */
    fun extractBracketText(toolName: String?, paramsJson: String?): String =
        extractTarget(toolName, paramsJson, DEFAULT_MAX_TARGET_LENGTH)

    /**
     * Converts a raw tool name (e.g. "default_api:run_command") to clean title case ("Run Command").
     */
    fun humanizeToolName(toolName: String?): String {
        if (toolName.isNullOrBlank()) return "Action"
        val clean = toolName.trim()
            .removePrefix("default_api:")
            .removePrefix("tools:")
            .replace("_", " ")
            .replace("-", " ")

        return clean.split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
            }
            .ifBlank { "Action" }
    }

    /**
     * Groups adjacent [ChatMessage.Tool] items into unified [TimelineItem.ActionStepperItem] clusters.
     */
    fun clusterChatMessages(messages: List<ChatMessage>?): List<TimelineItem> {
        return (messages ?: emptyList()).clusterAdjacentTools()
    }

    /**
     * Clusters a list of [ToolCall] items into a single or grouped [ToolCluster] representation.
     */
    fun clusterAdjacentToolCalls(toolCalls: List<ToolCall>?): List<ToolCluster> {
        if (toolCalls.isNullOrEmpty()) return emptyList()
        val isExecuting = toolCalls.any { it.isExecuting }
        val totalDuration = toolCalls.sumOf { it.durationSeconds }
        val errorCount = toolCalls.count { it.isError }
        val clusterId = toolCalls.firstOrNull()?.id ?: UUID.randomUUID().toString()

        return listOf(
            ToolCluster(
                id = clusterId,
                toolCalls = toolCalls,
                isExecuting = isExecuting,
                totalDurationSeconds = totalDuration,
                errorCount = errorCount
            )
        )
    }
}
