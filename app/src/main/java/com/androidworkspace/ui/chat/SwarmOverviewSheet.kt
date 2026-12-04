package com.androidworkspace.ui.chat

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import com.androidworkspace.R
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidworkspace.model.SwarmBoardMessage
import com.androidworkspace.model.SwarmSession
import com.androidworkspace.model.SwarmWorker
import com.androidworkspace.model.SwarmWorkerState
import com.androidworkspace.ui.theme.AgyMotion
import com.androidworkspace.ui.theme.LocalIsDarkTheme
import com.androidworkspace.ui.theme.LocalReducedMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Material Design 3 Modal Bottom Sheet displaying the collaborative native swarm:
 * Team Roster with real-time worker states, goal overview, and shared message board timeline.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwarmOverviewSheet(
    swarmSession: SwarmSession,
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    onSteerAgent: ((String, String) -> Unit)? = null,
    onCancelAgent: ((String) -> Unit)? = null,
    initialTabIndex: Int = 0,
    isGenerating: Boolean = false,
    isOffline: Boolean = false,
    modifier: Modifier = Modifier
) {
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(initialTabIndex.coerceIn(0, 1)) }
    var lastAppliedInitialTab by rememberSaveable { mutableIntStateOf(-1) }
    LaunchedEffect(initialTabIndex) {
        if (lastAppliedInitialTab != initialTabIndex) {
            lastAppliedInitialTab = initialTabIndex
            selectedTabIndex = if (initialTabIndex == 0 && swarmSession.workers.isEmpty() && swarmSession.board.isNotEmpty()) {
                1
            } else {
                initialTabIndex.coerceIn(0, 1)
            }
        }
    }

    val scope = rememberCoroutineScope()
    val dismissSheet: () -> Unit = {
        scope.launch {
            try {
                sheetState.hide()
            } finally {
                onDismissRequest()
            }
        }
    }

    val hasWorkingWorkers = remember(swarmSession.workers) {
        swarmSession.workers.any { it.state == SwarmWorkerState.WORKING }
    }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(hasWorkingWorkers) {
        if (hasWorkingWorkers) {
            nowMillis = System.currentTimeMillis()
            while (true) {
                delay(5_000L)
                nowMillis = System.currentTimeMillis()
            }
        }
    }

    val workerKeys = remember(swarmSession.workers) {
        val counts = mutableMapOf<String, Int>()
        swarmSession.workers.map { worker ->
            val base = worker.name.lowercase()
            val occ = counts.getOrDefault(base, 0)
            counts[base] = occ + 1
            if (occ == 0) base else "${base}_$occ"
        }
    }

    val boardKeys = remember(swarmSession.board) {
        val counts = mutableMapOf<String, Int>()
        swarmSession.board.map { post ->
            val base = "${post.sender.lowercase()}_${post.isThinking}_${post.text.trim().hashCode()}"
            val occ = counts.getOrDefault(base, 0)
            counts[base] = occ + 1
            "${base}_$occ"
        }
    }

    val tabTitles = listOf("Team Roster (${swarmSession.workers.size})", "Shared Board (${swarmSession.board.size})")
    val boardListState = rememberLazyListState()

    // Keep Shared Board scrolled to latest updates when viewing near the bottom
    LaunchedEffect(swarmSession.board.size, selectedTabIndex) {
        if (selectedTabIndex == 1 && swarmSession.board.isNotEmpty()) {
            val layoutInfo = boardListState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            if (layoutInfo.totalItemsCount == 0 || lastVisible >= layoutInfo.totalItemsCount - 3) {
                boardListState.animateScrollToItem(swarmSession.board.size - 1)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.85f)
                .imePadding()
                .padding(horizontal = 16.dp)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown &&
                        event.isCtrlPressed &&
                        event.key == Key.O
                    ) {
                        dismissSheet()
                        true
                    } else {
                        false
                    }
                }
        ) {
            // Sheet Header Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (LocalIsDarkTheme.current) Color(0xFF14161B)
                                else MaterialTheme.colorScheme.inverseSurface
                            )
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                RoundedCornerShape(10.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_agya_logo),
                            contentDescription = "Android Workspace",
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = swarmSession.title.ifEmpty { "Android Workspace Swarm" },
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val activeCount = swarmSession.activeWorkerCount
                        val statusLabel = when {
                            activeCount > 0 -> "$activeCount active agent${if (activeCount == 1) "" else "s"}"
                            swarmSession.workers.isNotEmpty() -> "${swarmSession.workers.size} agent${if (swarmSession.workers.size == 1) "" else "s"} ready"
                            else -> "Multi-agent orchestration"
                        }
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (activeCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                IconButton(onClick = dismissSheet) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close sheet",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Swarm Goal Card
            if (swarmSession.goalLine.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "OBJECTIVE",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = swarmSession.goalLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Material 3 Primary Tab Row
            PrimaryTabRow(
                selectedTabIndex = selectedTabIndex,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
            ) {
                tabTitles.forEachIndexed { index, title ->
                    val isSelected = selectedTabIndex == index
                    Tab(
                        selected = isSelected,
                        onClick = { selectedTabIndex = index },
                        text = {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        selectedContentColor = MaterialTheme.colorScheme.primary,
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Animated Tab Content with Silky Transitions
            val subtleFadeSpec = AgyMotion.subtleFadeSpec()
            AnimatedContent(
                targetState = selectedTabIndex,
                transitionSpec = {
                    if (targetState > initialState) {
                        (slideInHorizontally { width -> width } + fadeIn(animationSpec = subtleFadeSpec))
                            .togetherWith(slideOutHorizontally { width -> -width } + fadeOut(animationSpec = subtleFadeSpec))
                    } else {
                        (slideInHorizontally { width -> -width } + fadeIn(animationSpec = subtleFadeSpec))
                            .togetherWith(slideOutHorizontally { width -> width } + fadeOut(animationSpec = subtleFadeSpec))
                    }
                },
                label = "swarm_tab_transition",
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) { tabIndex ->
                when (tabIndex) {
                    0 -> {
                        // Roster View
                        if (swarmSession.workers.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .fillMaxHeight()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(56.dp)
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(
                                                if (LocalIsDarkTheme.current) Color(0xFF14161B)
                                                else MaterialTheme.colorScheme.inverseSurface
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Image(
                                            painter = painterResource(id = R.drawable.ic_agya_logo),
                                            contentDescription = "Android Workspace",
                                            modifier = Modifier.size(40.dp)
                                        )
                                    }
                                    Text(
                                        text = "No active swarm workers yet",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "Use /teamwork or /swarm to recruit a team of autonomous agents for parallel tasks.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .fillMaxHeight(),
                                contentPadding = PaddingValues(bottom = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                itemsIndexed(
                                    items = swarmSession.workers,
                                    key = { index, _ -> workerKeys[index] }
                                ) { _, worker ->
                                    SwarmWorkerCard(
                                        worker = worker,
                                        onSteerAgent = onSteerAgent,
                                        onCancelAgent = onCancelAgent,
                                        nowMillis = nowMillis,
                                        isGenerating = isGenerating,
                                        isOffline = isOffline
                                    )
                                }
                            }
                        }
                    }
                    1 -> {
                        // Shared Board Feed View
                        if (swarmSession.board.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .fillMaxHeight()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Forum,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                        modifier = Modifier.size(44.dp)
                                    )
                                    Text(
                                        text = "Shared board is empty",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "Collaborative messages and briefs posted by swarm agents will appear here in real time.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                state = boardListState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .fillMaxHeight(),
                                contentPadding = PaddingValues(bottom = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                itemsIndexed(
                                    items = swarmSession.board,
                                    key = { index, _ -> boardKeys[index] }
                                ) { _, post ->
                                    SwarmBoardPostCard(post = post)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SwarmWorkerCard(
    worker: SwarmWorker,
    onSteerAgent: ((String, String) -> Unit)? = null,
    onCancelAgent: ((String) -> Unit)? = null,
    nowMillis: Long = System.currentTimeMillis(),
    isGenerating: Boolean = false,
    isOffline: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var lastSteerTimestamp by remember(worker.name) { mutableLongStateOf(0L) }
    var lastCancelTimestamp by remember(worker.name) { mutableLongStateOf(0L) }
    var showSteerInput by rememberSaveable(worker.name) { mutableStateOf(false) }
    var steerInstruction by rememberSaveable(worker.name) { mutableStateOf("") }
    var showCancelConfirm by remember(worker.name) { mutableStateOf(false) }

    val isSubagentWorker = worker.isSubagent
    val canControl = worker.state == SwarmWorkerState.WORKING || worker.state == SwarmWorkerState.WAITING
    val dispatchBlocked = isOffline || isGenerating || isSubagentWorker || worker.name.isBlank()

    if (showCancelConfirm && onCancelAgent != null) {
        AlertDialog(
            onDismissRequest = { showCancelConfirm = false },
            title = { Text("Cancel @${worker.name}?") },
            text = {
                Text(
                    "This will stop @${worker.name} from continuing its current task. You can re-assign work later if needed."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCancelConfirm = false
                        val now = System.currentTimeMillis()
                        if (!dispatchBlocked && now - lastCancelTimestamp > 3000L) {
                            lastCancelTimestamp = now
                            onCancelAgent(worker.name)
                            Toast.makeText(context, "Cancel requested for @${worker.name}", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("Cancel agent", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCancelConfirm = false }) {
                    Text("Keep running")
                }
            }
        )
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            1.dp,
            if (worker.state == SwarmWorkerState.FAILED) MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
        ),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(AgyMotion.cardMorphIntSize())
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            // Header Row: Avatar, Name, Role, Model & State Chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(24.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = resolveAgentAvatar(worker.name, worker.role),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "@${worker.name}",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textDecoration = if (worker.state == SwarmWorkerState.KILLED) TextDecoration.LineThrough else TextDecoration.None
                        )

                        val showDistinctRole = worker.role.isNotBlank() && !worker.role.equals(worker.name, ignoreCase = true)
                        val metaLine = buildString {
                            if (showDistinctRole) append(worker.role)
                            if (worker.model.isNotBlank()) {
                                if (isNotEmpty()) append(" • ")
                                append(worker.model)
                            }
                        }
                        if (metaLine.isNotBlank()) {
                            Text(
                                text = metaLine,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                SwarmStateChip(state = worker.state)
            }

            // Stalled Worker Detection Alert (driven by periodic ticker while sheet is open)
            val isStalled = worker.state == SwarmWorkerState.WORKING && (nowMillis - worker.lastUpdated > 60_000L)
            if (isStalled) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Worker stalled (>60s inactivity)",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        if (onSteerAgent != null) {
                            AssistChip(
                                onClick = {
                                    val now = System.currentTimeMillis()
                                    if (!dispatchBlocked && now - lastSteerTimestamp > 3000L) {
                                        lastSteerTimestamp = now
                                        onSteerAgent(worker.name, "Please report your current progress immediately.")
                                        Toast.makeText(context, "Ping sent to @${worker.name}", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                enabled = !dispatchBlocked,
                                label = { Text("Ping", fontSize = 11.sp) },
                                colors = AssistChipDefaults.assistChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    labelColor = MaterialTheme.colorScheme.onSurface
                                ),
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                        }
                    }
                }
            }

            // Direct Steer & Cancel controls on active/waiting workers
            if (canControl && (onSteerAgent != null || onCancelAgent != null)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (onSteerAgent != null) {
                            OutlinedButton(
                                onClick = { showSteerInput = !showSteerInput },
                                enabled = !dispatchBlocked,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text(
                                    text = if (showSteerInput) "Hide Steer" else "Steer",
                                    fontSize = 12.sp
                                )
                            }
                        }
                        if (onCancelAgent != null) {
                            TextButton(
                                onClick = {
                                    val now = System.currentTimeMillis()
                                    if (!dispatchBlocked && now - lastCancelTimestamp > 3000L) {
                                        showCancelConfirm = true
                                    }
                                },
                                enabled = !dispatchBlocked,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text(
                                    text = "Cancel",
                                    fontSize = 12.sp,
                                    color = if (dispatchBlocked) {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    }
                                )
                            }
                        }
                    }

                    if (isOffline) {
                        Text(
                            text = "Offline — reconnect to steer or cancel agents",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else if (isGenerating) {
                        Text(
                            text = "Wait for current response to finish before steering or cancelling",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else if (isSubagentWorker) {
                        Text(
                            text = "Subagent worker — steer and cancel require a native /swarm roster member",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    AnimatedVisibility(visible = showSteerInput && !isSubagentWorker && onSteerAgent != null) {
                        val sendSteerInstruction: () -> Unit = {
                            val now = System.currentTimeMillis()
                            if (!dispatchBlocked && now - lastSteerTimestamp > 3000L) {
                                lastSteerTimestamp = now
                                val msg = steerInstruction.trim()
                                    .ifBlank { "Please report your current progress immediately." }
                                onSteerAgent?.invoke(worker.name, msg)
                                steerInstruction = ""
                                showSteerInput = false
                                Toast.makeText(context, "Instruction sent to @${worker.name}", Toast.LENGTH_SHORT).show()
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = steerInstruction,
                                onValueChange = { steerInstruction = it },
                                placeholder = {
                                    Text(
                                        text = "Optional instruction (default: progress ping)",
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                singleLine = true,
                                enabled = !dispatchBlocked,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = { sendSteerInstruction() }),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = sendSteerInstruction,
                                enabled = !dispatchBlocked,
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text("Send", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // Ongoing Task & Live Progress (Replaces static role overview)
            val currentTask = worker.currentTask.ifBlank { worker.brief }
            if (currentTask.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Text(
                            text = "ONGOING TASK & PROGRESS",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            letterSpacing = 0.5.sp
                        )
                        Text(
                            text = currentTask,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }

            // Expandable Thinking Process Accordion
            if (worker.thinking.isNotBlank()) {
                var isThinkingExpanded by rememberSaveable(worker.name) { mutableStateOf(false) }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(
                                    role = Role.Button,
                                    onClick = { isThinkingExpanded = !isThinkingExpanded }
                                )
                                .semantics {
                                    stateDescription = if (isThinkingExpanded) "Expanded" else "Collapsed"
                                }
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Psychology,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Thinking Process",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                            Icon(
                                imageVector = if (isThinkingExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (isThinkingExpanded) "Collapse" else "Expand",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        AnimatedVisibility(
                            visible = isThinkingExpanded,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            Column {
                                Spacer(modifier = Modifier.height(6.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 240.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    MarkdownContent(
                                        content = worker.thinking,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SwarmStateChip(
    state: SwarmWorkerState,
    modifier: Modifier = Modifier
) {
    val (label, bgColor, textColor) = when (state) {
        SwarmWorkerState.WORKING -> Triple(
            "working",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer
        )
        SwarmWorkerState.COMPLETED -> Triple(
            "completed",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
        SwarmWorkerState.FAILED -> Triple(
            "failed",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer
        )
        SwarmWorkerState.WAITING -> Triple(
            "waiting",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer
        )
        SwarmWorkerState.STOPPED -> Triple(
            "stopped",
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant
        )
        SwarmWorkerState.KILLED -> Triple(
            "killed",
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.error
        )
    }

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bgColor,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            when (state) {
                SwarmWorkerState.WORKING -> {
                    if (!LocalReducedMotion.current) {
                        val infiniteTransition = rememberInfiniteTransition(label = "worker_pulse")
                        val pulseAlpha by infiniteTransition.animateFloat(
                            initialValue = 0.3f,
                            targetValue = 1f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(600, easing = FastOutSlowInEasing),
                                repeatMode = RepeatMode.Reverse
                            ),
                            label = "pulse_alpha"
                        )
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .graphicsLayer { alpha = pulseAlpha }
                                .background(textColor, CircleShape)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(textColor, CircleShape)
                        )
                    }
                }
                SwarmWorkerState.COMPLETED -> {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(11.dp)
                    )
                }
                SwarmWorkerState.WAITING -> {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(11.dp)
                    )
                }
                SwarmWorkerState.FAILED -> {
                    Icon(
                        imageVector = Icons.Default.Error,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(11.dp)
                    )
                }
                SwarmWorkerState.STOPPED -> {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(11.dp)
                    )
                }
                SwarmWorkerState.KILLED -> {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(11.dp)
                    )
                }
            }
            Text(
                text = label,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = textColor
            )
        }
    }
}

@Composable
fun SwarmBoardPostCard(
    post: SwarmBoardMessage,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (post.isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(0.5.dp, if (post.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(AgyMotion.cardMorphIntSize())
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = "#${post.seq}",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }

                    Text(
                        text = "@${post.sender}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (post.isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false)
                    )

                    if (post.isThinking) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Psychology,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    text = "THOUGHT",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }
                }

                if (!post.targetMention.isNullOrBlank()) {
                    Text(
                        text = "➔ @${post.targetMention}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (post.isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .widthIn(max = 140.dp)
                            .padding(start = 8.dp)
                    )
                }
            }

            if (post.isThinking) {
                MarkdownContent(
                    content = post.text,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                )
            } else {
                Text(
                    text = post.text,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = if (post.isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}
