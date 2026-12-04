package com.androidworkspace.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.res.painterResource
import com.androidworkspace.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidworkspace.model.ArtifactItem
import com.androidworkspace.model.AskQuestionItem
import com.androidworkspace.model.ChatMessage
import com.androidworkspace.model.TimelineItem
import com.androidworkspace.model.ToolActionType
import com.androidworkspace.model.ToolCall
import com.androidworkspace.model.parseArtifactFromWriteFile
import com.androidworkspace.model.parseAskQuestionItems
import com.androidworkspace.service.AppSettings
import com.androidworkspace.service.FileOpener
import com.androidworkspace.ui.components.LoadingMorphIndicator
import com.androidworkspace.ui.theme.AgyMotion
import com.androidworkspace.ui.theme.LocalIsDarkTheme
import com.androidworkspace.ui.theme.LocalReducedMotion
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.graphics.TransformOrigin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val VOICE_NOTE_REGEX = Regex(
    """!\[Voice Note\]\(([^)]+)\)|\[Voice Note:\s*([^\]]+)\]|\[Voice Note\]\(([^)]+)\)|\[Voice Note\s*•\s*([^\]]+)\]"""
)
private val IMAGE_REGEX = Regex(
    """!\[Attached Image\]\(([^)]+)\)|!\[Image\]\(([^)]+)\)"""
)

@Composable
fun MessageBubble(
    message: ChatMessage,
    modifier: Modifier = Modifier,
    onSendResponse: (String) -> Unit = {},
    artifacts: List<ArtifactItem> = emptyList(),
    onOpenArtifact: (ArtifactItem) -> Unit = {},
    onProceedArtifact: (ArtifactItem) -> Unit = {},
    onQuoteMessage: ((String) -> Unit)? = null,
    onDismissBtw: ((String) -> Unit)? = null
) {
    val context = LocalContext.current

    when (message) {
        is ChatMessage.User -> {
            // Parse voice notes and images out of content (AUD-017)
            val parsed = remember(message.content) { parseUserMessage(message.content) }
            val reducedMotion = LocalReducedMotion.current
            val quickBounceSpec = AgyMotion.quickBounce()
            var hasAnimated by rememberSaveable(message.id) { mutableStateOf(reducedMotion) }
            val enterProgress = remember(message.id) { Animatable(if (hasAnimated) 1f else 0f) }

            LaunchedEffect(message.id) {
                if (!hasAnimated) {
                    enterProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = quickBounceSpec
                    )
                    hasAnimated = true
                }
            }

            BoxWithConstraints(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .graphicsLayer {
                        val p = enterProgress.value.coerceIn(0f, 1.05f)
                        alpha = p.coerceIn(0f, 1f)
                        translationY = (1f - p) * 28f
                        val s = 0.94f + 0.06f * p
                        scaleX = s
                        scaleY = s
                        transformOrigin = TransformOrigin(0.95f, 1f)
                    },
                contentAlignment = Alignment.CenterEnd
            ) {
                val maxBubbleWidth = maxWidth * 0.85f
                Surface(
                    shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    tonalElevation = 0.dp,
                    modifier = Modifier.widthIn(max = maxBubbleWidth)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // Render voice note badges if present (duration only, no file extensions)
                        parsed.voiceNotes.forEach { durationText ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Mic,
                                        contentDescription = "Voice Note",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Voice Note • $durationText",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }

                        // Render image attachment thumbnails/chips outside SelectionContainer so taps work directly
                        parsed.images.forEach { attachment ->
                            UserImageAttachmentCard(
                                attachment = attachment,
                                maxBubbleWidth = maxBubbleWidth
                            )
                        }

                        if (parsed.cleanText.isNotBlank()) {
                            SelectionContainer {
                                Text(
                                    text = parsed.cleanText,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }

        is ChatMessage.Agent -> {
            val reducedMotion = LocalReducedMotion.current
            val subtleFadeSpec = AgyMotion.subtleFadeSpec()
            var hasAnimated by rememberSaveable(message.id) { mutableStateOf(reducedMotion) }
            val enterAlpha = remember(message.id) { Animatable(if (hasAnimated) 1f else 0f) }

            LaunchedEffect(message.id) {
                if (!hasAnimated) {
                    enterAlpha.animateTo(
                        targetValue = 1f,
                        animationSpec = subtleFadeSpec
                    )
                    hasAnimated = true
                }
            }

            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp)
                    .graphicsLayer { alpha = enterAlpha.value }
            ) {
                // Agent Attribution Badge (Coordinator, Swarm Worker, Subagent)
                if (!message.agentName.isNullOrBlank()) {
                    AgentAttributionBadge(
                        agentName = message.agentName,
                        agentRole = message.agentRole,
                        modelTier = message.modelTier,
                        isStreaming = message.isStreaming
                    )
                }

                // Expandable Thinking Process Accordion Card (Ctrl+O)
                if (!message.thinking.isNullOrBlank()) {
                    ThinkingAccordionCard(
                        thinkingText = message.thinking,
                        isThinking = message.isThinking,
                        durationSeconds = message.durationSeconds,
                        thinkingTokens = message.usage?.thinkingTokens ?: 0,
                        messageId = message.id
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }

                // Subtle leading Gemini brand/streaming indicator for default assistant turns
                // Gated on blank thinking and non-blank content to avoid duplicating ThinkingAccordionCard or ThinkingIndicatorBubble
                if (message.agentName.isNullOrBlank() && message.thinking.isNullOrBlank() && message.content.isNotBlank()) {
                    Row(
                        modifier = Modifier.padding(bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (message.isStreaming) {
                            LoadingMorphIndicator(
                                size = 18.dp,
                                contentDescription = "Generating response"
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(
                                        if (LocalIsDarkTheme.current) Color(0xFF14161B)
                                        else MaterialTheme.colorScheme.inverseSurface
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.ic_agya_logo),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                // Full width markdown content (no bubble container, no sender title)
                if (message.content.isNotBlank()) {
                    MarkdownContent(
                        content = message.content,
                        isStreaming = message.isStreaming
                    )
                }

                if (message.isStreaming) {
                    StreamingCursor(color = MaterialTheme.colorScheme.primary)
                }

                // Subtle action bar below response (Copy button & stats)
                if (!message.isStreaming && message.content.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val clip = ClipData.newPlainText("Agya Response", message.content)
                                    clipboard.setPrimaryClip(clip)
                                    Toast.makeText(context, "Copied response", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy text",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            if (onQuoteMessage != null) {
                                IconButton(
                                    onClick = { onQuoteMessage(message.content) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.FormatQuote,
                                        contentDescription = "Quote message",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        if (message.usage != null || message.durationSeconds > 0) {
                            val stats = buildString {
                                if (message.durationSeconds > 0) {
                                    append(String.format(Locale.US, "%.2fs", message.durationSeconds))
                                }
                                message.usage?.let { u ->
                                    if (isNotEmpty()) append(" • ")
                                    append("${u.totalTokens} tokens")
                                }
                            }
                            Text(
                                text = stats,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        is ChatMessage.Tool -> {
            SingleToolCallCard(
                toolCall = message.toolCall,
                modifier = modifier,
                onSendResponse = onSendResponse,
                artifacts = artifacts,
                onOpenArtifact = onOpenArtifact,
                onProceedArtifact = onProceedArtifact
            )
        }

        is ChatMessage.SystemNotice -> {
            Row(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (message.isError) MaterialTheme.colorScheme.errorContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    Text(
                        text = message.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (message.isError) MaterialTheme.colorScheme.onErrorContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }
        }

        is ChatMessage.Btw -> {
            BtwSideCard(
                message = message,
                modifier = modifier,
                onCopy = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = ClipData.newPlainText("Side Question Answer", message.answer)
                    clipboard.setPrimaryClip(clip)
                    Toast.makeText(context, "Copied answer", Toast.LENGTH_SHORT).show()
                },
                onDismiss = { onDismissBtw?.invoke(message.id) }
            )
        }
    }
}

@Composable
private fun StreamingCursor(color: Color) {
    val reducedMotion = LocalReducedMotion.current
    val alphaState = if (reducedMotion) {
        null
    } else {
        val infiniteTransition = rememberInfiniteTransition(label = "cursor")
        infiniteTransition.animateFloat(
            initialValue = 0.2f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(400),
                repeatMode = RepeatMode.Reverse
            ),
            label = "cursor_alpha"
        )
    }
    // Read State<Float>.value strictly inside graphicsLayer to avoid recomposing on every frame.
    Box(
        modifier = Modifier
            .padding(top = 4.dp)
            .size(8.dp, 16.dp)
            .graphicsLayer { alpha = alphaState?.value ?: 1f }
            .background(color, RoundedCornerShape(2.dp))
    )
}

@Composable
private fun BtwSideCard(
    message: ChatMessage.Btw,
    modifier: Modifier = Modifier,
    onCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Text(
                        text = "Side Question",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onCopy,
                        enabled = message.answer.isNotBlank(),
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy answer",
                            tint = MaterialTheme.colorScheme.onSecondaryContainer.copy(
                                alpha = if (message.answer.isNotBlank()) 0.85f else 0.35f
                            ),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss side question",
                            tint = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (message.question.isNotBlank()) {
                Text(
                    text = message.question,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(end = 8.dp, bottom = 6.dp)
                )
            }

            if (message.isLoading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 4.dp, horizontal = 2.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = "Answering side question...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                    )
                }
            } else if (message.answer.isNotBlank()) {
                Box(modifier = Modifier.padding(end = 8.dp)) {
                    MarkdownContent(content = message.answer)
                }
            }
        }
    }
}

/**
 * Renders a unified [TimelineItem], routing clustered tool actions to [ActivityStepper]
 * and user, agent, and system notice messages to [MessageBubble].
 */
@Composable
fun TimelineBubble(
    item: TimelineItem,
    modifier: Modifier = Modifier,
    onSendResponse: (String) -> Unit = {},
    artifacts: List<ArtifactItem> = emptyList(),
    onOpenArtifact: (ArtifactItem) -> Unit = {},
    onProceedArtifact: (ArtifactItem) -> Unit = {},
    onQuoteMessage: ((String) -> Unit)? = null,
    onDismissBtw: ((String) -> Unit)? = null
) {
    when (item) {
        is TimelineItem.UserItem -> {
            MessageBubble(
                message = item.message,
                modifier = modifier,
                onSendResponse = onSendResponse,
                artifacts = artifacts,
                onOpenArtifact = onOpenArtifact,
                onProceedArtifact = onProceedArtifact,
                onQuoteMessage = onQuoteMessage,
                onDismissBtw = onDismissBtw
            )
        }
        is TimelineItem.AgentItem -> {
            MessageBubble(
                message = item.message,
                modifier = modifier,
                onSendResponse = onSendResponse,
                artifacts = artifacts,
                onOpenArtifact = onOpenArtifact,
                onProceedArtifact = onProceedArtifact,
                onQuoteMessage = onQuoteMessage,
                onDismissBtw = onDismissBtw
            )
        }
        is TimelineItem.ActionStepperItem -> {
            val single = if (item.cluster.count == 1) item.cluster.toolCalls.first() else null
            if (single != null) {
                SingleToolCallCard(
                    toolCall = single,
                    modifier = modifier,
                    onSendResponse = onSendResponse,
                    artifacts = artifacts,
                    onOpenArtifact = onOpenArtifact,
                    onProceedArtifact = onProceedArtifact
                )
            } else {
                ActivityStepper(cluster = item.cluster, modifier = modifier)
            }
        }
        is TimelineItem.NoticeItem -> {
            MessageBubble(
                message = item.message,
                modifier = modifier,
                onSendResponse = onSendResponse,
                artifacts = artifacts,
                onOpenArtifact = onOpenArtifact,
                onProceedArtifact = onProceedArtifact,
                onQuoteMessage = onQuoteMessage,
                onDismissBtw = onDismissBtw
            )
        }
        is TimelineItem.BtwItem -> {
            MessageBubble(
                message = item.message,
                modifier = modifier,
                onSendResponse = onSendResponse,
                artifacts = artifacts,
                onOpenArtifact = onOpenArtifact,
                onProceedArtifact = onProceedArtifact,
                onQuoteMessage = onQuoteMessage,
                onDismissBtw = onDismissBtw
            )
        }
    }
}

/**
 * Overload allowing [MessageBubble] to accept a [TimelineItem] directly.
 */
@Composable
fun MessageBubble(
    item: TimelineItem,
    modifier: Modifier = Modifier,
    onSendResponse: (String) -> Unit = {},
    artifacts: List<ArtifactItem> = emptyList(),
    onOpenArtifact: (ArtifactItem) -> Unit = {},
    onProceedArtifact: (ArtifactItem) -> Unit = {},
    onQuoteMessage: ((String) -> Unit)? = null,
    onDismissBtw: ((String) -> Unit)? = null
) {
    TimelineBubble(
        item = item,
        modifier = modifier,
        onSendResponse = onSendResponse,
        artifacts = artifacts,
        onOpenArtifact = onOpenArtifact,
        onProceedArtifact = onProceedArtifact,
        onQuoteMessage = onQuoteMessage,
        onDismissBtw = onDismissBtw
    )
}

/**
 * Routes a single [ToolCall] to its specialized card.
 * Workflow orchestration tools (`run_workflow`, `workflow`) are evaluated before
 * [ToolActionType.SUBAGENT] so they are not shadowed by `AgentHandoffCard`.
 */
@Composable
private fun SingleToolCallCard(
    toolCall: ToolCall,
    modifier: Modifier = Modifier,
    onSendResponse: (String) -> Unit = {},
    artifacts: List<ArtifactItem> = emptyList(),
    onOpenArtifact: (ArtifactItem) -> Unit = {},
    onProceedArtifact: (ArtifactItem) -> Unit = {}
) {
    val cleanName = toolCall.toolName
        .trim()
        .removePrefix("default_api:")
        .removePrefix("tools:")
        .lowercase(Locale.US)
    if (cleanName == "ask_question") {
        val questions = remember(toolCall.parametersJson) {
            parseAskQuestionItems(toolCall.parametersJson)
        }
        if (questions.isNotEmpty()) {
            AskQuestionCard(
                toolCall = toolCall,
                questions = questions,
                onSendResponse = onSendResponse,
                modifier = modifier
            )
            return
        }
    }
    if (cleanName == "write_file" || cleanName == "create_file") {
        val parsedArtifact = remember(toolCall.id, toolCall.parametersJson) {
            parseArtifactFromWriteFile(toolCall.parametersJson, id = toolCall.id)
        }
        if (parsedArtifact != null) {
            val resolvedArtifact = remember(artifacts, parsedArtifact) {
                artifacts.firstOrNull { it.path == parsedArtifact.path } ?: parsedArtifact
            }
            ArtifactReviewCard(
                artifact = resolvedArtifact,
                isExecuting = toolCall.isExecuting,
                onOpenArtifact = onOpenArtifact,
                onProceedArtifact = onProceedArtifact,
                modifier = modifier
            )
            return
        }
    }

    val actionType = ActionResolver.resolveActionType(toolCall.toolName)
    when {
        isWorkflowOrchestrationTool(toolCall.toolName) -> {
            WorkflowPipelineCard(toolCall = toolCall, modifier = modifier)
        }
        actionType == ToolActionType.SUBAGENT -> {
            AgentHandoffCard(toolCall = toolCall, modifier = modifier)
        }
        else -> {
            ActivityStepper(toolCall = toolCall, modifier = modifier)
        }
    }
}

internal fun formatAskQuestionResponses(
    questions: List<AskQuestionItem>,
    selections: Map<Int, Set<String>>
): String {
    if (questions.size == 1) {
        val selected = selections[0].orEmpty()
        val ordered = questions[0].options.filter { it in selected }.ifEmpty { selected.toList() }
        return ordered.joinToString(", ")
    }
    return questions.mapIndexedNotNull { index, item ->
        val selected = selections[index]?.takeIf { it.isNotEmpty() } ?: return@mapIndexedNotNull null
        val ordered = item.options.filter { it in selected }.ifEmpty { selected.toList() }
        "Q${index + 1}: ${ordered.joinToString(", ")}"
    }.joinToString("\n")
}

private val AskQuestionSelectionsSaver =
    Saver<SnapshotStateMap<Int, Set<String>>, HashMap<Int, ArrayList<String>>>(
        save = { stateMap ->
            HashMap<Int, ArrayList<String>>(stateMap.size).apply {
                stateMap.forEach { (key, value) ->
                    put(key, ArrayList(value))
                }
            }
        },
        restore = { saved ->
            mutableStateMapOf<Int, Set<String>>().apply {
                saved.forEach { (key, value) ->
                    put(key, value.toSet())
                }
            }
        }
    )

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AskQuestionCard(
    toolCall: ToolCall,
    questions: List<AskQuestionItem>,
    onSendResponse: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var submitted by rememberSaveable(toolCall.id) { mutableStateOf(false) }
    var sendFailed by rememberSaveable(toolCall.id) { mutableStateOf(false) }
    val selections = rememberSaveable(toolCall.id, saver = AskQuestionSelectionsSaver) {
        mutableStateMapOf<Int, Set<String>>()
    }
    val hasAnySelection = questions.indices.any { !selections[it].isNullOrEmpty() }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.HelpOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = if (questions.size == 1) "Question" else "Questions (${questions.size})",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            questions.forEachIndexed { index, item ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (questions.size > 1) "${index + 1}. ${item.question}" else item.question,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (item.isMultiSelect) {
                        Text(
                            text = "Select one or more",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val currentSelection = selections[index].orEmpty()
                        item.options.forEach { option ->
                            val isSelected = option in currentSelection
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    if (!submitted) {
                                        if (item.isMultiSelect) {
                                            selections[index] = if (isSelected) {
                                                currentSelection - option
                                            } else {
                                                currentSelection + option
                                            }
                                        } else {
                                            selections[index] = setOf(option)
                                        }
                                    }
                                },
                                enabled = !submitted,
                                label = {
                                    Text(
                                        text = option,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            )
                        }
                    }
                }
            }

            if (sendFailed) {
                Text(
                    text = "Failed to send response. You can retry.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (submitted) {
                    TextButton(
                        onClick = {
                            submitted = false
                            sendFailed = false
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Edit")
                    }
                }
                FilledTonalButton(
                    onClick = {
                        if (!submitted && hasAnySelection) {
                            val response = formatAskQuestionResponses(questions, selections)
                            val result = runCatching { onSendResponse(response) }
                            if (result.isSuccess) {
                                submitted = true
                                sendFailed = false
                            } else {
                                submitted = false
                                sendFailed = true
                            }
                        }
                    },
                    enabled = hasAnySelection && !submitted,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(
                        when {
                            submitted -> "Submitted"
                            sendFailed -> "Retry"
                            else -> "Submit Answer"
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtifactReviewCard(
    artifact: ArtifactItem,
    isExecuting: Boolean,
    onOpenArtifact: (ArtifactItem) -> Unit,
    onProceedArtifact: (ArtifactItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val displayTitle = artifact.title.ifBlank {
        artifact.path.substringAfterLast('/').ifBlank { artifact.path }
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (artifact.extension.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = artifact.extension.uppercase(Locale.US),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            if (artifact.summary.isNotBlank()) {
                Text(
                    text = artifact.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { onOpenArtifact(artifact) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("View Artifact")
                }

                if (artifact.isReviewed) {
                    ArtifactReviewedChip()
                } else if (artifact.requestFeedback) {
                    FilledTonalButton(
                        onClick = { onProceedArtifact(artifact) },
                        enabled = !isExecuting,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Proceed")
                    }
                }
            }
        }
    }
}

private fun isWorkflowOrchestrationTool(toolName: String): Boolean {
    val cleanName = toolName.trim()
        .removePrefix("default_api:")
        .removePrefix("tools:")
        .lowercase(Locale.US)
    return cleanName == "run_workflow" || cleanName == "workflow"
}

/**
 * Expandable Material Design 3 accordion card for model thinking process.
 * Respects /thinking toggle and displays live deliberation tokens.
 */
@Composable
fun ThinkingAccordionCard(
    thinkingText: String,
    isThinking: Boolean = false,
    durationSeconds: Double = 0.0,
    thinkingTokens: Int = 0,
    messageId: String = "",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appSettings = remember { AppSettings.getInstance(context) }
    val showThinkingPref by appSettings.showThinking.collectAsState()

    val saveKey = messageId.ifBlank { null }
    var isExpanded by rememberSaveable(saveKey) {
        mutableStateOf(showThinkingPref)
    }
    var userToggled by rememberSaveable(saveKey) {
        mutableStateOf(false)
    }
    var previousShowThinkingPref by rememberSaveable(saveKey) {
        mutableStateOf(showThinkingPref)
    }

    LaunchedEffect(showThinkingPref) {
        if (showThinkingPref != previousShowThinkingPref) {
            previousShowThinkingPref = showThinkingPref
            if (!userToggled) {
                isExpanded = showThinkingPref
            }
        }
    }

    val headerText = when {
        isThinking -> "Thinking..."
        thinkingTokens > 0 -> "Thought Process • $thinkingTokens tokens"
        durationSeconds > 0 -> String.format(Locale.US, "Thought Process • %.1fs", durationSeconds)
        else -> "Thought Process"
    }

    val chevronRotation by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        label = "thinking_chevron_rotation"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .clickable {
                            userToggled = true
                            isExpanded = !isExpanded
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            stateDescription = if (isExpanded) "Expanded" else "Collapsed"
                            contentDescription = "$headerText, ${if (isExpanded) "collapse" else "expand"} thought process"
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.inverseSurface),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_agya_logo),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                    }

                    Text(
                        text = headerText,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isThinking) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(18.dp)
                            .graphicsLayer { rotationZ = chevronRotation }
                    )
                }
            }

            // Keep Copy IconButton outside mergeDescendants clickable Row so TalkBack focuses both independently
            if (isExpanded) {
                IconButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText("Thought Process", thinkingText)
                        clipboard.setPrimaryClip(clip)
                        Toast.makeText(context, "Copied thoughts", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy thoughts",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = isExpanded,
            enter = fadeIn(AgyMotion.subtleFadeSpec()) + expandVertically(AgyMotion.cardMorphIntSize()),
            exit = fadeOut(AgyMotion.subtleFadeSpec()) + shrinkVertically(AgyMotion.cardMorphIntSize())
        ) {
            Column {
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState())
                        .background(
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .padding(12.dp)
                ) {
                    MarkdownContent(
                        content = thinkingText,
                        isStreaming = isThinking,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

private data class UserImageAttachment(
    val rawPath: String,
    val displayLabel: String
)

private data class ParsedUserMessage(
    val voiceNotes: List<String>,
    val images: List<UserImageAttachment>,
    val cleanText: String
)

private fun parseUserMessage(content: String): ParsedUserMessage {
    val voiceNotes = VOICE_NOTE_REGEX.findAll(content).map { match ->
        val raw = match.groupValues[1].ifEmpty {
            match.groupValues[2].ifEmpty {
                match.groupValues[3].ifEmpty { match.groupValues[4] }
            }
        }
        if (raw.contains(":")) raw.trim() else "0:00"
    }.toList()

    val rawImagePaths = IMAGE_REGEX.findAll(content).mapNotNull { match ->
        match.groupValues[1].ifEmpty { match.groupValues[2] }.trim().takeIf { it.isNotBlank() }
    }.toList()

    val images = rawImagePaths.mapIndexed { index, rawPath ->
        UserImageAttachment(
            rawPath = rawPath,
            displayLabel = formatUserImageLabel(
                rawPath = rawPath,
                index = index,
                totalCount = rawImagePaths.size
            )
        )
    }

    val cleanText = content
        .replace(VOICE_NOTE_REGEX, "")
        .replace(IMAGE_REGEX, "")
        .trim()

    return ParsedUserMessage(
        voiceNotes = voiceNotes,
        images = images,
        cleanText = cleanText
    )
}

private fun formatUserImageLabel(rawPath: String, index: Int, totalCount: Int): String {
    val cleanPath = rawPath.removePrefix("file://").trim()
    val name = File(cleanPath).name
    val isTempName = name.isBlank() ||
        name.startsWith("attached_img_", ignoreCase = true) ||
        name.startsWith("tmp_", ignoreCase = true)
    return if (isTempName) {
        if (totalCount > 1) "Attached Image ${index + 1}" else "Attached Image"
    } else {
        "Image ($name)"
    }
}

private sealed interface AttachmentBitmapState {
    data object Loading : AttachmentBitmapState
    data class Ready(val bitmap: ImageBitmap) : AttachmentBitmapState
    data object MissingOrBlocked : AttachmentBitmapState
}

@Composable
private fun UserImageAttachmentCard(
    attachment: UserImageAttachment,
    maxBubbleWidth: Dp
) {
    val context = LocalContext.current
    val file = remember(attachment.rawPath) {
        File(attachment.rawPath.removePrefix("file://").trim())
    }
    val density = LocalDensity.current
    val targetMaxWidthPx = remember(maxBubbleWidth, density) {
        with(density) { maxBubbleWidth.roundToPx().coerceAtLeast(256) }
    }
    val targetMaxHeightPx = remember(density) {
        with(density) { 180.dp.roundToPx().coerceAtLeast(256) }
    }

    val previewState by produceState<AttachmentBitmapState>(
        initialValue = AttachmentBitmapState.Loading,
        key1 = file.absolutePath,
        key2 = targetMaxWidthPx
    ) {
        value = withContext(Dispatchers.IO) {
            decodeSampledAttachmentBitmap(
                context = context,
                file = file,
                reqWidth = targetMaxWidthPx,
                reqHeight = targetMaxHeightPx
            )
        }
    }

    val isClickable = previewState !is AttachmentBitmapState.MissingOrBlocked
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .then(
                if (isClickable) {
                    Modifier
                        .clickable {
                            val activeWorkspace = AppSettings.getInstance(context).activeWorkspace.value
                            if (FileOpener.isPathAllowed(context, file, activeWorkspace) && file.exists()) {
                                FileOpener.openFile(context, file, activeWorkspace)
                            } else {
                                Toast.makeText(context, "Image is no longer available", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "Open ${attachment.displayLabel}"
                        }
                } else {
                    Modifier
                }
            )
    ) {
        when (val state = previewState) {
            is AttachmentBitmapState.Ready -> {
                Image(
                    bitmap = state.bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp, max = 180.dp)
                )
            }
            is AttachmentBitmapState.Loading,
            is AttachmentBitmapState.MissingOrBlocked -> {
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Image,
                        contentDescription = null,
                        tint = if (state is AttachmentBitmapState.MissingOrBlocked) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (state is AttachmentBitmapState.MissingOrBlocked) {
                            "${attachment.displayLabel} (unavailable)"
                        } else {
                            attachment.displayLabel
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (state is AttachmentBitmapState.MissingOrBlocked) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                }
            }
        }
    }
}

private fun decodeSampledAttachmentBitmap(
    context: Context,
    file: File,
    reqWidth: Int,
    reqHeight: Int
): AttachmentBitmapState {
    return try {
        val activeWorkspace = AppSettings.getInstance(context).activeWorkspace.value
        if (!FileOpener.isPathAllowed(context, file, activeWorkspace)) {
            return AttachmentBitmapState.MissingOrBlocked
        }
        if (!file.exists() || !file.isFile || !file.canRead()) {
            return AttachmentBitmapState.MissingOrBlocked
        }
        val boundsOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, boundsOptions)
        if (boundsOptions.outWidth <= 0 || boundsOptions.outHeight <= 0) {
            return AttachmentBitmapState.MissingOrBlocked
        }
        val sampleSize = calculateInSampleSize(
            outWidth = boundsOptions.outWidth,
            outHeight = boundsOptions.outHeight,
            reqWidth = reqWidth,
            reqHeight = reqHeight
        )
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
        }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, decodeOptions)
            ?: return AttachmentBitmapState.MissingOrBlocked
        AttachmentBitmapState.Ready(bitmap.asImageBitmap())
    } catch (_: Exception) {
        AttachmentBitmapState.MissingOrBlocked
    }
}

private fun calculateInSampleSize(
    outWidth: Int,
    outHeight: Int,
    reqWidth: Int,
    reqHeight: Int
): Int {
    var inSampleSize = 1
    if (outHeight > reqHeight || outWidth > reqWidth) {
        val halfHeight = outHeight / 2
        val halfWidth = outWidth / 2
        while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
            inSampleSize *= 2
        }
    }
    // Also cap extreme single-axis dimensions to prevent OOM on panoramic/tall images
    val maxSingleDim = maxOf(reqWidth, reqHeight) * 2
    while ((outWidth / inSampleSize) > maxSingleDim || (outHeight / inSampleSize) > maxSingleDim) {
        inSampleSize *= 2
    }
    return inSampleSize
}
