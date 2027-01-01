package io.androidasaagent.app.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.core.AppConfig
import io.androidasaagent.app.core.RootShell

/**
 * Lightweight, draggable global floating emergency-stop & live status capsule (P0-2).
 * Automatically hides when high-risk financial/anti-fraud apps are in foreground.
 */
class FloatingOverlayController(
    private val context: Context,
    private val config: AppConfig,
    private val onEmergencyStop: () -> Unit
) {
    companion object {
        private const val TAG = "FloatingOverlay"
        private val HIGH_RISK_PACKAGES = setOf(
            "com.eg.android.AlipayGphone",
            "com.tencent.mm",
            "com.unionpay",
            "com.icbc",
            "com.chinamworld.main",
            "com.cmbchina.pb",
            "com.android.bankabc"
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: LinearLayout? = null
    private var statusTextView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun grantOverlayViaRoot(): Boolean {
        val r = RootShell.execSync("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow", asRoot = true, timeoutMs = 4000)
        return r.ok && canDrawOverlays()
    }

    fun showOrUpdate(statusText: String, foregroundPkg: String = "") {
        if (!config.overlayEnabled) {
            hide()
            return
        }
        if (config.overlayAutoHideRisky && foregroundPkg in HIGH_RISK_PACKAGES) {
            hide()
            return
        }
        if (!canDrawOverlays()) return

        mainHandler.post {
            if (rootView == null) {
                createAndAttach(statusText)
            } else {
                statusTextView?.text = statusText.take(28)
            }
        }
    }

    fun hide() {
        mainHandler.post {
            rootView?.let { v ->
                runCatching { windowManager.removeView(v) }
            }
            rootView = null
            statusTextView = null
            layoutParams = null
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createAndAttach(initialStatus: String) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(7), dp(8), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60F172A"))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.parseColor("#6638BDF8"))
            }
            elevation = dp(6).toFloat()
        }

        val dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#38BDF8"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(8)
            }
        }

        val label = TextView(context).apply {
            text = initialStatus.take(28)
            setTextColor(Color.parseColor("#F1F5F9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
        }

        val stopBtn = TextView(context).apply {
            text = "STOP"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(9), dp(4), dp(9), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EF4444"))
                cornerRadius = dp(14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(10) }
            setOnClickListener {
                AgentLogger.w(TAG, "Emergency STOP tapped on floating overlay")
                onEmergencyStop()
                hide()
            }
        }

        container.addView(dot)
        container.addView(label)
        container.addView(stopBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(96)
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - touchX).toInt()
                    params.y = startY + (event.rawY - touchY).toInt()
                    runCatching { windowManager.updateViewLayout(container, params) }
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(container, params)
            rootView = container
            statusTextView = label
            layoutParams = params
        }.onFailure { e ->
            AgentLogger.e(TAG, "Failed to attach floating overlay", e)
        }
    }
}
