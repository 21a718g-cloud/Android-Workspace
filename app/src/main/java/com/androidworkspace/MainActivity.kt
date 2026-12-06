package com.androidworkspace

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.androidworkspace.service.AgySessionService
import com.androidworkspace.service.AppSettings
import com.androidworkspace.ui.chat.ChatScreen
import com.androidworkspace.ui.chat.ChatViewModel
import com.androidworkspace.ui.chat.LiveVoiceOverlay
import com.androidworkspace.ui.settings.AboutDialog
import com.androidworkspace.ui.settings.SettingsScreen
import com.androidworkspace.ui.settings.SettingsViewModel
import com.androidworkspace.ui.settings.TosDialog
import com.androidworkspace.ui.setup.SetupScreen
import com.androidworkspace.ui.setup.SetupViewModel
import com.androidworkspace.ui.terminal.RawTerminalScreen
import com.androidworkspace.ui.terminal.TerminalViewModel
import com.androidworkspace.ui.workspaces.WorkspacesScreen
import com.androidworkspace.ui.workspaces.WorkspacesViewModel
import com.androidworkspace.ui.theme.AgyConsoleTheme
import com.androidworkspace.ui.theme.LocalReducedMotion
import kotlinx.coroutines.launch

enum class AppTab(val title: String, val icon: ImageVector) {
    CHAT("Chat", Icons.Default.Forum),
    TERMINAL("Terminal", Icons.Default.Terminal),
    WORKSPACES("Workspaces", Icons.Default.FolderOpen),
    SETTINGS("Settings", Icons.Default.Tune)
}

class MainActivity : ComponentActivity() {

    private val chatViewModel: ChatViewModel by viewModels()
    private val terminalViewModel: TerminalViewModel by viewModels()
    private val workspacesViewModel: WorkspacesViewModel by viewModels()
    private val settingsViewModel: SettingsViewModel by viewModels()
    private val setupViewModel: SetupViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Parse widget deep links before ViewModels initialize so cold-start workspace switches
        // take effect before StreamJsonManager boots its initial session.
        val isFromHistory = (intent?.flags ?: 0) and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !isFromHistory) {
            com.androidworkspace.widget.WidgetDeepLinkRouter.enqueueFromIntent(intent)
        }
        val initialReq = com.androidworkspace.widget.WidgetDeepLinkRouter.pendingRequest.value
        if (initialReq is com.androidworkspace.widget.WidgetRequest.SwitchWorkspace) {
            AppSettings.getInstance(this).setActiveWorkspace(initialReq.path)
            AppSettings.getInstance(this).setTargetConversation(null)
        }

        // Start foreground execution service safely without crashing on Android 12+ background restrictions (BUG-017)
        try {
            AgySessionService.startService(this)
        } catch (e: Exception) {
            android.util.Log.w("MainActivity", "Failed starting AgySessionService: ${e.message}")
        }

        // Request notification permission on Android 13+ so the foreground service notification remains visible
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                androidx.core.app.ActivityCompat.requestPermissions(
                    this,
                    arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                    101
                )
            }
        }

        setContent {
            val appSettings = remember { AppSettings.getInstance(this) }
            val themeMode by appSettings.themeMode.collectAsState()
            val darkTheme = when (themeMode) {
                "light" -> false
                "dark" -> true
                else -> androidx.compose.foundation.isSystemInDarkTheme()
            }
            AgyConsoleTheme(darkTheme = darkTheme, dynamicColor = false) {
                AppRoot(
                    chatViewModel = chatViewModel,
                    terminalViewModel = terminalViewModel,
                    workspacesViewModel = workspacesViewModel,
                    settingsViewModel = settingsViewModel,
                    setupViewModel = setupViewModel
                )
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        com.androidworkspace.widget.WidgetDeepLinkRouter.enqueueFromIntent(intent)
    }
}

@Composable
fun AppRoot(
    chatViewModel: ChatViewModel,
    terminalViewModel: TerminalViewModel,
    workspacesViewModel: WorkspacesViewModel,
    settingsViewModel: SettingsViewModel,
    setupViewModel: SetupViewModel
) {
    val context = LocalContext.current
    val appSettings = remember { AppSettings.getInstance(context) }
    val alpineManager = remember { com.androidworkspace.runtime.AlpineManager.getInstance(context) }

    val tosAccepted by appSettings.tosAccepted.collectAsState()
    val setupCompleted by appSettings.setupCompleted.collectAsState()
    val alpineInstalled by appSettings.alpineInstalled.collectAsState()
    val glibcManager = remember { com.androidworkspace.runtime.GlibcSymlinkManager(context) }
    var engineInstalled by remember { mutableStateOf(true) }

    // Reconcile disk state truth with preferences on startup and auto-sync bridging layer
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val (diskEngineInstalled, diskAlpineInstalled) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            glibcManager.isEngineInstalled() to alpineManager.isInstalled()
        }
        engineInstalled = diskEngineInstalled
        if (alpineInstalled != diskAlpineInstalled) {
            appSettings.setAlpineInstalled(diskAlpineInstalled)
        }
        if (diskAlpineInstalled) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                alpineManager.deployMuslBridgingLayer()
                alpineManager.syncAlpineBinaries()
            }
        }
    }

    var showTerminalFromSetup by rememberSaveable { mutableStateOf(false) }

    if (!tosAccepted) {
        TosDialog(
            onAccept = { appSettings.setTosAccepted(true) },
            onDecline = { (context as? ComponentActivity)?.finish() }
        )
    } else if (showTerminalFromSetup) {
        BackHandler {
            showTerminalFromSetup = false
        }
        RawTerminalScreen(
            viewModel = terminalViewModel,
            onBack = {
                showTerminalFromSetup = false
            }
        )
    } else if (!setupCompleted || !engineInstalled) {
        // SetupScreen handles initial onboarding AND Thin-APK engine download if missing after upgrade
        SetupScreen(
            viewModel = setupViewModel,
            onSetupComplete = {
                engineInstalled = glibcManager.isEngineInstalled()
                appSettings.setSetupCompleted(true)
            },
            onOpenTerminal = {
                terminalViewModel.switchSession(com.androidworkspace.ui.terminal.TerminalSessionType.AGY_CLI)
                showTerminalFromSetup = true
            }
        )
    } else {
        MainAppScaffold(
            chatViewModel = chatViewModel,
            terminalViewModel = terminalViewModel,
            workspacesViewModel = workspacesViewModel,
            settingsViewModel = settingsViewModel
        )
    }
}

@Composable
fun MainAppScaffold(
    chatViewModel: ChatViewModel,
    terminalViewModel: TerminalViewModel,
    workspacesViewModel: WorkspacesViewModel,
    settingsViewModel: SettingsViewModel
) {
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(AppTab.CHAT.ordinal) }
    val currentTab = AppTab.entries[selectedTabIndex]

    val context = LocalContext.current
    val appSettings = remember { AppSettings.getInstance(context) }
    val conversations by workspacesViewModel.conversations.collectAsState()
    val activeConversationId by chatViewModel.conversationId.collectAsState()

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showAboutDialog by rememberSaveable { mutableStateOf(false) }
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val isExpandedWidth = screenWidthDp >= 840
    val isMediumWidth = screenWidthDp in 600 until 840

    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            workspacesViewModel.refresh()
        }
    }

    LaunchedEffect(activeConversationId, isExpandedWidth) {
        if (isExpandedWidth) {
            workspacesViewModel.refresh()
        }
    }

    // Hierarchical back handling: closes drawer first (on compact), or returns to Chat tab
    BackHandler(enabled = (!isExpandedWidth && !isMediumWidth && drawerState.isOpen) || selectedTabIndex != AppTab.CHAT.ordinal) {
        if (!isExpandedWidth && !isMediumWidth && drawerState.isOpen) {
            scope.launch { drawerState.close() }
        } else {
            selectedTabIndex = AppTab.CHAT.ordinal
        }
    }

    val liveVoiceState by chatViewModel.liveVoiceState.collectAsState()
    val pendingWidgetReq by com.androidworkspace.widget.WidgetDeepLinkRouter.pendingRequest.collectAsState()

    LaunchedEffect(pendingWidgetReq) {
        val req = pendingWidgetReq ?: return@LaunchedEffect
        when (req) {
            com.androidworkspace.widget.WidgetRequest.OpenChat -> {
                selectedTabIndex = AppTab.CHAT.ordinal
            }
            com.androidworkspace.widget.WidgetRequest.NewChat -> {
                selectedTabIndex = AppTab.CHAT.ordinal
                chatViewModel.startNewChat()
            }
            com.androidworkspace.widget.WidgetRequest.OpenVoice -> {
                selectedTabIndex = AppTab.CHAT.ordinal
                chatViewModel.startLiveVoice()
            }
            com.androidworkspace.widget.WidgetRequest.OpenSwarm -> {
                selectedTabIndex = AppTab.CHAT.ordinal
                chatViewModel.requestOpenSwarmSheet()
            }
            com.androidworkspace.widget.WidgetRequest.StartSwarm -> {
                selectedTabIndex = AppTab.CHAT.ordinal
                chatViewModel.requestPrefillPrompt("/swarm ")
            }
            com.androidworkspace.widget.WidgetRequest.OpenUsage -> {
                selectedTabIndex = AppTab.CHAT.ordinal
                chatViewModel.openUsageSheet()
            }
            com.androidworkspace.widget.WidgetRequest.OpenWorkspaces -> {
                selectedTabIndex = AppTab.WORKSPACES.ordinal
                workspacesViewModel.refresh()
            }
            com.androidworkspace.widget.WidgetRequest.OpenTerminal -> {
                selectedTabIndex = AppTab.TERMINAL.ordinal
            }
            com.androidworkspace.widget.WidgetRequest.OpenSetup -> {
                selectedTabIndex = AppTab.SETTINGS.ordinal
            }
            is com.androidworkspace.widget.WidgetRequest.SwitchWorkspace -> {
                selectedTabIndex = AppTab.CHAT.ordinal
                if (appSettings.activeWorkspace.value != req.path) {
                    appSettings.setTargetConversation(null)
                    appSettings.setActiveWorkspace(req.path)
                }
            }
        }
        com.androidworkspace.widget.WidgetDeepLinkRouter.consume(req)
    }

    val drawerWindowInsets = DrawerDefaults.windowInsets.union(
        WindowInsets.displayCutout.only(WindowInsetsSides.Start)
    )

    Box(modifier = Modifier.fillMaxSize()) {
        if (isExpandedWidth) {
        PermanentNavigationDrawer(
            drawerContent = {
                PermanentDrawerSheet(
                    drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    drawerContentColor = MaterialTheme.colorScheme.onSurface,
                    windowInsets = drawerWindowInsets,
                    modifier = Modifier.widthIn(max = 300.dp)
                ) {
                    DrawerContentBody(
                        currentTab = currentTab,
                        conversations = conversations,
                        activeConversationId = activeConversationId,
                        showCloseButton = false,
                        onCloseDrawer = {},
                        onNewChat = {
                            chatViewModel.startNewChat()
                            selectedTabIndex = AppTab.CHAT.ordinal
                        },
                        onSelectTab = { tab -> selectedTabIndex = tab.ordinal },
                        onResumeConversation = { convId ->
                            chatViewModel.resumeConversation(convId)
                            selectedTabIndex = AppTab.CHAT.ordinal
                        },
                        onOpenAbout = { showAboutDialog = true }
                    )
                }
            }
        ) {
            MainTabContent(
                currentTab = currentTab,
                chatViewModel = chatViewModel,
                terminalViewModel = terminalViewModel,
                workspacesViewModel = workspacesViewModel,
                settingsViewModel = settingsViewModel,
                isDrawerOpen = false,
                onSelectTab = { tab -> selectedTabIndex = tab.ordinal },
                onOpenAbout = { showAboutDialog = true },
                onOpenDrawer = null,
                modifier = Modifier.consumeWindowInsets(
                    WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(WindowInsetsSides.Start)
                )
            )
        }
    } else if (isMediumWidth) {
        Row(modifier = Modifier.fillMaxSize()) {
            NavigationRail(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                windowInsets = NavigationRailDefaults.windowInsets.union(
                    WindowInsets.displayCutout.only(WindowInsetsSides.Start)
                ),
                header = {
                    FloatingActionButton(
                        onClick = {
                            chatViewModel.startNewChat()
                            selectedTabIndex = AppTab.CHAT.ordinal
                        },
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "New chat"
                        )
                    }
                }
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(AppTab.CHAT, AppTab.WORKSPACES, AppTab.TERMINAL, AppTab.SETTINGS).forEach { tab ->
                        NavigationRailItem(
                            selected = currentTab == tab,
                            onClick = { selectedTabIndex = tab.ordinal },
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = {
                                Text(
                                    text = tab.title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        )
                    }
                }
                NavigationRailItem(
                    selected = false,
                    onClick = { showAboutDialog = true },
                    icon = { Icon(Icons.Default.Info, contentDescription = null) },
                    label = {
                        Text(
                            text = "About",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) {
                MainTabContent(
                    currentTab = currentTab,
                    chatViewModel = chatViewModel,
                    terminalViewModel = terminalViewModel,
                    workspacesViewModel = workspacesViewModel,
                    settingsViewModel = settingsViewModel,
                    isDrawerOpen = false,
                    onSelectTab = { tab -> selectedTabIndex = tab.ordinal },
                    onOpenAbout = { showAboutDialog = true },
                    onOpenDrawer = null,
                    modifier = Modifier.consumeWindowInsets(
                        WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(WindowInsetsSides.Start)
                    )
                )
            }
        }
    } else {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(
                    drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    drawerContentColor = MaterialTheme.colorScheme.onSurface,
                    drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
                    windowInsets = drawerWindowInsets,
                    modifier = Modifier.widthIn(max = 320.dp)
                ) {
                    DrawerContentBody(
                        currentTab = currentTab,
                        conversations = conversations,
                        activeConversationId = activeConversationId,
                        showCloseButton = true,
                        onCloseDrawer = { scope.launch { drawerState.close() } },
                        onNewChat = {
                            chatViewModel.startNewChat()
                            selectedTabIndex = AppTab.CHAT.ordinal
                            scope.launch { drawerState.close() }
                        },
                        onSelectTab = { tab ->
                            selectedTabIndex = tab.ordinal
                            scope.launch { drawerState.close() }
                        },
                        onResumeConversation = { convId ->
                            chatViewModel.resumeConversation(convId)
                            selectedTabIndex = AppTab.CHAT.ordinal
                            scope.launch { drawerState.close() }
                        },
                        onOpenAbout = {
                            scope.launch { drawerState.close() }
                            showAboutDialog = true
                        }
                    )
                }
            }
        ) {
            MainTabContent(
                currentTab = currentTab,
                chatViewModel = chatViewModel,
                terminalViewModel = terminalViewModel,
                workspacesViewModel = workspacesViewModel,
                settingsViewModel = settingsViewModel,
                isDrawerOpen = drawerState.isOpen,
                onSelectTab = { tab -> selectedTabIndex = tab.ordinal },
                onOpenAbout = { showAboutDialog = true },
                onOpenDrawer = {
                    scope.launch { drawerState.open() }
                }
            )
        }
    }

        if (showAboutDialog) {
            AboutDialog(onDismiss = { showAboutDialog = false })
        }

        AnimatedVisibility(
            visible = liveVoiceState.isActive,
            enter = fadeIn() + slideInVertically { it / 12 },
            exit = fadeOut() + slideOutVertically { it / 12 }
        ) {
            LiveVoiceOverlay(
                state = liveVoiceState,
                onToggleMute = { chatViewModel.toggleLiveVoiceMute() },
                onInterrupt = { chatViewModel.interruptLiveVoice() },
                onSelectRoute = { route -> chatViewModel.selectLiveVoiceRoute(route) },
                onToggleHandsFreeDuplex = { chatViewModel.toggleLiveVoiceHandsFree() },
                onToggleNarrateTools = { chatViewModel.toggleLiveVoiceNarrateTools() },
                onRetryStart = { chatViewModel.requestOpenLiveVoice() },
                onEndSession = { chatViewModel.stopLiveVoice() }
            )
        }
    }
}

@Composable
private fun ColumnScope.DrawerContentBody(
    currentTab: AppTab,
    conversations: List<com.androidworkspace.model.ConversationItem>,
    activeConversationId: String?,
    showCloseButton: Boolean,
    onCloseDrawer: () -> Unit,
    onNewChat: () -> Unit,
    onSelectTab: (AppTab) -> Unit,
    onResumeConversation: (String) -> Unit,
    onOpenAbout: () -> Unit
) {
    // Drawer Header
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 12.dp, top = 16.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            com.androidworkspace.ui.theme.AntigravityLogo(
                size = 36.dp,
                contentDescription = "Android Workspace Logo"
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = "Android Workspace",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        if (showCloseButton) {
            IconButton(onClick = onCloseDrawer) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close navigation menu",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    // Primary action separated from destinations per MD3 guidance
    FilledTonalButton(
        onClick = onNewChat,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(28.dp)
    ) {
        Icon(
            imageVector = Icons.Default.Add,
            contentDescription = null
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "New chat",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold
        )
    }

    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant,
        modifier = Modifier.padding(horizontal = 16.dp)
    )

    // Navigation destinations
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            text = "NAVIGATE",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .semantics { heading() }
        )

        val drawerItemColors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
            selectedTextColor = MaterialTheme.colorScheme.onSecondaryContainer,
            unselectedContainerColor = Color.Transparent,
            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
        )

        listOf(AppTab.CHAT, AppTab.WORKSPACES, AppTab.TERMINAL, AppTab.SETTINGS).forEach { tab ->
            NavigationDrawerItem(
                icon = { Icon(tab.icon, contentDescription = null) },
                label = { Text(tab.title, style = MaterialTheme.typography.labelLarge) },
                shape = RoundedCornerShape(28.dp),
                selected = currentTab == tab,
                onClick = { onSelectTab(tab) },
                colors = drawerItemColors
            )
        }
    }

    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    )

    // Recent Chats Section
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "RECENT CHATS",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() }
        )
        if (conversations.isNotEmpty()) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Text(
                    text = "${conversations.size}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
    }

    if (conversations.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.ChatBubbleOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.size(36.dp)
                )
                Text(
                    text = "No previous chats yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    } else {
        val recentItemColors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
            selectedTextColor = MaterialTheme.colorScheme.onSecondaryContainer,
            unselectedContainerColor = Color.Transparent,
            unselectedIconColor = MaterialTheme.colorScheme.primary,
            unselectedTextColor = MaterialTheme.colorScheme.onSurface
        )
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 12.dp)
        ) {
            items(conversations, key = { it.id }) { conv ->
                val isActiveConv = conv.id == activeConversationId
                NavigationDrawerItem(
                    icon = {
                        Icon(
                            imageVector = Icons.Default.ChatBubbleOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    label = {
                        Column {
                            Text(
                                text = conv.title.ifBlank { "Untitled Conversation" },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isActiveConv) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (conv.relativeTime.isNotBlank()) {
                                Text(
                                    text = conv.relativeTime,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isActiveConv) {
                                        MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    },
                    selected = isActiveConv,
                    onClick = { onResumeConversation(conv.id) },
                    shape = RoundedCornerShape(28.dp),
                    colors = recentItemColors
                )
            }
        }
    }

    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    )

    NavigationDrawerItem(
        icon = { Icon(Icons.Default.Info, contentDescription = null) },
        label = { Text("About", style = MaterialTheme.typography.labelLarge) },
        shape = RoundedCornerShape(28.dp),
        selected = false,
        onClick = onOpenAbout,
        colors = NavigationDrawerItemDefaults.colors(
            unselectedContainerColor = Color.Transparent,
            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
        ),
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

@Composable
private fun MainTabContent(
    currentTab: AppTab,
    chatViewModel: ChatViewModel,
    terminalViewModel: TerminalViewModel,
    workspacesViewModel: WorkspacesViewModel,
    settingsViewModel: SettingsViewModel,
    isDrawerOpen: Boolean,
    onSelectTab: (AppTab) -> Unit,
    onOpenAbout: () -> Unit,
    onOpenDrawer: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        val reducedMotion = LocalReducedMotion.current
        AnimatedContent(
            targetState = currentTab,
            transitionSpec = {
                if (reducedMotion) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    val direction = if (targetState.ordinal > initialState.ordinal) 1 else -1
                    (slideInHorizontally(
                        initialOffsetX = { fullWidth -> (fullWidth * 0.25f * direction).toInt() },
                        animationSpec = spring(stiffness = 500f)
                    ) + fadeIn(animationSpec = spring(stiffness = 500f))) togetherWith
                    (slideOutHorizontally(
                        targetOffsetX = { fullWidth -> (-fullWidth * 0.25f * direction).toInt() },
                        animationSpec = spring(stiffness = 500f)
                    ) + fadeOut(animationSpec = spring(stiffness = 500f)))
                }
            },
            label = "tab_transition"
        ) { tab ->
            when (tab) {
                AppTab.CHAT -> {
                    ChatScreen(
                        viewModel = chatViewModel,
                        onSwitchToTerminal = { onSelectTab(AppTab.TERMINAL) },
                        onOpenDrawer = onOpenDrawer
                    )
                }
                AppTab.TERMINAL -> {
                    RawTerminalScreen(
                        viewModel = terminalViewModel,
                        onOpenDrawer = onOpenDrawer
                    )
                }
                AppTab.WORKSPACES -> {
                    WorkspacesScreen(
                        workspacesViewModel = workspacesViewModel,
                        onResumeConversation = { convId ->
                            chatViewModel.resumeConversation(convId)
                            onSelectTab(AppTab.CHAT)
                        },
                        onStartNewChat = {
                            chatViewModel.startNewChat()
                            onSelectTab(AppTab.CHAT)
                        },
                        onMentionInChat = { mention ->
                            chatViewModel.queuePendingMention(mention)
                            onSelectTab(AppTab.CHAT)
                        },
                        onOpenInTerminal = { path ->
                            terminalViewModel.openInDirectory(path)
                            onSelectTab(AppTab.TERMINAL)
                        },
                        isDrawerOpen = isDrawerOpen,
                        onOpenDrawer = onOpenDrawer
                    )
                }
                AppTab.SETTINGS -> {
                    SettingsScreen(
                        settingsViewModel = settingsViewModel,
                        onOpenAuth = {
                            chatViewModel.triggerAuthOrLogin()
                            onSelectTab(AppTab.CHAT)
                        },
                        onOpenAbout = onOpenAbout,
                        isDrawerOpen = isDrawerOpen,
                        onOpenDrawer = onOpenDrawer
                    )
                }
            }
        }
    }
}
