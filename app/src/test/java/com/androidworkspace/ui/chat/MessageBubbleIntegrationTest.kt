package com.androidworkspace.ui.chat

import com.androidworkspace.model.AskQuestionItem
import com.androidworkspace.model.ChatMessage
import com.androidworkspace.model.TimelineItem
import com.androidworkspace.model.TokenUsage
import com.androidworkspace.model.ToolCall
import com.androidworkspace.model.clusterAdjacentTools
import com.androidworkspace.model.parseArtifactFromWriteFile
import com.androidworkspace.model.parseAskQuestionItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class MessageBubbleIntegrationTest {

    @Test
    fun testClusterAdjacentTools_emptyList_returnsEmpty() {
        val emptyList = emptyList<ChatMessage>()
        val result = emptyList.clusterAdjacentTools()
        assertTrue(result.isEmpty())
    }

    @Test
    fun testClusterAdjacentTools_onlyUserAndAgentMessages_preservesIdentityAndOrder() {
        val u1 = ChatMessage.User(id = "u1", content = "Hello")
        val a1 = ChatMessage.Agent(id = "a1", content = "Hi there!")
        val u2 = ChatMessage.User(id = "u2", content = "How are you?")

        val messages = listOf(u1, a1, u2)
        val timeline = messages.clusterAdjacentTools()

        assertEquals(3, timeline.size)
        assertTrue(timeline[0] is TimelineItem.UserItem)
        assertEquals("u1", (timeline[0] as TimelineItem.UserItem).message.id)
        assertTrue(timeline[1] is TimelineItem.AgentItem)
        assertEquals("a1", (timeline[1] as TimelineItem.AgentItem).message.id)
        assertTrue(timeline[2] is TimelineItem.UserItem)
        assertEquals("u2", (timeline[2] as TimelineItem.UserItem).message.id)
    }

    @Test
    fun testClusterAdjacentTools_consecutiveTools_collapseIntoSingleCluster() {
        val t1 = ChatMessage.Tool(
            id = "t1",
            toolCall = ToolCall(id = "tc1", toolName = "read_file", durationSeconds = 0.4, isExecuting = false)
        )
        val t2 = ChatMessage.Tool(
            id = "t2",
            toolCall = ToolCall(id = "tc2", toolName = "edit_file", durationSeconds = 1.1, isExecuting = false)
        )
        val t3 = ChatMessage.Tool(
            id = "t3",
            toolCall = ToolCall(id = "tc3", toolName = "run_command", durationSeconds = 2.5, isExecuting = false)
        )

        val messages = listOf(t1, t2, t3)
        val timeline = messages.clusterAdjacentTools()

        assertEquals(1, timeline.size)
        assertTrue(timeline.first() is TimelineItem.ActionStepperItem)

        val clusterItem = timeline.first() as TimelineItem.ActionStepperItem
        assertEquals("tc1", clusterItem.cluster.id)
        assertEquals(3, clusterItem.cluster.count)
        assertEquals(4.0, clusterItem.cluster.totalDurationSeconds, 0.001)
        assertFalse(clusterItem.cluster.isExecuting)
        assertFalse(clusterItem.cluster.hasError)
    }

    @Test
    fun testClusterAdjacentTools_interleavedMessagesAndTools_preservesSequence() {
        val u1 = ChatMessage.User(id = "u1", content = "Refactor this file")
        val t1 = ChatMessage.Tool(
            id = "t1",
            toolCall = ToolCall(id = "tc1", toolName = "read_file", durationSeconds = 0.3)
        )
        val t2 = ChatMessage.Tool(
            id = "t2",
            toolCall = ToolCall(id = "tc2", toolName = "edit_file", durationSeconds = 0.7)
        )
        val a1 = ChatMessage.Agent(id = "a1", content = "Refactored the file. Now testing.")
        val t3 = ChatMessage.Tool(
            id = "t3",
            toolCall = ToolCall(id = "tc3", toolName = "run_command", durationSeconds = 1.2)
        )
        val n1 = ChatMessage.SystemNotice(id = "n1", message = "Build completed")
        val a2 = ChatMessage.Agent(id = "a2", content = "All done!", usage = TokenUsage(totalTokens = 150))

        val messages = listOf(u1, t1, t2, a1, t3, n1, a2)
        val timeline = messages.clusterAdjacentTools()

        assertEquals(6, timeline.size)

        // 1. User
        assertTrue(timeline[0] is TimelineItem.UserItem)
        assertEquals("u1", timeline[0].id)

        // 2. Clustered Tool 1 & 2
        assertTrue(timeline[1] is TimelineItem.ActionStepperItem)
        val cluster1 = (timeline[1] as TimelineItem.ActionStepperItem).cluster
        assertEquals(2, cluster1.count)
        assertEquals("tc1", cluster1.id)

        // 3. Agent narrative
        assertTrue(timeline[2] is TimelineItem.AgentItem)
        assertEquals("a1", timeline[2].id)

        // 4. Isolated Tool 3
        assertTrue(timeline[3] is TimelineItem.ActionStepperItem)
        val cluster2 = (timeline[3] as TimelineItem.ActionStepperItem).cluster
        assertEquals(1, cluster2.count)
        assertEquals("tc3", cluster2.id)

        // 5. System Notice
        assertTrue(timeline[4] is TimelineItem.NoticeItem)
        assertEquals("n1", timeline[4].id)

        // 6. Agent final
        assertTrue(timeline[5] is TimelineItem.AgentItem)
        assertEquals("a2", timeline[5].id)
    }

    @Test
    fun testClusterAdjacentTools_activeExecutingStep_propagatesToCluster() {
        val t1 = ChatMessage.Tool(
            id = "t1",
            toolCall = ToolCall(id = "tc1", toolName = "read_file", isExecuting = false, durationSeconds = 0.5)
        )
        val t2 = ChatMessage.Tool(
            id = "t2",
            toolCall = ToolCall(id = "tc2", toolName = "run_command", isExecuting = true)
        )

        val messages = listOf(t1, t2)
        val timeline = messages.clusterAdjacentTools()

        assertEquals(1, timeline.size)
        val cluster = (timeline.first() as TimelineItem.ActionStepperItem).cluster
        assertTrue(cluster.isExecuting)
        assertEquals(2, cluster.count)
    }

    @Test
    fun testClusterAdjacentTools_errorInStep_accumulatesErrorCount() {
        val t1 = ChatMessage.Tool(
            id = "t1",
            toolCall = ToolCall(id = "tc1", toolName = "read_file", isError = true, isExecuting = false)
        )
        val t2 = ChatMessage.Tool(
            id = "t2",
            toolCall = ToolCall(id = "tc2", toolName = "edit_file", isError = false, isExecuting = false)
        )
        val t3 = ChatMessage.Tool(
            id = "t3",
            toolCall = ToolCall(id = "tc3", toolName = "write_file", isError = true, isExecuting = false)
        )

        val messages = listOf(t1, t2, t3)
        val timeline = messages.clusterAdjacentTools()

        val cluster = (timeline.first() as TimelineItem.ActionStepperItem).cluster
        assertTrue(cluster.hasError)
        assertEquals(2, cluster.errorCount)
    }

    @Test
    fun testTimelineItem_idConsistency_usesFirstToolCallId() {
        val customId = UUID.randomUUID().toString()
        val t1 = ChatMessage.Tool(
            id = "tool_msg_1",
            toolCall = ToolCall(id = customId, toolName = "run_command")
        )
        val t2 = ChatMessage.Tool(
            id = "tool_msg_2",
            toolCall = ToolCall(id = "another_id", toolName = "read_file")
        )

        val timeline = listOf(t1, t2).clusterAdjacentTools()
        assertEquals(customId, timeline.first().id)
    }

    @Test
    fun testAgentMessageWithThinkingPreserved() {
        val a = ChatMessage.Agent(
            id = "a1",
            content = "Here is the result",
            thinking = "Analyzing user inquiry and calculating token distribution...",
            isThinking = false
        )
        assertEquals("a1", a.id)
        assertEquals("Here is the result", a.content)
        assertEquals("Analyzing user inquiry and calculating token distribution...", a.thinking)
        assertFalse(a.isThinking)
    }

    @Test
    fun testFormatAskQuestionResponses_singleQuestion_joinsWithComma() {
        val questions = listOf(
            AskQuestionItem(
                question = "Which target?",
                options = listOf("Android", "iOS", "Web"),
                isMultiSelect = true
            )
        )
        val formatted = formatAskQuestionResponses(
            questions = questions,
            selections = mapOf(0 to setOf("Web", "Android"))
        )
        assertEquals("Android, Web", formatted)
    }

    @Test
    fun testFormatAskQuestionResponses_multipleQuestions_formatsNumberedLines() {
        val questions = listOf(
            AskQuestionItem(
                question = "Framework?",
                options = listOf("Compose", "XML"),
                isMultiSelect = false
            ),
            AskQuestionItem(
                question = "Targets?",
                options = listOf("Phone", "Tablet", "Foldable"),
                isMultiSelect = true
            )
        )
        val formatted = formatAskQuestionResponses(
            questions = questions,
            selections = mapOf(
                0 to setOf("Compose"),
                1 to setOf("Foldable", "Phone")
            )
        )
        assertEquals("Q1: Compose\nQ2: Phone, Foldable", formatted)
    }

    @Test
    fun testAskQuestionToolCall_preservesSingleItemCluster() {
        val qTool = ChatMessage.Tool(
            id = "q1",
            toolCall = ToolCall(
                id = "tc_q1",
                toolName = "default_api:ask_question",
                parametersJson = """{"questions":[{"question":"Proceed?","options":["Yes","No"]}]}"""
            )
        )
        val timeline = listOf(qTool).clusterAdjacentTools()
        assertEquals(1, timeline.size)
        assertTrue(timeline.first() is TimelineItem.ActionStepperItem)
        val cluster = (timeline.first() as TimelineItem.ActionStepperItem).cluster
        assertEquals(1, cluster.count)
        assertEquals("default_api:ask_question", cluster.toolCalls.first().toolName)
    }

    @Test
    fun testParseAskQuestionItems_supportsCamelCaseAndSkipsEmptyOptions() {
        val json = """
            {
              "questions": [
                {
                  "question": "Select modules",
                  "isMultiSelect": true,
                  "options": ["Core", "UI"]
                },
                {
                  "question": "Missing options",
                  "options": ["   ", ""]
                }
              ]
            }
        """.trimIndent()
        val parsed = parseAskQuestionItems(json)
        assertEquals(1, parsed.size)
        assertEquals(
            AskQuestionItem(
                question = "Select modules",
                options = listOf("Core", "UI"),
                isMultiSelect = true
            ),
            parsed.first()
        )
    }

    @Test
    fun testClusterAdjacentTools_isolatesWriteFileWithArtifactMetadata_clustersPlainWriteFile() {
        val read = ChatMessage.Tool(
            id = "t1",
            toolCall = ToolCall(id = "tc1", toolName = "read_file", parametersJson = """{"Path":"/tmp/a.kt"}""")
        )
        val plainWrite = ChatMessage.Tool(
            id = "t2",
            toolCall = ToolCall(
                id = "tc2",
                toolName = "write_file",
                parametersJson = """{"Path":"/tmp/b.kt","Content":"fun b() {}"}"""
            )
        )
        val artifactWrite = ChatMessage.Tool(
            id = "t3",
            toolCall = ToolCall(
                id = "tc3",
                toolName = "default_api:write_file",
                parametersJson = """{"Path":"/tmp/plan.md","Content":"# Plan","ArtifactMetadata":{"Summary":"Implementation plan","UserFacing":true,"RequestFeedback":true}}"""
            )
        )
        val edit = ChatMessage.Tool(
            id = "t4",
            toolCall = ToolCall(id = "tc4", toolName = "edit_file", parametersJson = """{"Path":"/tmp/c.kt"}""")
        )

        val timeline = listOf(read, plainWrite, artifactWrite, edit).clusterAdjacentTools()

        assertEquals(3, timeline.size)

        // 1. read_file + plain write_file clustered together
        val firstCluster = (timeline[0] as TimelineItem.ActionStepperItem).cluster
        assertEquals(2, firstCluster.count)
        assertEquals(listOf("tc1", "tc2"), firstCluster.toolCalls.map { it.id })

        // 2. write_file with ArtifactMetadata isolated as single-item cluster
        val artifactCluster = (timeline[1] as TimelineItem.ActionStepperItem).cluster
        assertEquals(1, artifactCluster.count)
        assertEquals("tc3", artifactCluster.toolCalls.first().id)

        // 3. trailing edit_file
        val thirdCluster = (timeline[2] as TimelineItem.ActionStepperItem).cluster
        assertEquals(1, thirdCluster.count)
        assertEquals("tc4", thirdCluster.toolCalls.first().id)
    }

    @Test
    fun testParseArtifactFromWriteFile_validAndInvalidInputs() {
        val validJson = """
            {
              "Path": "/workspace/brain/implementation_plan.md",
              "Content": "# Plan\nDetails",
              "ArtifactMetadata": {
                "Summary": "Step-by-step plan",
                "UserFacing": true,
                "RequestFeedback": true
              }
            }
        """.trimIndent()
        val parsed = parseArtifactFromWriteFile(validJson, id = "art_1")
        assertNotNull(parsed)
        assertEquals("art_1", parsed!!.id)
        assertEquals("/workspace/brain/implementation_plan.md", parsed.path)
        assertEquals("implementation_plan.md", parsed.title)
        assertEquals("md", parsed.extension)
        assertEquals("Step-by-step plan", parsed.summary)
        assertEquals("# Plan\nDetails", parsed.content)
        assertTrue(parsed.userFacing)
        assertTrue(parsed.requestFeedback)
        assertFalse(parsed.isReviewed)

        // Snake-case metadata and mmd extension
        val snakeJson = """
            {
              "path": "/workspace/diagram.mmd",
              "content": "flowchart TD\nA-->B",
              "artifact_metadata": {
                "summary": "Flow",
                "user_facing": true,
                "request_feedback": false
              }
            }
        """.trimIndent()
        val parsedSnake = parseArtifactFromWriteFile(snakeJson)
        assertNotNull(parsedSnake)
        assertEquals("diagram.mmd", parsedSnake!!.title)
        assertEquals("mmd", parsedSnake.extension)
        assertTrue(parsedSnake.userFacing)
        assertFalse(parsedSnake.requestFeedback)

        // Plain write_file without ArtifactMetadata -> null
        assertNull(parseArtifactFromWriteFile("""{"Path":"/tmp/a.txt","Content":"hi"}"""))
        // Both UserFacing and RequestFeedback false -> null
        assertNull(
            parseArtifactFromWriteFile(
                """{"Path":"/tmp/a.md","ArtifactMetadata":{"Summary":"Internal","UserFacing":false,"RequestFeedback":false}}"""
            )
        )
        // Malformed JSON -> null
        assertNull(parseArtifactFromWriteFile("{not-json"))
    }
}
