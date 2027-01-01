package io.androidasaagent.app

import android.app.Application
import io.androidasaagent.app.agent.AgentOrchestrator
import io.androidasaagent.app.agent.LlmClient
import io.androidasaagent.app.agent.SafetyGuard
import io.androidasaagent.app.agent.SystemPromptBuilder
import io.androidasaagent.app.agent.ToolRegistry
import io.androidasaagent.app.core.AppConfig
import io.androidasaagent.app.daemon.DaemonManager
import io.androidasaagent.app.device.AppLauncher
import io.androidasaagent.app.device.HumanInputEngine
import io.androidasaagent.app.device.ScreenController
import io.androidasaagent.app.device.UiTreeInspector
import io.androidasaagent.app.device.VirtualDisplayManager
import io.androidasaagent.app.experience.ExperienceStore
import io.androidasaagent.app.experience.SessionStore
import io.androidasaagent.app.mcp.McpClientManager
import io.androidasaagent.app.scripting.QuickJsRuntime
import io.androidasaagent.app.server.McpServer
import io.androidasaagent.app.triggers.TriggerEngine
import io.androidasaagent.app.triggers.TriggerStore
import io.androidasaagent.app.ui.overlay.FloatingOverlayController

class AgentApplication : Application() {
    lateinit var config: AppConfig
        private set
    lateinit var daemonManager: DaemonManager
        private set
    lateinit var virtualDisplayManager: VirtualDisplayManager
        private set
    lateinit var screenController: ScreenController
        private set
    lateinit var humanInputEngine: HumanInputEngine
        private set
    lateinit var uiTreeInspector: UiTreeInspector
        private set
    lateinit var appLauncher: AppLauncher
        private set
    lateinit var experienceStore: ExperienceStore
        private set
    lateinit var sessionStore: SessionStore
        private set
    lateinit var triggerStore: TriggerStore
        private set
    lateinit var mcpClientManager: McpClientManager
        private set
    lateinit var safetyGuard: SafetyGuard
        private set
    lateinit var quickJsRuntime: QuickJsRuntime
        private set
    lateinit var llmClient: LlmClient
        private set
    lateinit var systemPromptBuilder: SystemPromptBuilder
        private set
    lateinit var toolRegistry: ToolRegistry
        private set
    lateinit var orchestrator: AgentOrchestrator
        private set
    lateinit var overlayController: FloatingOverlayController
        private set
    lateinit var triggerEngine: TriggerEngine
        private set
    lateinit var mcpServer: McpServer
        private set

    override fun onCreate() {
        super.onCreate()
        config = AppConfig(this)
        daemonManager = DaemonManager(this, config)
        virtualDisplayManager = VirtualDisplayManager(this)
        screenController = ScreenController(this, virtualDisplayManager)
        humanInputEngine = HumanInputEngine(screenController)
        uiTreeInspector = UiTreeInspector()
        appLauncher = AppLauncher(this)
        experienceStore = ExperienceStore(this)
        sessionStore = SessionStore(this)
        triggerStore = TriggerStore(this)
        mcpClientManager = McpClientManager(this, config)
        safetyGuard = SafetyGuard(config)
        quickJsRuntime = QuickJsRuntime(
            context = this,
            config = config,
            screenController = screenController,
            virtualDisplayManager = virtualDisplayManager,
            humanInputEngine = humanInputEngine,
            uiTreeInspector = uiTreeInspector,
            appLauncher = appLauncher,
            experienceStore = experienceStore,
            safetyGuard = safetyGuard
        )
        llmClient = LlmClient(this, config)
        systemPromptBuilder = SystemPromptBuilder(config, screenController, experienceStore)
        toolRegistry = ToolRegistry(
            context = this,
            config = config,
            screenController = screenController,
            virtualDisplayManager = virtualDisplayManager,
            humanInputEngine = humanInputEngine,
            uiTreeInspector = uiTreeInspector,
            appLauncher = appLauncher,
            quickJsRuntime = quickJsRuntime,
            experienceStore = experienceStore,
            daemonManager = daemonManager,
            safetyGuard = safetyGuard,
            triggerStore = triggerStore,
            mcpClientManager = mcpClientManager
        )
        orchestrator = AgentOrchestrator(
            context = this,
            config = config,
            llmClient = llmClient,
            systemPromptBuilder = systemPromptBuilder,
            toolRegistry = toolRegistry,
            experienceStore = experienceStore,
            sessionStore = sessionStore,
            uiTreeInspector = uiTreeInspector,
            virtualDisplayManager = virtualDisplayManager
        )
        overlayController = FloatingOverlayController(
            context = this,
            config = config,
            onEmergencyStop = { orchestrator.cancelActive() }
        )
        orchestrator.overlayController = overlayController
        toolRegistry.overlayController = overlayController
        triggerEngine = TriggerEngine(
            context = this,
            triggerStore = triggerStore,
            experienceStore = experienceStore,
            quickJsRuntime = quickJsRuntime,
            orchestrator = orchestrator
        )
        mcpServer = McpServer(
            config = config,
            toolRegistry = toolRegistry,
            experienceStore = experienceStore,
            daemonManager = daemonManager,
            orchestrator = orchestrator
        )
    }
}
