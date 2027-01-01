package io.androidasaagent.app.device

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.PowerManager
import android.util.Base64
import android.util.DisplayMetrics
import android.view.WindowManager
import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.core.RootShell
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File

@Serializable
data class ScreenSize(val width: Int, val height: Int, val densityDpi: Int)

@Serializable
data class ScreenActionResult(
    val ok: Boolean,
    val awakeBefore: Boolean = false,
    val awakeAfter: Boolean = false,
    val message: String = ""
)

@Serializable
data class ScreenCaptureResult(
    val ok: Boolean,
    val displayId: Int,
    val path: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val error: String = ""
)

class ScreenController(
    private val context: Context,
    private val virtualDisplayManager: VirtualDisplayManager
) {
    companion object {
        private const val TAG = "ScreenController"
    }

    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var activeWakeLock: PowerManager.WakeLock? = null

    fun isAwake(): Boolean = powerManager.isInteractive

    @Suppress("DEPRECATION")
    fun wakeUp(dismissKeyguard: Boolean = true): ScreenActionResult {
        val before = isAwake()
        return try {
            val wl = powerManager.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "AndroidAsAAgent:WakeUp"
            )
            wl.acquire(6_000L)
            if (!before) {
                RootShell.execSync("input keyevent KEYCODE_WAKEUP", asRoot = true, timeoutMs = 3000)
                Thread.sleep(350)
            }
            if (dismissKeyguard) {
                RootShell.execSync("wm dismiss-keyguard", asRoot = true, timeoutMs = 2000)
            }
            val after = isAwake()
            AgentLogger.i(TAG, "wakeUp: before=$before after=$after")
            ScreenActionResult(ok = after, awakeBefore = before, awakeAfter = after, message = "Screen awake=$after")
        } catch (e: Exception) {
            AgentLogger.e(TAG, "wakeUp failed", e)
            ScreenActionResult(ok = false, awakeBefore = before, awakeAfter = isAwake(), message = e.message ?: "error")
        }
    }

    fun sleep(): ScreenActionResult {
        val before = isAwake()
        releaseKeepAwake()
        val r = RootShell.execSync("input keyevent KEYCODE_SLEEP", asRoot = true, timeoutMs = 3000)
        Thread.sleep(250)
        val after = isAwake()
        return ScreenActionResult(ok = r.ok, awakeBefore = before, awakeAfter = after, message = if (r.ok) "Sleep sent" else r.stderr)
    }

    @Suppress("DEPRECATION")
    fun keepAwake(durationMs: Long = 60_000L): ScreenActionResult {
        val clamped = durationMs.coerceIn(1_000L, 600_000L)
        return try {
            releaseKeepAwake()
            val wl = powerManager.newWakeLock(
                PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "AndroidAsAAgent:KeepAwake"
            )
            wl.acquire(clamped)
            activeWakeLock = wl
            ScreenActionResult(ok = true, awakeBefore = isAwake(), awakeAfter = true, message = "KeepAwake for ${clamped}ms")
        } catch (e: Exception) {
            ScreenActionResult(ok = false, message = e.message ?: "keepAwake failed")
        }
    }

    fun releaseKeepAwake() {
        runCatching {
            activeWakeLock?.let { if (it.isHeld) it.release() }
        }
        activeWakeLock = null
    }

    fun size(): ScreenSize {
        // Prefer wm size/density for physical screen accuracy even when in background
        val wmSize = RootShell.execSync("wm size && wm density", asRoot = false, timeoutMs = 2000).stdout
        val sizeMatch = Regex("""(\d+)x(\d+)""").find(wmSize)
        val densityMatch = Regex("""density:\s*(\d+)""").find(wmSize)
        if (sizeMatch != null) {
            val w = sizeMatch.groupValues[1].toInt()
            val h = sizeMatch.groupValues[2].toInt()
            val d = densityMatch?.groupValues?.get(1)?.toIntOrNull() ?: 440
            return ScreenSize(w, h, d)
        }
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val bounds = wm.currentWindowMetrics.bounds
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay?.getRealMetrics(dm)
        return ScreenSize(bounds.width(), bounds.height(), dm.densityDpi.takeIf { it > 0 } ?: 440)
    }

    fun capture(displayId: Int = 0): ScreenCaptureResult {
        val dir = File(context.cacheDir, "captures").apply { mkdirs() }
        val outFile = File(dir, "cap_d${displayId}_${System.currentTimeMillis()}.png")

        // If this is a managed virtual display, grab directly from its ImageReader surface
        if (displayId > 0 && virtualDisplayManager.hasDisplay(displayId)) {
            val (ok, info) = virtualDisplayManager.capturePng(displayId, outFile)
            return if (ok) {
                val vd = virtualDisplayManager.getInfo(displayId)
                ScreenCaptureResult(true, displayId, outFile.absolutePath, vd?.width ?: 0, vd?.height ?: 0)
            } else {
                ScreenCaptureResult(false, displayId, error = info)
            }
        }

        // Physical display 0 (or external display) via Root screencap
        val cmd = if (displayId == 0) {
            "screencap -p '${outFile.absolutePath}' && chmod 644 '${outFile.absolutePath}'"
        } else {
            "screencap -d $displayId -p '${outFile.absolutePath}' && chmod 644 '${outFile.absolutePath}'"
        }
        val res = RootShell.execSync(cmd, asRoot = true, timeoutMs = 8000)
        return if (res.ok && outFile.exists() && outFile.length() > 0) {
            val sz = size()
            ScreenCaptureResult(true, displayId, outFile.absolutePath, sz.width, sz.height)
        } else {
            ScreenCaptureResult(false, displayId, error = res.stderr.ifBlank { "screencap failed" })
        }
    }

    /**
     * Captures screen and encodes a downscaled JPEG Base64 suitable for VLM multimodal inspection.
     */
    fun captureVisionBase64(displayId: Int = 0, maxEdge: Int = 1080, quality: Int = 78): Pair<ScreenCaptureResult, String?> {
        val cap = capture(displayId)
        if (!cap.ok || cap.path.isBlank()) return cap to null
        return runCatching {
            val src = BitmapFactory.decodeFile(cap.path) ?: return cap.copy(ok = false, error = "decodeFile returned null") to null
            val scale = minOf(1f, maxEdge.toFloat() / maxOf(src.width, src.height).coerceAtLeast(1))
            val bmp = if (scale < 0.99f) {
                Bitmap.createScaledBitmap(src, (src.width * scale).toInt().coerceAtLeast(1), (src.height * scale).toInt().coerceAtLeast(1), true)
            } else src
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            val w = bmp.width
            val h = bmp.height
            if (bmp !== src) bmp.recycle()
            src.recycle()
            cap.copy(width = w, height = h) to b64
        }.getOrElse { e ->
            cap.copy(ok = false, error = e.message ?: "vision encode error") to null
        }
    }
}
