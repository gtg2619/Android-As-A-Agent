package io.androidasaagent.app.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import io.androidasaagent.app.AgentApplication
import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.ui.MainActivity

class EngineForegroundService : Service() {
    companion object {
        private const val TAG = "EngineService"
        private const val CHANNEL_ID = "aaa_engine_channel"
        private const val NOTIF_ID = 1001

        fun start(context: Context) {
            val intent = Intent(context, EngineForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        val app = application as AgentApplication
        if (app.config.agentPortEnabled) {
            app.mcpServer.start()
        }
        app.triggerEngine.start()
        AgentLogger.i(TAG, "EngineForegroundService created and active")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as AgentApplication
        if (app.config.agentPortEnabled && !app.mcpServer.isRunning) {
            app.mcpServer.start()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        val app = application as AgentApplication
        app.triggerEngine.stop()
        app.overlayController.hide()
        app.mcpServer.stop()
        app.virtualDisplayManager.destroyAll()
        app.screenController.releaseKeepAwake()
        super.onDestroy()
        AgentLogger.w(TAG, "EngineForegroundService destroyed")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Android-As-A-Agent Engine",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent on-device Agent & MCP Server"
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val app = application as AgentApplication
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Android-As-A-Agent Running")
            .setContentText("MCP LAN :${app.config.agentPort} · ADB :${app.config.adbPort} · SSHD :${app.config.sshdPort}")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }
}
