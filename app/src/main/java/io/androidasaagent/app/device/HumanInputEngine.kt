package io.androidasaagent.app.device

import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.core.RootShell
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.pow
import kotlin.math.roundToInt

@Serializable
data class TouchDeviceSpec(
    val path: String,
    val name: String,
    val maxX: Int,
    val maxY: Int
)

@Serializable
data class InputActionResult(
    val ok: Boolean,
    val mode: String,
    val detail: String = ""
)

/**
 * Human-like touch & key input engine.
 * - For display 0 (foreground real screen): applies Gaussian jitter, natural press dwell time,
 *   cubic Bezier curved swipes with ease-in-out timing, and supports direct hardware `/dev/input/eventX`
 *   MT-Protocol-B injection (auto-detected via `getevent -pl`) with seamless fallback.
 * - For virtual displays (displayId > 0): routes via `input -d <displayId>` targeted injection.
 */
class HumanInputEngine(
    private val screenController: ScreenController
) {
    companion object {
        private const val TAG = "HumanInputEngine"
        private const val EV_SYN = 0
        private const val EV_KEY = 1
        private const val EV_ABS = 3
        private const val SYN_REPORT = 0
        private const val BTN_TOUCH = 330
        private const val ABS_MT_SLOT = 47
        private const val ABS_MT_TOUCH_MAJOR = 48
        private const val ABS_MT_POSITION_X = 53
        private const val ABS_MT_POSITION_Y = 54
        private const val ABS_MT_TRACKING_ID = 57
    }

    private val rng = Random()
    @Volatile
    private var cachedTouchSpec: TouchDeviceSpec? = null
    @Volatile
    private var touchSpecProbed = false
    @Volatile
    private var trackingCounter = 100

    fun detectTouchDevice(): TouchDeviceSpec? {
        if (touchSpecProbed) return cachedTouchSpec
        touchSpecProbed = true
        val res = RootShell.execSync("getevent -pl 2>/dev/null", asRoot = true, timeoutMs = 4000)
        if (!res.ok) return null

        var curPath = ""
        var curName = ""
        var maxX = -1
        var maxY = -1
        val devRegex = Regex("""add device \d+:\s*(/dev/input/event\d+)""")
        val nameRegex = Regex("""name:\s*"([^"]+)"""")
        val maxRegex = Regex("""max\s+(\d+)""")

        fun maybeCommit() {
            if (curPath.isNotEmpty() && maxX > 0 && maxY > 0 && cachedTouchSpec == null) {
                cachedTouchSpec = TouchDeviceSpec(curPath, curName, maxX, maxY)
                AgentLogger.i(TAG, "Detected hardware touchscreen: $curPath ($curName) max=${maxX}x${maxY}")
            }
        }

        for (line in res.stdout.lineSequence()) {
            devRegex.find(line)?.let {
                maybeCommit()
                curPath = it.groupValues[1]
                curName = ""
                maxX = -1
                maxY = -1
            }
            nameRegex.find(line)?.let { curName = it.groupValues[1] }
            if (line.contains("ABS_MT_POSITION_X")) {
                maxRegex.find(line)?.let { maxX = it.groupValues[1].toInt() }
            }
            if (line.contains("ABS_MT_POSITION_Y")) {
                maxRegex.find(line)?.let { maxY = it.groupValues[1].toInt() }
            }
        }
        maybeCommit()
        return cachedTouchSpec
    }

    private fun jitter(center: Int, spread: Int, maxBound: Int): Int {
        if (spread <= 0) return center.coerceIn(1, maxBound - 1)
        val delta = (rng.nextGaussian() * (spread * 0.45)).roundToInt().coerceIn(-spread, spread)
        return (center + delta).coerceIn(1, maxBound - 1)
    }

    fun tap(
        x: Int,
        y: Int,
        displayId: Int = 0,
        jitterX: Int = 6,
        jitterY: Int = 6,
        holdMs: Int = 55 + rng.nextInt(55),
        useHardwareTouch: Boolean = true
    ): InputActionResult {
        val sz = screenController.size()
        val tx = jitter(x, jitterX, sz.width)
        val ty = jitter(y, jitterY, sz.height)

        if (displayId == 0 && useHardwareTouch) {
            val spec = detectTouchDevice()
            if (spec != null) {
                val ok = injectHardwareTap(spec, sz, tx, ty, holdMs)
                if (ok) {
                    return InputActionResult(true, "hw_evdev", "tap($tx,$ty) hold=${holdMs}ms on ${spec.path}")
                }
            }
        }

        // Virtual display: direct `input -d <id> tap` is faster and avoids swipe-dwell jitter
        if (displayId > 0) {
            val res = RootShell.execSync(
                "input -d $displayId tap $x $y",
                asRoot = true,
                timeoutMs = 4000
            )
            return InputActionResult(res.ok, "input_vd_tap", "tap($x,$y) d=$displayId ${res.stderr}")
        }

        // Targeted display swipe-in-place simulates natural hold duration even via `input`
        val tx2 = (tx + rng.nextInt(3) - 1).coerceIn(1, sz.width - 1)
        val ty2 = (ty + rng.nextInt(3) - 1).coerceIn(1, sz.height - 1)
        val res = RootShell.execSync(
            "input touchscreen swipe $tx $ty $tx2 $ty2 $holdMs",
            asRoot = true,
            timeoutMs = 5000
        )
        return InputActionResult(res.ok, "input_swipe_tap", "tap($tx,$ty) d=$displayId hold=${holdMs}ms ${res.stderr}")
    }

    fun longPress(x: Int, y: Int, durationMs: Int = 650, displayId: Int = 0): InputActionResult {
        val actual = durationMs + rng.nextInt(120) - 40
        return tap(x, y, displayId = displayId, jitterX = 5, jitterY = 5, holdMs = actual.coerceAtLeast(300))
    }

    fun swipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int = 360,
        displayId: Int = 0,
        steps: Int = 18,
        useHardwareTouch: Boolean = true
    ): InputActionResult {
        val sz = screenController.size()
        val sx = jitter(x1, 8, sz.width)
        val sy = jitter(y1, 8, sz.height)
        val ex = jitter(x2, 8, sz.width)
        val ey = jitter(y2, 8, sz.height)
        val dur = (durationMs + rng.nextInt(90) - 40).coerceAtLeast(120)

        if (displayId == 0 && useHardwareTouch) {
            val spec = detectTouchDevice()
            if (spec != null) {
                val ok = injectHardwareBezierSwipe(spec, sz, sx, sy, ex, ey, dur, steps.coerceIn(8, 32))
                if (ok) {
                    return InputActionResult(true, "hw_evdev_bezier", "swipe($sx,$sy->$ex,$ey) ${dur}ms steps=$steps")
                }
            }
        }

        val dFlag = if (displayId > 0) "-d $displayId" else ""
        val res = RootShell.execSync(
            "input $dFlag touchscreen swipe $sx $sy $ex $ey $dur",
            asRoot = true,
            timeoutMs = 6000
        )
        return InputActionResult(res.ok, "input_swipe", "swipe($sx,$sy->$ex,$ey) d=$displayId ${dur}ms ${res.stderr}")
    }

    fun typeText(text: String, displayId: Int = 0): InputActionResult {
        // 1) Prefer Accessibility ACTION_SET_TEXT on focused/editable input on ANY display
        // (instant <10ms, Unicode-safe, works seamlessly on both Display 0 and Virtual Displays!)
        val acc = AgentAccessibilityService.instance
        if (acc != null && acc.setFocusedText(text, displayId)) {
            return InputActionResult(true, "accessibility_set_text", "len=${text.length} d=$displayId")
        }

        // 2) Pure ASCII fast human cadence via input text
        val isAscii = text.all { it.code in 32..126 && it != '\'' && it != '"' && it != '\\' && it != '$' && it != '`' }
        val dFlag = if (displayId > 0) "-d $displayId" else ""
        if (isAscii) {
            val escaped = text.replace(" ", "%s")
            val res = RootShell.execSync("input $dFlag text '$escaped'", asRoot = true, timeoutMs = 5000)
            return InputActionResult(res.ok, "input_text", "len=${text.length} ${res.stderr}")
        }

        // 3) Unicode fallback via service clipboard + KEYCODE_PASTE (279)
        val b64 = android.util.Base64.encodeToString(text.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        val cmd = """
            TXT=${'$'}(echo '$b64' | base64 -d)
            cmd clipboard set-text "${'$'}TXT" 2>/dev/null || service call clipboard 2 i32 1 s16 "${'$'}TXT" >/dev/null 2>&1
            input $dFlag keyevent 279
        """.trimIndent()
        val res = RootShell.execSync(cmd, asRoot = true, timeoutMs = 5000)
        return InputActionResult(res.ok, "clipboard_paste", "len=${text.length} ${res.stderr}")
    }

    fun keyEvent(keycode: Int, displayId: Int = 0): InputActionResult {
        // For ENTER (66), prefer Accessibility ACTION_IME_ENTER on focused input first (handles IME Search action!)
        if (keycode == 66) {
            val acc = AgentAccessibilityService.instance
            if (acc != null && acc.performImeEnter(displayId)) {
                return InputActionResult(true, "accessibility_ime_enter", "key=66 d=$displayId")
            }
        }
        val dFlag = if (displayId > 0) "-d $displayId" else ""
        val res = RootShell.execSync("input $dFlag keyevent $keycode", asRoot = true, timeoutMs = 4000)
        return InputActionResult(res.ok, "input_keyevent", "key=$keycode d=$displayId")
    }

    private fun toRawX(x: Int, sz: ScreenSize, spec: TouchDeviceSpec): Int =
        ((x.toDouble() / sz.width.coerceAtLeast(1)) * spec.maxX).roundToInt().coerceIn(0, spec.maxX)

    private fun toRawY(y: Int, sz: ScreenSize, spec: TouchDeviceSpec): Int =
        ((y.toDouble() / sz.height.coerceAtLeast(1)) * spec.maxY).roundToInt().coerceIn(0, spec.maxY)

    private fun packInputEvent(type: Int, code: Int, value: Int): ByteArray {
        // Linux aarch64 struct input_event (24 bytes, little-endian):
        // timeval (8B sec + 8B usec) + u16 type + u16 code + s32 value
        val nowNs = System.nanoTime()
        val sec = nowNs / 1_000_000_000L
        val usec = (nowNs % 1_000_000_000L) / 1_000L
        return ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(sec)
            .putLong(usec)
            .putShort(type.toShort())
            .putShort(code.toShort())
            .putInt(value)
            .array()
    }

    private fun buildFrame(vararg events: Triple<Int, Int, Int>): ByteArray {
        val baos = ByteArrayOutputStream(events.size * 24)
        for ((t, c, v) in events) {
            baos.write(packInputEvent(t, c, v))
        }
        return baos.toByteArray()
    }

    private fun injectHardwareTap(spec: TouchDeviceSpec, sz: ScreenSize, x: Int, y: Int, holdMs: Int): Boolean {
        val rx = toRawX(x, sz, spec)
        val ry = toRawY(y, sz, spec)
        val tid = ++trackingCounter
        val major = 4 + rng.nextInt(5)
        return runCatching {
            val proc = ProcessBuilder("su", "-t", "0", "-c", "cat > ${spec.path}").start()
            proc.outputStream.use { out ->
                out.write(
                    buildFrame(
                        Triple(EV_ABS, ABS_MT_SLOT, 0),
                        Triple(EV_ABS, ABS_MT_TRACKING_ID, tid),
                        Triple(EV_ABS, ABS_MT_POSITION_X, rx),
                        Triple(EV_ABS, ABS_MT_POSITION_Y, ry),
                        Triple(EV_ABS, ABS_MT_TOUCH_MAJOR, major),
                        Triple(EV_KEY, BTN_TOUCH, 1),
                        Triple(EV_SYN, SYN_REPORT, 0)
                    )
                )
                out.flush()
                Thread.sleep(holdMs.coerceIn(25, 2500).toLong())
                out.write(
                    buildFrame(
                        Triple(EV_ABS, ABS_MT_TRACKING_ID, -1),
                        Triple(EV_KEY, BTN_TOUCH, 0),
                        Triple(EV_SYN, SYN_REPORT, 0)
                    )
                )
                out.flush()
            }
            proc.waitFor() == 0
        }.getOrElse { e ->
            AgentLogger.w(TAG, "hw tap stream failed, falling back: ${e.message}")
            false
        }
    }

    private fun injectHardwareBezierSwipe(
        spec: TouchDeviceSpec,
        sz: ScreenSize,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int,
        steps: Int
    ): Boolean {
        // Zero-fork binary evdev streaming (~60Hz) prevents accidental long-press on media cards
        val dx = (x2 - x1).toDouble()
        val dy = (y2 - y1).toDouble()
        val perpX = -dy * (0.03 + rng.nextDouble() * 0.05) * (if (rng.nextBoolean()) 1 else -1)
        val perpY = dx * (0.03 + rng.nextDouble() * 0.05) * (if (rng.nextBoolean()) 1 else -1)
        val cx1 = x1 + dx * 0.30 + perpX
        val cy1 = y1 + dy * 0.30 + perpY
        val cx2 = x1 + dx * 0.72 + perpX * 0.6
        val cy2 = y1 + dy * 0.72 + perpY * 0.6

        val tid = ++trackingCounter
        val stepDelayMs = (durationMs.toDouble() / steps).roundToInt().coerceIn(8, 35).toLong()
        return runCatching {
            val proc = ProcessBuilder("su", "-t", "0", "-c", "cat > ${spec.path}").start()
            proc.outputStream.use { out ->
                for (i in 0..steps) {
                    val rawT = i.toDouble() / steps
                    // Mild ease-out-quad so finger starts moving immediately (no long-press dwell!)
                    val t = 1.0 - (1.0 - rawT) * (1.0 - rawT)
                    val u = 1.0 - t
                    val px = (u.pow(3) * x1 + 3 * u.pow(2) * t * cx1 + 3 * u * t.pow(2) * cx2 + t.pow(3) * x2).roundToInt()
                    val py = (u.pow(3) * y1 + 3 * u.pow(2) * t * cy1 + 3 * u * t.pow(2) * cy2 + t.pow(3) * y2).roundToInt()
                    val rx = toRawX(px, sz, spec)
                    val ry = toRawY(py, sz, spec)
                    if (i == 0) {
                        out.write(
                            buildFrame(
                                Triple(EV_ABS, ABS_MT_SLOT, 0),
                                Triple(EV_ABS, ABS_MT_TRACKING_ID, tid),
                                Triple(EV_ABS, ABS_MT_POSITION_X, rx),
                                Triple(EV_ABS, ABS_MT_POSITION_Y, ry),
                                Triple(EV_ABS, ABS_MT_TOUCH_MAJOR, 5),
                                Triple(EV_KEY, BTN_TOUCH, 1),
                                Triple(EV_SYN, SYN_REPORT, 0)
                            )
                        )
                    } else {
                        Thread.sleep(stepDelayMs)
                        out.write(
                            buildFrame(
                                Triple(EV_ABS, ABS_MT_POSITION_X, rx),
                                Triple(EV_ABS, ABS_MT_POSITION_Y, ry),
                                Triple(EV_SYN, SYN_REPORT, 0)
                            )
                        )
                    }
                    out.flush()
                }
                Thread.sleep(12)
                out.write(
                    buildFrame(
                        Triple(EV_ABS, ABS_MT_TRACKING_ID, -1),
                        Triple(EV_KEY, BTN_TOUCH, 0),
                        Triple(EV_SYN, SYN_REPORT, 0)
                    )
                )
                out.flush()
            }
            proc.waitFor() == 0
        }.getOrElse { e ->
            AgentLogger.w(TAG, "hw swipe stream failed, falling back: ${e.message}")
            false
        }
    }
}
