package io.androidasaagent.app.server

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.androidasaagent.app.core.AgentLogger

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AgentLogger.i("BootReceiver", "Received ${intent.action}, starting EngineForegroundService")
        runCatching { EngineForegroundService.start(context) }
    }
}
