package io.androidasaagent.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.androidasaagent.app.AgentApplication
import io.androidasaagent.app.agent.ChatMessageItem
import io.androidasaagent.app.agent.PendingConfirmation
import io.androidasaagent.app.core.AccentTheme
import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.core.AppLanguage
import io.androidasaagent.app.core.LlmProvider
import io.androidasaagent.app.core.LogEntry
import io.androidasaagent.app.core.ProxyDetector
import io.androidasaagent.app.core.ProxyInfo
import io.androidasaagent.app.core.ProxyMode
import io.androidasaagent.app.core.RootShell
import io.androidasaagent.app.core.ThemeMode
import io.androidasaagent.app.daemon.PortServiceStatus
import io.androidasaagent.app.experience.ChatSessionSummary
import io.androidasaagent.app.experience.SavedScript
import io.androidasaagent.app.experience.SkillSummary
import io.androidasaagent.app.mcp.ExternalMcpServer
import io.androidasaagent.app.scripting.JsExecutionResult
import io.androidasaagent.app.triggers.AutomationTrigger
import io.androidasaagent.app.triggers.TriggerActionType
import io.androidasaagent.app.triggers.TriggerType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AgentApplication
    private val prettyJson = Json { prettyPrint = true; encodeDefaults = true }

    val config = app.config
    val sessions: StateFlow<List<ChatSessionSummary>> = app.orchestrator.sessions
    val activeSessionId: StateFlow<String> = app.orchestrator.activeSessionId
    val messages: StateFlow<List<ChatMessageItem>> = app.orchestrator.messages
    val isBusy: StateFlow<Boolean> = app.orchestrator.isBusy
    val pendingConfirmation: StateFlow<PendingConfirmation?> = app.safetyGuard.pending
    val logs: StateFlow<List<LogEntry>> = AgentLogger.logs

    private val _themeMode = MutableStateFlow(config.themeMode)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _accentTheme = MutableStateFlow(config.accentTheme)
    val accentTheme: StateFlow<AccentTheme> = _accentTheme.asStateFlow()

    private val _appLanguage = MutableStateFlow(config.appLanguage)
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()

    private val _activeProvider = MutableStateFlow(config.activeProvider)
    val activeProvider: StateFlow<LlmProvider> = _activeProvider.asStateFlow()

    private val _portStatus = MutableStateFlow<PortServiceStatus?>(null)
    val portStatus: StateFlow<PortServiceStatus?> = _portStatus.asStateFlow()

    private val _authorizedKeys = MutableStateFlow<List<String>>(emptyList())
    val authorizedKeys: StateFlow<List<String>> = _authorizedKeys.asStateFlow()

    private val _proxyInfo = MutableStateFlow(ProxyInfo(false, source = "probing"))
    val proxyInfo: StateFlow<ProxyInfo> = _proxyInfo.asStateFlow()

    private val _scripts = MutableStateFlow<List<SavedScript>>(emptyList())
    val scripts: StateFlow<List<SavedScript>> = _scripts.asStateFlow()

    private val _skills = MutableStateFlow<List<SkillSummary>>(emptyList())
    val skills: StateFlow<List<SkillSummary>> = _skills.asStateFlow()

    private val _triggers = MutableStateFlow<List<AutomationTrigger>>(emptyList())
    val triggers: StateFlow<List<AutomationTrigger>> = _triggers.asStateFlow()

    private val _mcpServers = MutableStateFlow<List<ExternalMcpServer>>(emptyList())
    val mcpServers: StateFlow<List<ExternalMcpServer>> = _mcpServers.asStateFlow()

    private val _overlayGranted = MutableStateFlow(app.overlayController.canDrawOverlays())
    val overlayGranted: StateFlow<Boolean> = _overlayGranted.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(io.androidasaagent.app.device.AgentAccessibilityService.instance != null)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    private val _configRevision = MutableStateFlow(0)
    val configRevision: StateFlow<Int> = _configRevision.asStateFlow()

    private val _statusBanner = MutableStateFlow("")
    val statusBanner: StateFlow<String> = _statusBanner.asStateFlow()

    private val _lastScriptResult = MutableStateFlow<JsExecutionResult?>(null)
    val lastScriptResult: StateFlow<JsExecutionResult?> = _lastScriptResult.asStateFlow()

    private val _debugOutput = MutableStateFlow("")
    val debugOutput: StateFlow<String> = _debugOutput.asStateFlow()

    private val _isDebugRunning = MutableStateFlow(false)
    val isDebugRunning: StateFlow<Boolean> = _isDebugRunning.asStateFlow()

    init {
        refreshAll()
        // Sync live UI whenever Agent mutates settings via `app_settings` tool
        viewModelScope.launch {
            config.revision.collect { rev ->
                _configRevision.value = rev
                _themeMode.value = config.themeMode
                _accentTheme.value = config.accentTheme
                _appLanguage.value = config.appLanguage
                _activeProvider.value = config.activeProvider
                _overlayGranted.value = app.overlayController.canDrawOverlays()
                _accessibilityConnected.value = io.androidasaagent.app.device.AgentAccessibilityService.instance != null
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        config.themeMode = mode
        _themeMode.value = mode
    }

    fun setAccentTheme(accent: AccentTheme) {
        config.accentTheme = accent
        _accentTheme.value = accent
    }

    fun setAppLanguage(lang: AppLanguage) {
        config.appLanguage = lang
        _appLanguage.value = lang
    }

    fun switchProviderQuick(provider: LlmProvider) {
        config.activeProvider = provider
        _activeProvider.value = provider
    }

    fun refreshAll() {
        refreshPorts()
        refreshProxy()
        refreshExperience()
        refreshTriggers()
        refreshMcpServers()
        _overlayGranted.value = app.overlayController.canDrawOverlays()
        _accessibilityConnected.value = io.androidasaagent.app.device.AgentAccessibilityService.instance != null
    }

    fun enableAccessibilityViaRoot() {
        viewModelScope.launch {
            val (ok, msg) = withContext(Dispatchers.IO) {
                RootShell.enableAccessibilityService(
                    app.packageName,
                    io.androidasaagent.app.device.AgentAccessibilityService::class.java.name
                )
            }
            kotlinx.coroutines.delay(600)
            _accessibilityConnected.value = io.androidasaagent.app.device.AgentAccessibilityService.instance != null
            _statusBanner.value = if (ok) "无障碍服务已通过 Root 开启" else "开启失败: $msg"
        }
    }

    fun saveAgentParams(maxSteps: Int, timeoutSec: Int, maxHist: Int, maxChars: Int, customPrompt: String) {
        config.maxAgentIterations = maxSteps
        config.toolTimeoutSec = timeoutSec
        config.maxHistoryMessages = maxHist
        config.toolOutputMaxChars = maxChars
        config.customSystemPrompt = customPrompt
        _statusBanner.value = "Agent 参数已更新（上限 $maxSteps 步 · 上下文 $maxHist 条）"
    }

    // ---------- Multi-Session Management ----------

    fun newSession() {
        app.orchestrator.newSession()
    }

    fun selectSession(sessionId: String) {
        app.orchestrator.selectSession(sessionId)
    }

    fun deleteSession(sessionId: String) {
        app.orchestrator.deleteSession(sessionId)
    }

    fun sendMessage(text: String) = app.orchestrator.sendUserMessage(text)
    fun cancelAgent() = app.orchestrator.cancelActive()
    fun clearChat() = app.orchestrator.clearCurrentSession()
    fun resolveConfirmation(id: String, approved: Boolean) = app.safetyGuard.resolve(id, approved)

    fun retryLastMessage() {
        val lastUser = messages.value.lastOrNull { it.isUser }?.content ?: return
        app.orchestrator.sendUserMessage(lastUser)
    }

    // ---------- Ports & Watchdog ----------

    fun refreshPorts() {
        viewModelScope.launch {
            _portStatus.value = app.daemonManager.probeStatus()
            _authorizedKeys.value = app.daemonManager.listAuthorizedKeys()
        }
    }

    fun refreshProxy() {
        viewModelScope.launch {
            _proxyInfo.value = ProxyDetector.detect(app, app.config)
        }
    }

    fun refreshExperience() {
        _scripts.value = app.experienceStore.listScripts(includeCode = true)
        _skills.value = app.experienceStore.listSkillSummaries()
    }

    fun installOrSyncWatchdog() {
        viewModelScope.launch {
            _statusBanner.value = "Syncing Magisk service.d watchdog & LAN firewall..."
            val (ok, msg) = app.daemonManager.installAndSyncWatchdog()
            if (app.config.agentPortEnabled && !app.mcpServer.isRunning) app.mcpServer.start()
            else if (!app.config.agentPortEnabled && app.mcpServer.isRunning) app.mcpServer.stop()
            _statusBanner.value = if (ok) "OK: $msg" else "ERR: $msg"
            refreshPorts()
        }
    }

    fun bootstrapTermuxSshd() {
        viewModelScope.launch {
            _statusBanner.value = "Installing OpenSSH inside Termux..."
            val (ok, msg) = app.daemonManager.bootstrapTermuxOpenSsh()
            _statusBanner.value = if (ok) msg else "Failed: $msg"
            refreshPorts()
        }
    }

    fun addSshKey(key: String) {
        viewModelScope.launch {
            val (ok, msg) = app.daemonManager.addAuthorizedKey(key)
            _statusBanner.value = msg
            if (ok) refreshPorts()
        }
    }

    fun removeSshKey(key: String) {
        viewModelScope.launch {
            app.daemonManager.removeAuthorizedKey(key)
            refreshPorts()
        }
    }

    fun uninstallWatchdog() {
        viewModelScope.launch {
            app.daemonManager.uninstallServiceD()
            _statusBanner.value = "Watchdog & AAA_LAN_GUARD removed"
            refreshPorts()
        }
    }

    // ---------- Triggers (P0-4) ----------

    fun refreshTriggers() {
        _triggers.value = app.triggerStore.listTriggers()
    }

    fun saveTrigger(name: String, type: TriggerType, condition: String, actionType: TriggerActionType, target: String) {
        app.triggerStore.saveTrigger(
            AutomationTrigger(
                name = name.trim().ifBlank { type.name },
                type = type,
                condition = condition.trim(),
                actionType = actionType,
                actionTarget = target.trim()
            )
        )
        refreshTriggers()
    }

    fun toggleTrigger(id: String, enabled: Boolean) {
        app.triggerStore.setEnabled(id, enabled)
        refreshTriggers()
    }

    fun deleteTrigger(id: String) {
        app.triggerStore.deleteTrigger(id)
        refreshTriggers()
    }

    fun testFireTrigger(id: String) {
        app.triggerEngine.testFire(id)
        _statusBanner.value = "Triggered test execution"
    }

    // ---------- MCP Clients (P0-5) ----------

    fun refreshMcpServers() {
        _mcpServers.value = app.mcpClientManager.listServers()
    }

    fun addMcpServer(name: String, url: String, token: String) {
        val srv = app.mcpClientManager.saveServer(
            ExternalMcpServer(name = name, url = url, authToken = token)
        )
        refreshMcpServers()
        syncMcpServer(srv.id)
    }

    fun syncMcpServer(id: String) {
        viewModelScope.launch {
            _statusBanner.value = "Syncing MCP tools..."
            val (_, msg) = app.mcpClientManager.syncServerTools(id)
            _statusBanner.value = msg
            refreshMcpServers()
        }
    }

    fun toggleMcpServer(id: String, enabled: Boolean) {
        app.mcpClientManager.setEnabled(id, enabled)
        refreshMcpServers()
    }

    fun deleteMcpServer(id: String) {
        app.mcpClientManager.deleteServer(id)
        refreshMcpServers()
    }

    // ---------- Floating Overlay (P0-2) ----------

    fun grantOverlayViaRoot() {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { app.overlayController.grantOverlayViaRoot() }
            _overlayGranted.value = ok
            _statusBanner.value = if (ok) "已通过 Root 授予悬浮窗权限" else "Root 授权失败，请手动开启悬浮窗"
        }
    }

    fun testShowOverlay() {
        if (!app.overlayController.canDrawOverlays()) {
            grantOverlayViaRoot()
        }
        app.overlayController.showOrUpdate("Agent 急停悬浮窗测试")
        viewModelScope.launch {
            kotlinx.coroutines.delay(4500)
            if (!isBusy.value) app.overlayController.hide()
        }
    }

    // ---------- Scripts & Settings & Debug ----------

    fun runSavedScript(script: SavedScript) {
        viewModelScope.launch {
            _statusBanner.value = "Running ${script.name}..."
            val res = app.quickJsRuntime.eval(script.code, "{}", script.name)
            app.experienceStore.recordScriptRun(script.name, res.ok, res.durationMs)
            _lastScriptResult.value = res
            _statusBanner.value = if (res.ok) "${script.name} OK (${res.durationMs}ms)" else "${script.name} ERR: ${res.error}"
            refreshExperience()
        }
    }

    fun saveScript(name: String, description: String, code: String, mode: String) {
        app.experienceStore.saveScript(name, code, description, executionMode = mode)
        refreshExperience()
    }

    fun deleteScript(name: String) {
        app.experienceStore.deleteScript(name)
        refreshExperience()
    }

    fun readSkill(name: String): String = app.experienceStore.readSkill(name).orEmpty()

    fun saveProviderConfig(provider: LlmProvider, apiKey: String, model: String, baseUrl: String) {
        config.activeProvider = provider
        _activeProvider.value = provider
        config.setApiKey(provider, apiKey)
        config.setModel(provider, model)
        config.setBaseUrl(provider, baseUrl)
        _statusBanner.value = "${provider.displayName} saved & active"
    }

    fun pingProvider(provider: LlmProvider) {
        viewModelScope.launch {
            _isDebugRunning.value = true
            _statusBanner.value = "Pinging ${provider.displayName}..."
            val (ok, ms, msg) = app.llmClient.ping(provider)
            val summary = if (ok) "API OK (${ms}ms): $msg" else "API ERR (${ms}ms): $msg"
            _statusBanner.value = summary
            _debugOutput.value = summary
            _isDebugRunning.value = false
        }
    }

    fun updateProxyMode(mode: ProxyMode, host: String, port: Int) {
        config.proxyMode = mode
        config.manualProxyHost = host
        config.manualProxyPort = port
        refreshProxy()
    }

    fun testWakeUpScreen() {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { app.screenController.wakeUp() }
            val text = "WakeUp: ok=${res.ok} (${res.message})"
            _statusBanner.value = text
            _debugOutput.value = text
        }
    }

    fun runDebugJs(code: String) {
        viewModelScope.launch {
            _isDebugRunning.value = true
            val res = app.quickJsRuntime.eval(code, "{}", "debug_repl")
            _debugOutput.value = buildString {
                appendLine("ok=${res.ok} | ${res.durationMs}ms | cleanedVDisplays=${res.cleanedUpVirtualDisplays}")
                if (res.logs.isNotEmpty()) {
                    appendLine("--- logs ---")
                    res.logs.forEach { appendLine(it) }
                }
                appendLine("--- result ---")
                append(res.result.ifBlank { res.error })
            }
            _isDebugRunning.value = false
        }
    }

    fun runDebugHardwareProbe() {
        viewModelScope.launch {
            _isDebugRunning.value = true
            val out = withContext(Dispatchers.IO) {
                val sz = app.screenController.size()
                val touch = app.humanInputEngine.detectTouchDevice()
                val proxy = ProxyDetector.detect(app, config)
                val vds = app.virtualDisplayManager.list()
                val curApp = app.uiTreeInspector.currentApp()
                val root = RootShell.isRootAvailable()
                val termux = RootShell.isTermuxAvailable()
                buildString {
                    appendLine("Root: $root | Termux: $termux | Overlay: ${app.overlayController.canDrawOverlays()}")
                    appendLine("Screen: ${sz.width}x${sz.height}@${sz.densityDpi}dpi | Awake=${app.screenController.isAwake()}")
                    appendLine("Touch evdev: ${touch?.let { "${it.path} (${it.name}) max=${it.maxX}x${it.maxY}" } ?: "fallback input"}")
                    appendLine("Proxy: ${if (proxy.enabled) "${proxy.host}:${proxy.port} (${proxy.source})" else "direct"}")
                    appendLine("Active VirtualDisplays: ${vds.size} | MCP Ext Tools: ${app.mcpClientManager.exposedToolSpecs().size}")
                    appendLine("Foreground App: ${curApp.packageName}/${curApp.activityName}")
                }
            }
            _debugOutput.value = out
            _isDebugRunning.value = false
        }
    }

    fun runDebugUiDump() {
        viewModelScope.launch {
            _isDebugRunning.value = true
            val out = withContext(Dispatchers.IO) {
                prettyJson.encodeToString(app.uiTreeInspector.dumpTree(0).take(25))
            }
            _debugOutput.value = out
            _isDebugRunning.value = false
        }
    }

    fun runDebugTermux(cmd: String) {
        viewModelScope.launch {
            _isDebugRunning.value = true
            val res = RootShell.execTermux(cmd, timeoutMs = 20_000)
            _debugOutput.value = "exit=${res.exitCode} (${res.durationMs}ms)\n${res.stdout}\n${res.stderr}".trim()
            _isDebugRunning.value = false
        }
    }

    fun regenerateToken(): String {
        val tok = config.regenerateMcpToken()
        _statusBanner.value = "MCP Bearer Token regenerated"
        return tok
    }
}
