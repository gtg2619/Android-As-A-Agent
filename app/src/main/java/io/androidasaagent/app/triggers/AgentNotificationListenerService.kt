package io.androidasaagent.app.triggers

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import io.androidasaagent.app.AgentApplication
import io.androidasaagent.app.core.AgentLogger

class AgentNotificationListenerService : NotificationListenerService() {
    companion object {
        private const val TAG = "NotificationListener"
        @Volatile
        var isConnected: Boolean = false
            private set
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        AgentLogger.i(TAG, "NotificationListener connected")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
        AgentLogger.w(TAG, "NotificationListener disconnected")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val notif = sbn.notification ?: return
        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val plainText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val text = bigText.ifBlank { plainText }
        if (title.isBlank() && text.isBlank()) return

        // Gather rich metadata (shortcutId, tag, key, subText, conversationTitle, UIN/sender extras)
        // so triggers can match either a sender ID (e.g., QQ number) or display nickname.
        val metaParts = mutableListOf<String>()
        sbn.tag?.takeIf { it.isNotBlank() }?.let { metaParts.add("tag=$it") }
        sbn.key?.takeIf { it.isNotBlank() }?.let { metaParts.add("key=$it") }
        notif.shortcutId?.takeIf { it.isNotBlank() }?.let { metaParts.add("shortcut=$it") }
        extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.takeIf { it.isNotBlank() }?.let { metaParts.add("sub=$it") }
        extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.takeIf { it.isNotBlank() }?.let { metaParts.add("conv=$it") }
        runCatching {
            for (k in extras.keySet()) {
                if (k == Notification.EXTRA_TITLE || k == Notification.EXTRA_TEXT || k == Notification.EXTRA_BIG_TEXT) continue
                @Suppress("DEPRECATION")
                val v = extras.get(k)
                if (v is CharSequence || v is Number) {
                    val s = v.toString()
                    if (s.isNotBlank() && s.length <= 160) metaParts.add("$k=$s")
                }
            }
        }
        val app = application as? AgentApplication ?: return
        app.triggerEngine.onNotificationPosted(
            pkg = sbn.packageName.orEmpty(),
            title = title,
            text = text,
            metadata = metaParts.joinToString(" | ").take(1200)
        )
    }
}
