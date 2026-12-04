package com.androidworkspace.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FrontHand
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.androidworkspace.service.voice.LiveVoiceState
import com.androidworkspace.service.voice.LiveVoiceUiState
import com.androidworkspace.service.voice.VoiceAudioRoute
import com.androidworkspace.ui.theme.AgyMotion
import com.androidworkspace.ui.theme.AntigravityLogo
import com.androidworkspace.ui.theme.LocalReducedMotion

@Composable
fun LiveVoiceOverlay(
    state: LiveVoiceUiState,
    onToggleMute: () -> Unit,
    onInterrupt: () -> Unit,
    onSelectRoute: (VoiceAudioRoute) -> Unit,
    onToggleHandsFreeDuplex: () -> Unit,
    onToggleNarrateTools: () -> Unit,
    onRetryStart: () -> Unit,
    onEndSession: () -> Unit
) {
    val reducedMotion = LocalReducedMotion.current
    val hostView = LocalView.current
    DisposableEffect(hostView) {
        val prev = hostView.keepScreenOn
        hostView.keepScreenOn = true
        onDispose {
            hostView.keepScreenOn = prev
        }
    }

    var showRouteMenu by remember { mutableStateOf(false) }

    BackHandler(onBack = onEndSession)

    // Render directly inside the Activity window (not a secondary Dialog window) so edge-to-edge
    // WindowInsets.statusBars and WindowInsets.navigationBars are always honored cleanly.
    Surface(
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        IconButton(
                            onClick = onEndSession,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "Close Live Voice and return to chat",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Live Voice (/voice live)",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = buildString {
                                    append(if (state.handsFreeDuplex) "Duplex: On" else "Duplex: Off")
                                    append(" • ")
                                    append(state.selectedRoute.label)
                                    if (state.isAecActive) append(" • Echo cancel on")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(start = 8.dp, end = 8.dp, top = 4.dp)
                    ) {
                        FilterChip(
                            selected = state.handsFreeDuplex,
                            onClick = onToggleHandsFreeDuplex,
                            leadingIcon = {
                                Icon(
                                    imageVector = if (state.handsFreeDuplex) Icons.Rounded.GraphicEq else Icons.Rounded.TouchApp,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = if (state.handsFreeDuplex) "Duplex: On" else "Duplex: Off",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1
                                )
                            }
                        )
                    }
                }
            },
            bottomBar = {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout))
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(28.dp),
                        tonalElevation = 2.dp,
                        modifier = Modifier
                            .widthIn(max = 460.dp)
                            .fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            // 1. Audio Output Route
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.weight(1f)
                            ) {
                                val routeIcon = when (state.selectedRoute) {
                                    VoiceAudioRoute.BLUETOOTH -> Icons.Rounded.BluetoothAudio
                                    VoiceAudioRoute.WIRED_HEADSET -> Icons.Rounded.Headset
                                    VoiceAudioRoute.EARPIECE -> Icons.Rounded.PhoneInTalk
                                    VoiceAudioRoute.SPEAKER -> Icons.Rounded.VolumeUp
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    FilledTonalIconButton(
                                        onClick = { showRouteMenu = true },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = routeIcon,
                                            contentDescription = "Audio output: ${state.selectedRoute.label}"
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = state.selectedRoute.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                DropdownMenu(
                                    expanded = showRouteMenu,
                                    onDismissRequest = { showRouteMenu = false }
                                ) {
                                    state.availableRoutes.forEach { route ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = route.label,
                                                    fontWeight = if (route == state.selectedRoute) FontWeight.Bold else FontWeight.Normal
                                                )
                                            },
                                            onClick = {
                                                onSelectRoute(route)
                                                showRouteMenu = false
                                            }
                                        )
                                    }
                                }
                            }

                            // 2. Mute / Unmute Mic
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.weight(1f)
                            ) {
                                FilledIconToggleButton(
                                    checked = state.isMuted,
                                    onCheckedChange = { onToggleMute() },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = if (state.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                        contentDescription = if (state.isMuted) "Unmute microphone" else "Mute microphone"
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (state.isMuted) "Unmute" else "Mute",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }

                            // 3. Interrupt / Speak Now
                            val canInterrupt = state.state == LiveVoiceState.SPEAKING ||
                                state.state == LiveVoiceState.THINKING
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.weight(1f)
                            ) {
                                FilledTonalIconButton(
                                    onClick = onInterrupt,
                                    enabled = canInterrupt,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.FrontHand,
                                        contentDescription = "Interrupt AI and speak"
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Interrupt",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (canInterrupt) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                    },
                                    maxLines = 1
                                )
                            }

                            // 4. End Live Session
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.weight(1f)
                            ) {
                                FilledIconButton(
                                    onClick = onEndSession,
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                                    ),
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "End Live Voice session"
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "End",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 20.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp)
                ) {
                    LiveVoiceOrb(
                        state = state,
                        reducedMotion = reducedMotion,
                        onClick = {
                            when (state.state) {
                                LiveVoiceState.MUTED -> onToggleMute()
                                LiveVoiceState.SPEAKING,
                                LiveVoiceState.THINKING -> onInterrupt()
                                LiveVoiceState.ERROR -> onRetryStart()
                                else -> Unit
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Text(
                        text = state.statusLabel,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )

                    val helperHint = when (state.state) {
                        LiveVoiceState.LISTENING -> "Speak naturally — I'll respond when you pause"
                        LiveVoiceState.THINKING -> "Working on your request..."
                        LiveVoiceState.SPEAKING -> if (state.handsFreeDuplex) {
                            "Start speaking or tap Interrupt to chime in"
                        } else {
                            "Tap Interrupt or the logo to ask a follow-up"
                        }
                        LiveVoiceState.MUTED -> "Microphone is muted — tap Unmute or the logo"
                        LiveVoiceState.INTERRUPTING -> "Switching back to listening..."
                        LiveVoiceState.ERROR -> "Voice couldn't start — check mic permissions"
                        LiveVoiceState.IDLE -> ""
                    }
                    if (helperHint.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = helperHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }

                    AnimatedVisibility(
                        visible = !state.activeToolLabel.isNullOrBlank(),
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.padding(top = 10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = state.activeToolLabel.orEmpty(),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    val noticeText = state.errorMessage ?: state.warningMessage
                    AnimatedVisibility(
                        visible = !noticeText.isNullOrBlank(),
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        val isFatalError = state.errorMessage != null
                        Surface(
                            color = if (isFatalError) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .widthIn(max = 520.dp)
                                .fillMaxWidth()
                                .padding(top = 10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (isFatalError) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = noticeText.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isFatalError) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                if (isFatalError) {
                                    TextButton(onClick = onRetryStart) {
                                        Text("Retry")
                                    }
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
private fun LiveVoiceOrb(
    state: LiveVoiceUiState,
    reducedMotion: Boolean,
    onClick: () -> Unit
) {
    val normalizedMic = ((state.micRmsDb + 55f) / 40f).coerceIn(0f, 1f)
    val smoothMic by animateFloatAsState(
        targetValue = if (state.state == LiveVoiceState.LISTENING) normalizedMic else 0f,
        animationSpec = AgyMotion.specOrSnap(tween(90, easing = FastOutSlowInEasing), reducedMotion),
        label = "orb_mic_level"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "orb_idle_pulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_pulse"
    )

    val scale = when {
        reducedMotion -> 1f
        state.state == LiveVoiceState.LISTENING -> 1f + (smoothMic * 0.24f)
        state.state == LiveVoiceState.SPEAKING -> pulse
        else -> 1f
    }

    val orbRingColor by animateColorAsState(
        targetValue = when (state.state) {
            LiveVoiceState.LISTENING -> MaterialTheme.colorScheme.primaryContainer
            LiveVoiceState.SPEAKING -> MaterialTheme.colorScheme.secondaryContainer
            LiveVoiceState.THINKING,
            LiveVoiceState.INTERRUPTING -> MaterialTheme.colorScheme.tertiaryContainer
            LiveVoiceState.MUTED -> MaterialTheme.colorScheme.surfaceContainerHighest
            LiveVoiceState.ERROR -> MaterialTheme.colorScheme.errorContainer
            LiveVoiceState.IDLE -> MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "orb_ring_color"
    )

    val orbAccentColor by animateColorAsState(
        targetValue = when (state.state) {
            LiveVoiceState.LISTENING -> MaterialTheme.colorScheme.primary
            LiveVoiceState.SPEAKING -> MaterialTheme.colorScheme.secondary
            LiveVoiceState.THINKING,
            LiveVoiceState.INTERRUPTING -> MaterialTheme.colorScheme.tertiary
            LiveVoiceState.MUTED -> MaterialTheme.colorScheme.onSurfaceVariant
            LiveVoiceState.ERROR -> MaterialTheme.colorScheme.error
            LiveVoiceState.IDLE -> MaterialTheme.colorScheme.onSurface
        },
        label = "orb_accent_color"
    )

    val actionDesc = when (state.state) {
        LiveVoiceState.MUTED -> "Voice muted. Tap to unmute"
        LiveVoiceState.SPEAKING -> "Agent speaking. Tap to interrupt"
        LiveVoiceState.THINKING -> "Agent thinking. Tap to interrupt"
        LiveVoiceState.ERROR -> "Voice error. Tap to retry"
        else -> state.statusLabel
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(188.dp)
    ) {
        // Outer reactive halo
        Box(
            modifier = Modifier
                .size(164.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    alpha = if (state.state == LiveVoiceState.MUTED) 0.25f else 0.45f
                }
                .clip(CircleShape)
                .background(orbRingColor)
        )

        if (state.state == LiveVoiceState.THINKING) {
            CircularProgressIndicator(
                modifier = Modifier.size(144.dp),
                strokeWidth = 3.dp,
                color = orbAccentColor,
                trackColor = orbRingColor.copy(alpha = 0.35f)
            )
        }

        // Medium-big Android Workspace brand logo at center
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(128.dp)
                .clip(CircleShape)
                .background(orbRingColor.copy(alpha = 0.85f))
                .clickable(onClick = onClick)
                .semantics {
                    contentDescription = actionDesc
                    role = Role.Button
                }
        ) {
            AntigravityLogo(
                size = 84.dp,
                contentDescription = null
            )

            // Small non-obstructive status badge when muted or in error state
            if (state.state == LiveVoiceState.MUTED || state.state == LiveVoiceState.ERROR) {
                Surface(
                    color = if (state.state == LiveVoiceState.ERROR) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    shape = CircleShape,
                    tonalElevation = 4.dp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .size(30.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (state.state == LiveVoiceState.ERROR) {
                                Icons.Rounded.ErrorOutline
                            } else {
                                Icons.Rounded.MicOff
                            },
                            contentDescription = null,
                            tint = if (state.state == LiveVoiceState.ERROR) {
                                MaterialTheme.colorScheme.onError
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}
