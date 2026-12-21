package com.meetingnotes.app.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Today
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.launch
import com.meetingnotes.app.data.UiStyle
import com.meetingnotes.app.ui.cutaway.CutawayNavigation
import com.meetingnotes.app.ui.cutaway.CutawayNavItem
import com.meetingnotes.app.ui.theme.MeetingTheme
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.course.SemesterScreen

@Composable
fun AppRoot(taskLink: String?, openBriefing: Boolean = false, consumeLink: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val paired by container.settings.authenticationState.collectAsState()

    if (!paired) {
        PairingScreen(
            initialServerUrl = container.settings.serverUrl,
            onPaired = {},
        )
    } else {
        MainScaffold(taskLink, openBriefing, consumeLink, onUnpaired = { container.settings.clearPairing() })
    }
}

private data class Tab(
    val route: String,
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
)

private val standardTabs = listOf(
    Tab("today", "今日", Icons.Filled.Today),
    Tab("notes", "笔记", Icons.AutoMirrored.Filled.Notes),
    Tab("record", "录音", Icons.Filled.Mic),
    Tab("semester", "课表", Icons.Filled.CalendarMonth),
    Tab("todos", "待办", Icons.Filled.Checklist),
)

private val captureTabs = listOf(
    Tab("today", "今日", Icons.Filled.Today),
    Tab("todos", "待办", Icons.Filled.Checklist),
    Tab("capture", "采集", Icons.Filled.Sensors),
    Tab("semester", "课表", Icons.Filled.CalendarMonth),
    Tab("profile", "我的", Icons.Filled.AccountCircle),
)

@Composable
private fun MainScaffold(
    taskLink: String?,
    openBriefing: Boolean,
    consumeLink: () -> Unit,
    onUnpaired: () -> Unit,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as MeetingApp).container
    val captureMode = container.settings.deviceKind == "capture"
    val uiStyle by container.settings.uiStyleState.collectAsState()
    val cutaway = uiStyle == UiStyle.CUTAWAY
    val cutawayDark = isSystemInDarkTheme()
    val tabs = if (captureMode) captureTabs else standardTabs
    val updateState by container.updates.state.collectAsState()
    var dismissedVersion by rememberSaveable { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val checkScope = rememberCoroutineScope()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val selectedTabRoute = when (currentRoute) {
        "note/{jobId}" -> "notes"
        "todo/{todoId}", "todo-edit", "todo-edit/{todoId}" -> "todos"
        "briefing" -> "today"
        "archives", "settings", "design", "recording/{recordingId}", "profile" ->
            if (captureMode) "profile" else "today"
        "diagnostics" -> if (captureMode) "capture" else "today"
        else -> currentRoute
    }
    val showTopLevelNavigation = tabs.any { it.route == currentRoute }
    LaunchedEffect(taskLink) {
        if (taskLink != null) {
            navController.navigate("todos") { launchSingleTop = true }
            val item = container.todoStore.items().firstOrNull { it.reminderKey == taskLink }
            if (item != null) navController.navigate("todo/" + item.id)
            consumeLink()
        }
    }
    LaunchedEffect(openBriefing) {
        if (openBriefing) {
            navController.navigate("briefing") { launchSingleTop = true }
            consumeLink()
        }
    }

    LaunchedEffect(Unit) {
        container.updates.check()
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) checkScope.launch { container.updates.check() }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(container.settings.localDataOwnerScope) {
        container.recordingClock.refresh()
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp
        val navigateToTab: (Tab) -> Unit = { tab ->
            navController.navigate(tab.route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                if (showTopLevelNavigation && !useNavigationRail) {
                    if (cutaway) {
                        CutawayNavigation(
                            items = tabs.map { CutawayNavItem(it.route, it.label, it.icon) },
                            selectedRoute = selectedTabRoute,
                            onSelect = { route -> tabs.firstOrNull { it.route == route }?.let(navigateToTab) },
                            dark = cutawayDark,
                        )
                    } else {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            tonalElevation = 0.dp,
                            windowInsets = NavigationBarDefaults.windowInsets,
                        ) {
                            tabs.forEach { tab ->
                                NavigationBarItem(
                                    selected = selectedTabRoute == tab.route,
                                    onClick = { navigateToTab(tab) },
                                    icon = { Icon(tab.icon, contentDescription = null) },
                                    label = { Text(tab.label) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                )
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (showTopLevelNavigation && useNavigationRail) {
                    if (cutaway) {
                        CutawayNavigation(
                            items = tabs.map { CutawayNavItem(it.route, it.label, it.icon) },
                            selectedRoute = selectedTabRoute,
                            onSelect = { route -> tabs.firstOrNull { it.route == route }?.let(navigateToTab) },
                            dark = cutawayDark,
                            rail = true,
                        )
                    } else {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            tabs.forEach { tab ->
                                NavigationRailItem(
                                    selected = selectedTabRoute == tab.route,
                                    onClick = { navigateToTab(tab) },
                                    icon = { Icon(tab.icon, contentDescription = null) },
                                    label = { Text(tab.label) },
                                    alwaysShowLabel = true,
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = if (captureMode) "todos" else "today",
                        modifier = Modifier
                            .weight(1f)
                            .widthIn(max = 1080.dp)
                            .fillMaxWidth()
                            .align(Alignment.CenterHorizontally),
                    ) {
                        composable("today") {
                            TodayScreen(
                                onOpenBriefing = { navController.navigate("briefing") },
                                onOpenProfile = { navController.navigate("profile") { launchSingleTop = true } },
                                onOpenTodo = { id -> navController.navigate("todo/$id") },
                                onOpenTodos = { navigateToTab(Tab("todos", "待办", Icons.Filled.Checklist)) },
                                onCreateTodo = { navController.navigate("todo-edit") },
                                onOpenRecord = { navigateToTab(Tab("record", "录音", Icons.Filled.Mic)) },
                                onOpenSemester = { navigateToTab(Tab("semester", "课表", Icons.Filled.CalendarMonth)) },
                            )
                        }
                        composable("record") { RecordScreen() }
                        composable("notes") {
                            NotesScreen(onOpenNote = { jobId -> navController.navigate("note/$jobId") })
                        }
                        composable("todos") {
                            TodoScreen(
                                onOpenTodo = { id -> navController.navigate("todo/$id") },
                                onCreate = { navController.navigate("todo-edit") },
                            )
                        }
                        composable("todo/{todoId}") { entry ->
                            val todoId = entry.arguments?.getString("todoId").orEmpty()
                            TodoDetailScreen(
                                todoId = todoId,
                                onBack = { navController.popBackStack() },
                                onEdit = { id -> navController.navigate("todo-edit/$id") },
                            )
                        }
                        composable("todo-edit") {
                            TodoEditScreen(todoId = null, onDone = { navController.popBackStack() })
                        }
                        composable("todo-edit/{todoId}") { entry ->
                            TodoEditScreen(
                                todoId = entry.arguments?.getString("todoId"),
                                onDone = { navController.popBackStack() },
                            )
                        }
                        composable("capture") {
                            CaptureSettingsScreen(
                                onBack = { navController.popBackStack() },
                                onOpenDiagnostics = { navController.navigate("diagnostics") },
                            )
                        }
                        composable("diagnostics") {
                            CaptureDiagnosticsScreen(onBack = { navController.popBackStack() })
                        }
                        composable("settings") {
                            SettingsScreen(
                                onUnpaired = onUnpaired,
                                onOpenCapture = { navController.navigate("capture") },
                                onOpenDiagnostics = { navController.navigate("diagnostics") },
                                onOpenSemester = { navController.navigate("semester") },
                                onOpenDesign = { navController.navigate("design") },
                                onBack = { navController.popBackStack() },
                            )
                        }
                        composable("design") {
                            MeetingTheme(darkTheme = false, cutaway = true) {
                                CutawayDesignScreen(onBack = { navController.popBackStack() })
                            }
                        }
                        composable("profile") {
                            AccountProfileScreen(
                                onBack = if (captureMode) null else ({ navController.popBackStack(); Unit }),
                                onOpenSettings = { navController.navigate("settings") { launchSingleTop = true } },
                                onOpenArchives = { navController.navigate("archives") },
                            )
                        }
                        composable("briefing") {
                            DailyBriefingScreen(onBack = { navController.popBackStack() })
                        }
                        composable("archives") {
                            ArchivesScreen(
                                onBack = { navController.popBackStack() },
                                onOpenResource = { reference ->
                                    when (reference.kind) {
                                        "note" -> navController.navigate("note/${reference.entityId}")
                                        "todo" -> navController.navigate("todo/${reference.entityId}")
                                        "recording" -> navController.navigate("recording/${reference.entityId}")
                                    }
                                },
                            )
                        }
                        composable("recording/{recordingId}") { entry ->
                            ProcessingDialog(
                                api = container.api,
                                recordingId = entry.arguments?.getString("recordingId").orEmpty(),
                                title = "档案中的录音",
                                onDismiss = { navController.popBackStack() },
                            )
                        }
                        composable("semester") {
                            SemesterScreen()
                        }
                        composable("note/{jobId}") { entry ->
                            val jobId = entry.arguments?.getString("jobId").orEmpty()
                            NoteDetailScreen(
                                jobId = jobId,
                                onBack = { navController.popBackStack() },
                            )
                        }
                    }
                }
            }
        }

        val pendingRelease = updateState.release
        if (pendingRelease != null && pendingRelease.versionCode != dismissedVersion) {
            AppUpdateDialog(
                release = pendingRelease,
                state = updateState,
                onDismiss = { dismissedVersion = pendingRelease.versionCode },
                onUpdate = { container.updates.startDownload() },
                onInstall = { container.updates.install() },
            )
        }
    }
}
