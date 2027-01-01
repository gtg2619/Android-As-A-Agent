package io.androidasaagent.app.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.androidasaagent.app.core.AccentTheme
import io.androidasaagent.app.core.AppLanguage
import io.androidasaagent.app.core.LlmProvider
import io.androidasaagent.app.core.ProxyMode
import io.androidasaagent.app.core.ThemeMode
import io.androidasaagent.app.ui.MainViewModel
import io.androidasaagent.app.ui.i18n.LocalStrings
import kotlin.math.roundToInt

/**
 * Structured Collapsible Settings Screen (grouped accordion sections instead of flat stacked cards).
 */
@Composable
fun SettingsScreen(viewModel: MainViewModel) {
    val s = LocalStrings.current
    val context = LocalContext.current
    val proxyInfo by viewModel.proxyInfo.collectAsState()
    val banner by viewModel.statusBanner.collectAsState()
    val themeMode by viewModel.themeMode.collectAsState()
    val accentTheme by viewModel.accentTheme.collectAsState()
    val appLanguage by viewModel.appLanguage.collectAsState()
    val activeProvider by viewModel.activeProvider.collectAsState()
    val overlayGranted by viewModel.overlayGranted.collectAsState()
    val accConnected by viewModel.accessibilityConnected.collectAsState()
    val portStatus by viewModel.portStatus.collectAsState()
    val configRev by viewModel.configRevision.collectAsState()

    var expandedSection by remember { mutableStateOf("agent") }

    // Agent execution parameters state (re-syncs on configRev from `app_settings` tool!)
    var maxSteps by remember(configRev) { mutableFloatStateOf(viewModel.config.maxAgentIterations.toFloat()) }
    var timeoutSec by remember(configRev) { mutableFloatStateOf(viewModel.config.toolTimeoutSec.toFloat()) }
    var maxHist by remember(configRev) { mutableFloatStateOf(viewModel.config.maxHistoryMessages.toFloat()) }
    var maxChars by remember(configRev) { mutableFloatStateOf(viewModel.config.toolOutputMaxChars.toFloat()) }
    var customPrompt by remember(configRev) { mutableStateOf(viewModel.config.customSystemPrompt) }

    // Provider state
    var selectedProvider by remember(activeProvider) { mutableStateOf(activeProvider) }
    var apiKey by remember(selectedProvider, configRev) { mutableStateOf(viewModel.config.getApiKey(selectedProvider)) }
    var model by remember(selectedProvider, configRev) { mutableStateOf(viewModel.config.getModel(selectedProvider)) }
    var baseUrl by remember(selectedProvider, configRev) { mutableStateOf(viewModel.config.getBaseUrl(selectedProvider)) }

    // Proxy state
    var proxyMode by remember(configRev) { mutableStateOf(viewModel.config.proxyMode) }
    var manualHost by remember(configRev) { mutableStateOf(viewModel.config.manualProxyHost) }
    var manualPort by remember(configRev) { mutableStateOf(viewModel.config.manualProxyPort.toString()) }

    // Safety / Overlay switches
    var autoWake by remember(configRev) { mutableStateOf(viewModel.config.autoWakeScreen) }
    var riskyConfirm by remember(configRev) { mutableStateOf(viewModel.config.requireRiskyConfirmation) }
    var overlayEnabled by remember(configRev) { mutableStateOf(viewModel.config.overlayEnabled) }
    var overlayAutoHide by remember(configRev) { mutableStateOf(viewModel.config.overlayAutoHideRisky) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (banner.isNotBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(banner, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
            }
        }

        // 1) Agent Execution Parameters (New!)
        StructuredSection(
            icon = Icons.Default.Tune,
            title = if (s.isZh) "Agent 执行参数" else "Agent Runtime Parameters",
            subtitle = if (s.isZh) {
                "最大 ${maxSteps.roundToInt()} 步 · 上下文 ${maxHist.roundToInt()} 条 · 超时 ${timeoutSec.roundToInt()}s"
            } else {
                "Max ${maxSteps.roundToInt()} steps · Context ${maxHist.roundToInt()} msgs · ${timeoutSec.roundToInt()}s timeout"
            },
            expanded = expandedSection == "agent",
            onToggle = { expandedSection = if (expandedSection == "agent") "" else "agent" }
        ) {
            Text(
                if (s.isZh) "单轮最大执行步数: ${maxSteps.roundToInt()}" else "Max Steps / Turn: ${maxSteps.roundToInt()}",
                style = MaterialTheme.typography.labelMedium
            )
            Slider(value = maxSteps, onValueChange = { maxSteps = it }, valueRange = 8f..100f)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(16, 32, 50, 80).forEach { preset ->
                    FilterChip(
                        selected = maxSteps.roundToInt() == preset,
                        onClick = { maxSteps = preset.toFloat() },
                        label = { Text("$preset") }
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            Text(
                if (s.isZh) "上下文滑动窗口: ${maxHist.roundToInt()} 条消息" else "Context Window: ${maxHist.roundToInt()} messages",
                style = MaterialTheme.typography.labelMedium
            )
            Slider(value = maxHist, onValueChange = { maxHist = it }, valueRange = 8f..64f)

            Text(
                if (s.isZh) "单工具超时: ${timeoutSec.roundToInt()}s · 输出截断: ${maxChars.roundToInt()} 字" else "Tool Timeout: ${timeoutSec.roundToInt()}s · Max Output: ${maxChars.roundToInt()} chars",
                style = MaterialTheme.typography.labelMedium
            )
            Slider(value = timeoutSec, onValueChange = { timeoutSec = it }, valueRange = 15f..180f)

            OutlinedTextField(
                value = customPrompt,
                onValueChange = { customPrompt = it },
                label = { Text(if (s.isZh) "附加系统指令（可选）" else "Custom System Prompt Append") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 4
            )
            Button(
                onClick = {
                    viewModel.saveAgentParams(
                        maxSteps.roundToInt(),
                        timeoutSec.roundToInt(),
                        maxHist.roundToInt(),
                        maxChars.roundToInt(),
                        customPrompt
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(if (s.isZh) "保存 Agent 参数" else "Save Agent Parameters")
            }
        }

        // 2) Model Provider (BYOK)
        StructuredSection(
            icon = Icons.Default.Memory,
            title = s.providerSection,
            subtitle = "${activeProvider.displayName} · ${viewModel.config.getModel(activeProvider)}",
            expanded = expandedSection == "model",
            onToggle = { expandedSection = if (expandedSection == "model") "" else "model" }
        ) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(LlmProvider.entries) { p ->
                    FilterChip(
                        selected = selectedProvider == p,
                        onClick = { selectedProvider = p },
                        label = { Text(p.displayName) }
                    )
                }
            }
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("${selectedProvider.displayName} API Key (AES-256)") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("Model Name") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("Base URL") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.saveProviderConfig(selectedProvider, apiKey, model, baseUrl) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) { Text(s.saveProvider(selectedProvider.displayName)) }
                OutlinedButton(
                    onClick = {
                        viewModel.saveProviderConfig(selectedProvider, apiKey, model, baseUrl)
                        viewModel.pingProvider(selectedProvider)
                    },
                    shape = RoundedCornerShape(10.dp)
                ) { Text(s.testApi) }
            }
        }

        // 3) Permissions, Accessibility & Safety Guardrails
        val rootOk = portStatus?.rootAvailable == true
        StructuredSection(
            icon = Icons.Default.Security,
            title = s.safetySection,
            subtitle = "Root ${if (rootOk) "✓" else "✗"} · ${if (s.isZh) "无障碍" else "A11y"} ${if (accConnected) "✓" else "✗"} · ${if (s.isZh) "悬浮窗" else "Overlay"} ${if (overlayGranted) "✓" else "✗"}",
            expanded = expandedSection == "safety",
            onToggle = { expandedSection = if (expandedSection == "safety") "" else "safety" }
        ) {
            SettingSwitchRow(s.autoWakeLabel, autoWake) { autoWake = it; viewModel.config.autoWakeScreen = it; viewModel.config.touch() }
            SettingSwitchRow(s.confirmRiskyLabel, riskyConfirm) { riskyConfirm = it; viewModel.config.requireRiskyConfirmation = it; viewModel.config.touch() }
            SettingSwitchRow(
                if (s.isZh) "后台执行显示全局急停胶囊" else "Global floating STOP pill",
                overlayEnabled
            ) { overlayEnabled = it; viewModel.config.overlayEnabled = it; viewModel.config.touch() }
            SettingSwitchRow(
                if (s.isZh) "高风控 App 下自动隐藏悬浮窗" else "Auto-hide overlay on risky apps",
                overlayAutoHide
            ) { overlayAutoHide = it; viewModel.config.overlayAutoHideRisky = it; viewModel.config.touch() }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.enableAccessibilityViaRoot() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) { Text(if (s.isZh) "Root 开启无障碍" else "Enable A11y (Root)") }
                OutlinedButton(
                    onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    shape = RoundedCornerShape(10.dp)
                ) { Text(if (s.isZh) "系统页" else "System") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { viewModel.grantOverlayViaRoot() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) { Text(if (s.isZh) "Root 授权悬浮窗" else "Grant Overlay") }
                OutlinedButton(
                    onClick = { viewModel.testShowOverlay() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) { Text(if (s.isZh) "测试急停胶囊" else "Test Pill") }
            }
        }

        // 4) Proxy & Network
        StructuredSection(
            icon = Icons.Default.Language,
            title = s.proxySection,
            subtitle = if (proxyInfo.enabled) "${proxyInfo.host}:${proxyInfo.port} (${proxyInfo.source})" else "Direct (${proxyInfo.source})",
            expanded = expandedSection == "proxy",
            onToggle = { expandedSection = if (expandedSection == "proxy") "" else "proxy" }
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProxyMode.entries.forEach { m ->
                    FilterChip(
                        selected = proxyMode == m,
                        onClick = {
                            proxyMode = m
                            viewModel.updateProxyMode(m, manualHost, manualPort.toIntOrNull() ?: 7890)
                        },
                        label = { Text(m.name) }
                    )
                }
            }
            if (proxyMode == ProxyMode.MANUAL) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = manualHost, onValueChange = { manualHost = it }, label = { Text("Host") }, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = manualPort, onValueChange = { manualPort = it }, label = { Text("Port") }, modifier = Modifier.weight(0.6f))
                }
                Button(onClick = { viewModel.updateProxyMode(proxyMode, manualHost, manualPort.toIntOrNull() ?: 7890) }) { Text(s.save) }
            } else {
                OutlinedButton(onClick = { viewModel.refreshProxy() }) { Text(s.redetectProxy) }
            }
        }

        // 5) Appearance & Language
        StructuredSection(
            icon = Icons.Default.Palette,
            title = s.appearanceSection,
            subtitle = "${themeMode.name} · ${accentTheme.name} · ${appLanguage.name}",
            expanded = expandedSection == "appearance",
            onToggle = { expandedSection = if (expandedSection == "appearance") "" else "appearance" }
        ) {
            Text(s.themeLabel, style = MaterialTheme.typography.labelMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ThemeMode.entries) { tm ->
                    FilterChip(selected = themeMode == tm, onClick = { viewModel.setThemeMode(tm) }, label = { Text(tm.name) })
                }
            }
            Text(s.accentLabel, style = MaterialTheme.typography.labelMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(AccentTheme.entries) { ac ->
                    FilterChip(selected = accentTheme == ac, onClick = { viewModel.setAccentTheme(ac) }, label = { Text(ac.name) })
                }
            }
            Text(s.languageLabel, style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppLanguage.entries.forEach { lang ->
                    val label = when (lang) {
                        AppLanguage.SYSTEM -> if (s.isZh) "跟随系统" else "System"
                        AppLanguage.ZH -> "简体中文"
                        AppLanguage.EN -> "English"
                    }
                    FilterChip(selected = appLanguage == lang, onClick = { viewModel.setAppLanguage(lang) }, label = { Text(label) })
                }
            }
        }
    }
}

@Composable
private fun StructuredSection(
    icon: ImageVector,
    title: String,
    subtitle: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            1.dp,
            if (expanded) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    shape = CircleShape,
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AnimatedVisibility(visible = expanded, enter = expandVertically(), exit = shrinkVertically()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
