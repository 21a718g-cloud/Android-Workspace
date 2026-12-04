package com.androidworkspace.ui.terminal

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardReturn
import androidx.compose.material.icons.filled.KeyboardTab
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun ExtraKeysToolbar(
    isCtrlActive: Boolean,
    onCtrlToggle: () -> Unit,
    onKey: (SpecialKey) -> Unit,
    onToggleKeyboard: () -> Unit,
    onCopyLog: () -> Unit = {},
    modifier: Modifier = Modifier,
    isAltActive: Boolean = false,
    onAltToggle: () -> Unit = {},
    onPaste: () -> Unit = {},
    ctrlState: ModifierState = if (isCtrlActive) ModifierState.LATCHED else ModifierState.OFF,
    altState: ModifierState = if (isAltActive) ModifierState.LATCHED else ModifierState.OFF,
    enabled: Boolean = true,
    canCopyLog: Boolean = true
) {
    val scrollState = rememberScrollState()
    val haptic = LocalHapticFeedback.current

    val triggerHaptic = {
        try {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        } catch (_: Exception) {}
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
        shadowElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Scrollable extra keys row
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(scrollState),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // --- Cluster 1: Modifiers ---
                KeyPill(
                    label = "ESC",
                    contentDescription = "Escape",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.ESC) }
                )

                KeyPill(
                    label = "TAB",
                    icon = Icons.Default.KeyboardTab,
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.TAB) }
                )

                // CTRL with reactive animated glow and 3-state toggleable semantics
                val ctrlContainerColor by animateColorAsState(
                    targetValue = when (ctrlState) {
                        ModifierState.LOCKED -> MaterialTheme.colorScheme.tertiary
                        ModifierState.LATCHED -> MaterialTheme.colorScheme.primary
                        ModifierState.OFF -> MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    animationSpec = spring(stiffness = 500f),
                    label = "ctrl_container_color"
                )
                val ctrlContentColor by animateColorAsState(
                    targetValue = when (ctrlState) {
                        ModifierState.LOCKED -> MaterialTheme.colorScheme.onTertiary
                        ModifierState.LATCHED -> MaterialTheme.colorScheme.onPrimary
                        ModifierState.OFF -> MaterialTheme.colorScheme.onSurface
                    },
                    animationSpec = spring(stiffness = 500f),
                    label = "ctrl_content_color"
                )

                ToggleKeyPill(
                    label = if (ctrlState == ModifierState.LOCKED) "CTRL*" else "CTRL",
                    contentDescription = "Control",
                    modifierState = ctrlState,
                    containerColor = ctrlContainerColor,
                    contentColor = ctrlContentColor,
                    enabled = enabled,
                    onCheckedChange = { triggerHaptic(); onCtrlToggle() }
                )

                val altContainerColor by animateColorAsState(
                    targetValue = when (altState) {
                        ModifierState.LOCKED -> MaterialTheme.colorScheme.tertiary
                        ModifierState.LATCHED -> MaterialTheme.colorScheme.primary
                        ModifierState.OFF -> MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    animationSpec = spring(stiffness = 500f),
                    label = "alt_container_color"
                )
                val altContentColor by animateColorAsState(
                    targetValue = when (altState) {
                        ModifierState.LOCKED -> MaterialTheme.colorScheme.onTertiary
                        ModifierState.LATCHED -> MaterialTheme.colorScheme.onPrimary
                        ModifierState.OFF -> MaterialTheme.colorScheme.onSurface
                    },
                    animationSpec = spring(stiffness = 500f),
                    label = "alt_content_color"
                )

                ToggleKeyPill(
                    label = if (altState == ModifierState.LOCKED) "ALT*" else "ALT",
                    contentDescription = "Alt",
                    modifierState = altState,
                    containerColor = altContainerColor,
                    contentColor = altContentColor,
                    enabled = enabled,
                    onCheckedChange = { triggerHaptic(); onAltToggle() }
                )

                ClusterDivider()

                // --- Cluster 2: Directional Navigation & Paging ---
                KeyPill(
                    icon = Icons.Default.KeyboardArrowUp,
                    contentDescription = "Arrow Up",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.ARROW_UP) }
                )
                KeyPill(
                    icon = Icons.Default.KeyboardArrowDown,
                    contentDescription = "Arrow Down",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.ARROW_DOWN) }
                )
                KeyPill(
                    icon = Icons.Default.KeyboardArrowLeft,
                    contentDescription = "Arrow Left",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.ARROW_LEFT) }
                )
                KeyPill(
                    icon = Icons.Default.KeyboardArrowRight,
                    contentDescription = "Arrow Right",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.ARROW_RIGHT) }
                )
                KeyPill(
                    icon = Icons.Default.KeyboardReturn,
                    contentDescription = "Enter",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.ENTER) }
                )
                KeyPill(
                    label = "HOME",
                    contentDescription = "Home",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.HOME) }
                )
                KeyPill(
                    label = "END",
                    contentDescription = "End",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.END) }
                )
                KeyPill(
                    label = "PGUP",
                    contentDescription = "Page Up",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.PAGE_UP) }
                )
                KeyPill(
                    label = "PGDN",
                    contentDescription = "Page Down",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.PAGE_DOWN) }
                )

                ClusterDivider()

                // --- Cluster 3: Symbols ---
                KeyPill(label = "~", contentDescription = "Tilde", enabled = enabled, onClick = { triggerHaptic(); onKey(SpecialKey.TILDE) })
                KeyPill(label = "/", contentDescription = "Forward Slash", enabled = enabled, onClick = { triggerHaptic(); onKey(SpecialKey.SLASH) })
                KeyPill(label = "-", contentDescription = "Dash", enabled = enabled, onClick = { triggerHaptic(); onKey(SpecialKey.DASH) })
                KeyPill(label = "|", contentDescription = "Pipe", enabled = enabled, onClick = { triggerHaptic(); onKey(SpecialKey.PIPE) })

                ClusterDivider()

                // --- Cluster 4: POSIX Signals & Log ---
                KeyPill(
                    label = "^D",
                    contentDescription = "Ctrl D (EOF)",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.CTRL_D) }
                )
                KeyPill(
                    label = "^Z",
                    contentDescription = "Ctrl Z (Suspend)",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.CTRL_Z) }
                )
                KeyPill(
                    label = "^L",
                    contentDescription = "Ctrl L (Clear)",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.CTRL_L) }
                )
                KeyPill(
                    label = "LOG",
                    icon = Icons.Default.ContentCopy,
                    contentDescription = "Copy terminal log",
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    enabled = canCopyLog,
                    onClick = { triggerHaptic(); onCopyLog() }
                )
            }

            Spacer(modifier = Modifier.width(6.dp))
            ClusterDivider()
            Spacer(modifier = Modifier.width(6.dp))

            // --- Pinned High-Frequency Utilities (Ctrl+C, Paste, Keyboard) ---
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                KeyPill(
                    label = "^C",
                    contentDescription = "Ctrl C (Interrupt)",
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    enabled = enabled,
                    onClick = { triggerHaptic(); onKey(SpecialKey.CTRL_C) }
                )
                KeyPill(
                    icon = Icons.Default.ContentPaste,
                    contentDescription = "Paste",
                    enabled = enabled,
                    onClick = { triggerHaptic(); onPaste() }
                )
                KeyPill(
                    icon = Icons.Default.Keyboard,
                    contentDescription = "Toggle Keyboard",
                    onClick = { triggerHaptic(); onToggleKeyboard() }
                )
            }
        }
    }
}

@Composable
private fun ClusterDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(24.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    )
}

@Composable
private fun KeyPill(
    label: String? = null,
    icon: ImageVector? = null,
    contentDescription: String? = label,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val semanticsModifier = if (contentDescription != null && label != null && contentDescription != label) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else {
        Modifier
    }

    val effectiveContainerColor = if (enabled) containerColor else containerColor.copy(alpha = 0.45f)
    val effectiveContentColor = if (enabled) contentColor else contentColor.copy(alpha = 0.38f)

    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        color = effectiveContainerColor,
        contentColor = effectiveContentColor,
        border = androidx.compose.foundation.BorderStroke(
            0.5.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)
        ),
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .then(semanticsModifier)
    ) {
        KeyPillContent(
            label = label,
            icon = icon,
            iconContentDescription = if (label != null) null else contentDescription
        )
    }
}

@Composable
private fun ToggleKeyPill(
    label: String,
    contentDescription: String,
    modifierState: ModifierState,
    containerColor: Color,
    contentColor: Color,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    val checked = modifierState != ModifierState.OFF
    val effectiveContainerColor = if (enabled) containerColor else containerColor.copy(alpha = 0.45f)
    val effectiveContentColor = if (enabled) contentColor else contentColor.copy(alpha = 0.38f)
    val borderStroke = when (modifierState) {
        ModifierState.LATCHED -> androidx.compose.foundation.BorderStroke(
            1.5.dp,
            if (enabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.38f)
        )
        ModifierState.LOCKED -> androidx.compose.foundation.BorderStroke(
            1.5.dp,
            if (enabled) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.38f)
        )
        ModifierState.OFF -> androidx.compose.foundation.BorderStroke(
            0.5.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)
        )
    }

    Surface(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        color = effectiveContainerColor,
        contentColor = effectiveContentColor,
        border = borderStroke,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .semantics {
                this.contentDescription = contentDescription
                stateDescription = when (modifierState) {
                    ModifierState.OFF -> "Off"
                    ModifierState.LATCHED -> "Latched"
                    ModifierState.LOCKED -> "Locked"
                }
            }
    ) {
        KeyPillContent(
            label = label,
            icon = null,
            iconContentDescription = null,
            showLatchedIndicator = modifierState == ModifierState.LATCHED
        )
    }
}

@Composable
private fun KeyPillContent(
    label: String?,
    icon: ImageVector?,
    iconContentDescription: String?,
    showLatchedIndicator: Boolean = false
) {
    Row(
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = iconContentDescription,
                modifier = Modifier.size(16.dp)
            )
            if (label != null) {
                Spacer(modifier = Modifier.width(4.dp))
            }
        }
        if (label != null) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (showLatchedIndicator) {
            Spacer(modifier = Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .background(
                        color = androidx.compose.material3.LocalContentColor.current,
                        shape = CircleShape
                    )
            )
        }
    }
}
