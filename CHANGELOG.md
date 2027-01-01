# Changelog

All notable changes to **Android-As-A-Agent** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.1.0] - 2027-01-01

### Added
- **Core Agent Runtime**:
  - Multi-provider LLM client supporting **Gemini**, **OpenAI (GPT)**, and **DeepSeek** with Keystore AES-256-GCM secret storage and automatic local proxy detection.
  - Configurable execution parameters (`maxAgentIterations`, `toolTimeoutSec`, `maxHistoryMessages`, `toolOutputMaxChars`, `customSystemPrompt`) and self-configuration tool `app_settings`.
  - Multimodal screen inspection (`vision_inspect_screen`), `SafetyGuard` confirmation flow for high-risk shell/UI actions, and floating emergency-stop pill overlay.
- **QuickJS Experience Engine**:
  - Embedded `quickjs-kt` runtime exposing `utils.screen`, `utils.display` (RAII `withVirtual`), `utils.human`, `utils.ui`, `utils.app`, `utils.notify`, `utils.clipboard`, `utils.shell`, `utils.net` (256KB proxy-aware fetch), `utils.memory`, `utils.guard`, and `utils.flow`.
  - Versioned persistent JS script store (`ExperienceStore`) with minimal generic starter templates (`wake_and_inspect`, `human_scroll_read`, `virtual_bg_template`), progressive `SKILL.md` playbooks, and KV/episodic memory.
- **Device Automation & Multi-Display Efficiency**:
  - Android 11+ multi-display `AgentAccessibilityService` (`windowsOnAllDisplays`) with sub-10ms UI dumps, cross-display `ACTION_SET_TEXT`, and `ACTION_IME_ENTER`.
  - 60Hz zero-fork binary `/dev/input/eventX` Bezier touch engine (`HumanInputEngine`) on Display 0 and targeted `input -d` controls on Virtual Displays.
  - In-memory launcher resolution (`AppLauncher`), adaptive `utils.flow.waitAppReady` polling, zero-delta scroll early exit, and zero-UI `<40ms` `NotificationInspector`.
- **Three Persistent Ports & Watchdog**:
  - Ktor CIO **MCP Server** (`:18765`, Streamable HTTP `/mcp`, SSE `/mcp/sse`, REST `/api/*`, Bearer auth) + external **MCP Client** federation.
  - Persistent **ADB TCP** (`:5555`) and Termux **OpenSSH** (`:2222`, pubkey-only) managed by Magisk `/data/adb/service.d/99-android-as-a-agent.sh` + `watchdog.sh` with `iptables` `AAA_LAN_GUARD` LAN isolation.
- **Event-Driven & Scheduled Triggers**:
  - `AgentNotificationListenerService` + `TriggerEngine` supporting `NOTIFICATION` (multi-alias comma matching, Unicode NFKC normalization, metadata inspection, `[COPY_RESULT]` auto-clipboard copy), `INTERVAL`, `DAILY_TIME`, charging, and Wi-Fi triggers.
- **Agent Desktop UI**:
  - Wakeable navigation drawer with recency-sorted sessions and "Show more" pagination, expandable execution trace, Markdown rendering, local-timezone timestamps, 4 themes × 4 accents, and ZH/EN localization.
- **Testing & Documentation**:
  - JVM unit test suite (`TriggerMatcherTest`, `NotificationInspectorTest`, `SafetyGuardTest`), host-side dynamic MCP script verification harness (`scripts/verify_scripts_mcp.py`), and full `docs/` documentation set.
