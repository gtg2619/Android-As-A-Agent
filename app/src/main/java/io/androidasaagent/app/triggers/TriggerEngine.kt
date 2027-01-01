package io.androidasaagent.app.triggers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import io.androidasaagent.app.agent.AgentOrchestrator
import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.device.ClipboardHelper
import io.androidasaagent.app.experience.ExperienceStore
import io.androidasaagent.app.scripting.QuickJsRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class TriggerEngine(
    private val context: Context,
    private val triggerStore: TriggerStore,
    private val experienceStore: ExperienceStore,
    private val quickJsRuntime: QuickJsRuntime,
    private val orchestrator: AgentOrchestrator
) {
    companion object {
        private const val TAG = "TriggerEngine"

        /**
         * Pure notification condition matcher supporting `package|alias1,alias2,...`
         * with Unicode NFKC normalization so styled nicknames match plain ASCII aliases.
         */
        fun matchesNotification(
            condition: String,
            pkg: String,
            title: String,
            text: String,
            metadata: String = ""
        ): Boolean {
            val parts = condition.split("|", limit = 2)
            val targetPkg = parts.getOrNull(0)?.trim().orEmpty()
            val keywordExpr = parts.getOrNull(1)?.trim().orEmpty()
            val pkgOk = targetPkg.isEmpty() || pkg.equals(targetPkg, ignoreCase = true)
            if (!pkgOk) return false

            val keywords = keywordExpr.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (keywords.isEmpty()) return true

            val fullRaw = "$title $text $metadata"
            val fullNorm = Normalizer.normalize(fullRaw, Normalizer.Form.NFKC)
            return keywords.any { kw ->
                val kwNorm = Normalizer.normalize(kw, Normalizer.Form.NFKC)
                fullRaw.contains(kw, ignoreCase = true) || fullNorm.contains(kwNorm, ignoreCase = true)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tickJob: Job? = null
    private var receiverRegistered = false
    private val hhmm = SimpleDateFormat("HH:mm", Locale.US)
    private val recentNotifDedup = ConcurrentHashMap<String, Long>()

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_POWER_CONNECTED -> onEvent(TriggerType.CHARGING_CONNECTED, "charging_connected")
                Intent.ACTION_POWER_DISCONNECTED -> onEvent(TriggerType.CHARGING_DISCONNECTED, "charging_disconnected")
                @Suppress("DEPRECATION")
                ConnectivityManager.CONNECTIVITY_ACTION -> {
                    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
                    if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                        onEvent(TriggerType.WIFI_CONNECTED, "wifi_connected")
                    }
                }
            }
        }
    }

    fun start() {
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                @Suppress("DEPRECATION")
                addAction(ConnectivityManager.CONNECTIVITY_ACTION)
            }
            context.registerReceiver(systemReceiver, filter)
            receiverRegistered = true
        }
        if (tickJob?.isActive != true) {
            tickJob = scope.launch {
                while (isActive) {
                    evaluateScheduledTriggers()
                    delay(30_000L)
                }
            }
        }
        AgentLogger.i(TAG, "TriggerEngine started")
    }

    fun stop() {
        tickJob?.cancel()
        tickJob = null
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(systemReceiver) }
            receiverRegistered = false
        }
    }

    fun onNotificationPosted(pkg: String, title: String, text: String, metadata: String = "") {
        if (pkg == context.packageName) return
        val now = System.currentTimeMillis()
        val triggers = triggerStore.listTriggers().filter { it.enabled && it.type == TriggerType.NOTIFICATION }
        for (t in triggers) {
            if (!matchesNotification(t.condition, pkg, title, text, metadata)) continue

            // Smart dedup: skip identical (trigger, title, text) within 8s, allow new distinct messages after 2s
            val dedupKey = "${t.id}|$title|$text"
            val lastSame = recentNotifDedup[dedupKey] ?: 0L
            if (now - lastSame < 8_000L) continue
            if (now - t.lastTriggeredAt < 2_000L) continue
            recentNotifDedup[dedupKey] = now

            fireTrigger(
                t,
                """{"pkg":${quote(pkg)},"title":${quote(title)},"text":${quote(text)},"metadata":${quote(metadata.take(400))}}"""
            )
        }
    }

    fun testFire(triggerId: String) {
        val t = triggerStore.listTriggers().firstOrNull { it.id == triggerId } ?: return
        fireTrigger(t, """{"manualTest":true}""")
    }

    private fun onEvent(type: TriggerType, eventPayload: String) {
        val now = System.currentTimeMillis()
        triggerStore.listTriggers()
            .filter { it.enabled && it.type == type && now - it.lastTriggeredAt > 20_000L }
            .forEach { fireTrigger(it, """{"event":"$eventPayload"}""") }
    }

    private fun evaluateScheduledTriggers() {
        val now = System.currentTimeMillis()
        val nowHm = hhmm.format(Date(now))
        for (t in triggerStore.listTriggers().filter { it.enabled }) {
            when (t.type) {
                TriggerType.INTERVAL -> {
                    val mins = t.condition.trim().toLongOrNull()?.coerceAtLeast(1L) ?: continue
                    if (now - t.lastTriggeredAt >= mins * 60_000L) {
                        fireTrigger(t, """{"trigger":"interval","minutes":$mins}""")
                    }
                }
                TriggerType.DAILY_TIME -> {
                    if (t.condition.trim() == nowHm && now - t.lastTriggeredAt > 90_000L) {
                        fireTrigger(t, """{"trigger":"daily_time","time":"$nowHm"}""")
                    }
                }
                else -> Unit
            }
        }
    }

    private fun fireTrigger(t: AutomationTrigger, contextJson: String) {
        AgentLogger.i(TAG, "Firing trigger '${t.name}' (${t.type} -> ${t.actionType}:${t.actionTarget})")
        scope.launch {
            val shouldCopyResult = t.actionTarget.contains("[COPY_RESULT]", ignoreCase = true) ||
                t.actionTarget.contains("拷贝") || t.actionTarget.contains("复制")
            var fullOutput = ""
            val summary = try {
                when (t.actionType) {
                    TriggerActionType.RUN_SCRIPT -> {
                        val saved = experienceStore.getScript(t.actionTarget)
                        if (saved == null) {
                            "Script not found: ${t.actionTarget}"
                        } else {
                            val r = quickJsRuntime.eval(saved.code, contextJson, saved.name)
                            experienceStore.recordScriptRun(saved.name, r.ok, r.durationMs)
                            fullOutput = if (r.ok) r.result else r.error
                            if (r.ok) "OK (${r.durationMs}ms): ${r.result.take(180)}" else "ERR: ${r.error}"
                        }
                    }
                    TriggerActionType.RUN_AGENT -> {
                        val prompt = "[Auto Trigger: ${t.name} | $contextJson]\n${t.actionTarget}"
                        val turn = orchestrator.runTurn(prompt)
                        fullOutput = turn.content
                        "Agent done (${turn.totalDurationMs}ms): ${turn.content.take(180)}"
                    }
                }
            } catch (e: Exception) {
                "Exception: ${e.message}"
            }
            if (fullOutput.isNotBlank()) {
                experienceStore.setMemory("trigger_last_output_${t.id}", fullOutput.take(4000))
                if (shouldCopyResult) {
                    ClipboardHelper.setText(context, fullOutput, "AAA Trigger Result")
                    AgentLogger.i(TAG, "Copied trigger '${t.name}' result (${fullOutput.length} chars) to clipboard")
                }
            }
            triggerStore.recordFired(t.id, summary)
        }
    }

    private fun quote(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\""
}
