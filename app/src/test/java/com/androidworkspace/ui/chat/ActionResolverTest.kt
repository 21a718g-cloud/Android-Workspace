package com.androidworkspace.ui.chat

import com.androidworkspace.model.ChatMessage
import com.androidworkspace.model.ResolvedAction
import com.androidworkspace.model.TimelineItem
import com.androidworkspace.model.ToolActionType
import com.androidworkspace.model.ToolCall
import com.androidworkspace.model.ToolCluster
import com.androidworkspace.model.clusterAdjacentTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Robust, comprehensive unit test suite for [ActionResolver], [ResolvedAction],
 * and adjacent tool clustering logic in AgyConsole.
 *
 * Covers:
 * 1. Verb resolution across canonical tool names (read, edit, write, run, search, delegate, generic).
 * 2. Active present continuous verb conjugation for streaming/running states.
 * 3. Target parameter extraction across various JSON schemas and field keys.
 * 4. Truncation rules (exact truncation, ellipsis, edge lengths).
 * 5. Duration formatting (seconds, minutes, sub-seconds).
 * 6. Timeline clustering: adjacent ToolCalls collapsed into unified ActionStepper clusters.
 * 7. Null safety, malformed JSON resilience, and extreme edge cases.
 */
class ActionResolverTest {

    // =========================================================================
    // 1. Verb Resolution & Action Type Mapping
    // =========================================================================

    @Test
    fun testResolveActionType_readFileVariants() {
        val readVariants = listOf(
            "read_file",
            "default_api:read_file",
            "tools:read_file",
            "readfile",
            "read",
            "view_file",
            "cat",
            "READ_FILE",
            "  read_file  "
        )
        for (tool in readVariants) {
            val type = ActionResolver.resolveActionType(tool)
            assertEquals("Expected READ for $tool", ToolActionType.READ, type)
            assertEquals("Expected 'Read' verb for $tool", "Read", ActionResolver.resolveVerb(type))
            assertEquals("Expected 'Reading' active verb for $tool", "Reading", ActionResolver.resolveVerb(tool, isExecuting = true))
        }
    }

    @Test
    fun testResolveActionType_editFileVariants() {
        val editVariants = listOf(
            "edit_file",
            "default_api:edit_file",
            "tools:edit_file",
            "editfile",
            "edit",
            "modify_file",
            "patch_file",
            "apply_patch",
            "EDIT_FILE"
        )
        for (tool in editVariants) {
            val type = ActionResolver.resolveActionType(tool)
            assertEquals("Expected EDIT for $tool", ToolActionType.EDIT, type)
            assertEquals("Expected 'Edited' verb for $tool", "Edited", ActionResolver.resolveVerb(type))
            assertEquals("Expected 'Editing' active verb for $tool", "Editing", ActionResolver.resolveVerb(tool, isExecuting = true))
        }
    }

    @Test
    fun testResolveActionType_writeFileVariants() {
        val writeVariants = listOf(
            "write_file",
            "default_api:write_file",
            "tools:write_file",
            "writefile",
            "write",
            "create_file",
            "save_file",
            "WRITE_FILE"
        )
        for (tool in writeVariants) {
            val type = ActionResolver.resolveActionType(tool)
            assertEquals("Expected WRITE for $tool", ToolActionType.WRITE, type)
            assertEquals("Expected 'Wrote' verb for $tool", "Wrote", ActionResolver.resolveVerb(type))
            assertEquals("Expected 'Writing' active verb for $tool", "Writing", ActionResolver.resolveVerb(tool, isExecuting = true))
        }
    }

    @Test
    fun testResolveActionType_runCommandVariants() {
        val runVariants = listOf(
            "run_command",
            "default_api:run_command",
            "tools:run_command",
            "runcommand",
            "run",
            "execute_command",
            "bash",
            "sh",
            "terminal",
            "shell",
            "exec",
            "run_cmd",
            "RUN_COMMAND"
        )
        for (tool in runVariants) {
            val type = ActionResolver.resolveActionType(tool)
            assertEquals("Expected COMMAND for $tool", ToolActionType.COMMAND, type)
            assertEquals("Expected 'Ran' verb for $tool", "Ran", ActionResolver.resolveVerb(type))
            assertEquals("Expected 'Running' active verb for $tool", "Running", ActionResolver.resolveVerb(tool, isExecuting = true))
        }
    }

    @Test
    fun testResolveActionType_searchWebVariants() {
        val searchVariants = listOf(
            "search_web",
            "default_api:search_web",
            "tools:search_web",
            "searchweb",
            "web_search",
            "search",
            "google_search",
            "SEARCH_WEB"
        )
        for (tool in searchVariants) {
            val type = ActionResolver.resolveActionType(tool)
            assertEquals("Expected SEARCH for $tool", ToolActionType.SEARCH, type)
            assertEquals("Expected 'Searched' verb for $tool", "Searched", ActionResolver.resolveVerb(type))
            assertEquals("Expected 'Searching' active verb for $tool", "Searching", ActionResolver.resolveVerb(tool, isExecuting = true))
        }
    }

    @Test
    fun testResolveActionType_invokeSubagentVariants() {
        val subagentVariants = listOf(
            "invoke_subagent",
            "default_api:invoke_subagent",
            "tools:invoke_subagent",
            "invokesubagent",
            "define_subagent",
            "send_message",
            "swarm",
            "subagent",
            "delegate",
            "agent",
            "INVOKE_SUBAGENT"
        )
        for (tool in subagentVariants) {
            val type = ActionResolver.resolveActionType(tool)
            assertEquals("Expected SUBAGENT for $tool", ToolActionType.SUBAGENT, type)
            assertEquals("Expected 'Delegated' verb for $tool", "Delegated", ActionResolver.resolveVerb(type))
            assertEquals("Expected 'Delegating' active verb for $tool", "Delegating", ActionResolver.resolveVerb(tool, isExecuting = true))
        }
    }

    @Test
    fun testResolveActionType_unknownAndFallbackTools() {
        val unknownTools = listOf(
            "custom_tool",
            "unknown_action",
            "do_something",
            "git_commit"
        )
        for (tool in unknownTools) {
            val type = ActionResolver.resolveActionType(tool)
            assertEquals(ToolActionType.GENERIC, type)
            assertEquals("Executed", ActionResolver.resolveVerb(type))
            assertEquals("Executing", ActionResolver.resolveVerb(tool, isExecuting = true))
        }

        // Null, empty, blank
        assertEquals(ToolActionType.GENERIC, ActionResolver.resolveActionType(null))
        assertEquals(ToolActionType.GENERIC, ActionResolver.resolveActionType(""))
        assertEquals(ToolActionType.GENERIC, ActionResolver.resolveActionType("   "))
    }

    // =========================================================================
    // 2. Target Parameter Extraction
    // =========================================================================

    @Test
    fun testExtractTarget_readFile_extractsFilenameBasename() {
        val jsonWithPath = """{"Path": "/data/data/com.termux/files/home/MainActivity.kt"}"""
        val target = ActionResolver.extractTarget("read_file", jsonWithPath)
        assertEquals("MainActivity.kt", target)

        // Lowercase path
        val jsonWithLowerPath = """{"path": "src/test/resources/sample.json"}"""
        assertEquals("sample.json", ActionResolver.extractTarget("read_file", jsonWithLowerPath))

        // Windows-style path with backslashes
        val jsonWithWinPath = """{"filePath": "C:\\Users\\AndroidDev\\Project\\Build.gradle"}"""
        assertEquals("Build.gradle", ActionResolver.extractTarget("read_file", jsonWithWinPath))

        // file and filename alternatives
        val jsonFile = """{"file": "/etc/resolv.conf"}"""
        assertEquals("resolv.conf", ActionResolver.extractTarget("read_file", jsonFile))

        val jsonFilename = """{"filename": "archive.tar.gz"}"""
        assertEquals("archive.tar.gz", ActionResolver.extractTarget("read_file", jsonFilename))
    }

    @Test
    fun testExtractTarget_editAndWriteFile_extractsBasename() {
        val editJson = """{"Path": "/app/src/main/java/agya/mg/com/ui/chat/ToolCallCard.kt", "Target": "old", "Replacement": "new"}"""
        assertEquals("ToolCallCard.kt", ActionResolver.extractTarget("edit_file", editJson))

        val writeJson = """{"Path": "docs/architecture/stepper_spec.md", "Content": "spec content"}"""
        assertEquals("stepper_spec.md", ActionResolver.extractTarget("write_file", writeJson))
    }

    @Test
    fun testExtractTarget_runCommand_prioritizesToolSummary() {
        // When toolSummary is present, it must be chosen over CommandLine
        val jsonWithSummary = """
            {
                "CommandLine": "find /data -name '*.so' | xargs rm -f",
                "toolSummary": "Clean native libraries"
            }
        """.trimIndent()
        assertEquals("Clean native libraries", ActionResolver.extractTarget("run_command", jsonWithSummary))

        // tool_summary alternative
        val jsonWithUnderScoreSummary = """
            {
                "CommandLine": "git log --oneline",
                "tool_summary": "Check git history"
            }
        """.trimIndent()
        assertEquals("Check git history", ActionResolver.extractTarget("run_command", jsonWithUnderScoreSummary))

        // summary alternative
        val jsonWithSummaryOnly = """
            {
                "CommandLine": "ls -la",
                "summary": "Directory listing"
            }
        """.trimIndent()
        assertEquals("Directory listing", ActionResolver.extractTarget("run_command", jsonWithSummaryOnly))
    }

    @Test
    fun testExtractTarget_runCommand_fallsBackToFirstCommandLine() {
        val singleLineCmd = """{"CommandLine": "ls -la /sdcard"}"""
        assertEquals("ls -la /sdcard", ActionResolver.extractTarget("run_command", singleLineCmd))

        // Multiline command: takes first non-empty line
        val multilineCmd = """
            {
                "CommandLine": "\n\n  ./gradlew testDebugUnitTest  \n  echo 'done'\n"
            }
        """.trimIndent()
        assertEquals("./gradlew testDebugUnitTest", ActionResolver.extractTarget("run_command", multilineCmd))

        // Alternative keys: commandLine, command, cmd
        val cmdKey = """{"cmd": "uptime"}"""
        assertEquals("uptime", ActionResolver.extractTarget("run_command", cmdKey))

        val commandKey = """{"command": "uname -a"}"""
        assertEquals("uname -a", ActionResolver.extractTarget("run_command", commandKey))
    }

    @Test
    fun testExtractTarget_searchWeb_extractsQuery() {
        val queryJson = """{"query": "Material Design 3 expressive guidelines"}"""
        assertEquals("Material Design 3 expressive guidelines", ActionResolver.extractTarget("search_web", queryJson))

        // search_query
        val searchQueryJson = """{"search_query": "Kotlin sealed interface"}"""
        assertEquals("Kotlin sealed interface", ActionResolver.extractTarget("search_web", searchQueryJson))

        // q
        val qJson = """{"q": "Android Compose derivedStateOf"}"""
        assertEquals("Android Compose derivedStateOf", ActionResolver.extractTarget("search_web", qJson))

        // term
        val termJson = """{"term": "Jetpack Compose animations"}"""
        assertEquals("Jetpack Compose animations", ActionResolver.extractTarget("search_web", termJson))
    }

    @Test
    fun testExtractTarget_invokeSubagent_extractsNameAndBrief() {
        // Both name and brief
        val fullSubagent = """
            {
                "name": "verifier",
                "brief": "Run test suite and check logs"
            }
        """.trimIndent()
        assertEquals("verifier (Run test suite and check logs)", ActionResolver.extractTarget("invoke_subagent", fullSubagent))

        // Name only
        val nameOnly = """{"name": "test-engineer"}"""
        assertEquals("test-engineer", ActionResolver.extractTarget("invoke_subagent", nameOnly))

        // Brief only
        val briefOnly = """{"brief": "Implement stepper unit tests"}"""
        assertEquals("Implement stepper unit tests", ActionResolver.extractTarget("invoke_subagent", briefOnly))

        // Role alias
        val roleOnly = """{"Role": "MD3 Designer"}"""
        assertEquals("MD3 Designer", ActionResolver.extractTarget("invoke_subagent", roleOnly))
    }

    @Test
    fun testExtractTarget_genericFallback_handlesVariousKeys() {
        // Description
        val descJson = """{"Description": "Sync project dependencies"}"""
        assertEquals("Sync project dependencies", ActionResolver.extractTarget("custom_tool", descJson))

        // Path in generic tool extracts filename
        val genericPath = """{"Path": "/system/bin/app_process"}"""
        assertEquals("app_process", ActionResolver.extractTarget("custom_tool", genericPath))

        // Prompt
        val promptJson = """{"Prompt": "Summarize user input"}"""
        assertEquals("Summarize user input", ActionResolver.extractTarget("custom_tool", promptJson))

        // Blank params falls back to humanized tool name
        assertEquals("Custom Tool", ActionResolver.extractTarget("custom_tool", ""))
        assertEquals("Custom Tool", ActionResolver.extractTarget("custom_tool", "   "))
        assertEquals("Custom Tool", ActionResolver.extractTarget("custom_tool", "{}"))
    }

    // =========================================================================
    // 3. Target Truncation & String Helpers
    // =========================================================================

    @Test
    fun testTruncate_exactLengthBounds() {
        val text = "1234567890123456789012345678901234567890ExtraLongContent"
        val truncated = ActionResolver.truncate(text, maxLength = 40)
        assertEquals(40, truncated.length)
        assertEquals("1234567890123456789012345678901234567890", truncated)

        // Shorter than maxLength
        assertEquals("Short", ActionResolver.truncate("Short", 40))

        // Exactly maxLength
        assertEquals("12345", ActionResolver.truncate("12345", 5))

        // Empty, blank, null
        assertEquals("", ActionResolver.truncate(null, 40))
        assertEquals("", ActionResolver.truncate("", 40))
        assertEquals("", ActionResolver.truncate("   ", 40))

        // Zero maxLength
        assertEquals("", ActionResolver.truncate("Hello", 0))
    }

    @Test
    fun testTruncateWithEllipsis() {
        val text = "The quick brown fox jumps over the lazy dog"
        val res = ActionResolver.truncateWithEllipsis(text, maxLength = 20)
        assertEquals(20, res.length)
        assertEquals("The quick brown f...", res)

        // Equal to maxLength
        assertEquals("Short", ActionResolver.truncateWithEllipsis("Short", 5))

        // Less than maxLength
        assertEquals("Hi", ActionResolver.truncateWithEllipsis("Hi", 10))

        // Small maxLength edge cases (<= 3)
        assertEquals("The", ActionResolver.truncateWithEllipsis("The quick", 3))
        assertEquals("Th", ActionResolver.truncateWithEllipsis("The quick", 2))
        assertEquals("T", ActionResolver.truncateWithEllipsis("The quick", 1))
        assertEquals("", ActionResolver.truncateWithEllipsis("The quick", 0))

        // Null and blank
        assertEquals("", ActionResolver.truncateWithEllipsis(null, 20))
        assertEquals("", ActionResolver.truncateWithEllipsis("", 20))
    }

    @Test
    fun testExtractFileName() {
        assertEquals("file.txt", ActionResolver.extractFileName("/a/b/c/file.txt"))
        assertEquals("file.txt", ActionResolver.extractFileName("C:\\Users\\test\\file.txt"))
        assertEquals("file.txt", ActionResolver.extractFileName("file.txt"))
        assertEquals("file.txt", ActionResolver.extractFileName("/file.txt"))
        assertEquals("", ActionResolver.extractFileName(""))
        assertEquals("", ActionResolver.extractFileName("   "))
        assertEquals("", ActionResolver.extractFileName(null))
        assertEquals("", ActionResolver.extractFileName("///"))
    }

    @Test
    fun testHumanizeToolName() {
        assertEquals("Run Command", ActionResolver.humanizeToolName("run_command"))
        assertEquals("Run Command", ActionResolver.humanizeToolName("default_api:run_command"))
        assertEquals("Custom Action", ActionResolver.humanizeToolName("tools:custom_action"))
        assertEquals("Read File", ActionResolver.humanizeToolName("read-file"))
        assertEquals("Action", ActionResolver.humanizeToolName(null))
        assertEquals("Action", ActionResolver.humanizeToolName(""))
        assertEquals("Action", ActionResolver.humanizeToolName("   "))
    }

    @Test
    fun testFormatDuration() {
        assertEquals("", ActionResolver.formatDuration(0.0))
        assertEquals("", ActionResolver.formatDuration(-1.0))
        assertEquals("0.5s", ActionResolver.formatDuration(0.5))
        assertEquals("15s", ActionResolver.formatDuration(15.2))
        assertEquals("59s", ActionResolver.formatDuration(59.9))
        assertEquals("1m", ActionResolver.formatDuration(60.0))
        assertEquals("2m", ActionResolver.formatDuration(120.0))
        assertEquals("3m 12s", ActionResolver.formatDuration(192.0))
        assertEquals("1m 1s", ActionResolver.formatDuration(61.0))

        // Verify backward-compatible alias
        assertEquals("3m 12s", ActionResolver.formatThoughtDuration(192.0))
    }

    // =========================================================================
    // 4. ResolvedAction Domain Object & Headline Verification
    // =========================================================================

    @Test
    fun testResolvedAction_headlineStates() {
        // Normal completed
        val actionDone = ActionResolver.resolve(
            toolName = "read_file",
            parametersJson = """{"Path": "MainActivity.kt"}""",
            isExecuting = false,
            isError = false,
            durationSeconds = 1.5
        )
        assertEquals(ToolActionType.READ, actionDone.type)
        assertEquals("Read", actionDone.verb)
        assertEquals("MainActivity.kt", actionDone.target)
        assertEquals("Read MainActivity.kt", actionDone.headline)
        assertEquals("1s", actionDone.durationText)
        assertFalse(actionDone.isExecuting)
        assertFalse(actionDone.isError)

        // Running / Active
        val actionRunning = ActionResolver.resolve(
            toolName = "read_file",
            parametersJson = """{"Path": "MainActivity.kt"}""",
            isExecuting = true,
            isError = false
        )
        assertEquals("Reading MainActivity.kt...", actionRunning.headline)
        assertTrue(actionRunning.isExecuting)

        // Error / Failed
        val actionFailed = ActionResolver.resolve(
            toolName = "read_file",
            parametersJson = """{"Path": "MainActivity.kt"}""",
            isExecuting = false,
            isError = true
        )
        assertEquals("Read MainActivity.kt (Failed)", actionFailed.headline)
        assertTrue(actionFailed.isError)

        // Empty target headlines
        val actionNoTargetRunning = ResolvedAction(
            type = ToolActionType.COMMAND,
            verb = "Ran",
            target = "",
            isExecuting = true
        )
        assertEquals("Running...", actionNoTargetRunning.headline)

        val actionNoTargetFailed = ResolvedAction(
            type = ToolActionType.COMMAND,
            verb = "Ran",
            target = "",
            isError = true
        )
        assertEquals("Ran (Failed)", actionNoTargetFailed.headline)

        val actionNoTargetDone = ResolvedAction(
            type = ToolActionType.COMMAND,
            verb = "Ran",
            target = ""
        )
        assertEquals("Ran", actionNoTargetDone.headline)
    }

    @Test
    fun testResolvedAction_activeVerbCompanion() {
        assertEquals("Reading", ResolvedAction.activeVerb("read"))
        assertEquals("Reading", ResolvedAction.activeVerb("Read"))
        assertEquals("Editing", ResolvedAction.activeVerb("edit"))
        assertEquals("Editing", ResolvedAction.activeVerb("Edited"))
        assertEquals("Writing", ResolvedAction.activeVerb("write"))
        assertEquals("Writing", ResolvedAction.activeVerb("Wrote"))
        assertEquals("Running", ResolvedAction.activeVerb("run"))
        assertEquals("Running", ResolvedAction.activeVerb("Ran"))
        assertEquals("Searching", ResolvedAction.activeVerb("search"))
        assertEquals("Searching", ResolvedAction.activeVerb("Searched"))
        assertEquals("Delegating", ResolvedAction.activeVerb("delegate"))
        assertEquals("Delegating", ResolvedAction.activeVerb("Delegated"))

        // Custom verbs ending in "ed" or not
        assertEquals("Executing", ResolvedAction.activeVerb("Executed"))
        assertEquals("Building", ResolvedAction.activeVerb("Build"))
    }

    @Test
    fun testResolve_withToolCallObject() {
        val toolCall = ToolCall(
            stepIndex = 1,
            toolName = "search_web",
            parametersJson = """{"query": "AgyConsole"}""",
            output = "Results...",
            isExecuting = false,
            durationSeconds = 2.4,
            isError = false
        )
        val resolved = ActionResolver.resolve(toolCall)
        assertEquals(ToolActionType.SEARCH, resolved.type)
        assertEquals("Searched", resolved.verb)
        assertEquals("AgyConsole", resolved.target)
        assertEquals("Searched AgyConsole", resolved.headline)
        assertEquals("2s", resolved.durationText)

        // Null ToolCall returns safe default
        val nullResolved = ActionResolver.resolve(null as ToolCall?)
        assertNotNull(nullResolved)
        assertEquals(ToolActionType.GENERIC, nullResolved.type)
        assertEquals("Executed", nullResolved.verb)
        assertEquals("Action", nullResolved.target)
    }

    // =========================================================================
    // 5. Tool Clustering Logic
    // =========================================================================

    @Test
    fun testClusterChatMessages_emptyList() {
        val empty = emptyList<ChatMessage>()
        val clustered = empty.clusterAdjacentTools()
        assertTrue(clustered.isEmpty())

        val clusteredViaResolver = ActionResolver.clusterChatMessages(null)
        assertTrue(clusteredViaResolver.isEmpty())
    }

    @Test
    fun testClusterChatMessages_singleToolCollapsesIntoActionStepperItem() {
        val toolCall = ToolCall(
            id = "t1",
            toolName = "read_file",
            parametersJson = """{"Path": "Test.kt"}""",
            isExecuting = false,
            durationSeconds = 1.0,
            isError = false
        )
        val messages = listOf(ChatMessage.Tool(toolCall = toolCall))
        val timeline = messages.clusterAdjacentTools()

        assertEquals(1, timeline.size)
        assertTrue(timeline[0] is TimelineItem.ActionStepperItem)

        val stepper = timeline[0] as TimelineItem.ActionStepperItem
        assertEquals("t1", stepper.id)
        assertEquals(1, stepper.cluster.count)
        assertEquals(1.0, stepper.cluster.totalDurationSeconds, 0.001)
        assertFalse(stepper.cluster.isExecuting)
        assertFalse(stepper.cluster.hasError)
        assertEquals(0, stepper.cluster.errorCount)
        assertEquals("Test.kt", ActionResolver.extractTarget(stepper.cluster.toolCalls[0].toolName, stepper.cluster.toolCalls[0].parametersJson))
    }

    @Test
    fun testClusterChatMessages_multipleAdjacentToolsCollapseIntoSingleCluster() {
        val tool1 = ToolCall(id = "t1", toolName = "read_file", parametersJson = """{"Path": "A.kt"}""", durationSeconds = 1.5, isExecuting = false)
        val tool2 = ToolCall(id = "t2", toolName = "edit_file", parametersJson = """{"Path": "A.kt"}""", durationSeconds = 2.0, isExecuting = false)
        val tool3 = ToolCall(id = "t3", toolName = "run_command", parametersJson = """{"CommandLine": "kotlinc"}""", durationSeconds = 3.5, isError = true, isExecuting = false)

        val messages = listOf(
            ChatMessage.Tool(toolCall = tool1),
            ChatMessage.Tool(toolCall = tool2),
            ChatMessage.Tool(toolCall = tool3)
        )

        val timeline = messages.clusterAdjacentTools()
        assertEquals(1, timeline.size)
        assertTrue(timeline[0] is TimelineItem.ActionStepperItem)

        val cluster = (timeline[0] as TimelineItem.ActionStepperItem).cluster
        assertEquals(3, cluster.count)
        assertEquals("t1", cluster.id)
        assertEquals(7.0, cluster.totalDurationSeconds, 0.001)
        assertEquals(1, cluster.errorCount)
        assertTrue(cluster.hasError)
        assertFalse(cluster.isExecuting)
        assertEquals(listOf(tool1, tool2, tool3), cluster.toolCalls)
    }

    @Test
    fun testClusterChatMessages_interleavedChatSequenceMaintainsOrder() {
        val userMsg1 = ChatMessage.User(content = "Please fix bug")
        val tool1 = ToolCall(id = "t1", toolName = "read_file", parametersJson = """{"Path": "Bug.kt"}""", durationSeconds = 0.8)
        val tool2 = ToolCall(id = "t2", toolName = "write_file", parametersJson = """{"Path": "Bug.kt"}""", durationSeconds = 1.2)
        val agentMsg1 = ChatMessage.Agent(content = "I have updated the file.")
        val tool3 = ToolCall(id = "t3", toolName = "run_command", parametersJson = """{"CommandLine": "git diff"}""", durationSeconds = 0.5)
        val userMsg2 = ChatMessage.User(content = "Looks good!")

        val messages = listOf(
            userMsg1,
            ChatMessage.Tool(toolCall = tool1),
            ChatMessage.Tool(toolCall = tool2),
            agentMsg1,
            ChatMessage.Tool(toolCall = tool3),
            userMsg2
        )

        val timeline = ActionResolver.clusterChatMessages(messages)
        assertEquals(5, timeline.size)

        // 1. User
        assertTrue(timeline[0] is TimelineItem.UserItem)
        assertEquals(userMsg1.id, (timeline[0] as TimelineItem.UserItem).message.id)

        // 2. ActionStepper cluster with tool1 + tool2
        assertTrue(timeline[1] is TimelineItem.ActionStepperItem)
        val cluster1 = (timeline[1] as TimelineItem.ActionStepperItem).cluster
        assertEquals(2, cluster1.count)
        assertEquals("t1", cluster1.id)
        assertEquals(listOf(tool1, tool2), cluster1.toolCalls)

        // 3. Agent
        assertTrue(timeline[2] is TimelineItem.AgentItem)
        assertEquals(agentMsg1.id, (timeline[2] as TimelineItem.AgentItem).message.id)

        // 4. ActionStepper cluster with tool3
        assertTrue(timeline[3] is TimelineItem.ActionStepperItem)
        val cluster2 = (timeline[3] as TimelineItem.ActionStepperItem).cluster
        assertEquals(1, cluster2.count)
        assertEquals("t3", cluster2.id)

        // 5. User
        assertTrue(timeline[4] is TimelineItem.UserItem)
        assertEquals(userMsg2.id, (timeline[4] as TimelineItem.UserItem).message.id)
    }

    @Test
    fun testClusterChatMessages_systemNoticeSplitsToolClusters() {
        val tool1 = ToolCall(id = "t1", toolName = "read_file", parametersJson = """{"Path": "A.kt"}""")
        val notice = ChatMessage.SystemNotice(message = "Context window reset")
        val tool2 = ToolCall(id = "t2", toolName = "read_file", parametersJson = """{"Path": "B.kt"}""")

        val messages = listOf(
            ChatMessage.Tool(toolCall = tool1),
            notice,
            ChatMessage.Tool(toolCall = tool2)
        )

        val timeline = messages.clusterAdjacentTools()
        assertEquals(3, timeline.size)

        assertTrue(timeline[0] is TimelineItem.ActionStepperItem)
        assertEquals("t1", (timeline[0] as TimelineItem.ActionStepperItem).cluster.id)

        assertTrue(timeline[1] is TimelineItem.NoticeItem)
        assertEquals(notice.id, (timeline[1] as TimelineItem.NoticeItem).message.id)

        assertTrue(timeline[2] is TimelineItem.ActionStepperItem)
        assertEquals("t2", (timeline[2] as TimelineItem.ActionStepperItem).cluster.id)
    }

    @Test
    fun testClusterChatMessages_executingStatePropagation() {
        val toolDone = ToolCall(id = "t1", isExecuting = false, durationSeconds = 1.0)
        val toolRunning = ToolCall(id = "t2", isExecuting = true, durationSeconds = 0.5)

        val messages = listOf(
            ChatMessage.Tool(toolCall = toolDone),
            ChatMessage.Tool(toolCall = toolRunning)
        )

        val timeline = messages.clusterAdjacentTools()
        val cluster = (timeline[0] as TimelineItem.ActionStepperItem).cluster
        assertTrue("Cluster must be executing if any tool is executing", cluster.isExecuting)
    }

    @Test
    fun testClusterAdjacentToolCalls_directHelper() {
        assertTrue(ActionResolver.clusterAdjacentToolCalls(null).isEmpty())
        assertTrue(ActionResolver.clusterAdjacentToolCalls(emptyList()).isEmpty())

        val toolCalls = listOf(
            ToolCall(id = "call1", durationSeconds = 2.0, isExecuting = false),
            ToolCall(id = "call2", durationSeconds = 3.0, isExecuting = true, isError = true)
        )
        val clusters = ActionResolver.clusterAdjacentToolCalls(toolCalls)
        assertEquals(1, clusters.size)
        val cluster = clusters[0]
        assertEquals("call1", cluster.id)
        assertEquals(2, cluster.count)
        assertEquals(5.0, cluster.totalDurationSeconds, 0.001)
        assertTrue(cluster.isExecuting)
        assertTrue(cluster.hasError)
        assertEquals(1, cluster.errorCount)
    }

    // =========================================================================
    // 6. Malformed JSON Resilience & Defensive String Extraction
    // =========================================================================

    @Test
    fun testExtractTarget_malformedJsonNeverThrows() {
        val brokenJson1 = "{ not valid json at all }"
        val target1 = ActionResolver.extractTarget("read_file", brokenJson1)
        assertNotNull(target1)

        val brokenJson2 = "{\"Path\": "
        val target2 = ActionResolver.extractTarget("read_file", brokenJson2)
        assertNotNull(target2)

        val brokenJson3 = "[1, 2, 3]"
        val target3 = ActionResolver.extractTarget("run_command", brokenJson3)
        assertNotNull(target3)
    }

    @Test
    fun testExtractJsonStringField_handlesEscapedCharactersAndNewlines() {
        // Escaped quotes inside path
        val escapedJson = """{"Path": "/storage/my\"file\".txt"}"""
        val extracted = ActionResolver.extractJsonStringField(escapedJson, "Path")
        assertEquals("/storage/my\"file\".txt", extracted)

        // Escaped newlines and tabs
        val multiLineJson = """{"CommandLine": "echo line1\necho line2"}"""
        val cmd = ActionResolver.extractJsonStringField(multiLineJson, "CommandLine")
        assertTrue(cmd!!.contains("\n"))

        // Null value string
        val nullValueJson = """{"Path": null}"""
        val nullResult = ActionResolver.extractJsonStringField(nullValueJson, "Path")
        assertEquals(null, nullResult)
    }

    @Test
    fun testAliases_extractBracketTextAndTargetLabel() {
        val json = """{"CommandLine": "cat file.txt"}"""
        assertEquals("cat file.txt", ActionResolver.extractBracketText("run_command", json))
        assertEquals("cat file.txt", ActionResolver.extractTargetLabel("run_command", json))
    }

    @Test
    fun testResolve_twoParameterOverload() {
        val res = ActionResolver.resolve("read_file", """{"Path": "Build.gradle"}""")
        assertEquals(ToolActionType.READ, res.type)
        assertEquals("Read", res.verb)
        assertEquals("Build.gradle", res.target)
        assertFalse(res.isExecuting)
        assertFalse(res.isError)
        assertEquals(0.0, res.durationSeconds, 0.001)
    }

    @Test
    fun testExtractTarget_withActionTypeDirectly() {
        val res = ActionResolver.extractTarget("read_file", """{"Path": "App.kt"}""", ToolActionType.READ, 40)
        assertEquals("App.kt", res)
    }

    @Test
    fun testExtractJsonStringField_emptyJsonReturnsNull() {
        assertNull(ActionResolver.extractJsonStringField("", "Path"))
        assertNull(ActionResolver.extractJsonStringField("   ", "Path"))
        assertNull(ActionResolver.extractJsonStringField("{}", "Path"))
    }

    @Test
    fun testToolCluster_properties() {
        val c1 = ToolCluster(errorCount = 1)
        assertTrue(c1.hasError)
        val c2 = ToolCluster(toolCalls = listOf(ToolCall(isError = true)))
        assertTrue(c2.hasError)
        val c3 = ToolCluster(toolCalls = listOf(ToolCall(), ToolCall()))
        assertFalse(c3.hasError)
        assertEquals(2, c3.count)
    }

    @Test
    fun testResolveActionType_antigravityCliNativeTools() {
        assertEquals(ToolActionType.EDIT, ActionResolver.resolveActionType("replace_file_content"))
        assertEquals(ToolActionType.EDIT, ActionResolver.resolveActionType("multi_replace_file_content"))
        assertEquals(ToolActionType.EDIT, ActionResolver.resolveActionType("sed_file"))
        assertEquals(ToolActionType.WRITE, ActionResolver.resolveActionType("write_to_file"))
        assertEquals(ToolActionType.SEARCH, ActionResolver.resolveActionType("grep_search"))
        assertEquals(ToolActionType.SEARCH, ActionResolver.resolveActionType("find_by_name"))
        assertEquals(ToolActionType.SUBAGENT, ActionResolver.resolveActionType("run_workflow"))
        assertEquals(ToolActionType.SUBAGENT, ActionResolver.resolveActionType("manage_subagents"))
        assertEquals(ToolActionType.SUBAGENT, ActionResolver.resolveActionType("browser_subagent"))

        assertEquals("Edited", ActionResolver.resolveVerb(ToolActionType.EDIT))
        assertEquals("Wrote", ActionResolver.resolveVerb(ToolActionType.WRITE))
        assertEquals("Searched", ActionResolver.resolveVerb(ToolActionType.SEARCH))
        assertEquals("Delegated", ActionResolver.resolveVerb(ToolActionType.SUBAGENT))
    }

    @Test
    fun testExtractTarget_antigravityTools() {
        val editTarget = ActionResolver.extractTarget(
            "replace_file_content",
            """{"Path": "/app/src/MainActivity.kt", "Target": "old", "Replacement": "new"}""",
            40
        )
        assertEquals("MainActivity.kt", editTarget)

        val writeTarget = ActionResolver.extractTarget(
            "write_to_file",
            """{"Path": "/app/build.gradle.kts", "Content": "plugins {}"}""",
            40
        )
        assertEquals("build.gradle.kts", writeTarget)

        val grepTarget = ActionResolver.extractTarget(
            "grep_search",
            """{"query": "ANTIGRAVITY_COMMANDS"}""",
            40
        )
        assertEquals("ANTIGRAVITY_COMMANDS", grepTarget)
    }
}
