package com.androidworkspace.service

import com.androidworkspace.model.clusterAdjacentTools
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ConversationManagerTest {

    @Test
    fun testCleanUserPromptStandardAntigravityFormat() {
        val raw = """
            <USER_REQUEST>
            hi
            </USER_REQUEST>
            <ADDITIONAL_METADATA>
            The current local time is: 2026-11-16T06:41:58Z.
            </ADDITIONAL_METADATA>
            <USER_SETTINGS_CHANGE>
            The user changed setting `Model Selection` from None to Gemini 3.8 Flash (Medium). No need to comment on this change if the user doesn't ask about it.
            </USER_SETTINGS_CHANGE>
        """.trimIndent()

        val cleaned = ConversationManager.cleanUserPrompt(raw)
        assertEquals("hi", cleaned)
    }

    @Test
    fun testCleanUserPromptMultilineContent() {
        val raw = """
            <USER_REQUEST>
            Line 1 of request.
            Line 2 of request.
            Line 3 of request.
            </USER_REQUEST>
            <ADDITIONAL_METADATA>
            The current local time is: 2026-11-16T06:41:58Z.
            </ADDITIONAL_METADATA>
        """.trimIndent()

        val cleaned = ConversationManager.cleanUserPrompt(raw)
        assertEquals("Line 1 of request.\nLine 2 of request.\nLine 3 of request.", cleaned)
    }

    @Test
    fun testCleanUserPromptWithoutMetadataTags() {
        val raw = "Hello Antigravity, please help me build this feature."
        val cleaned = ConversationManager.cleanUserPrompt(raw)
        assertEquals(raw, cleaned)
    }

    @Test
    fun testCleanUserPromptMalformedOrMissingAngleBrackets() {
        val raw = """
            USER_REQUEST>
            fix the login issue
            USER_REQUEST>
            <ADDITIONAL_METADATA>
            The current local time is: 2026-11-16T06:41:58Z.
            ADDITIONAL_METADATA>
        """.trimIndent()

        val cleaned = ConversationManager.cleanUserPrompt(raw)
        assertEquals("fix the login issue", cleaned)
    }

    @Test
    fun testCleanUserPromptEmptyAndWhitespace() {
        assertEquals("", ConversationManager.cleanUserPrompt(""))
        assertEquals("", ConversationManager.cleanUserPrompt("   \n\t  "))
    }

    @Test
    fun testCleanUserPromptStripsVoiceInstructionsAndExtractsLatestTalkerUserLine() {
        val raw = """
            <voice_instructions>
            With <talker_agent_context>, a live voice handles casual chat, sends tasks here, and speaks your reply.
            </voice_instructions>
            <talker_agent_context>
            [2026-12-03T04:12:01-08:00] user: "Hi, how are you doing?"
            [2026-12-03T04:12:02-08:00] talker: "I'm doing well, thanks for asking!"
            [2026-12-03T04:12:13-08:00] user: "Can you check when will the anti-gravity will allow the argon or neon usage on ProTile?"
            [2026-12-03T04:12:23-08:00] talker: "I'll look into the ProTile specifications"
            </talker_agent_context>
        """.trimIndent()

        val cleaned = ConversationManager.cleanUserPrompt(raw)
        assertEquals(
            "Can you check when will the anti-gravity will allow the argon or neon usage on ProTile?",
            cleaned
        )
    }

    @Test
    fun testCleanUserPromptUnwrapsUserRequestContainingVoiceInstructionsAndTalkerContext() {
        val raw = """
            <USER_REQUEST>
            <voice_instructions>
            With <talker_agent_context>, a live voice handles casual chat, sends tasks here, and speaks your reply.
            </voice_instructions>
            <talker_agent_context>
            [2026-12-03T20:27:37-08:00] user: "Hello."
            [2026-12-03T20:27:38-08:00] talker: "Hello there, I'm here if you need any assistance today."
            [2026-12-03T20:28:06-08:00] user: "Can you"
            [2026-12-03T20:28:08-08:00] talker: "I'll search for the latest schedule"
            </talker_agent_context>
            </USER_REQUEST>
            <ADDITIONAL_METADATA>
            The current local time is: 2026-12-04T10:53:28Z.
            </ADDITIONAL_METADATA>
        """.trimIndent()

        val cleaned = ConversationManager.cleanUserPrompt(raw)
        assertEquals("Can you", cleaned)
    }

    @Test
    fun testLoadConversationsFromDirFiltersSubagentsAndSwarmWorkersWhilePreservingMainChats() {
        val brainDir = Files.createTempDirectory("brain_test").toFile()
        try {
            fun writeTranscript(convId: String, lines: List<String>) {
                val logsDir = File(brainDir, "$convId/.system_generated/logs")
                logsDir.mkdirs()
                File(logsDir, "transcript.jsonl").writeText(lines.joinToString("\n"))
            }

            // 1. Main conversation with DB summary title
            writeTranscript(
                "main-conv-1",
                listOf(
                    """{"type":"USER_INPUT","content":"<USER_REQUEST>Fix voice mode</USER_REQUEST>"}""",
                    """{"type":"PLANNER_RESPONSE","content":"Done"}"""
                )
            )

            // 2. Brand-new main conversation not yet in DB summaries (must be preserved!)
            writeTranscript(
                "brand-new-main-2",
                listOf(
                    """{"type":"USER_INPUT","content":"<USER_REQUEST>New unindexed chat</USER_REQUEST>"}"""
                )
            )

            // 3. Subagent conversation marked in DB (even though it starts with USER_INPUT)
            writeTranscript(
                "subagent-db-3",
                listOf(
                    """{"type":"USER_INPUT","content":"Investigate timer bug"}"""
                )
            )

            // 4. Swarm worker listed in main-conv-1's swarm/members.json (not yet in DB)
            writeTranscript(
                "swarm-worker-4",
                listOf(
                    """{"type":"USER_INPUT","content":"Audit ViewModels"}"""
                )
            )
            val swarmDir = File(brainDir, "main-conv-1/.system_generated/swarm")
            swarmDir.mkdirs()
            File(swarmDir, "members.json").writeText(
                """
                {
                  "members": {
                    "coordinator": { "conversation_id": "main-conv-1", "role": "coordinator" },
                    "auditor-1": { "conversation_id": "swarm-worker-4", "role": "worker" }
                  }
                }
                """.trimIndent()
            )

            // 5. System-initiated subagent/workflow transcript starting with SYSTEM_MESSAGE
            writeTranscript(
                "system-subagent-5",
                listOf(
                    """{"type":"SYSTEM_MESSAGE","content":"Subagent bootstrap"}""",
                    """{"type":"USER_INPUT","content":"Internal task"}"""
                )
            )

            val summaries = mapOf(
                "main-conv-1" to ConversationSummaryMeta(
                    title = "Voice Mode Investigation",
                    agentName = "",
                    parentConversationId = "",
                    nestingDepth = 0
                ),
                "subagent-db-3" to ConversationSummaryMeta(
                    title = "Timer Investigator",
                    agentName = "research",
                    parentConversationId = "main-conv-1",
                    nestingDepth = 1
                )
            )

            val result = ConversationManager.loadConversationsFromDir(
                brainDir = brainDir,
                summaries = summaries,
                relativeTimeFormatter = { "just now" }
            )

            assertEquals(listOf("main-conv-1", "brand-new-main-2").sorted(), result.map { it.id }.sorted())
            val mainItem = result.first { it.id == "main-conv-1" }
            assertEquals("Voice Mode Investigation", mainItem.title)
            assertEquals(2, mainItem.turnCount)
            val newItem = result.first { it.id == "brand-new-main-2" }
            assertEquals("New unindexed chat", newItem.title)
        } finally {
            brainDir.deleteRecursively()
        }
    }

    @Test
    fun testParseTranscriptMessagesAssignsUniqueIdsWhenStepIndexRepeats() {
        val tempFile = Files.createTempFile("transcript_dup", ".jsonl").toFile()
        try {
            tempFile.writeText(
                listOf(
                    """{"step_index":27,"type":"USER_INPUT","content":"<USER_REQUEST>First</USER_REQUEST>"}""",
                    """{"step_index":27,"type":"PLANNER_RESPONSE","content":"Checking alpha"}""",
                    """{"step_index":27,"type":"PLANNER_RESPONSE","content":"Checking beta","tool_calls":[{"name":"read_file","args":{"Path":"a.kt"}}]}""",
                    """{"step_index":27,"type":"PLANNER_RESPONSE","content":"Finished gamma"}"""
                ).joinToString("\n")
            )

            val parsed = ConversationManager.parseTranscriptMessages(tempFile)
            val ids = parsed.map { it.id }
            assertEquals("Expected all parsed message IDs to be unique, got $ids", ids.size, ids.distinct().size)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testClusterAdjacentToolsGuaranteesUniqueTimelineIds() {
        val messages = listOf(
            com.androidworkspace.model.ChatMessage.Agent(id = "agent-27", content = "First response"),
            com.androidworkspace.model.ChatMessage.Agent(id = "agent-27", content = "Second response"),
            com.androidworkspace.model.ChatMessage.User(id = "user-1", content = "Hello"),
            com.androidworkspace.model.ChatMessage.User(id = "user-1", content = "Again")
        )

        val timeline = messages.clusterAdjacentTools()
        val ids = timeline.map { it.id }
        assertEquals(4, ids.size)
        assertEquals("Expected all timeline item IDs to be unique, got $ids", ids.size, ids.distinct().size)
    }
}
