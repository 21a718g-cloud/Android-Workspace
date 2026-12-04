package com.androidworkspace.ui.chat

sealed class SlashCommand {
    object ClearOrReset : SlashCommand()
    object Help : SlashCommand()
    object Status : SlashCommand()
    object Cost : SlashCommand()
    data class Model(val modelId: String) : SlashCommand()
    object Boost : SlashCommand()
    object Compact : SlashCommand()
    object Login : SlashCommand()
    object Logout : SlashCommand()
    data class Voice(val mode: String = "") : SlashCommand()
    data class Terminal(val command: String = "") : SlashCommand()
    data class Teamwork(val task: String = "") : SlashCommand()
    data class Goal(val milestone: String = "") : SlashCommand()
    data class Plan(val planText: String = "") : SlashCommand()
    data class Schedule(val scheduleText: String = "") : SlashCommand()
    data class Browser(val query: String = "") : SlashCommand()
    data class GrillMe(val topic: String = "") : SlashCommand()
    data class Learn(val lesson: String = "") : SlashCommand()
    data class Workflow(val scriptOrArgs: String = "") : SlashCommand()
    data class Swarm(val task: String = "") : SlashCommand()
    data class Thinking(val mode: String = "") : SlashCommand()
    data class Btw(val question: String = "") : SlashCommand()
    object Context : SlashCommand()
    object Usage : SlashCommand()
    object Diff : SlashCommand()
    data class CodeSearch(val query: String = "") : SlashCommand()
    data class Effort(val level: String = "") : SlashCommand()
    data class Copy(val target: String = "") : SlashCommand()
    data class Rename(val newTitle: String = "") : SlashCommand()
    data class PluginCommand(
        val pluginName: String,
        val commandName: String,
        val args: String = "",
        val rawCommand: String
    ) : SlashCommand()
    data class Unknown(val commandName: String) : SlashCommand()
}

object ChatSlashCommandParser {
    private val PLUGIN_COMMAND_REGEX = Regex("""^/([a-zA-Z0-9_-]+):([a-zA-Z0-9_-]+)$""")

    fun parse(rawInput: String): SlashCommand? {
        val trimmed = rawInput.trim()
        if (!trimmed.startsWith("/")) return null
        val parts = trimmed.split(Regex("""\s+"""), limit = 2)
        val rawCmd = parts[0]
        val cmd = rawCmd.lowercase()
        val arg = if (parts.size > 1) parts[1].trim() else ""
        return when (cmd) {
            "/clear", "/reset" -> SlashCommand.ClearOrReset
            "/help" -> SlashCommand.Help
            "/status" -> SlashCommand.Status
            "/cost" -> SlashCommand.Cost
            "/model" -> SlashCommand.Model(arg)
            "/boost" -> SlashCommand.Boost
            "/compact" -> SlashCommand.Compact
            "/login" -> SlashCommand.Login
            "/logout" -> SlashCommand.Logout
            "/voice" -> SlashCommand.Voice(arg)
            "/terminal" -> SlashCommand.Terminal(arg)
            "/teamwork" -> SlashCommand.Teamwork(arg)
            "/goal" -> SlashCommand.Goal(arg)
            "/plan" -> SlashCommand.Plan(arg)
            "/schedule" -> SlashCommand.Schedule(arg)
            "/browser" -> SlashCommand.Browser(arg)
            "/grill-me" -> SlashCommand.GrillMe(arg)
            "/learn" -> SlashCommand.Learn(arg)
            "/workflow" -> SlashCommand.Workflow(arg)
            "/swarm" -> SlashCommand.Swarm(arg)
            "/thinking" -> SlashCommand.Thinking(arg)
            "/btw" -> SlashCommand.Btw(arg)
            "/context" -> SlashCommand.Context
            "/usage" -> SlashCommand.Usage
            "/diff" -> SlashCommand.Diff
            "/codesearch", "/cs", "/search" -> SlashCommand.CodeSearch(arg)
            "/effort" -> SlashCommand.Effort(arg)
            "/copy" -> SlashCommand.Copy(arg)
            "/rename" -> SlashCommand.Rename(arg)
            else -> {
                val pluginMatch = PLUGIN_COMMAND_REGEX.matchEntire(rawCmd)
                if (pluginMatch != null) {
                    SlashCommand.PluginCommand(
                        pluginName = pluginMatch.groupValues[1],
                        commandName = pluginMatch.groupValues[2],
                        args = arg,
                        rawCommand = rawCmd
                    )
                } else {
                    SlashCommand.Unknown(cmd)
                }
            }
        }
    }
}
