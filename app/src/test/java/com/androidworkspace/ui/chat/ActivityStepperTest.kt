package com.androidworkspace.ui.chat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.PostAdd
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Terminal
import com.androidworkspace.model.ToolActionType
import com.androidworkspace.model.ToolCall
import com.androidworkspace.model.ToolCluster
import com.androidworkspace.model.clusterAdjacentTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityStepperTest {

    @Test
    fun testResolveActionIcon_mapsAllActionTypesCorrectly() {
        assertEquals(Icons.AutoMirrored.Filled.MenuBook, resolveActionIcon(ToolActionType.READ))
        assertEquals(Icons.Default.Edit, resolveActionIcon(ToolActionType.EDIT))
        assertEquals(Icons.Default.PostAdd, resolveActionIcon(ToolActionType.WRITE))
        assertEquals(Icons.Default.Terminal, resolveActionIcon(ToolActionType.COMMAND))
        assertEquals(Icons.Default.Search, resolveActionIcon(ToolActionType.SEARCH))
        assertEquals(Icons.Default.SmartToy, resolveActionIcon(ToolActionType.SUBAGENT))
        assertEquals(Icons.Default.AutoAwesome, resolveActionIcon(ToolActionType.GENERIC))
    }

    @Test
    fun testToolCluster_emptyCluster_hasZeroCount() {
        val cluster = ToolCluster()
        assertEquals(0, cluster.count)
        assertFalse(cluster.hasError)
        assertFalse(cluster.isExecuting)
        assertEquals(0.0, cluster.totalDurationSeconds, 0.001)
    }

    @Test
    fun testToolCluster_withSuccessfulSteps_calculatesTotals() {
        val tools = listOf(
            ToolCall(id = "1", toolName = "read_file", durationSeconds = 0.5, isExecuting = false),
            ToolCall(id = "2", toolName = "edit_file", durationSeconds = 1.2, isExecuting = false)
        )
        val clusters = ActionResolver.clusterAdjacentToolCalls(tools)
        assertEquals(1, clusters.size)
        val cluster = clusters.first()

        assertEquals(2, cluster.count)
        assertEquals(1.7, cluster.totalDurationSeconds, 0.001)
        assertFalse(cluster.hasError)
        assertFalse(cluster.isExecuting)
        assertEquals(0, cluster.errorCount)
    }

    @Test
    fun testToolCluster_withErrorStep_detectsErrors() {
        val tools = listOf(
            ToolCall(id = "1", toolName = "run_command", isExecuting = false, isError = true, durationSeconds = 2.0),
            ToolCall(id = "2", toolName = "read_file", isExecuting = false, isError = false, durationSeconds = 0.3)
        )
        val clusters = ActionResolver.clusterAdjacentToolCalls(tools)
        val cluster = clusters.first()

        assertEquals(2, cluster.count)
        assertTrue(cluster.hasError)
        assertEquals(1, cluster.errorCount)
        assertFalse(cluster.isExecuting)
    }

    @Test
    fun testToolCluster_withExecutingStep_marksClusterExecuting() {
        val tools = listOf(
            ToolCall(id = "1", toolName = "search_web", isExecuting = false, durationSeconds = 0.8),
            ToolCall(id = "2", toolName = "invoke_subagent", isExecuting = true)
        )
        val clusters = ActionResolver.clusterAdjacentToolCalls(tools)
        val cluster = clusters.first()

        assertEquals(2, cluster.count)
        assertTrue(cluster.isExecuting)
    }

    @Test
    fun testActionResolverIntegration_stepLabels() {
        val step1 = ToolCall(
            toolName = "default_api:read_file",
            parametersJson = """{"Path":"/path/to/ActivityStepper.kt"}""",
            isExecuting = false,
            durationSeconds = 0.12
        )
        val resolved = ActionResolver.resolve(step1)

        assertEquals(ToolActionType.READ, resolved.type)
        assertEquals("Read", resolved.verb)
        assertEquals("ActivityStepper.kt", resolved.target)
        assertEquals("0.1s", resolved.durationText)
        assertEquals("Read ActivityStepper.kt", resolved.headline)
    }

    @Test
    fun testRecompositionStability_clusterIdAndCompletedStepsStableAcrossStreamingDeltas() {
        // Step 1: Initial state with 1 completed tool and 1 active streaming tool
        val step1Completed = ToolCall(
            id = "tool-step-1",
            stepIndex = 1,
            toolName = "read_file",
            parametersJson = """{"Path":"/workspace/App.kt"}""",
            output = "class App {}",
            isExecuting = false,
            durationSeconds = 0.42
        )
        val step2ActiveInitial = ToolCall(
            id = "tool-step-2",
            stepIndex = 2,
            toolName = "run_command",
            parametersJson = """{"CommandLine":"./build.sh"}""",
            output = "Building",
            isExecuting = true,
            durationSeconds = 0.0
        )

        val initialTools = listOf(step1Completed, step2ActiveInitial)
        val initialCluster = ActionResolver.clusterAdjacentToolCalls(initialTools).first()

        assertEquals("tool-step-1", initialCluster.id)
        assertTrue(initialCluster.isExecuting)
        assertEquals(2, initialCluster.count)

        // Step 2: Streaming delta arrives for step 2 (output text expands)
        val step2ActiveDelta = step2ActiveInitial.copy(
            output = "Building target: 50% completed"
        )
        val updatedTools = listOf(step1Completed, step2ActiveDelta)
        val updatedCluster = ActionResolver.clusterAdjacentToolCalls(updatedTools).first()

        // Cluster ID must remain identical so LazyColumn / ActivityStepper identity is preserved
        assertEquals(initialCluster.id, updatedCluster.id)
        assertEquals(2, updatedCluster.count)
        assertTrue(updatedCluster.isExecuting)

        // Step 1 reference must be completely identical (referential and structural equality)
        // so Compose ActivityStepRow skips recomposition for step 1
        assertTrue(step1Completed === updatedCluster.toolCalls[0])
        assertEquals(step1Completed.id, updatedCluster.toolCalls[0].id)
        assertFalse(updatedCluster.toolCalls[0].isExecuting)

        // Step 2 has updated delta
        assertEquals("Building target: 50% completed", updatedCluster.toolCalls[1].output)
        assertEquals("tool-step-2", updatedCluster.toolCalls[1].id)
    }

    @Test
    fun testTimelineClusteringStability_preservesClusterIdentityAcrossTurnUpdates() {
        val step1 = ToolCall(id = "tool-alpha", stepIndex = 1, toolName = "read_file", isExecuting = false)
        val step2 = ToolCall(id = "tool-beta", stepIndex = 2, toolName = "write_file", isExecuting = true)

        val messages = listOf(
            com.androidworkspace.model.ChatMessage.User(id = "user-1", content = "Refactor code"),
            com.androidworkspace.model.ChatMessage.Tool(id = "msg-tool-1", toolCall = step1),
            com.androidworkspace.model.ChatMessage.Tool(id = "msg-tool-2", toolCall = step2)
        )

        val timelineItems = messages.clusterAdjacentTools()
        assertEquals(2, timelineItems.size)
        assertTrue(timelineItems[0] is com.androidworkspace.model.TimelineItem.UserItem)
        assertTrue(timelineItems[1] is com.androidworkspace.model.TimelineItem.ActionStepperItem)

        val stepperItem = timelineItems[1] as com.androidworkspace.model.TimelineItem.ActionStepperItem
        assertEquals("tool-alpha", stepperItem.id)
        assertEquals("tool-alpha", stepperItem.cluster.id)
        assertEquals(2, stepperItem.cluster.count)
        assertTrue(stepperItem.cluster.isExecuting)
    }

    @Test
    fun testToolCluster_actionBreakdownCounts_calculatesTypeCountsCorrectly() {
        val tools = listOf(
            ToolCall(id = "1", toolName = "read_file"),
            ToolCall(id = "2", toolName = "read_file"),
            ToolCall(id = "3", toolName = "edit_file"),
            ToolCall(id = "4", toolName = "write_file"),
            ToolCall(id = "5", toolName = "run_command"),
            ToolCall(id = "6", toolName = "search_web"),
            ToolCall(id = "7", toolName = "invoke_subagent")
        )
        val cluster = ToolCluster(toolCalls = tools)

        assertEquals(7, cluster.count)
        assertTrue(cluster.isSpamBatch)
        assertEquals(2, cluster.readCount)
        assertEquals(1, cluster.editCount)
        assertEquals(1, cluster.writeCount)
        assertEquals(1, cluster.commandCount)
        assertEquals(1, cluster.searchCount)
        assertEquals(1, cluster.subagentCount)
    }

    @Test
    fun testTimelineClustering_antiSpamBundling_mergesAdjacentActionClusters() {
        val step1 = ToolCall(id = "tool-1", toolName = "read_file")
        val step2 = ToolCall(id = "tool-2", toolName = "edit_file")
        val step3 = ToolCall(id = "tool-3", toolName = "run_command")

        val messages = listOf(
            com.androidworkspace.model.ChatMessage.User(content = "Execute tasks"),
            com.androidworkspace.model.ChatMessage.Tool(toolCall = step1),
            com.androidworkspace.model.ChatMessage.Tool(toolCall = step2),
            com.androidworkspace.model.ChatMessage.Tool(toolCall = step3)
        )

        val timeline = messages.clusterAdjacentTools()
        assertEquals(2, timeline.size)
        assertTrue(timeline[0] is com.androidworkspace.model.TimelineItem.UserItem)
        assertTrue(timeline[1] is com.androidworkspace.model.TimelineItem.ActionStepperItem)

        val stepper = timeline[1] as com.androidworkspace.model.TimelineItem.ActionStepperItem
        assertEquals(3, stepper.cluster.count)
        assertTrue(stepper.cluster.isSpamBatch)
    }

    @Test
    fun testSwarmSession_domainModelProperties() {
        val worker1 = com.androidworkspace.model.SwarmWorker(
            name = "auditor",
            role = "Security Auditor",
            state = com.androidworkspace.model.SwarmWorkerState.WORKING
        )
        val worker2 = com.androidworkspace.model.SwarmWorker(
            name = "verifier",
            role = "Test Verifier",
            state = com.androidworkspace.model.SwarmWorkerState.WAITING
        )
        val session = com.androidworkspace.model.SwarmSession(
            title = "12-Agent Swarm",
            goalLine = "Zero regression security audit",
            workers = listOf(worker1, worker2),
            isActive = true
        )

        assertTrue(session.isActive)
        assertEquals(1, session.activeWorkerCount)
        assertEquals(2, session.workers.size)
    }

    @Test
    fun testChatMessageAgent_attributionFields_defaultsToNull() {
        val agentMsg = com.androidworkspace.model.ChatMessage.Agent(
            content = "Hello from coordinator",
            agentName = "coordinator",
            agentRole = "Swarm Coordinator",
            modelTier = "gemini-3.8-flash-high"
        )
        assertEquals("coordinator", agentMsg.agentName)
        assertEquals("Swarm Coordinator", agentMsg.agentRole)
        assertEquals("gemini-3.8-flash-high", agentMsg.modelTier)
    }
}
