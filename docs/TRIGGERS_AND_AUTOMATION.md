# Triggers & Automation

Android-As-A-Agent includes an always-on `TriggerEngine` backed by SQLite (`TriggerStore`) and `AgentNotificationListenerService`.

## Supported Trigger Types

| Type | `condition` Format | Example |
|---|---|---|
| `NOTIFICATION` | `<package>\|<alias1,alias2,...>` (either side optional) | `com.tencent.mobileqq\|123456789,Alice` |
| `INTERVAL` | Minutes (`>= 1`) | `30` |
| `DAILY_TIME` | Local 24-hour `HH:mm` | `08:30` |
| `CHARGING_CONNECTED` | _(empty)_ | `""` |
| `CHARGING_DISCONNECTED` | _(empty)_ | `""` |
| `WIFI_CONNECTED` | _(empty)_ | `""` |

## Notification Trigger Details

1. **Prerequisites**:
   - Target app has Android notification permission (`POST_NOTIFICATIONS`) and in-app message preview enabled.
   - `AgentNotificationListenerService` is enabled in Android Notification Access (or via `app_settings(action="enable_notification_listener")`).
2. **Metadata & Unicode NFKC Matching**:
   - `AgentNotificationListenerService` captures `title`, `text`, `bigText`, `subText`, `conversationTitle`, `shortcutId`, `tag`, `key`, and scalar notification extras.
   - `TriggerEngine.matchesNotification` normalizes both the notification payload and comma-separated aliases using **Unicode NFKC**, ensuring stylized/italic nicknames match plain ASCII aliases as well as raw user IDs.
3. **Deduplication**:
   - Identical `(triggerId, title, text)` notifications are deduplicated within 8 seconds; distinct messages from the same sender can fire again after 2 seconds.
4. **Automatic Clipboard Copy (`[COPY_RESULT]`)**:
   - Include `[COPY_RESULT]` in `actionTarget` (or instruct the trigger to copy results) and `TriggerEngine` will automatically write the final script/Agent output to the Android system clipboard via `ClipboardHelper` and persist it in memory under `trigger_last_output_<triggerId>`.

### Example: Creating a Notification Trigger via MCP

```json
{
  "name": "save_trigger",
  "arguments": {
    "name": "VIP Message Handler",
    "type": "NOTIFICATION",
    "condition": "com.tencent.mobileqq|123456789,Alice",
    "actionType": "RUN_AGENT",
    "actionTarget": "[COPY_RESULT] Process the incoming message (read-only, do not send replies), copy the final summary to clipboard via clipboard_set, and return it."
  }
}
```
