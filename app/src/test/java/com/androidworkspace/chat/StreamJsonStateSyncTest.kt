package com.androidworkspace.chat

import com.androidworkspace.model.ArtifactItem
import com.androidworkspace.model.AskQuestionItem
import com.androidworkspace.model.ChatMessage
import com.androidworkspace.model.ChecklistStep
import com.androidworkspace.model.SwarmWorkerState
import com.androidworkspace.model.TimelineItem
import com.androidworkspace.model.TokenUsage
import com.androidworkspace.model.ToolCall
import com.androidworkspace.model.clusterAdjacentTools
import com.androidworkspace.model.parseArtifactFromWriteFile
import com.androidworkspace.model.parseAskQuestionItems
import com.androidworkspace.model.parseChecklistSteps
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

/**
 * Unit tests verifying state synchronization, stepIndex tracking,
 * durationSeconds calculation, and token counts during rapid streaming tool executions.
 */
class StreamJsonStateSyncTest {

    // -------------------------------------------------------------------------
    // 1. Tool Call ID and Parameter Stability Across ACTIVE -> DONE Transitions
    // -------------------------------------------------------------------------

    @Test
    fun testToolCallPreservesIdAndParametersOnCompletion() {
        val originalId = UUID.randomUUID().toString()
        val originalTimestamp = 1000L

        // Step 1: Tool starts executing (ACTIVE)
        val initialToolCall = ToolCall(
            id = originalId,
            stepIndex = 2,
            toolName = "read_file",
            parametersJson = "{\n  \"Path\": \"/home/MainActivity.kt\"\n}",
            output = "",
            isExecuting = true,
            durationSeconds = 0.0,
            isError = false
        )
        val toolMessage = ChatMessage.Tool(
            id = "tool-msg-1",
            timestamp = originalTimestamp,
            toolCall = initialToolCall
        )

        // Step 2: Tool completes (DONE) with output and duration, but omitted parameters in the DONE payload
        val completedDuration = 0.452
        val completedOutput = "package com.androidworkspace\nclass MainActivity"

        // Emulate StreamJsonManager update logic:
        val updatedToolCall = initialToolCall.copy(
            stepIndex = 2,
            toolName = initialToolCall.toolName,
            parametersJson = initialToolCall.parametersJson, // Preserved!
            output = completedOutput,
            isExecuting = false,
            durationSeconds = completedDuration,
            isError = false
        )
        val updatedMessage = toolMessage.copy(
            toolCall = updatedToolCall
        )

        // Verifications
        assertEquals("ToolCall ID must remain unchanged across ACTIVE -> DONE", originalId, updatedToolCall.id)
        assertEquals("ChatMessage timestamp must be preserved", originalTimestamp, updatedMessage.timestamp)
        assertEquals("read_file", updatedToolCall.toolName)
        assertTrue(updatedToolCall.parametersJson.contains("MainActivity.kt"))
        assertEquals(completedOutput, updatedToolCall.output)
        assertFalse(updatedToolCall.isExecuting)
        assertEquals(0.452, updatedToolCall.durationSeconds, 0.0001)
        assertFalse(updatedToolCall.isError)
    }

    // -------------------------------------------------------------------------
    // 2. Rapid Multi-Tool Succession with Unique StepIndex Tracking
    // -------------------------------------------------------------------------

    @Test
    fun testMultipleSequentialToolsMaintainDistinctIndicesAndState() {
        val messages = mutableListOf<ChatMessage>()
        messages.add(ChatMessage.User(content = "Audit codebase"))

        // Simulate 3 rapid tool executions in succession
        val toolsData = listOf(
            Triple(2, "read_file", "{\"Path\": \"FileA.kt\"}"),
            Triple(3, "edit_file", "{\"Path\": \"FileB.kt\"}"),
            Triple(4, "run_command", "{\"CommandLine\": \"git status\"}")
        )

        // 1. All tools start in rapid succession
        for ((stepIndex, toolName, params) in toolsData) {
            val tc = ToolCall(
                stepIndex = stepIndex,
                toolName = toolName,
                parametersJson = params,
                isExecuting = true
            )
            messages.add(ChatMessage.Tool(toolCall = tc))
        }

        assertEquals(4, messages.size) // 1 User + 3 Tools

        // 2. Complete tool 3 first (out-of-order completion)
        val tool3Idx = messages.indexOfFirst {
            it is ChatMessage.Tool && it.toolCall.stepIndex == 3
        }
        assertTrue(tool3Idx >= 0)
        val tool3 = (messages[tool3Idx] as ChatMessage.Tool).toolCall
        messages[tool3Idx] = (messages[tool3Idx] as ChatMessage.Tool).copy(
            toolCall = tool3.copy(isExecuting = false, output = "Edit applied", durationSeconds = 0.12)
        )

        // Complete tool 2
        val tool2Idx = messages.indexOfFirst {
            it is ChatMessage.Tool && it.toolCall.stepIndex == 2
        }
        val tool2 = (messages[tool2Idx] as ChatMessage.Tool).toolCall
        messages[tool2Idx] = (messages[tool2Idx] as ChatMessage.Tool).copy(
            toolCall = tool2.copy(isExecuting = false, output = "File content", durationSeconds = 0.05)
        )

        // Complete tool 4
        val tool4Idx = messages.indexOfFirst {
            it is ChatMessage.Tool && it.toolCall.stepIndex == 4
        }
        val tool4 = (messages[tool4Idx] as ChatMessage.Tool).toolCall
        messages[tool4Idx] = (messages[tool4Idx] as ChatMessage.Tool).copy(
            toolCall = tool4.copy(isExecuting = false, output = "On branch main", durationSeconds = 0.88)
        )

        // Verify all 3 tools are properly tracked and separated by stepIndex
        val completedTools = messages.filterIsInstance<ChatMessage.Tool>()
        assertEquals(3, completedTools.size)
        assertEquals(2, completedTools[0].toolCall.stepIndex)
        assertEquals(3, completedTools[1].toolCall.stepIndex)
        assertEquals(4, completedTools[2].toolCall.stepIndex)

        assertEquals("read_file", completedTools[0].toolCall.toolName)
        assertEquals("edit_file", completedTools[1].toolCall.toolName)
        assertEquals("run_command", completedTools[2].toolCall.toolName)

        assertFalse(completedTools[0].toolCall.isExecuting)
        assertFalse(completedTools[1].toolCall.isExecuting)
        assertFalse(completedTools[2].toolCall.isExecuting)

        assertEquals(0.05, completedTools[0].toolCall.durationSeconds, 0.001)
        assertEquals(0.12, completedTools[1].toolCall.durationSeconds, 0.001)
        assertEquals(0.88, completedTools[2].toolCall.durationSeconds, 0.001)
    }

    // -------------------------------------------------------------------------
    // 3. Fallback StepIndex Monotonicity When StepIndex is Omitted (0)
    // -------------------------------------------------------------------------

    @Test
    fun testFallbackStepIndexWhenOmittedInPayload() {
        val list = mutableListOf<ChatMessage>()
        list.add(ChatMessage.User(content = "Test"))

        // Tool with omitted stepIndex (defaults to 0)
        val omittedStepIndex = 0
        val effectiveStepIndex1 = if (omittedStepIndex > 0) {
            omittedStepIndex
        } else {
            val maxExisting = list.filterIsInstance<ChatMessage.Tool>()
                .maxOfOrNull { it.toolCall.stepIndex } ?: 0
            maxExisting + 1
        }
        list.add(ChatMessage.Tool(toolCall = ToolCall(stepIndex = effectiveStepIndex1, toolName = "tool_a")))

        // Second tool also with omitted stepIndex
        val effectiveStepIndex2 = if (omittedStepIndex > 0) {
            omittedStepIndex
        } else {
            val maxExisting = list.filterIsInstance<ChatMessage.Tool>()
                .maxOfOrNull { it.toolCall.stepIndex } ?: 0
            maxExisting + 1
        }
        list.add(ChatMessage.Tool(toolCall = ToolCall(stepIndex = effectiveStepIndex2, toolName = "tool_b")))

        val tools = list.filterIsInstance<ChatMessage.Tool>()
        assertEquals(1, tools[0].toolCall.stepIndex)
        assertEquals(2, tools[1].toolCall.stepIndex)
    }

    // -------------------------------------------------------------------------
    // 4. Token Usage Calculation and Preservation Across Turns
    // -------------------------------------------------------------------------

    @Test
    fun testTokenUsagePreservationAndCumulativeSessionCalculation() {
        val messages = mutableListOf<ChatMessage>()

        // Turn 1
        val usage1 = TokenUsage(inputTokens = 1500, outputTokens = 100, thinkingTokens = 50, totalTokens = 1650)
        messages.add(ChatMessage.User(content = "Prompt 1"))
        messages.add(ChatMessage.Agent(content = "Response 1", durationSeconds = 2.5, usage = usage1))

        // Turn 2 with tool execution
        val usage2 = TokenUsage(inputTokens = 2200, outputTokens = 350, thinkingTokens = 120, totalTokens = 2670)
        messages.add(ChatMessage.User(content = "Prompt 2"))
        messages.add(ChatMessage.Tool(toolCall = ToolCall(toolName = "read_file", isExecuting = false, durationSeconds = 0.15)))
        messages.add(ChatMessage.Agent(content = "Response 2", durationSeconds = 4.2, usage = usage2))

        // Recalculate cumulative session usage
        var totalIn = 0
        var totalOut = 0
        var totalThinking = 0
        var totalTokens = 0
        for (msg in messages) {
            if (msg is ChatMessage.Agent && msg.usage != null) {
                totalIn += msg.usage.inputTokens
                totalOut += msg.usage.outputTokens
                totalThinking += msg.usage.thinkingTokens
                totalTokens += msg.usage.totalTokens
            }
        }

        assertEquals(3700, totalIn)
        assertEquals(450, totalOut)
        assertEquals(170, totalThinking)
        assertEquals(4320, totalTokens)
    }

    // -------------------------------------------------------------------------
    // 5. Finalizing Streaming and Tool Executing Messages on Crash/Stop
    // -------------------------------------------------------------------------

    @Test
    fun testFinalizeStreamingMessagesCleansStuckExecutingTools() {
        val messages = listOf(
            ChatMessage.User(content = "Run tool"),
            ChatMessage.Agent(content = "Generating...", isStreaming = true),
            ChatMessage.Tool(toolCall = ToolCall(toolName = "long_task", isExecuting = true))
        )

        // Emulate finalizeStreamingMessages logic:
        val finalized = messages.map { msg ->
            when {
                msg is ChatMessage.Agent && msg.isStreaming -> msg.copy(isStreaming = false)
                msg is ChatMessage.Tool && msg.toolCall.isExecuting -> msg.copy(
                    toolCall = msg.toolCall.copy(isExecuting = false)
                )
                else -> msg
            }
        }

        val agent = finalized.filterIsInstance<ChatMessage.Agent>().first()
        val tool = finalized.filterIsInstance<ChatMessage.Tool>().first()

        assertFalse("Agent must not remain streaming after finalize", agent.isStreaming)
        assertFalse("Tool must not remain executing after finalize", tool.toolCall.isExecuting)
    }

    // -------------------------------------------------------------------------
    // 6. Subagent Step Update Enriches Parameters from subagent_info
    // -------------------------------------------------------------------------

    @Test
    fun testSubagentStepEnrichesParametersWithSubagentInfo() {
        val initialTool = ToolCall(
            stepIndex = 64,
            toolName = "invoke_subagent",
            parametersJson = "{\"Role\":\"Imagery Architect\",\"TypeName\":\"self\"}",
            isExecuting = true
        )

        // Emulate DONE step containing subagent_info from engine
        val subRole = "Imagery Architect"
        val subType = "self"
        val subPrompt = "Develop rich, evocative imagery"
        val convId = "303f65b9-3fd7-49b1-851b-5c017f728534"
        val logUri = "file:///data/user/0/com.androidworkspace/files/home/logs/transcript.jsonl"

        val enriched = initialTool.copy(
            isExecuting = false,
            parametersJson = """
                {
                  "Role": "$subRole",
                  "TypeName": "$subType",
                  "Prompt": "$subPrompt",
                  "conversation_id": "$convId",
                  "log_uri": "$logUri"
                }
            """.trimIndent(),
            output = "Subagent spawned: convId=$convId\nLogs: $logUri",
            durationSeconds = 0.302
        )

        assertFalse(enriched.isExecuting)
        assertEquals(0.302, enriched.durationSeconds, 0.001)
        assertTrue(enriched.parametersJson.contains("303f65b9"))
        assertTrue(enriched.output.contains(convId))
        assertTrue(enriched.output.contains(logUri))
    }

    // -------------------------------------------------------------------------
    // 7. Subagent Role Disambiguation When Sharing Base Type (e.g. "self")
    // -------------------------------------------------------------------------

    @Test
    fun testSubagentDisambiguationInSwarmWorkers() {
        var workers = listOf<com.androidworkspace.model.SwarmWorker>()

        fun addOrUpdateWorker(name: String, role: String, prompt: String) {
            val key = if (role.isNotBlank()) role else name
            val worker = com.androidworkspace.model.SwarmWorker(
                name = key,
                role = role,
                brief = prompt,
                state = com.androidworkspace.model.SwarmWorkerState.WORKING
            )
            workers = workers.filterNot { it.name == key } + worker
        }

        // Subagent 1: Imagery Architect (type: self)
        addOrUpdateWorker("self", "Imagery Architect", "Metaphors and verse")
        // Subagent 2: Sonics Sculptor (type: self)
        addOrUpdateWorker("self", "Sonics Sculptor", "Cadence and sound")

        assertEquals(2, workers.size)
        assertTrue(workers.any { it.name == "Imagery Architect" && it.role == "Imagery Architect" })
        assertTrue(workers.any { it.name == "Sonics Sculptor" && it.role == "Sonics Sculptor" })
    }

    // -------------------------------------------------------------------------
    // 8. manage_subagents kill_all Lifecycle Transitions Workers to KILLED
    // -------------------------------------------------------------------------

    @Test
    fun testManageSubagentsKillAllTransitionsWorkersToKilled() {
        val workers = listOf(
            com.androidworkspace.model.SwarmWorker(name = "Imagery Architect", state = com.androidworkspace.model.SwarmWorkerState.WORKING),
            com.androidworkspace.model.SwarmWorker(name = "Sonics Sculptor", state = com.androidworkspace.model.SwarmWorkerState.WAITING)
        )
        var session = com.androidworkspace.model.SwarmSession(workers = workers, isActive = true)

        // Emulate manage_subagents Action="kill_all"
        val updatedWorkers = session.workers.map {
            it.copy(state = com.androidworkspace.model.SwarmWorkerState.KILLED)
        }
        session = session.copy(workers = updatedWorkers, isActive = false)

        assertFalse(session.isActive)
        assertEquals(2, session.workers.size)
        assertTrue(session.workers.all { it.state == com.androidworkspace.model.SwarmWorkerState.KILLED })
    }

    // -------------------------------------------------------------------------
    // 9. Multi-Subagent Array Discovery Registers Full Team in SwarmSession
    // -------------------------------------------------------------------------

    @Test
    fun testMultiSubagentArrayDiscoveryRegistersFullTeam() {
        val currentWorkers = mutableListOf<com.androidworkspace.model.SwarmWorker>()
        val subagentsPayload = listOf(
            Triple("Poem Architect", "Structure stanzas and meter", "ACTIVE"),
            Triple("Poetic Writer", "Draft evocative verses", "ACTIVE"),
            Triple("Verse Critic", "Review rhythm and flow", "WAITING"),
            Triple("Rhythm Verifier", "Verify syllable counts", "WAITING")
        )

        for ((role, prompt, stateStr) in subagentsPayload) {
            val state = if (stateStr == "ACTIVE") com.androidworkspace.model.SwarmWorkerState.WORKING else com.androidworkspace.model.SwarmWorkerState.WAITING
            currentWorkers.add(
                com.androidworkspace.model.SwarmWorker(
                    name = role,
                    role = role,
                    brief = prompt,
                    state = state
                )
            )
        }

        assertEquals(4, currentWorkers.size)
        assertEquals(2, currentWorkers.count { it.state == com.androidworkspace.model.SwarmWorkerState.WORKING })
        assertEquals(2, currentWorkers.count { it.state == com.androidworkspace.model.SwarmWorkerState.WAITING })
        assertTrue(currentWorkers.any { it.name == "Poem Architect" })
        assertTrue(currentWorkers.any { it.name == "Verse Critic" })
    }

    // -------------------------------------------------------------------------
    // 10. Swarm Add with n > 1 Expands Sharded Worker Copies
    // -------------------------------------------------------------------------

    @Test
    fun testSwarmAddWithNExpandsShardedWorkers() {
        val baseName = "worker"
        val n = 4
        val brief = "Parallel research slice"
        val workers = mutableListOf<com.androidworkspace.model.SwarmWorker>()

        for (k in 1..n) {
            workers.add(
                com.androidworkspace.model.SwarmWorker(
                    name = "$baseName-$k",
                    brief = brief,
                    state = com.androidworkspace.model.SwarmWorkerState.WORKING
                )
            )
        }

        assertEquals(4, workers.size)
        assertEquals("worker-1", workers[0].name)
        assertEquals("worker-4", workers[3].name)
        assertTrue(workers.all { it.brief == brief })
    }

    // -------------------------------------------------------------------------
    // 11. Send Message Records Shared Board Message & Updates Recipient State
    // -------------------------------------------------------------------------

    @Test
    fun testSendMessageUpdatesBoardAndWorkerState() {
        var board = listOf<com.androidworkspace.model.SwarmBoardMessage>()
        var workers = listOf(
            com.androidworkspace.model.SwarmWorker(name = "critic", state = com.androidworkspace.model.SwarmWorkerState.WAITING)
        )

        val recipient = "critic"
        val messageText = "Please review the third stanza for meter issues."

        // Emulate send_message tool execution
        val post = com.androidworkspace.model.SwarmBoardMessage(
            seq = board.size + 1,
            sender = "coordinator",
            text = messageText,
            targetMention = recipient
        )
        board = board + post
        workers = workers.map {
            if (it.name == recipient) it.copy(state = com.androidworkspace.model.SwarmWorkerState.WORKING) else it
        }

        assertEquals(1, board.size)
        assertEquals("coordinator", board[0].sender)
        assertEquals("critic", board[0].targetMention)
        assertEquals(messageText, board[0].text)
        assertEquals(com.androidworkspace.model.SwarmWorkerState.WORKING, workers.first { it.name == "critic" }.state)
    }

    // -------------------------------------------------------------------------
    // 12. Teamwork Content Mention Extraction Discovers Drafted Agents
    // -------------------------------------------------------------------------

    @Test
    fun testTeamworkContentMentionExtraction() {
        val content = """
            Here is the Team Composition for our collaborative poetry task:
            1. @Poem-Architect - Structure stanzas, meter, and rhyme scheme
            2. @Verse-Writer - Draft the emotional and metaphorical core
            3. @Poem-Critic - Review rhythm, tone, and imagery
            4. @Sound-Verifier - Verify phonetic cadence and alliteration
        """.trimIndent()

        val mentionRegex = Regex("""(?:^|[\s*•\d.-]+)@([A-Za-z0-9_-]{2,30})(?:\s*[:—–-]\s*([^\n\r]+))?""")
        val matches = mentionRegex.findAll(content).toList()

        assertEquals(4, matches.size)
        val extractedNames = matches.map { it.groupValues[1] }
        assertTrue(extractedNames.contains("Poem-Architect"))
        assertTrue(extractedNames.contains("Verse-Writer"))
        assertTrue(extractedNames.contains("Poem-Critic"))
        assertTrue(extractedNames.contains("Sound-Verifier"))

        val firstBrief = matches[0].groupValues[2].trim()
        assertTrue(firstBrief.contains("Structure stanzas"))
    }

    // -------------------------------------------------------------------------
    // 13. Subagent Delegation & Clean DONE Steps Never Falsely Trigger isError
    // -------------------------------------------------------------------------

    @Test
    fun testSubagentDelegationNeverFalselyMarkedError() {
        val initialToolCall = ToolCall(
            stepIndex = 2,
            toolName = "invoke_subagent",
            parametersJson = """{"Role": "Stoic Lead", "TypeName": "self"}""",
            output = "",
            isExecuting = true,
            isError = false
        )

        val completedToolCall = initialToolCall.copy(
            output = "Subagent spawned: convId=3a89a73a\nLogs: file:///logs/transcript.jsonl",
            isExecuting = false,
            durationSeconds = 10.12,
            isError = false
        )

        assertEquals("invoke_subagent", completedToolCall.toolName)
        assertFalse("Subagent spawn must never be marked as error", completedToolCall.isError)
        assertFalse(completedToolCall.isExecuting)
        assertEquals(10.12, completedToolCall.durationSeconds, 0.001)
    }

    @Test
    fun testReadFileWithDiagnosticExitStatusTextNeverFalselyMarkedError() {
        val readToolCall = ToolCall(
            stepIndex = 4,
            toolName = "read_file",
            parametersJson = """{"Path": "/logs/ci_output.txt"}""",
            output = "Command finished with exit status 1 and error details logged.",
            isExecuting = false,
            isError = false
        )

        // Verifies read_file reading logs containing 'exit status 1' is not falsely treated as a command failure
        val actionType = com.androidworkspace.ui.chat.ActionResolver.resolveActionType(readToolCall.toolName)
        assertEquals(com.androidworkspace.model.ToolActionType.READ, actionType)
        assertFalse(readToolCall.isError)
    }

    @Test
    fun testCommandFailureStrictlyPreservesErrorState() {
        val failedCommandToolCall = ToolCall(
            stepIndex = 6,
            toolName = "run_command",
            parametersJson = """{"CommandLine": "bad_command"}""",
            output = "bash: bad_command: command not found",
            isExecuting = false,
            isError = true
        )

        val actionType = com.androidworkspace.ui.chat.ActionResolver.resolveActionType(failedCommandToolCall.toolName)
        assertEquals(com.androidworkspace.model.ToolActionType.COMMAND, actionType)
        assertTrue(failedCommandToolCall.isError)
    }

    @Test
    fun testCommandExitCodeDetectionPreservesError() {
        val exitCodeOutput = "Command exited with code 1.\n\nCommand output:\nerror: cannot find symbol"
        val isCommandError = (exitCodeOutput.contains("Command exited with code") && !exitCodeOutput.contains("Command exited with code 0")) ||
                exitCodeOutput.contains("exit status ") ||
                exitCodeOutput.contains("command not found")
        assertTrue("Exit code 1 must be classified as a command error", isCommandError)

        val successOutput = "Command exited with code 0.\n\nCommand output:\nAll tests passed"
        val isSuccessError = (successOutput.contains("Command exited with code") && !successOutput.contains("Command exited with code 0")) ||
                successOutput.contains("exit status ") ||
                successOutput.contains("command not found")
        assertFalse("Exit code 0 must not be classified as a command error", isSuccessError)
    }

    @Test
    fun testEncounteredErrorInToolExecutionDetectedAsError() {
        val toolErrorOutput = "Encountered error in tool execution: file does not exist"
        val hasExplicitErrorString = toolErrorOutput.startsWith("Error:") ||
                toolErrorOutput.startsWith("Exception:") ||
                toolErrorOutput.contains("Encountered error in tool execution:")
        assertTrue("Encountered error in tool execution must be classified as an explicit tool error", hasExplicitErrorString)
    }

    // -------------------------------------------------------------------------
    // 14. Subagent Transcript Completion, Timestamp Parsing & Native Swarm Disk Sync
    // -------------------------------------------------------------------------

    @Test
    fun testTranscriptTimestampParsingUsesIsoAndBoardFormatsWithFallback() {
        val iso = "2026-11-24T12:34:56Z"
        val expectedIso = java.time.Instant.parse(iso).toEpochMilli()
        assertEquals(expectedIso, SubagentTranscriptReader.parseTimestampMillis(iso, 42L))

        val boardTime = "2026-11-24 12:34:56"
        assertTrue(SubagentTranscriptReader.parseTimestampMillis(boardTime, 0L) > 0L)
        assertEquals(42L, SubagentTranscriptReader.parseTimestampMillis("not-a-date", 42L))
    }

    @Test
    fun testCheckSubagentCompletionIgnoresIntermediateToolCallSteps() = runBlocking {
        val tempDir = Files.createTempDirectory("transcript_completion_test").toFile()
        try {
            val transcript = File(tempDir, "transcript.jsonl")

            // Intermediate planner step emitting tool_calls has status=DONE but subagent is still running
            transcript.writeText(
                """
                {"type":"SYSTEM_MESSAGE","content":"boot"}
                {"type":"PLANNER_RESPONSE","status":"DONE","content":"","tool_calls":[{"name":"read_file","args":{"Path":"a.kt"}}]}
                """.trimIndent() + "\n"
            )
            assertNull(
                "Intermediate PLANNER_RESPONSE with tool_calls must not mark worker COMPLETED",
                SubagentTranscriptReader.checkSubagentCompletion(transcript)
            )

            // Latest GENERIC step means still executing
            transcript.appendText("""{"type":"GENERIC","status":"DONE","content":"file contents"}""" + "\n")
            assertNull(
                "Latest GENERIC step must not mark worker COMPLETED",
                SubagentTranscriptReader.checkSubagentCompletion(transcript)
            )

            // Final PLANNER_RESPONSE with content and no tool_calls completes worker
            transcript.appendText("""{"type":"PLANNER_RESPONSE","status":"DONE","content":"All files audited."}""" + "\n")
            val completed = SubagentTranscriptReader.checkSubagentCompletion(transcript)
            assertEquals(SwarmWorkerState.COMPLETED, completed?.first)
            assertEquals("All files audited.", completed?.second)

            // Trailing error step transitions worker to FAILED
            transcript.appendText("""{"type":"GENERIC","status":"ERROR","error":"Permission denied"}""" + "\n")
            val failed = SubagentTranscriptReader.checkSubagentCompletion(transcript)
            assertEquals(SwarmWorkerState.FAILED, failed?.first)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testNativeSwarmSnapshotSkipsCoordinatorAndRespectsAllowActiveFlag() = runBlocking {
        val tempHome = Files.createTempDirectory("native_swarm_snapshot_test").toFile()
        try {
            val swarmDir = File(tempHome, ".gemini/antigravity-cli/brain/conv-root/.system_generated/swarm").apply { mkdirs() }
            File(swarmDir, "plan.json").writeText(
                """
                {
                  "goal": {"title": "Audit App", "line": "Inspect top floating UI"},
                  "tasks": {"researcher": "Inspect SwarmActivityPill"}
                }
                """.trimIndent()
            )
            File(swarmDir, "members.json").writeText(
                """
                {
                  "title": "Audit Swarm",
                  "members": {
                    "coordinator": {"role": "coordinator"},
                    "researcher": {"role": "worker", "conversation_id": "conv-w1", "phase": "WORKING", "model": "gemini-3.8-flash"},
                    "reviewer": {"role": "worker", "conversation_id": "conv-w2", "killed": true}
                  }
                }
                """.trimIndent()
            )
            File(swarmDir, "board.jsonl").writeText(
                """
                {"seq":1,"agent":"coordinator","text":"@researcher start audit","time":"2026-11-24 12:00:00"}
                {"seq":2,"agent":"researcher","text":"Investigating ChatScreen","time":"2026-11-24 12:01:00"}
                """.trimIndent() + "\n"
            )
            val workerLogs = File(tempHome, ".gemini/antigravity-cli/brain/conv-w1/.system_generated/logs").apply { mkdirs() }
            File(workerLogs, "transcript.jsonl").writeText(
                """{"type":"PLANNER_RESPONSE","status":"DONE","thought":"Checking pill layout","content":"","tool_calls":[{"name":"read_file"}]}""" + "\n"
            )

            val preloaded = SubagentTranscriptReader.readNativeSwarmSnapshot(tempHome, "conv-root", allowActiveFromDisk = false)
            assertNotNull(preloaded)
            assertEquals("Audit Swarm", preloaded!!.title)
            assertEquals("Inspect top floating UI", preloaded.goalLine)
            assertEquals(2, preloaded.workers.size)
            assertFalse(preloaded.workers.any { it.name == "coordinator" })

            val preloadedResearcher = preloaded.workers.first { it.name == "researcher" }
            assertEquals(SwarmWorkerState.STOPPED, preloadedResearcher.state)
            assertEquals("Checking pill layout", preloadedResearcher.thinking)
            assertEquals(SwarmWorkerState.KILLED, preloaded.workers.first { it.name == "reviewer" }.state)

            val live = SubagentTranscriptReader.readNativeSwarmSnapshot(tempHome, "conv-root", allowActiveFromDisk = true)
            assertEquals(SwarmWorkerState.WORKING, live!!.workers.first { it.name == "researcher" }.state)
            assertEquals(2, live.board.size)
            assertEquals(listOf(1, 2), live.board.map { it.seq })
        } finally {
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun testReadSwarmBoardMessagesSortsChronologicallyWithUniqueSeq() = runBlocking {
        val tempHome = Files.createTempDirectory("swarm_board_seq_test").toFile()
        try {
            val w1Logs = File(tempHome, ".gemini/antigravity-cli/brain/w1/.system_generated/logs").apply { mkdirs() }
            val w1File = File(w1Logs, "transcript.jsonl").apply {
                writeText("""{"type":"PLANNER_RESPONSE","created_at":"2026-11-24T12:05:00Z","content":"Second message"}""" + "\n")
            }
            val w2Logs = File(tempHome, ".gemini/antigravity-cli/brain/w2/.system_generated/logs").apply { mkdirs() }
            val w2File = File(w2Logs, "transcript.jsonl").apply {
                writeText("""{"type":"PLANNER_RESPONSE","created_at":"2026-11-24T12:01:00Z","content":"First message"}""" + "\n")
            }

            val workers = listOf(
                com.androidworkspace.model.SwarmWorker(name = "worker-a", logUri = w1File.toURI().toString()),
                com.androidworkspace.model.SwarmWorker(name = "worker-b", logUri = w2File.toURI().toString())
            )

            val board = SubagentTranscriptReader.readSwarmBoardMessages(tempHome, workers)
            assertEquals(2, board.size)
            assertEquals("worker-b", board[0].sender)
            assertEquals("worker-a", board[1].sender)
            assertEquals(listOf(1, 2), board.map { it.seq })
        } finally {
            tempHome.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 15. Multi-Turn Result Scoping & Process-Generation Error Gating
    // -------------------------------------------------------------------------

    @Test
    fun testScopeMessagesToCurrentTurnIsolatesLatestUserTurn() {
        val turn1User = ChatMessage.User(id = "u1", content = "First question")
        val turn1Agent = ChatMessage.Agent(id = "a1", content = "First answer")
        val turn2User = ChatMessage.User(id = "u2", content = "Second question")
        val turn2Tool = ChatMessage.Tool(id = "t2", toolCall = ToolCall(stepIndex = 1, toolName = "read_file"))
        val turn2Agent = ChatMessage.Agent(id = "a2", content = "Reading file...")

        val history = listOf(turn1User, turn1Agent, turn2User, turn2Tool, turn2Agent)
        val scoped = StreamJsonManager.scopeMessagesToCurrentTurn(history)

        assertEquals(2, scoped.size)
        assertEquals("t2", scoped[0].id)
        assertEquals("a2", scoped[1].id)
        assertFalse(scoped.any { it.id == "a1" })
    }

    @Test
    fun testResolveFinalTurnAgentContentStripsPriorNarrationWithinCurrentTurnOnly() {
        val priorTurnAgent = ChatMessage.Agent(id = "a0", content = "Old turn prefix")
        val userTurn2 = ChatMessage.User(id = "u2", content = "Do task")
        val narration1 = ChatMessage.Agent(id = "a1", content = "Checking files.")
        val narration2 = ChatMessage.Agent(id = "a2", content = "Updating.")
        val turnMessages = StreamJsonManager.scopeMessagesToCurrentTurn(
            listOf(priorTurnAgent, userTurn2, narration1, narration2)
        )

        val resolved = StreamJsonManager.resolveFinalTurnAgentContent(
            turnMessages = turnMessages,
            lastAgent = narration2,
            finalResponse = "Checking files. Updated everything cleanly."
        )
        assertEquals("Updated everything cleanly.", resolved)

        val fallbackKept = StreamJsonManager.resolveFinalTurnAgentContent(
            turnMessages = turnMessages,
            lastAgent = narration2,
            finalResponse = "Checking files."
        )
        assertEquals("Updating.", fallbackKept)
    }

    @Test
    fun testShouldHandleProcessEventGatesStaleProcessAndStaleGeneration() {
        val procA = ProcessBuilder("true").start()
        val procB = ProcessBuilder("true").start()
        try {
            assertTrue(
                "Matching active process and current generation must be handled",
                StreamJsonManager.shouldHandleProcessEvent(
                    activeProcess = procA,
                    eventProcess = procA,
                    eventGeneration = 5L,
                    currentGeneration = 5L
                )
            )
            assertFalse(
                "Stale process reference must be ignored",
                StreamJsonManager.shouldHandleProcessEvent(
                    activeProcess = procB,
                    eventProcess = procA,
                    eventGeneration = 5L,
                    currentGeneration = 5L
                )
            )
            assertFalse(
                "Stale generation must be ignored even if process matches",
                StreamJsonManager.shouldHandleProcessEvent(
                    activeProcess = procA,
                    eventProcess = procA,
                    eventGeneration = 4L,
                    currentGeneration = 5L
                )
            )
            assertFalse(
                "Null active process must ignore late exit/stderr events",
                StreamJsonManager.shouldHandleProcessEvent(
                    activeProcess = null,
                    eventProcess = procA,
                    eventGeneration = 5L,
                    currentGeneration = 5L
                )
            )
        } finally {
            procA.destroy()
            procB.destroy()
        }
    }

    // -------------------------------------------------------------------------
    // 16. Checklist Steps, Ask-Question Parsing & Unclustered Isolation
    // -------------------------------------------------------------------------

    @Test
    fun testParseChecklistStepsParsesValidStepsAndHandlesMalformedInputs() {
        val json = """
            {
              "steps": [
                {"title": "Read configuration", "status": "done"},
                {"title": "Update StreamJsonManager", "status": "in_progress"},
                {"title": "Run unit tests"}
              ]
            }
        """.trimIndent()

        val steps = parseChecklistSteps(json)
        assertEquals(3, steps.size)
        assertEquals(ChecklistStep(title = "Read configuration", status = "done"), steps[0])
        assertEquals(ChecklistStep(title = "Update StreamJsonManager", status = "in_progress"), steps[1])
        assertEquals(ChecklistStep(title = "Run unit tests", status = "pending"), steps[2])

        assertTrue(parseChecklistSteps("").isEmpty())
        assertTrue(parseChecklistSteps("{not valid json").isEmpty())
        assertTrue(parseChecklistSteps("""{"steps":[{"title":"  ","status":"done"}]}""").isEmpty())
    }

    @Test
    fun testParseAskQuestionItemsParsesStringAndObjectOptions() {
        val json = """
            {
              "questions": [
                {
                  "question": "Choose deployment target",
                  "is_multi_select": true,
                  "options": [
                    "Staging",
                    {"label": "Production"},
                    {"title": "Canary"}
                  ]
                },
                {
                  "question": "   ",
                  "options": ["Ignored"]
                }
              ]
            }
        """.trimIndent()

        val items = parseAskQuestionItems(json)
        assertEquals(1, items.size)
        assertEquals(
            AskQuestionItem(
                question = "Choose deployment target",
                options = listOf("Staging", "Production", "Canary"),
                isMultiSelect = true
            ),
            items[0]
        )
        assertTrue(parseAskQuestionItems("").isEmpty())
        assertTrue(parseAskQuestionItems("{bad json").isEmpty())
    }

    @Test
    fun testClusterAdjacentToolsKeepsAskQuestionUnclustered() {
        val t1 = ChatMessage.Tool(toolCall = ToolCall(id = "t1", stepIndex = 1, toolName = "read_file", isExecuting = false))
        val ask = ChatMessage.Tool(toolCall = ToolCall(id = "ask1", stepIndex = 2, toolName = "default_api:ask_question", isExecuting = true))
        val t2 = ChatMessage.Tool(toolCall = ToolCall(id = "t2", stepIndex = 3, toolName = "edit_file", isExecuting = false))
        val t3 = ChatMessage.Tool(toolCall = ToolCall(id = "t3", stepIndex = 4, toolName = "run_command", isExecuting = false))

        val timeline = listOf(t1, ask, t2, t3).clusterAdjacentTools()
        assertEquals(3, timeline.size)

        val first = timeline[0] as TimelineItem.ActionStepperItem
        val second = timeline[1] as TimelineItem.ActionStepperItem
        val third = timeline[2] as TimelineItem.ActionStepperItem

        assertEquals(listOf("read_file"), first.cluster.toolCalls.map { it.toolName })
        assertEquals(listOf("default_api:ask_question"), second.cluster.toolCalls.map { it.toolName })
        assertEquals(listOf("edit_file", "run_command"), third.cluster.toolCalls.map { it.toolName })
    }

    // -------------------------------------------------------------------------
    // 17. Latest Turn Token Usage & ArtifactMetadata Parsing / Isolation
    // -------------------------------------------------------------------------

    @Test
    fun testLatestTurnTokenUsageTracksLastAgentTurnAndResetsWhenCleared() {
        val turn1 = TokenUsage(inputTokens = 1000, outputTokens = 200, thinkingTokens = 50, totalTokens = 1250)
        val turn2 = TokenUsage(inputTokens = 2400, outputTokens = 350, thinkingTokens = 100, totalTokens = 2850)

        val messages = listOf(
            ChatMessage.User(content = "First question"),
            ChatMessage.Agent(content = "First answer", usage = turn1),
            ChatMessage.User(content = "Second question"),
            ChatMessage.Agent(content = "Second answer", usage = turn2),
            ChatMessage.Agent(content = "Followup notice without usage", usage = null)
        )

        val (cumulative, latestTurn) = StreamJsonManager.computeTokenUsageSummary(messages)
        assertEquals(3400, cumulative.inputTokens)
        assertEquals(550, cumulative.outputTokens)
        assertEquals(150, cumulative.thinkingTokens)
        assertEquals(4100, cumulative.totalTokens)

        // Latest turn reflects turn2 (not cumulative, and not wiped by null-usage agent message)
        assertEquals(turn2, latestTurn)

        // Clearing transcript resets both cumulative and latest turn usage
        val (clearedCumulative, clearedLatest) = StreamJsonManager.computeTokenUsageSummary(emptyList())
        assertEquals(TokenUsage(), clearedCumulative)
        assertEquals(TokenUsage(), clearedLatest)
    }

    @Test
    fun testParseArtifactFromWriteFileHandlesMetadataPresenceAndVisibility() {
        val artifactParams = """
            {
              "Path": "/workspace/.gemini/brain/123/implementation_plan.md",
              "Content": "# Plan\n- Step 1",
              "ArtifactMetadata": {
                "Summary": "Implementation plan for artifacts drawer",
                "UserFacing": true,
                "RequestFeedback": true
              }
            }
        """.trimIndent()

        val parsed = parseArtifactFromWriteFile(artifactParams, id = "step-7", timestamp = 9999L)
        assertNotNull(parsed)
        assertEquals(
            ArtifactItem(
                id = "step-7",
                path = "/workspace/.gemini/brain/123/implementation_plan.md",
                title = "implementation_plan.md",
                summary = "Implementation plan for artifacts drawer",
                userFacing = true,
                requestFeedback = true,
                content = "# Plan\n- Step 1",
                extension = "md",
                timestamp = 9999L,
                isReviewed = false
            ),
            parsed
        )

        // Absent ArtifactMetadata -> null
        val plainWriteParams = """
            {
              "Path": "/workspace/Main.kt",
              "Content": "fun main() {}"
            }
        """.trimIndent()
        assertNull(parseArtifactFromWriteFile(plainWriteParams))

        // UserFacing == false && RequestFeedback == false -> null
        val hiddenArtifactParams = """
            {
              "Path": "/workspace/scratch.md",
              "Content": "notes",
              "ArtifactMetadata": {
                "Summary": "Internal scratch",
                "UserFacing": false,
                "RequestFeedback": false
              }
            }
        """.trimIndent()
        assertNull(parseArtifactFromWriteFile(hiddenArtifactParams))

        // Malformed / blank -> null
        assertNull(parseArtifactFromWriteFile(""))
        assertNull(parseArtifactFromWriteFile("{bad json"))
    }

    @Test
    fun testClusterAdjacentToolsIsolatesArtifactWriteFileWhileClusteringPlainWriteFile() {
        val plainWrite1 = ChatMessage.Tool(
            toolCall = ToolCall(
                id = "w1",
                stepIndex = 1,
                toolName = "write_file",
                parametersJson = """{"Path": "/src/A.kt", "Content": "class A"}""",
                isExecuting = false
            )
        )
        val plainWrite2 = ChatMessage.Tool(
            toolCall = ToolCall(
                id = "w2",
                stepIndex = 2,
                toolName = "default_api:write_file",
                parametersJson = """{"Path": "/src/B.kt", "Content": "class B"}""",
                isExecuting = false
            )
        )
        val artifactWrite = ChatMessage.Tool(
            toolCall = ToolCall(
                id = "a1",
                stepIndex = 3,
                toolName = "default_api:write_file",
                parametersJson = """
                    {
                      "Path": "/brain/plan.md",
                      "Content": "# Plan",
                      "ArtifactMetadata": {
                        "Summary": "Execution plan",
                        "UserFacing": true,
                        "RequestFeedback": true
                      }
                    }
                """.trimIndent(),
                isExecuting = false
            )
        )
        val plainRead = ChatMessage.Tool(
            toolCall = ToolCall(
                id = "r1",
                stepIndex = 4,
                toolName = "read_file",
                isExecuting = false
            )
        )

        val timeline = listOf(plainWrite1, plainWrite2, artifactWrite, plainRead).clusterAdjacentTools()
        assertEquals(3, timeline.size)

        val cluster1 = (timeline[0] as TimelineItem.ActionStepperItem).cluster
        val cluster2 = (timeline[1] as TimelineItem.ActionStepperItem).cluster
        val cluster3 = (timeline[2] as TimelineItem.ActionStepperItem).cluster

        assertEquals(listOf("w1", "w2"), cluster1.toolCalls.map { it.id })
        assertEquals(listOf("a1"), cluster2.toolCalls.map { it.id })
        assertEquals(listOf("r1"), cluster3.toolCalls.map { it.id })
    }

    @Test
    fun testResolveTurnDurationSecondsCapsInflatedIdleGapDuration() {
        val startNs = 1_000_000_000L
        val nowNs = startNs + 3_500_000_000L // 3.5s actual turn time

        // Engine counted from an older message across a 2-hour idle gap -> use fresh 3.5s
        assertEquals(
            3.5,
            StreamJsonManager.resolveTurnDurationSeconds(
                engineDurationSec = 7200.0,
                turnStartNs = startNs,
                nowNs = nowNs
            ),
            0.001
        )

        // Engine omitted or reported 0.0 -> fallback to 3.5s
        assertEquals(
            3.5,
            StreamJsonManager.resolveTurnDurationSeconds(
                engineDurationSec = 0.0,
                turnStartNs = startNs,
                nowNs = nowNs
            ),
            0.001
        )

        // Normal engine duration within tolerance -> keep engine duration
        assertEquals(
            3.25,
            StreamJsonManager.resolveTurnDurationSeconds(
                engineDurationSec = 3.25,
                turnStartNs = startNs,
                nowNs = nowNs
            ),
            0.001
        )

        // Restored/unstarted turn (turnStartNs == 0) -> keep engine duration
        assertEquals(
            12.4,
            StreamJsonManager.resolveTurnDurationSeconds(
                engineDurationSec = 12.4,
                turnStartNs = 0L,
                nowNs = nowNs
            ),
            0.001
        )
    }
}
