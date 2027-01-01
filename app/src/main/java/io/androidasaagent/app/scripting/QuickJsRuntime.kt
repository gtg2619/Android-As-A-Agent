package io.androidasaagent.app.scripting

import android.content.Context
import com.dokar.quickjs.binding.define
import com.dokar.quickjs.binding.function
import com.dokar.quickjs.quickJs
import io.androidasaagent.app.agent.SafetyGuard
import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.core.AppConfig
import io.androidasaagent.app.core.ProxyDetector
import io.androidasaagent.app.core.RootShell
import io.androidasaagent.app.device.AppLauncher
import io.androidasaagent.app.device.ClipboardHelper
import io.androidasaagent.app.device.HumanInputEngine
import io.androidasaagent.app.device.ScreenController
import io.androidasaagent.app.device.UiSelector
import io.androidasaagent.app.device.UiTreeInspector
import io.androidasaagent.app.device.VirtualDisplayManager
import io.androidasaagent.app.experience.ExperienceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

@Serializable
data class JsExecutionResult(
    val ok: Boolean,
    val result: String = "",
    val logs: List<String> = emptyList(),
    val error: String = "",
    val durationMs: Long = 0,
    val cleanedUpVirtualDisplays: Int = 0
)

/**
 * Embedded QuickJS runtime exposing the full `utils.*` standard library to persistent JS scripts.
 * Guarantees RAII cleanup of any Virtual Display created during script execution even on error.
 */
class QuickJsRuntime(
    private val context: Context,
    private val config: AppConfig,
    private val screenController: ScreenController,
    private val virtualDisplayManager: VirtualDisplayManager,
    private val humanInputEngine: HumanInputEngine,
    private val uiTreeInspector: UiTreeInspector,
    private val appLauncher: AppLauncher,
    private val experienceStore: ExperienceStore,
    private val safetyGuard: SafetyGuard
) {
    companion object {
        private const val TAG = "QuickJsRuntime"
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }
    private val bootstrapCode: String by lazy {
        context.assets.open("js/utils_bootstrap.js").bufferedReader().use { it.readText() }
    }

    suspend fun eval(
        code: String,
        argsJson: String = "{}",
        scriptName: String = "inline"
    ): JsExecutionResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val execOwner = "js_${scriptName}_${UUID.randomUUID().toString().take(8)}"
        val logs = mutableListOf<String>()
        var cleaned = 0

        try {
            val output = quickJs(Dispatchers.IO) {
                define("console") {
                    function("log") { args ->
                        val msg = args.joinToString(" ") { it?.toString() ?: "null" }
                        logs.add(msg)
                        AgentLogger.i("JS/$scriptName", msg)
                    }
                    function("error") { args ->
                        val msg = args.joinToString(" ") { it?.toString() ?: "null" }
                        logs.add("ERROR: $msg")
                        AgentLogger.e("JS/$scriptName", msg)
                    }
                }

                // ---- Screen ----
                function("__aaa_screen_wakeUp") { _ ->
                    json.encodeToString(screenController.wakeUp())
                }
                function("__aaa_screen_isAwake") { _ ->
                    screenController.isAwake().toString()
                }
                function("__aaa_screen_sleep") { _ ->
                    json.encodeToString(screenController.sleep())
                }
                function("__aaa_screen_keepAwake") { args ->
                    val ms = (args.firstOrNull() as? Number)?.toLong() ?: 60_000L
                    json.encodeToString(screenController.keepAwake(ms))
                }
                function("__aaa_screen_size") { _ ->
                    json.encodeToString(screenController.size())
                }
                function("__aaa_screen_capture") { args ->
                    val displayId = (args.firstOrNull() as? Number)?.toInt() ?: 0
                    json.encodeToString(screenController.capture(displayId))
                }

                // ---- On-demand Virtual Display (RAII owner-tagged) ----
                function("__aaa_display_createVirtual") { args ->
                    val optsStr = args.firstOrNull()?.toString() ?: "{}"
                    val obj = runCatching { json.parseToJsonElement(optsStr).jsonObject }.getOrNull()
                    val w = obj?.get("width")?.jsonPrimitive?.intOrNull ?: 720
                    val h = obj?.get("height")?.jsonPrimitive?.intOrNull ?: 1600
                    val dpi = obj?.get("dpi")?.jsonPrimitive?.intOrNull ?: 320
                    val name = obj?.get("name")?.jsonPrimitive?.contentOrNull ?: "aaa_vdisp_${System.currentTimeMillis() % 10000}"
                    json.encodeToString(virtualDisplayManager.create(w, h, dpi, name, execOwner))
                }
                function("__aaa_display_destroyVirtual") { args ->
                    val id = (args.firstOrNull() as? Number)?.toInt() ?: -1
                    json.encodeToString(virtualDisplayManager.destroy(id))
                }
                function("__aaa_display_list") { _ ->
                    json.encodeToString(virtualDisplayManager.list())
                }

                // ---- Human-like Input ----
                function("__aaa_human_tap") { args ->
                    val x = (args.getOrNull(0) as? Number)?.toInt() ?: 0
                    val y = (args.getOrNull(1) as? Number)?.toInt() ?: 0
                    val opts = runCatching { json.parseToJsonElement(args.getOrNull(2)?.toString() ?: "{}").jsonObject }.getOrNull()
                    val displayId = opts?.get("displayId")?.jsonPrimitive?.intOrNull ?: 0
                    val jx = opts?.get("jitterX")?.jsonPrimitive?.intOrNull ?: 6
                    val jy = opts?.get("jitterY")?.jsonPrimitive?.intOrNull ?: 6
                    val holdMs = opts?.get("holdMs")?.jsonPrimitive?.intOrNull ?: 75
                    json.encodeToString(humanInputEngine.tap(x, y, displayId, jx, jy, holdMs))
                }
                function("__aaa_human_longPress") { args ->
                    val x = (args.getOrNull(0) as? Number)?.toInt() ?: 0
                    val y = (args.getOrNull(1) as? Number)?.toInt() ?: 0
                    val dur = (args.getOrNull(2) as? Number)?.toInt() ?: 650
                    val opts = runCatching { json.parseToJsonElement(args.getOrNull(3)?.toString() ?: "{}").jsonObject }.getOrNull()
                    val displayId = opts?.get("displayId")?.jsonPrimitive?.intOrNull ?: 0
                    json.encodeToString(humanInputEngine.longPress(x, y, dur, displayId))
                }
                function("__aaa_human_swipe") { args ->
                    val x1 = (args.getOrNull(0) as? Number)?.toInt() ?: 0
                    val y1 = (args.getOrNull(1) as? Number)?.toInt() ?: 0
                    val x2 = (args.getOrNull(2) as? Number)?.toInt() ?: 0
                    val y2 = (args.getOrNull(3) as? Number)?.toInt() ?: 0
                    val opts = runCatching { json.parseToJsonElement(args.getOrNull(4)?.toString() ?: "{}").jsonObject }.getOrNull()
                    val dur = opts?.get("durationMs")?.jsonPrimitive?.intOrNull ?: 360
                    val displayId = opts?.get("displayId")?.jsonPrimitive?.intOrNull ?: 0
                    val steps = opts?.get("steps")?.jsonPrimitive?.intOrNull ?: 18
                    json.encodeToString(humanInputEngine.swipe(x1, y1, x2, y2, dur, displayId, steps))
                }
                function("__aaa_human_type") { args ->
                    val text = args.getOrNull(0)?.toString().orEmpty()
                    val opts = runCatching { json.parseToJsonElement(args.getOrNull(1)?.toString() ?: "{}").jsonObject }.getOrNull()
                    val displayId = opts?.get("displayId")?.jsonPrimitive?.intOrNull ?: 0
                    json.encodeToString(humanInputEngine.typeText(text, displayId))
                }
                function("__aaa_human_key") { args ->
                    val keycode = (args.getOrNull(0) as? Number)?.toInt() ?: 0
                    val displayId = (args.getOrNull(1) as? Number)?.toInt() ?: 0
                    json.encodeToString(humanInputEngine.keyEvent(keycode, displayId))
                }
                function("__aaa_sleep") { args ->
                    val ms = ((args.firstOrNull() as? Number)?.toLong() ?: 100L).coerceIn(0L, 60_000L)
                    Thread.sleep(ms)
                    ms.toString()
                }

                // ---- UI Hierarchy ----
                function("__aaa_ui_dumpTree") { args ->
                    val displayId = (args.firstOrNull() as? Number)?.toInt() ?: 0
                    json.encodeToString(uiTreeInspector.dumpTree(displayId))
                }
                function("__aaa_ui_find") { args ->
                    val selStr = args.getOrNull(0)?.toString() ?: "{}"
                    val displayId = (args.getOrNull(1) as? Number)?.toInt() ?: 0
                    val sel = runCatching { json.decodeFromString<UiSelector>(selStr) }.getOrDefault(UiSelector())
                    val node = uiTreeInspector.find(sel, displayId)
                    if (node != null) json.encodeToString(node) else ""
                }
                function("__aaa_ui_findAll") { args ->
                    val selStr = args.getOrNull(0)?.toString() ?: "{}"
                    val displayId = (args.getOrNull(1) as? Number)?.toInt() ?: 0
                    val sel = runCatching { json.decodeFromString<UiSelector>(selStr) }.getOrDefault(UiSelector())
                    json.encodeToString(uiTreeInspector.findAll(sel, displayId))
                }
                function("__aaa_ui_currentApp") { _ ->
                    json.encodeToString(uiTreeInspector.currentApp())
                }

                // ---- App Launcher ----
                function("__aaa_app_launch") { args ->
                    val pkg = args.getOrNull(0)?.toString().orEmpty()
                    val displayId = (args.getOrNull(1) as? Number)?.toInt() ?: 0
                    json.encodeToString(appLauncher.launch(pkg, displayId))
                }
                function("__aaa_app_stop") { args ->
                    val pkg = args.getOrNull(0)?.toString().orEmpty()
                    json.encodeToString(appLauncher.stop(pkg))
                }
                function("__aaa_app_intent") { args ->
                    val uri = args.getOrNull(0)?.toString().orEmpty()
                    val displayId = (args.getOrNull(1) as? Number)?.toInt() ?: 0
                    json.encodeToString(appLauncher.intent(uri, displayId))
                }
                function("__aaa_app_isInstalled") { args ->
                    val pkg = args.getOrNull(0)?.toString().orEmpty()
                    appLauncher.isInstalled(pkg).toString()
                }

                // ---- Zero-UI Notifications ----
                function("__aaa_notify_list") { args ->
                    val pkg = args.getOrNull(0)?.toString().orEmpty()
                    val kw = args.getOrNull(1)?.toString().orEmpty()
                    json.encodeToString(io.androidasaagent.app.device.NotificationInspector.listActive(pkg.ifBlank { null }, kw.ifBlank { null }))
                }

                // ---- Shell & Termux ----
                function("__aaa_shell_exec") { args ->
                    val cmd = args.getOrNull(0)?.toString().orEmpty()
                    val asRoot = args.getOrNull(1)?.toString() != "false"
                    if (safetyGuard.isDestructiveShell(cmd)) {
                        val approved = runBlocking { safetyGuard.requestConfirmation("高危 Shell 命令确认", cmd) }
                        if (!approved) {
                            return@function """{"ok":false,"exitCode":-1,"stdout":"","stderr":"Blocked by SafetyGuard"}"""
                        }
                    }
                    json.encodeToString(RootShell.execSync(cmd, asRoot = asRoot, timeoutMs = 30_000))
                }
                function("__aaa_shell_termux") { args ->
                    val cmd = args.getOrNull(0)?.toString().orEmpty()
                    json.encodeToString(RootShell.execTermuxSync(cmd, timeoutMs = 60_000))
                }

                // ---- Proxy-aware Net ----
                function("__aaa_net_proxyInfo") { _ ->
                    val info = runBlocking { ProxyDetector.detect(context, config) }
                    json.encodeToString(info)
                }
                function("__aaa_net_fetch") { args ->
                    val url = args.getOrNull(0)?.toString().orEmpty()
                    val optsObj = runCatching { json.parseToJsonElement(args.getOrNull(1)?.toString() ?: "{}").jsonObject }.getOrNull()
                    val method = optsObj?.get("method")?.jsonPrimitive?.contentOrNull?.uppercase() ?: "GET"
                    val bodyStr = optsObj?.get("body")?.jsonPrimitive?.contentOrNull
                    val proxyInfo = runBlocking { ProxyDetector.detect(context, config) }
                    val client = ProxyDetector.buildOkHttpClient(proxyInfo, timeoutSec = 30)
                    runCatching {
                        val rb = Request.Builder().url(url)
                        optsObj?.get("headers")?.jsonObject?.forEach { (k, v) ->
                            v.jsonPrimitive.contentOrNull?.let { rb.header(k, it) }
                        }
                        if (method == "POST" || method == "PUT" || method == "PATCH") {
                            rb.method(method, (bodyStr ?: "").toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                        } else {
                            rb.method(method, null)
                        }
                        client.newCall(rb.build()).execute().use { resp ->
                            val text = resp.body?.string().orEmpty().take(256_000)
                            """{"ok":${resp.isSuccessful},"status":${resp.code},"body":${json.encodeToString(text)}}"""
                        }
                    }.getOrElse { e ->
                        """{"ok":false,"status":0,"error":${json.encodeToString(e.message ?: "fetch error")}}"""
                    }
                }

                // ---- Clipboard ----
                function("__aaa_clipboard_set") { args ->
                    val text = args.firstOrNull()?.toString().orEmpty()
                    val ok = ClipboardHelper.setText(context, text)
                    """{"ok":$ok,"length":${text.length}}"""
                }
                function("__aaa_clipboard_get") { _ ->
                    val text = ClipboardHelper.getText(context)
                    """{"ok":true,"text":${json.encodeToString(text)}}"""
                }

                // ---- Memory & Guard ----
                function("__aaa_memory_get") { args ->
                    experienceStore.getMemory(args.getOrNull(0)?.toString().orEmpty()) ?: ""
                }
                function("__aaa_memory_set") { args ->
                    experienceStore.setMemory(args.getOrNull(0)?.toString().orEmpty(), args.getOrNull(1)?.toString().orEmpty())
                    "true"
                }
                function("__aaa_log") { args ->
                    val msg = args.firstOrNull()?.toString().orEmpty()
                    logs.add(msg)
                    AgentLogger.i("JS/$scriptName", msg)
                    "ok"
                }
                function("__aaa_guard_confirm") { args ->
                    val msg = args.firstOrNull()?.toString().orEmpty()
                    runBlocking { safetyGuard.requestConfirmation("脚本安全确认 ($scriptName)", msg) }.toString()
                }
                function("__aaa_guard_notify") { args ->
                    val title = args.getOrNull(0)?.toString().orEmpty()
                    val text = args.getOrNull(1)?.toString().orEmpty()
                    AgentLogger.i("JS/Notify", "$title: $text")
                    "ok"
                }

                // Initialize utils standard library & script args
                evaluate<Any?>(bootstrapCode)
                evaluate<Any?>("globalThis.args = (function(){ try { return JSON.parse(${json.encodeToString(argsJson)}); } catch(e) { return {}; } })();")

                // Support both expression scripts and top-level `return` scripts without breaking
                // nested returns inside callbacks, and auto-JSON-stringify non-string objects.
                val encodedCode = json.encodeToString(code)
                val wrappedEval = """
                    (function() {
                      const __src = $encodedCode;
                      let __r;
                      try {
                        __r = eval(__src);
                      } catch (e) {
                        if (String(e).indexOf("return") !== -1) {
                          __r = (new Function(__src))();
                        } else {
                          throw e;
                        }
                      }
                      if (__r === undefined) return "";
                      if (typeof __r === "string") return __r;
                      try { return JSON.stringify(__r); } catch(e) { return String(__r); }
                    })()
                """.trimIndent()
                val res = evaluate<Any?>(wrappedEval)
                res?.toString() ?: ""
            }

            JsExecutionResult(
                ok = true,
                result = output,
                logs = logs,
                durationMs = System.currentTimeMillis() - start
            )
        } catch (e: Exception) {
            AgentLogger.e(TAG, "JS eval error ($scriptName)", e)
            JsExecutionResult(
                ok = false,
                logs = logs,
                error = e.message ?: "JS execution failed",
                durationMs = System.currentTimeMillis() - start
            )
        } finally {
            // Engine-level RAII safety guarantee: never allow lingering virtual displays!
            cleaned = virtualDisplayManager.destroyAllForOwner(execOwner)
        }.let { res ->
            if (cleaned > 0) res.copy(cleanedUpVirtualDisplays = cleaned) else res
        }
    }
}
