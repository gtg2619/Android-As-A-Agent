package io.androidasaagent.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import io.androidasaagent.app.server.EngineForegroundService
import io.androidasaagent.app.ui.i18n.LocalStrings
import io.androidasaagent.app.ui.i18n.ProvideStrings
import io.androidasaagent.app.ui.screens.ChatScreen
import io.androidasaagent.app.ui.screens.McpClientsScreen
import io.androidasaagent.app.ui.screens.PortsScreen
import io.androidasaagent.app.ui.screens.ScriptsScreen
import io.androidasaagent.app.ui.screens.SettingsScreen
import io.androidasaagent.app.ui.screens.TriggersScreen
import io.androidasaagent.app.ui.theme.AgentTheme
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private enum class AppPage { CHAT, PORTS, SCRIPTS, TRIGGERS, MCP_CLIENTS, SETTINGS }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }

        EngineForegroundService.start(this)

        setContent {
            val vm: MainViewModel = viewModel()
            val themeMode by vm.themeMode.collectAsState()
            val accentTheme by vm.accentTheme.collectAsState()
            val appLanguage by vm.appLanguage.collectAsState()

            AgentTheme(themeMode = themeMode, accentTheme = accentTheme) {
                ProvideStrings(language = appLanguage) {
                    AgentDesktopShell(vm)
                }
            }
        }
    }
}

@Composable
private fun AgentDesktopShell(viewModel: MainViewModel) {
    val s = LocalStrings.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    var currentPage by remember { mutableStateOf(AppPage.CHAT) }
    var visibleSessionLimit by remember { mutableIntStateOf(5) }

    val sessions by viewModel.sessions.collectAsState()
    val activeSessionId by viewModel.activeSessionId.collectAsState()
    val activeProvider by viewModel.activeProvider.collectAsState()
    val proxyInfo by viewModel.proxyInfo.collectAsState()
    val triggers by viewModel.triggers.collectAsState()
    val mcpServers by viewModel.mcpServers.collectAsState()

    fun openDrawerClean() {
        keyboard?.hide()
        focusManager.clearFocus()
        scope.launch { drawerState.open() }
    }

    fun navigateTo(page: AppPage) {
        currentPage = page
        when (page) {
            AppPage.PORTS -> viewModel.refreshPorts()
            AppPage.SCRIPTS -> viewModel.refreshExperience()
            AppPage.TRIGGERS -> viewModel.refreshTriggers()
            AppPage.MCP_CLIENTS -> viewModel.refreshMcpServers()
            AppPage.SETTINGS -> viewModel.refreshAll()
            AppPage.CHAT -> Unit
        }
        scope.launch { drawerState.close() }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.width(308.dp),
                drawerContainerColor = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(horizontal = 14.dp, vertical = 14.dp)
                ) {
                    // 1) Top Title + Subtitle
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                            shape = CircleShape,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Android-As-A-Agent",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f)
                            )
                            val subtitle = buildString {
                                append(activeProvider.displayName)
                                append(" · ")
                                append(viewModel.config.getModel(activeProvider))
                                if (proxyInfo.enabled) append(" · :${proxyInfo.port}")
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    FilledTonalButton(
                        onClick = {
                            viewModel.newSession()
                            currentPage = AppPage.CHAT
                            scope.launch { drawerState.close() }
                        },
                        modifier = Modifier.fillMaxWidth().height(42.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (s.isZh) "新建会话" else "New Session", style = MaterialTheme.typography.labelLarge)
                    }

                    Spacer(Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (s.isZh) "最近会话 (${sessions.size})" else "Recent Sessions (${sessions.size})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (visibleSessionLimit > 5 && sessions.size > 5) {
                            Text(
                                text = if (s.isZh) "收起" else "Less",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.clickable { visibleSessionLimit = 5 }
                            )
                        }
                    }

                    // 2) Scrollable Sessions sorted DESC by lastActiveAt with "Show More" pagination control
                    val displayedSessions = sessions.take(visibleSessionLimit)
                    val remainingCount = (sessions.size - displayedSessions.size).coerceAtLeast(0)

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        items(displayedSessions, key = { it.id }) { sess ->
                            val selected = currentPage == AppPage.CHAT && sess.id == activeSessionId
                            Surface(
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
                                },
                                shape = RoundedCornerShape(12.dp),
                                border = if (selected) {
                                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                                } else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.selectSession(sess.id)
                                        currentPage = AppPage.CHAT
                                        scope.launch { drawerState.close() }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (selected) {
                                        Box(
                                            modifier = Modifier
                                                .width(3.dp)
                                                .height(22.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(MaterialTheme.colorScheme.primary)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = sess.title,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (selected) 0.95f else 0.8f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                text = formatRelativeTime(sess.lastActiveAt, s.isZh),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                                            )
                                            if (sess.preview.isNotBlank()) {
                                                Text(
                                                    text = sess.preview,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                    IconButton(
                                        onClick = { viewModel.deleteSession(sess.id) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.DeleteOutline,
                                            contentDescription = "Delete",
                                            modifier = Modifier.size(15.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                        )
                                    }
                                }
                            }
                        }

                        if (remainingCount > 0) {
                            item(key = "show_more_sessions") {
                                TextButton(
                                    onClick = { visibleSessionLimit += 10 },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = if (s.isZh) "显示更多（还有 $remainingCount 条）" else "Show more ($remainingCount more)",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                            }
                        } else if (sessions.size > 5) {
                            item(key = "collapse_sessions") {
                                TextButton(
                                    onClick = { visibleSessionLimit = 5 },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = if (s.isZh) "收起历史会话" else "Show fewer",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Icon(Icons.Default.ExpandLess, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                    )

                    // 3) Compact Structured Bottom Navigation
                    DrawerUtilItem(Icons.Default.Lan, s.tabPorts, currentPage == AppPage.PORTS) { navigateTo(AppPage.PORTS) }
                    DrawerUtilItem(Icons.Default.Code, s.tabExperience, currentPage == AppPage.SCRIPTS) { navigateTo(AppPage.SCRIPTS) }
                    DrawerUtilItem(
                        Icons.Default.Alarm,
                        if (s.isZh) "触发器 (${triggers.count { it.enabled }})" else "Triggers (${triggers.count { it.enabled }})",
                        currentPage == AppPage.TRIGGERS
                    ) { navigateTo(AppPage.TRIGGERS) }
                    DrawerUtilItem(
                        Icons.Default.Hub,
                        if (s.isZh) "MCP 客户端 (${mcpServers.sumOf { it.tools.size }})" else "MCP Clients (${mcpServers.sumOf { it.tools.size }})",
                        currentPage == AppPage.MCP_CLIENTS
                    ) { navigateTo(AppPage.MCP_CLIENTS) }
                    DrawerUtilItem(Icons.Default.Settings, s.tabSettings, currentPage == AppPage.SETTINGS) { navigateTo(AppPage.SETTINGS) }
                }
            }
        }
    ) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            if (currentPage == AppPage.CHAT) {
                ChatScreen(
                    viewModel = viewModel,
                    onOpenDrawer = { openDrawerClean() }
                )
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { currentPage = AppPage.CHAT }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                        val pageTitle = when (currentPage) {
                            AppPage.PORTS -> s.tabPorts
                            AppPage.SCRIPTS -> s.tabExperience
                            AppPage.TRIGGERS -> if (s.isZh) "自动化触发器" else "Automation Triggers"
                            AppPage.MCP_CLIENTS -> if (s.isZh) "外部 MCP 客户端" else "External MCP Clients"
                            AppPage.SETTINGS -> s.tabSettings
                            AppPage.CHAT -> ""
                        }
                        Text(
                            text = pageTitle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { openDrawerClean() }) {
                            Icon(Icons.Default.Menu, contentDescription = "Drawer")
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        when (currentPage) {
                            AppPage.PORTS -> PortsScreen(viewModel)
                            AppPage.SCRIPTS -> ScriptsScreen(viewModel)
                            AppPage.TRIGGERS -> TriggersScreen(viewModel)
                            AppPage.MCP_CLIENTS -> McpClientsScreen(viewModel)
                            AppPage.SETTINGS -> SettingsScreen(viewModel)
                            AppPage.CHAT -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerUtilItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    NavigationDrawerItem(
        icon = { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
        label = { Text(label, style = MaterialTheme.typography.bodySmall, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
        selected = selected,
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.height(40.dp),
        colors = NavigationDrawerItemDefaults.colors()
    )
}

private fun formatRelativeTime(ts: Long, isZh: Boolean): String {
    val diffSec = ((System.currentTimeMillis() - ts) / 1000L).coerceAtLeast(0L)
    val tz = TimeZone.getDefault()
    return when {
        diffSec < 60 -> if (isZh) "刚刚" else "now"
        diffSec < 3600 -> "${diffSec / 60}m"
        diffSec < 86_400 -> SimpleDateFormat("HH:mm", Locale.getDefault()).apply { timeZone = tz }.format(Date(ts))
        else -> SimpleDateFormat("MM-dd", Locale.getDefault()).apply { timeZone = tz }.format(Date(ts))
    }
}
