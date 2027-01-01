# System Architecture

Android-As-A-Agent is structured as a modular, single-APK Kotlin Android application with an embedded QuickJS scripting engine and an external Magisk `service.d` watchdog.

## Package Layout (`io.androidasaagent.app`)

| Package | Responsibility |
|---|---|
| `core` | `AppConfig` (Android Keystore AES-256-GCM secret storage), `ProxyDetector` (system & local proxy port auto-discovery), `RootShell` (`su -t 0` global mount namespace + Termux UID/GID bridge), `Logging`. |
| `device` | `AgentAccessibilityService` (Android 11+ multi-display tree dump, `ACTION_SET_TEXT`, `ACTION_IME_ENTER`), `UiTreeInspector`, `HumanInputEngine` (60Hz zero-fork binary `/dev/input/eventX` Bezier gestures), `VirtualDisplayManager` (RAII displays with `DESTROY_CONTENT_ON_REMOVAL`), `ScreenController`, `AppLauncher`, `NotificationInspector`, `ClipboardHelper`. |
| `scripting` | `QuickJsRuntime` bridging `assets/js/utils_bootstrap.js` to Kotlin native device primitives with guaranteed RAII virtual display cleanup on return or exception. |
| `experience` | `ExperienceStore` (SQLite + file-backed versioned JS scripts, `SKILL.md` playbooks, KV/episodic memory), `SessionStore` (multi-session chat persistence). |
| `agent` | `AgentOrchestrator` (sliding-window tool-calling loop), `LlmClient` (Gemini, OpenAI, DeepSeek), `ToolRegistry` (built-in tools + external MCP federation), `SystemPromptBuilder`, `SafetyGuard`. |
| `server` | `McpServer` (Ktor CIO Streamable HTTP `/mcp`, SSE `/mcp/sse`, REST `/api/*`), `EngineForegroundService`, `BootReceiver`. |
| `daemon` | `DaemonManager` managing `/data/adb/service.d/99-android-as-a-agent.sh`, `/data/adb/android_agent/watchdog.sh`, SSH `authorized_keys`, and Termux OpenSSH bootstrap. |
| `triggers` | `AgentNotificationListenerService`, `TriggerEngine` (NFKC multi-alias notification matching, schedule/power/Wi-Fi triggers, `[COPY_RESULT]` clipboard copy), `TriggerStore`. |
| `mcp` | `McpClientManager` connecting to external Streamable HTTP / SSE MCP servers and exposing their tools as `mcp_<server>_<tool>`. |
| `ui` | Jetpack Compose Desktop UI (`MainActivity`, `MainViewModel`, `ChatScreen`, `PortsScreen`, `ScriptsScreen`, `TriggersScreen`, `McpClientsScreen`, `SettingsScreen`), `MarkdownText`, `FloatingOverlayController`, `Theme`, `Strings`. |

## Key Design Decisions

### 1. Tiered Execution Modes
- **Zero-UI (`cli_background` / `api_background`)**: Preferred whenever notifications (`dumpsys notification --noredact`), local Root/Termux commands, or public APIs suffice (`40ms–1.5s`, zero screen disruption).
- **On-Demand Virtual Display (`virtual_on_demand`)**: Created via `DisplayManager.createVirtualDisplay` with `VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL (1 << 8)` so releasing the display never reparents background activities onto Display 0. Paired with `AccessibilityService.windowsOnAllDisplays`, UI nodes on the virtual display are read in `<10ms` without ever invoking `uiautomator dump`.
- **Foreground Real Screen (`foreground`)**: Reserved for high-risk IM/social apps (anti-bot/risk-control sensitive) and `FLAG_SECURE` apps. Uses zero-fork binary `struct input_event` streaming to `/dev/input/eventX` at ~60Hz with Gaussian tap jitter and curved Bezier swipes.

### 2. Root Namespace & Termux Bridging
- Magisk `su` invoked from an app process runs in an isolated mount namespace by default. `RootShell` executes via `su -t 0 -c` (global mount namespace) so `/data/data/com.termux` is consistently visible.
- Termux commands switch to Termux's UID while preserving Android network groups (`-G 3003 -G 3004 -G 9997` for `AID_INET` / `AID_NET_RAW` / `AID_EVERYBODY`).

### 3. Systemless Daemon Persistence
- Persistence uses only `/data/adb/service.d/` and `/data/adb/android_agent/` without modifying `/system`, `/vendor`, or injecting Zygisk modules.
