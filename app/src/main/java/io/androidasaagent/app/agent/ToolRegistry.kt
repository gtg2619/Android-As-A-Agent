package io.androidasaagent.app.agent

import android.content.Context
import io.androidasaagent.app.core.AccentTheme
import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.core.AppConfig
import io.androidasaagent.app.core.AppLanguage
import io.androidasaagent.app.core.LlmProvider
import io.androidasaagent.app.core.ProxyMode
import io.androidasaagent.app.core.RootShell
import io.androidasaagent.app.core.ThemeMode
import io.androidasaagent.app.daemon.DaemonManager
import io.androidasaagent.app.device.AgentAccessibilityService
import io.androidasaagent.app.device.AppLauncher
import io.androidasaagent.app.device.ClipboardHelper
import io.androidasaagent.app.device.HumanInputEngine
import io.androidasaagent.app.device.ScreenController
import io.androidasaagent.app.device.UiTreeInspector
import io.androidasaagent.app.device.VirtualDisplayManager
import io.androidasaagent.app.experience.ExperienceStore
import io.androidasaagent.app.mcp.McpClientManager
import io.androidasaagent.app.scripting.QuickJsRuntime
import io.androidasaagent.app.triggers.AutomationTrigger
import io.androidasaagent.app.triggers.TriggerActionType
import io.androidasaagent.app.triggers.TriggerStore
import io.androidasaagent.app.triggers.TriggerType
import io.androidasaagent.app.ui.overlay.FloatingOverlayController
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class ToolExecutionResult(
    val ok: Boolean,
    val output: String,
    val attachedImageBase64: String? = null
)

/**
 * Unified Tool Registry shared by both the on-device AgentOrchestrator and the LAN MCP Server,
 * and dynamically merged with enabled external MCP Client tools (P0-5).
 */
class ToolRegistry(
    private val context: Context,
    private val config: AppConfig,
    private val screenController: ScreenController,
    private val virtualDisplayManager: VirtualDisplayManager,
    private val humanInputEngine: HumanInputEngine,
    private val uiTreeInspector: UiTreeInspector,
    private val appLauncher: AppLauncher,
    private val quickJsRuntime: QuickJsRuntime,
    private val experienceStore: ExperienceStore,
    private val daemonManager: DaemonManager,
    private val safetyGuard: SafetyGuard,
    private val triggerStore: TriggerStore,
    private val mcpClientManager: McpClientManager
) {
    var overlayController: FloatingOverlayController? = null
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }

    fun allSpecs(): List<ToolSpec> = builtInSpecs() + mcpClientManager.exposedToolSpecs()

    private fun builtInSpecs(): List<ToolSpec> = listOf(
        spec("screen_wake_up", "Actively wake up the Android screen and optionally dismiss non-secure keyguard before foreground UI automation.") {
            prop("dismissKeyguard", "boolean", "Whether to dismiss swipe keyguard (default true)")
        },
        spec("screen_sleep", "Put the device screen to sleep.") {},
        spec("screen_capture", "Capture a screenshot file of display 0 (foreground) or a virtual display.") {
            prop("displayId", "integer", "Target displayId, default 0")
        },
        spec("vision_inspect_screen", "Capture a downscaled JPEG screenshot and attach it directly for multimodal VLM visual inspection (use for WebView, canvas, icons, or layouts where UI tree is insufficient).") {
            prop("displayId", "integer", "Target displayId, default 0")
        },
        spec("ui_dump_tree", "Inspect the live UI accessibility/hierarchy tree (fast, structured, preferred over screenshots).") {
            prop("displayId", "integer", "Target displayId, default 0")
            prop("maxNodes", "integer", "Max nodes to return, default 60")
        },
        spec("ui_current_app", "Return the currently focused foreground package and activity.") {},
        spec("human_tap", "Perform a human-like tap with Gaussian coordinate jitter and realistic dwell time (uses hardware evdev on display 0).") {
            prop("x", "integer", "Target X coordinate")
            prop("y", "integer", "Target Y coordinate")
            prop("displayId", "integer", "Target displayId, default 0")
            required("x", "y")
        },
        spec("human_swipe", "Perform a human-like curved Bezier swipe with ease-in-out velocity.") {
            prop("x1", "integer", "Start X")
            prop("y1", "integer", "Start Y")
            prop("x2", "integer", "End X")
            prop("y2", "integer", "End Y")
            prop("durationMs", "integer", "Swipe duration in ms (default 360)")
            prop("displayId", "integer", "Target displayId, default 0")
            required("x1", "y1", "x2", "y2")
        },
        spec("human_type", "Type text into the currently focused input field (supports Unicode/Chinese via Accessibility or clipboard).") {
            prop("text", "string", "Text to input")
            prop("displayId", "integer", "Target displayId, default 0")
            required("text")
        },
        spec("human_key", "Send an Android keyevent (e.g., 3=HOME, 4=BACK, 66=ENTER, 26=POWER).") {
            prop("keycode", "integer", "Android KeyEvent code")
            prop("displayId", "integer", "Target displayId, default 0")
            required("keycode")
        },
        spec("app_launch", "Launch an Android app by package name on display 0 or a virtual display.") {
            prop("packageName", "string", "Android package name, e.g., com.android.settings")
            prop("displayId", "integer", "Target displayId, default 0")
            required("packageName")
        },
        spec("app_stop", "Force-stop an Android app by package name.") {
            prop("packageName", "string", "Android package name")
            required("packageName")
        },
        spec(
            "run_js",
            "Execute JavaScript inside the embedded QuickJS engine with the full `utils` library (utils.screen, utils.display.withVirtual, utils.human, utils.ui, utils.app, utils.shell, utils.net, utils.memory, utils.guard). Virtual displays created are auto-destroyed when the script finishes."
        ) {
            prop("code", "string", "JavaScript code to evaluate; return/last expression is captured as output")
            prop("argsJson", "string", "Optional JSON string injected as global `args`")
            required("code")
        },
        spec("run_script", "Execute a saved persistent JS script by name with optional JSON args and automatically track success metrics.") {
            prop("name", "string", "Saved script name")
            prop("argsJson", "string", "Optional JSON object string passed as `args`")
            required("name")
        },
        spec("save_script", "Crystallize/save a reusable human-like JS script into the persistent experience library (versioned).") {
            prop("name", "string", "Short snake_case script name")
            prop("description", "string", "What this script does and what args it accepts")
            prop("code", "string", "Reusable JS code using `utils.*`")
            prop("tags", "string", "Comma-separated tags")
            prop("appPackage", "string", "Primary target Android package if applicable")
            prop("executionMode", "string", "foreground | virtual_on_demand | cli")
            required("name", "description", "code")
        },
        spec("get_script", "Read the source code and metadata of a saved JS script.") {
            prop("name", "string", "Script name")
            required("name")
        },
        spec("list_scripts", "List all saved persistent JS scripts with version and success rate stats.") {},
        spec("search_scripts", "Search saved persistent JS scripts by app name, package, tag, or capability keyword.") {
            prop("query", "string", "Search keyword (by app name, package, tag, or capability)")
            required("query")
        },
        spec("notifications_list", "Zero-UI instant (<40ms) read of active incoming notifications/messages/emails across all apps or a specific package.") {
            prop("packageName", "string", "Optional package filter, e.g., com.tencent.mm, com.google.android.gm, org.telegram.messenger")
            prop("keyword", "string", "Optional keyword filter")
        },
        spec("clipboard_set", "Copy text to the Android system clipboard so results can be pasted or returned immediately.") {
            prop("text", "string", "Text to copy to system clipboard")
            required("text")
        },
        spec("clipboard_get", "Read the current text from the Android system clipboard.") {},
        spec("read_skill", "Load the full Markdown instructions of a saved Skill on demand.") {
            prop("name", "string", "Skill name")
            required("name")
        },
        spec("save_skill", "Create or update a concise Skill playbook (SKILL.md) capturing reusable experience or device quirks.") {
            prop("name", "string", "Short kebab-case skill name")
            prop("description", "string", "One-line summary for progressive index")
            prop("triggers", "string", "Comma-separated trigger keywords")
            prop("content", "string", "Markdown instructions")
            required("name", "description", "content")
        },
        spec("memory_set", "Store a persistent key-value fact or user preference in long-term memory.") {
            prop("key", "string", "Memory key")
            prop("value", "string", "Memory value")
            required("key", "value")
        },
        spec("memory_get", "Read a key from long-term memory (omit key to list recent entries).") {
            prop("key", "string", "Optional key")
        },
        spec("shell_exec", "Execute an Android shell command (Root by default; guarded against destructive operations).") {
            prop("command", "string", "Shell command")
            prop("asRoot", "boolean", "Run as uid=0 root (default true)")
            required("command")
        },
        spec("termux_exec", "Execute a command inside the on-device Termux environment (bridges existing Termux packages, Python, Node, Git, etc.).") {
            prop("command", "string", "Command to execute inside Termux")
            required("command")
        },
        spec("ports_status", "Inspect live status of persistent ADB (LAN), SSHD (0.0.0.0 pubkey-only), Agent MCP (LAN), Watchdog, and iptables firewall.") {},
        spec(
            "app_settings",
            "Inspect or update Android-As-A-Agent's own settings & system integrations. Supports action='get' | 'set' | 'enable_accessibility' | 'grant_overlay' | 'sync_watchdog'."
        ) {
            prop("action", "string", "get | set | enable_accessibility | grant_overlay | sync_watchdog")
            prop("activeProvider", "string", "GEMINI | OPENAI | DEEPSEEK")
            prop("model", "string", "Model name for activeProvider")
            prop("maxAgentIterations", "integer", "Max steps per turn (4..100)")
            prop("toolTimeoutSec", "integer", "Per-tool timeout seconds (10..300)")
            prop("maxHistoryMessages", "integer", "Sliding context window messages (6..80)")
            prop("toolOutputMaxChars", "integer", "Max chars per tool output (1500..24000)")
            prop("customSystemPrompt", "string", "Optional custom instruction appended to system prompt")
            prop("themeMode", "string", "SYSTEM | LIGHT | DARK | AMOLED")
            prop("accentTheme", "string", "CYAN | INDIGO | EMERALD | AMBER")
            prop("appLanguage", "string", "SYSTEM | ZH | EN")
            prop("proxyMode", "string", "AUTO | MANUAL | DIRECT")
            prop("manualProxyHost", "string", "Manual proxy host")
            prop("manualProxyPort", "integer", "Manual proxy port")
            prop("autoWakeScreen", "boolean", "Auto wake screen before foreground tasks")
            prop("requireRiskyConfirmation", "boolean", "Require confirmation on risky operations")
            prop("overlayEnabled", "boolean", "Show floating emergency-stop pill in background")
            prop("overlayAutoHideRisky", "boolean", "Auto-hide floating pill on high-risk apps")
            prop("adbEnabled", "boolean", "Enable persistent LAN ADB port")
            prop("sshdEnabled", "boolean", "Enable persistent SSHD port")
            prop("agentPortEnabled", "boolean", "Enable persistent LAN MCP port")
            required("action")
        },
        spec("list_triggers", "List all scheduled & event-driven automation triggers.") {},
        spec("save_trigger", "Create or update an automation trigger (INTERVAL minutes, DAILY_TIME HH:mm, NOTIFICATION pkg|keyword, CHARGING_CONNECTED/DISCONNECTED, WIFI_CONNECTED).") {
            prop("name", "string", "Short trigger name")
            prop("type", "string", "INTERVAL | DAILY_TIME | NOTIFICATION | CHARGING_CONNECTED | CHARGING_DISCONNECTED | WIFI_CONNECTED")
            prop("condition", "string", "Condition payload (e.g. '30', '08:30', 'com.tencent.mm|验证码')")
            prop("actionType", "string", "RUN_SCRIPT | RUN_AGENT")
            prop("actionTarget", "string", "Saved script name or Agent prompt")
            required("name", "type", "actionType", "actionTarget")
        },
        spec("delete_trigger", "Delete an automation trigger by id.") {
            prop("id", "string", "Trigger ID")
            required("id")
        },
        spec("request_confirmation", "Pause and ask the user for explicit approval before a risky/irreversible action (payments, deletions, external messages).") {
            prop("title", "string", "Short approval title")
            prop("detail", "string", "Clear explanation of what will happen")
            required("title", "detail")
        }
    )

    suspend fun execute(name: String, argumentsJson: String): ToolExecutionResult {
        val args = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrDefault(buildJsonObject {})
        AgentLogger.i("ToolRegistry", "exec $name args=${argumentsJson.take(200)}")
        return try {
            when (name) {
                "screen_wake_up" -> {
                    val dismiss = args["dismissKeyguard"]?.jsonPrimitive?.booleanOrNull ?: true
                    val r = screenController.wakeUp(dismiss)
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "screen_sleep" -> {
                    val r = screenController.sleep()
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "screen_capture" -> {
                    val d = args["displayId"]?.jsonPrimitive?.intOrNull ?: 0
                    val r = screenController.capture(d)
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "vision_inspect_screen" -> {
                    val d = args["displayId"]?.jsonPrimitive?.intOrNull ?: 0
                    val (cap, b64) = screenController.captureVisionBase64(d)
                    ToolExecutionResult(
                        ok = cap.ok && !b64.isNullOrBlank(),
                        output = json.encodeToString(cap),
                        attachedImageBase64 = b64
                    )
                }
                "ui_dump_tree" -> {
                    val d = args["displayId"]?.jsonPrimitive?.intOrNull ?: 0
                    val maxNodes = (args["maxNodes"]?.jsonPrimitive?.intOrNull ?: 60).coerceIn(1, 200)
                    val nodes = uiTreeInspector.dumpTree(d).take(maxNodes)
                    val app = uiTreeInspector.currentApp()
                    val summary = buildJsonObject {
                        put("awake", screenController.isAwake())
                        put("currentApp", json.parseToJsonElement(json.encodeToString(app)))
                        put("totalReturned", nodes.size)
                        put("nodes", json.parseToJsonElement(json.encodeToString(nodes)))
                    }
                    ToolExecutionResult(true, summary.toString())
                }
                "ui_current_app" -> {
                    ToolExecutionResult(true, json.encodeToString(uiTreeInspector.currentApp()))
                }
                "human_tap" -> {
                    val x = args["x"]?.jsonPrimitive?.intOrNull ?: return ToolExecutionResult(false, "Missing x")
                    val y = args["y"]?.jsonPrimitive?.intOrNull ?: return ToolExecutionResult(false, "Missing y")
                    val d = args["displayId"]?.jsonPrimitive?.intOrNull ?: 0
                    val r = humanInputEngine.tap(x, y, displayId = d)
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "human_swipe" -> {
                    val x1 = args["x1"]?.jsonPrimitive?.intOrNull ?: return ToolExecutionResult(false, "Missing x1")
                    val y1 = args["y1"]?.jsonPrimitive?.intOrNull ?: return ToolExecutionResult(false, "Missing y1")
                    val x2 = args["x2"]?.jsonPrimitive?.intOrNull ?: return ToolExecutionResult(false, "Missing x2")
                    val y2 = args["y2"]?.jsonPrimitive?.intOrNull ?: return ToolExecutionResult(false, "Missing y2")
                    val dur = args["durationMs"]?.jsonPrimitive?.intOrNull ?: 360
                    val d = args["displayId"]?.jsonPrimitive?.intOrNull ?: 0
                    val r = humanInputEngine.swipe(x1, y1, x2, y2, dur, d)
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "human_type" -> {
                    val text = args["text"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing text")
                    val d = args["displayId"]?.jsonPrimitive?.intOrNull ?: 0
                    val r = humanInputEngine.typeText(text, d)
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "human_key" -> {
                    val kc = args["keycode"]?.jsonPrimitive?.intOrNull ?: return ToolExecutionResult(false, "Missing keycode")
                    val d = args["displayId"]?.jsonPrimitive?.intOrNull ?: 0
                    val r = humanInputEngine.keyEvent(kc, d)
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "app_launch" -> {
                    val pkg = args["packageName"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing packageName")
                    val d = args["displayId"]?.jsonPrimitive?.intOrNull ?: 0
                    val r = appLauncher.launch(pkg, d)
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "app_stop" -> {
                    val pkg = args["packageName"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing packageName")
                    val r = appLauncher.stop(pkg)
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "run_js" -> {
                    val code = args["code"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing code")
                    val a = args["argsJson"]?.jsonPrimitive?.contentOrNull ?: "{}"
                    val r = quickJsRuntime.eval(code, a, "inline")
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "run_script" -> {
                    val scriptName = args["name"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing name")
                    val a = args["argsJson"]?.jsonPrimitive?.contentOrNull ?: "{}"
                    val saved = experienceStore.getScript(scriptName)
                        ?: return ToolExecutionResult(false, "Script '$scriptName' not found")
                    val r = quickJsRuntime.eval(saved.code, a, saved.name)
                    experienceStore.recordScriptRun(saved.name, r.ok, r.durationMs)
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "save_script" -> {
                    val sName = args["name"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing name")
                    val desc = args["description"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing description")
                    val code = args["code"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing code")
                    val tags = args["tags"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val pkg = args["appPackage"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val mode = args["executionMode"]?.jsonPrimitive?.contentOrNull ?: "foreground"
                    val saved = experienceStore.saveScript(sName, code, desc, tags, pkg, mode)
                    ToolExecutionResult(true, json.encodeToString(saved.copy(code = "(saved ${saved.code.length} chars)")))
                }
                "get_script" -> {
                    val sName = args["name"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing name")
                    val saved = experienceStore.getScript(sName)
                        ?: return ToolExecutionResult(false, "Script '$sName' not found")
                    ToolExecutionResult(true, json.encodeToString(saved))
                }
                "list_scripts" -> {
                    ToolExecutionResult(true, json.encodeToString(experienceStore.listScripts(includeCode = false)))
                }
                "search_scripts" -> {
                    val q = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                    val matches = experienceStore.listScripts(includeCode = false).filter { s ->
                        q.isBlank() ||
                            s.name.contains(q, ignoreCase = true) ||
                            s.description.contains(q, ignoreCase = true) ||
                            s.tags.contains(q, ignoreCase = true) ||
                            s.appPackage.contains(q, ignoreCase = true)
                    }
                    ToolExecutionResult(true, json.encodeToString(matches))
                }
                "notifications_list" -> {
                    val pkg = args["packageName"]?.jsonPrimitive?.contentOrNull?.ifBlank { null }
                    val kw = args["keyword"]?.jsonPrimitive?.contentOrNull?.ifBlank { null }
                    val items = io.androidasaagent.app.device.NotificationInspector.listActive(pkg, kw)
                    ToolExecutionResult(true, json.encodeToString(items))
                }
                "clipboard_set" -> {
                    val txt = args["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val ok = ClipboardHelper.setText(context, txt)
                    ToolExecutionResult(ok, """{"ok":$ok,"length":${txt.length}}""")
                }
                "clipboard_get" -> {
                    val txt = ClipboardHelper.getText(context)
                    ToolExecutionResult(true, """{"ok":true,"text":${json.encodeToString(txt)}}""")
                }
                "read_skill" -> {
                    val skName = args["name"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing name")
                    val content = experienceStore.readSkill(skName)
                        ?: return ToolExecutionResult(false, "Skill '$skName' not found")
                    ToolExecutionResult(true, content)
                }
                "save_skill" -> {
                    val skName = args["name"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing name")
                    val desc = args["description"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing description")
                    val content = args["content"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing content")
                    val triggers = args["triggers"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val saved = experienceStore.saveSkill(skName, desc, content, triggers)
                    ToolExecutionResult(true, json.encodeToString(saved))
                }
                "memory_set" -> {
                    val k = args["key"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing key")
                    val v = args["value"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing value")
                    experienceStore.setMemory(k, v)
                    ToolExecutionResult(true, """{"ok":true,"key":${json.encodeToString(k)}}""")
                }
                "memory_get" -> {
                    val k = args["key"]?.jsonPrimitive?.contentOrNull
                    if (k.isNullOrBlank()) {
                        ToolExecutionResult(true, json.encodeToString(experienceStore.listMemory()))
                    } else {
                        val v = experienceStore.getMemory(k)
                        ToolExecutionResult(true, """{"key":${json.encodeToString(k)},"value":${json.encodeToString(v)}}""")
                    }
                }
                "shell_exec" -> {
                    val cmd = args["command"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing command")
                    val asRoot = args["asRoot"]?.jsonPrimitive?.booleanOrNull ?: true
                    if (safetyGuard.isDestructiveShell(cmd)) {
                        val approved = safetyGuard.requestConfirmation("高危 Root 命令确认", cmd)
                        if (!approved) return ToolExecutionResult(false, "User denied destructive shell command")
                    }
                    val r = RootShell.exec(cmd, asRoot = asRoot, timeoutMs = 30_000)
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "termux_exec" -> {
                    val cmd = args["command"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing command")
                    val r = RootShell.execTermux(cmd, timeoutMs = 60_000)
                    ToolExecutionResult(r.ok, json.encodeToString(r))
                }
                "ports_status" -> {
                    ToolExecutionResult(true, json.encodeToString(daemonManager.probeStatus()))
                }
                "app_settings" -> handleAppSettings(args)
                "list_triggers" -> {
                    ToolExecutionResult(true, json.encodeToString(triggerStore.listTriggers()))
                }
                "save_trigger" -> {
                    val tName = args["name"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing name")
                    val typeStr = args["type"]?.jsonPrimitive?.contentOrNull ?: "INTERVAL"
                    val cond = args["condition"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val actTypeStr = args["actionType"]?.jsonPrimitive?.contentOrNull ?: "RUN_SCRIPT"
                    val target = args["actionTarget"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing actionTarget")
                    val trig = AutomationTrigger(
                        name = tName,
                        type = runCatching { TriggerType.valueOf(typeStr.uppercase()) }.getOrDefault(TriggerType.INTERVAL),
                        condition = cond,
                        actionType = runCatching { TriggerActionType.valueOf(actTypeStr.uppercase()) }.getOrDefault(TriggerActionType.RUN_SCRIPT),
                        actionTarget = target
                    )
                    ToolExecutionResult(true, json.encodeToString(triggerStore.saveTrigger(trig)))
                }
                "delete_trigger" -> {
                    val id = args["id"]?.jsonPrimitive?.contentOrNull ?: return ToolExecutionResult(false, "Missing id")
                    ToolExecutionResult(true, """{"deleted":${triggerStore.deleteTrigger(id)}}""")
                }
                "request_confirmation" -> {
                    val title = args["title"]?.jsonPrimitive?.contentOrNull ?: "Confirm Action"
                    val detail = args["detail"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val approved = safetyGuard.requestConfirmation(title, detail)
                    ToolExecutionResult(true, """{"approved":$approved}""")
                }
                else -> {
                    if (name.startsWith("mcp_")) {
                        val (ok, out) = mcpClientManager.callExternalTool(name, argumentsJson)
                        ToolExecutionResult(ok, out)
                    } else {
                        ToolExecutionResult(false, "Unknown tool: $name")
                    }
                }
            }
        } catch (e: Exception) {
            AgentLogger.e("ToolRegistry", "Tool $name threw", e)
            ToolExecutionResult(false, "Exception in $name: ${e.message}")
        }
    }

    private suspend fun handleAppSettings(args: JsonObject): ToolExecutionResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: "get"
        return when (action) {
            "enable_accessibility" -> {
                val (ok, msg) = RootShell.enableAccessibilityService(
                    context.packageName,
                    AgentAccessibilityService::class.java.name
                )
                ToolExecutionResult(ok, """{"ok":$ok,"message":${json.encodeToString(msg)},"connected":${AgentAccessibilityService.instance != null}}""")
            }
            "enable_notification_listener" -> {
                val comp = "${context.packageName}/${io.androidasaagent.app.triggers.AgentNotificationListenerService::class.java.name}"
                val res = RootShell.exec("cmd notification allow_listener $comp", asRoot = true, timeoutMs = 4000)
                ToolExecutionResult(res.ok, """{"ok":${res.ok},"component":${json.encodeToString(comp)},"connected":${io.androidasaagent.app.triggers.AgentNotificationListenerService.isConnected}}""")
            }
            "grant_overlay" -> {
                val ok = overlayController?.grantOverlayViaRoot() ?: false
                ToolExecutionResult(ok, """{"ok":$ok,"overlayGranted":$ok}""")
            }
            "sync_watchdog" -> {
                val (ok, msg) = daemonManager.installAndSyncWatchdog()
                ToolExecutionResult(ok, """{"ok":$ok,"message":${json.encodeToString(msg)}}""")
            }
            "set" -> {
                val changed = mutableListOf<String>()
                args["activeProvider"]?.jsonPrimitive?.contentOrNull?.let { v ->
                    runCatching { LlmProvider.valueOf(v.uppercase()) }.getOrNull()?.let {
                        config.activeProvider = it; changed.add("activeProvider=${it.name}")
                    }
                }
                args["model"]?.jsonPrimitive?.contentOrNull?.let { v ->
                    config.setModel(config.activeProvider, v); config.touch(); changed.add("model=$v")
                }
                args["maxAgentIterations"]?.jsonPrimitive?.intOrNull?.let {
                    config.maxAgentIterations = it; changed.add("maxAgentIterations=${config.maxAgentIterations}")
                }
                args["toolTimeoutSec"]?.jsonPrimitive?.intOrNull?.let {
                    config.toolTimeoutSec = it; changed.add("toolTimeoutSec=${config.toolTimeoutSec}")
                }
                args["maxHistoryMessages"]?.jsonPrimitive?.intOrNull?.let {
                    config.maxHistoryMessages = it; changed.add("maxHistoryMessages=${config.maxHistoryMessages}")
                }
                args["toolOutputMaxChars"]?.jsonPrimitive?.intOrNull?.let {
                    config.toolOutputMaxChars = it; changed.add("toolOutputMaxChars=${config.toolOutputMaxChars}")
                }
                args["customSystemPrompt"]?.jsonPrimitive?.contentOrNull?.let {
                    config.customSystemPrompt = it; changed.add("customSystemPrompt(${it.length} chars)")
                }
                args["themeMode"]?.jsonPrimitive?.contentOrNull?.let { v ->
                    runCatching { ThemeMode.valueOf(v.uppercase()) }.getOrNull()?.let {
                        config.themeMode = it; changed.add("themeMode=${it.name}")
                    }
                }
                args["accentTheme"]?.jsonPrimitive?.contentOrNull?.let { v ->
                    runCatching { AccentTheme.valueOf(v.uppercase()) }.getOrNull()?.let {
                        config.accentTheme = it; changed.add("accentTheme=${it.name}")
                    }
                }
                args["appLanguage"]?.jsonPrimitive?.contentOrNull?.let { v ->
                    runCatching { AppLanguage.valueOf(v.uppercase()) }.getOrNull()?.let {
                        config.appLanguage = it; changed.add("appLanguage=${it.name}")
                    }
                }
                args["proxyMode"]?.jsonPrimitive?.contentOrNull?.let { v ->
                    runCatching { ProxyMode.valueOf(v.uppercase()) }.getOrNull()?.let {
                        config.proxyMode = it; config.touch(); changed.add("proxyMode=${it.name}")
                    }
                }
                args["manualProxyHost"]?.jsonPrimitive?.contentOrNull?.let {
                    config.manualProxyHost = it; config.touch(); changed.add("manualProxyHost=$it")
                }
                args["manualProxyPort"]?.jsonPrimitive?.intOrNull?.let {
                    config.manualProxyPort = it; config.touch(); changed.add("manualProxyPort=$it")
                }
                args["autoWakeScreen"]?.jsonPrimitive?.booleanOrNull?.let {
                    config.autoWakeScreen = it; config.touch(); changed.add("autoWakeScreen=$it")
                }
                args["requireRiskyConfirmation"]?.jsonPrimitive?.booleanOrNull?.let {
                    config.requireRiskyConfirmation = it; config.touch(); changed.add("requireRiskyConfirmation=$it")
                }
                args["overlayEnabled"]?.jsonPrimitive?.booleanOrNull?.let {
                    config.overlayEnabled = it; config.touch(); changed.add("overlayEnabled=$it")
                }
                args["overlayAutoHideRisky"]?.jsonPrimitive?.booleanOrNull?.let {
                    config.overlayAutoHideRisky = it; config.touch(); changed.add("overlayAutoHideRisky=$it")
                }
                args["adbEnabled"]?.jsonPrimitive?.booleanOrNull?.let {
                    config.adbEnabled = it; config.touch(); changed.add("adbEnabled=$it")
                }
                args["sshdEnabled"]?.jsonPrimitive?.booleanOrNull?.let {
                    config.sshdEnabled = it; config.touch(); changed.add("sshdEnabled=$it")
                }
                args["agentPortEnabled"]?.jsonPrimitive?.booleanOrNull?.let {
                    config.agentPortEnabled = it; config.touch(); changed.add("agentPortEnabled=$it")
                }
                ToolExecutionResult(true, buildJsonObject {
                    put("ok", true)
                    put("updated", changed.joinToString(", "))
                    put("snapshot", snapshotSettings())
                }.toString())
            }
            else -> ToolExecutionResult(true, snapshotSettings().toString())
        }
    }

    private fun snapshotSettings(): JsonObject = buildJsonObject {
        put("activeProvider", config.activeProvider.name)
        put("model", config.getModel(config.activeProvider))
        put("maxAgentIterations", config.maxAgentIterations)
        put("toolTimeoutSec", config.toolTimeoutSec)
        put("maxHistoryMessages", config.maxHistoryMessages)
        put("toolOutputMaxChars", config.toolOutputMaxChars)
        put("customSystemPrompt", config.customSystemPrompt)
        put("themeMode", config.themeMode.name)
        put("accentTheme", config.accentTheme.name)
        put("appLanguage", config.appLanguage.name)
        put("proxyMode", config.proxyMode.name)
        put("autoWakeScreen", config.autoWakeScreen)
        put("requireRiskyConfirmation", config.requireRiskyConfirmation)
        put("overlayEnabled", config.overlayEnabled)
        put("overlayAutoHideRisky", config.overlayAutoHideRisky)
        put("overlayGranted", overlayController?.canDrawOverlays() ?: false)
        put("accessibilityConnected", AgentAccessibilityService.instance != null)
        put("notificationListenerConnected", io.androidasaagent.app.triggers.AgentNotificationListenerService.isConnected)
        put("adbEnabled", config.adbEnabled)
        put("sshdEnabled", config.sshdEnabled)
        put("agentPortEnabled", config.agentPortEnabled)
    }

    private class SchemaBuilder {
        private val properties = linkedMapOf<String, JsonObject>()
        private val req = mutableListOf<String>()

        fun prop(name: String, type: String, description: String) {
            properties[name] = buildJsonObject {
                put("type", type)
                put("description", description)
            }
        }

        fun required(vararg names: String) {
            req.addAll(names)
        }

        fun build(): JsonObject = buildJsonObject {
            put("type", "object")
            put("properties", JsonObject(properties))
            if (req.isNotEmpty()) {
                put("required", buildJsonArray { req.forEach { add(JsonPrimitive(it)) } })
            }
        }
    }

    private fun spec(name: String, description: String, block: SchemaBuilder.() -> Unit): ToolSpec {
        val sb = SchemaBuilder().apply(block)
        return ToolSpec(name = name, description = description, parametersSchema = sb.build())
    }
}
