package com.androidworkspace.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

data class LicenseItem(
    val name: String,
    val author: String,
    val license: String,
    val description: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val licenses = listOf(
        LicenseItem(
            name = "Antigravity CLI (agy)",
            author = "Google DeepMind / Google LLC",
            license = "Proprietary / Preview License",
            description = "Agentic pair-programming CLI engine with autonomous multi-turn tool calling."
        ),
        LicenseItem(
            name = "Termux Terminal View",
            author = "Fredrik Fornwall & Termux Contributors",
            license = "GPL v3.0",
            description = "Android VT-compatible terminal emulator view and PTY bridge."
        ),
        LicenseItem(
            name = "GNU C Library (glibc)",
            author = "Free Software Foundation",
            license = "LGPL v2.1+",
            description = "ARM64 runtime dynamic linker (ld-linux-aarch64.so.1) and system shared libraries."
        ),
        LicenseItem(
            name = "Android Jetpack & Compose",
            author = "The Android Open Source Project (Google)",
            license = "Apache License 2.0",
            description = "Modern declarative UI toolkit, Material 3 Expressive components, Navigation, and DataStore."
        ),
        LicenseItem(
            name = "Kotlin Coroutines & Flow",
            author = "JetBrains s.r.o.",
            license = "Apache License 2.0",
            description = "Asynchronous programming and reactive streaming pipelines."
        ),
        LicenseItem(
            name = "PRoot",
            author = "STMicroelectronics & Termux Contributors",
            license = "GPL v2.0",
            description = "User-space chroot, mount --bind, and binfmt_misc implementation via ptrace system call interception."
        ),
        LicenseItem(
            name = "Alpine Linux",
            author = "Alpine Linux Development Team",
            license = "GPL v2.0 / Various Open Source",
            description = "Security-oriented, lightweight Linux distribution based on musl libc and busybox."
        )
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Open Source & Attributions",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                itemsIndexed(licenses) { index, item ->
                    ListItem(
                        headlineContent = {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        supportingContent = {
                            Column {
                                Text(
                                    text = item.author,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = item.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        trailingContent = {
                            Text(
                                text = item.license,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary,
                                textAlign = TextAlign.End,
                                modifier = Modifier.widthIn(max = 120.dp)
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                    )
                    if (index < licenses.lastIndex) {
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}
