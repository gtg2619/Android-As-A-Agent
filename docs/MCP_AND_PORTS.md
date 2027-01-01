# MCP Protocol & Persistent Ports

Android-As-A-Agent exposes three persistent ports kept alive by `/data/adb/service.d/99-android-as-a-agent.sh` and `/data/adb/android_agent/watchdog.sh`.

## Port Matrix & Network Security

| Service | Port | Bind / Scope | Authentication | Firewall Guard |
|---|---:|---|---|---|
| **Agent MCP** | `18765` | LAN (`0.0.0.0` + `iptables`) | `Authorization: Bearer <token>` | `AAA_LAN_GUARD` (Loopback / RFC1918 / CGNAT only) |
| **ADB TCP** | `5555` | LAN (`0.0.0.0` + `iptables`) | ADB RSA key | `AAA_LAN_GUARD` (Loopback / RFC1918 / CGNAT only) |
| **SSHD** | `2222` | `0.0.0.0` (Termux OpenSSH) | **Public-key only** (`PasswordAuthentication no`) | Publicly reachable if forwarded |

## MCP Endpoints (`2025-03-26`)

- `POST /mcp` — Streamable HTTP JSON-RPC 2.0 (`initialize`, `ping`, `tools/list`, `tools/call`, `resources/list`, `resources/read`)
- `GET /mcp/sse` + `POST /mcp/messages?sessionId=<id>` — Legacy SSE MCP transport
- `GET /health` — Unauthenticated liveness check
- `GET /api/ports` — Live daemon/port/firewall probe (Bearer auth)
- `GET /api/scripts` — Saved scripts metadata list (Bearer auth)
- `POST /api/chat` — Conversational Agent invocation over LAN (Bearer auth)

### Example: Calling a Script Directly via MCP

```bash
adb forward tcp:18765 tcp:18765

curl -s http://127.0.0.1:18765/mcp \
  -H "Authorization: Bearer $AAA_MCP_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "jsonrpc": "2.0",
    "id": 1,
    "method": "tools/call",
    "params": {
      "name": "run_script",
      "arguments": {
        "name": "wake_and_inspect",
        "argsJson": "{}"
      }
    }
  }'
```

## Built-in Tool Groups
- **Screen & UI**: `screen_wake_up`, `screen_sleep`, `screen_capture`, `vision_inspect_screen`, `ui_dump_tree`, `ui_current_app`
- **Human Input & Apps**: `human_tap`, `human_swipe`, `human_type`, `human_key`, `app_launch`, `app_stop`
- **Scripting & Experience**: `run_js`, `run_script`, `save_script`, `get_script`, `list_scripts`, `search_scripts`, `read_skill`, `save_skill`, `memory_get`, `memory_set`
- **Notifications & Clipboard**: `notifications_list`, `clipboard_get`, `clipboard_set`
- **System & Configuration**: `shell_exec`, `termux_exec`, `ports_status`, `app_settings`, `request_confirmation`
- **Automation Triggers**: `list_triggers`, `save_trigger`, `delete_trigger`
- **External MCP Clients**: Dynamically federated as `mcp_<server>_<tool>`
