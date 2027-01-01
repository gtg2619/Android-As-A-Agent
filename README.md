# Android-As-A-Agent

**Android-As-A-Agent** is a high-privilege, self-evolving on-device Android AI Agent designed for rooted devices (Magisk + Termux). It combines a native Kotlin control core, an embedded QuickJS experience scripting runtime (`utils.*`), human-like 60Hz hardware `evdev` input, on-demand RAII background Virtual Displays, event-driven triggers, and three persistent daemonized network ports (**ADB**, **MCP Server**, and **SSHD**).

> **Current Release**: `v0.1.0` · **Target**: Android 10–15 (`arm64-v8a`, Magisk Root, optional Termux bridge)

---

## Key Capabilities

- **Agent Desktop UI (Jetpack Compose)**
  - Wakeable navigation drawer with recency-sorted sessions (`last_active_at DESC`) and paginated "Show more" history.
  - Expandable Antigravity-style thought/tool execution trace, Markdown rendering, local-timezone timestamps, 4 themes × 4 accent palettes, and Chinese/English i18n.
  - Floating emergency-stop pill overlay with auto-hide on sensitive/high-risk apps.
- **Multi-Provider LLM & Proxy Auto-Detection**
  - Supports **Gemini**, **OpenAI (GPT)**, and **DeepSeek** with Keystore AES-256-GCM encrypted API keys.
  - Automatically detects local Android proxy ports (e.g., `127.0.0.1:7890`).
  - Configurable execution parameters (`maxAgentIterations`, `toolTimeoutSec`, `maxHistoryMessages`, `toolOutputMaxChars`, custom system prompt) editable via UI or the `app_settings` tool.
- **Tiered Execution Modes (Speed + Safety)**
  - **`cli_background`** (`<500ms`): Zero-UI Root/Termux shell & active notification inspection (`utils.notify.list`, `<40ms`).
  - **`api_background`**: Proxy-aware REST API queries with zero UI overhead.
  - **`virtual_on_demand`**: On-demand RAII Virtual Displays (`VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL`) with Android 11+ multi-display Accessibility (`windowsOnAllDisplays`, `<10ms`) — created on demand and destroyed immediately on exit.
  - **`foreground`**: Real Display 0 with 60Hz zero-fork binary `/dev/input/eventX` Bezier touch for high-risk IM/social apps and `FLAG_SECURE` apps, plus active screen wake-up (`utils.screen.wakeUp()`).
- **Self-Evolving Experience Library**
  - Persistent versioned JavaScript scripts (`ExperienceStore`) backed by `quickjs-kt` and a rich `utils.*` standard library (`utils.flow`, `utils.display`, `utils.human`, `utils.ui`, `utils.notify`, `utils.clipboard`, `utils.net`, `utils.shell`).
  - Built-in minimal generic templates (`wake_and_inspect`, `human_scroll_read`, `virtual_bg_template`) and progressive `SKILL.md` playbooks; app-specific scripts are authored and evolved dynamically on-device at runtime.
- **Three Persistent Ports (Magisk `service.d` Watchdog)**
  - **ADB TCP** (`LAN:5555`) — LAN-only via `iptables` `AAA_LAN_GUARD` chain.
  - **Agent MCP Server** (`LAN:18765`) — MCP `2025-03-26` Streamable HTTP (`/mcp`), SSE (`/mcp/sse`), and REST APIs protected by Bearer Token + `AAA_LAN_GUARD`.
  - **SSHD** (`0.0.0.0:2222`) — OpenSSH via Termux bridge, strict public-key authentication only (`PasswordAuthentication no`).
  - Zero `/system` or Zygisk modifications — all daemon scripts live cleanly under `/data/adb/`.
- **Event-Driven & Scheduled Triggers**
  - Real-time `NotificationListenerService` triggers supporting multi-alias matching, Unicode NFKC nickname normalization, rich metadata scanning, and automatic clipboard copy-back (`[COPY_RESULT]`).
  - Interval, daily time (`HH:mm`), charging, and Wi-Fi triggers.

---

## Architecture Overview

```mermaid
flowchart TB
    User["User / External MCP Client / SSH"] --> UI["Jetpack Compose Desktop UI"]
    User --> MCP["McpServer (:18765 LAN, Bearer)"]
    User --> SSHD["Termux OpenSSH (:2222 Pubkey)"]
    User --> ADB["ADB TCP (:5555 LAN)"]

    UI --> Orch["AgentOrchestrator (Gemini / OpenAI / DeepSeek)"]
    MCP --> Reg["ToolRegistry (Built-in + External MCP Clients)"]
    Orch --> Reg
    Trig["TriggerEngine (Notification / Schedule / System)"] --> Orch
    Trig --> QJS

    Reg --> QJS["QuickJsRuntime (utils.* + RAII VirtualDisplay)"]
    Reg --> Dev["Device Layer (Accessibility / 60Hz evdev / Screen / Notify / Clipboard)"]
    QJS --> Dev
    Dev --> Root["RootShell (Magisk su -t 0 + Termux Bridge)"]
    WD["Magisk service.d Watchdog"] -.-> MCP
    WD -.-> SSHD
    WD -.-> ADB
```

---

## Quick Start

### Prerequisites
- Android 10+ (`arm64-v8a`) device with **Magisk Root**
- Optional (recommended): **Termux** installed for OpenSSH (`sshd`) and Linux CLI tools
- Host build tools: **JDK 17**, **Android SDK 35**, **Gradle 8.10+**

### 1. Build & Run Unit Tests
```bash
./gradlew testDebugUnitTest assembleDebug
```

### 2. Install on Device
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
# Or via root pm install on ROMs restricting USB install:
adb push app/build/outputs/apk/debug/app-debug.apk /data/local/tmp/aaa.apk
adb shell "su -t 0 -c 'pm install -r /data/local/tmp/aaa.apk && rm -f /data/local/tmp/aaa.apk'"
```

### 3. First-Time Device Setup
1. Open **Android-As-A-Agent** and grant Magisk Root permission.
2. Enable Accessibility Service & Notification Listener (from Settings/Triggers or via ADB root):
   ```bash
   adb shell "su -t 0 -c '
     settings put secure enabled_accessibility_services io.androidasaagent.app/io.androidasaagent.app.device.AgentAccessibilityService
     settings put secure accessibility_enabled 1
     cmd notification allow_listener io.androidasaagent.app/io.androidasaagent.app.triggers.AgentNotificationListenerService
   '"
   ```
3. Configure an LLM provider (**Gemini / OpenAI / DeepSeek**) in **Settings**.
4. Open **Ports** to sync the `service.d` Watchdog, add your SSH public key, and copy your MCP Bearer Token.

### 4. Verify Scripts Directly via MCP
```bash
adb forward tcp:18765 tcp:18765
AAA_MCP_TOKEN="<your_mcp_token>" python3 scripts/verify_scripts_mcp.py
```

---

## Repository Structure

```text
android_agent/
├── app/
│   ├── build.gradle.kts                 # App module config (v0.1.0, Compose, Ktor, QuickJS)
│   ├── proguard-rules.pro               # Release shrinking keep rules
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/
│       │   │   ├── daemon/              # Magisk service.d & watchdog.sh scripts
│       │   │   └── js/utils_bootstrap.js# QuickJS utils.* standard library
│       │   └── java/io/androidasaagent/app/
│       │       ├── agent/               # AgentOrchestrator, LlmClient, ToolRegistry, SafetyGuard
│       │       ├── core/                # AppConfig (Keystore), ProxyDetector, RootShell, Logging
│       │       ├── daemon/              # DaemonManager (ADB/SSHD/MCP watchdog & SSH keys)
│       │       ├── device/              # Accessibility, HumanInputEngine, VirtualDisplay, Notify, Clipboard
│       │       ├── experience/          # ExperienceStore, SessionStore
│       │       ├── mcp/                 # External MCP Client manager
│       │       ├── scripting/           # QuickJsRuntime (RAII virtual display cleanup)
│       │       ├── server/              # McpServer (Ktor CIO), EngineForegroundService, BootReceiver
│       │       ├── triggers/            # TriggerEngine, TriggerStore, AgentNotificationListenerService
│       │       └── ui/                  # Compose Desktop UI, Themes, i18n, Floating Overlay
│       └── test/                        # JVM unit tests (Trigger, Notification, Safety, Catalog)
├── docs/
│   ├── ARCHITECTURE.md                  # Deep-dive system & runtime architecture
│   ├── SCRIPTING_GUIDE.md               # QuickJS utils.* API reference & authoring guide
│   ├── MCP_AND_PORTS.md                 # MCP 2025-03-26 protocol, tools, ports & firewall
│   └── TRIGGERS_AND_AUTOMATION.md       # Notification & schedule trigger guide
├── scripts/
│   └── verify_scripts_mcp.py            # Host-side MCP script verification harness
├── CHANGELOG.md
└── LICENSE
```

---

## Documentation

- [Architecture Guide](docs/ARCHITECTURE.md)
- [QuickJS Scripting & `utils.*` Reference](docs/SCRIPTING_GUIDE.md)
- [MCP Protocol & Persistent Ports](docs/MCP_AND_PORTS.md)
- [Triggers & Automation](docs/TRIGGERS_AND_AUTOMATION.md)
- [Changelog](CHANGELOG.md)

## License

Released under the [MIT License](LICENSE).
