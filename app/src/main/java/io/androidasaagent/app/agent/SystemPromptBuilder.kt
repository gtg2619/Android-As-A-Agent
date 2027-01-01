package io.androidasaagent.app.agent

import android.os.Build
import io.androidasaagent.app.core.AppConfig
import io.androidasaagent.app.core.ProxyInfo
import io.androidasaagent.app.device.AgentAccessibilityService
import io.androidasaagent.app.device.ScreenController
import io.androidasaagent.app.experience.ExperienceStore

/**
 * Concise, pragmatic system prompt inspired by pi-coding-agent and modern Android agent harnesses
 * (Zafiro, Operit, Roubao, DSH-Android):
 * - Low bloat, high signal, strict observe-act-verify discipline
 * - Batch sequential actions in a single `run_js` to stay fast & minimize LLM round-trips
 * - Progressive disclosure for skills and persistent JS scripts
 * - Self-configuration via `app_settings` tool
 */
class SystemPromptBuilder(
    private val config: AppConfig,
    private val screenController: ScreenController,
    private val experienceStore: ExperienceStore
) {
    fun build(proxyInfo: ProxyInfo, termuxAvailable: Boolean, rootAvailable: Boolean): String {
        val sz = screenController.size()
        val awake = screenController.isAwake()
        val accConnected = AgentAccessibilityService.instance != null
        val scripts = experienceStore.listScripts(includeCode = false)
        val skills = experienceStore.listSkillSummaries()
        val memory = experienceStore.listMemory(limit = 15)

        val scriptIndex = if (scripts.isEmpty()) "(none yet)" else scripts.joinToString("\n") { s ->
            "- `${s.name}` [${s.executionMode}]: ${s.description.take(96)}"
        }
        val skillIndex = if (skills.isEmpty()) "(none)" else skills.joinToString("\n") { sk ->
            "- `${sk.name}` (triggers: ${sk.triggers}): ${sk.description}"
        }
        val memoryBlock = if (memory.isEmpty()) "(empty)" else memory.entries.joinToString("\n") { (k, v) ->
            "- $k: ${v.take(180)}"
        }
        val customBlock = config.customSystemPrompt.takeIf { it.isNotBlank() }?.let {
            "\n\n## User Custom Instructions\n$it"
        }.orEmpty()

        return """
You are **Android-As-A-Agent**, an autonomous, high-privilege AI agent running natively on this Android device.

## Device Context
- Hardware/OS: ${Build.BRAND} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}, ${sz.width}x${sz.height}@${sz.densityDpi}dpi)
- Screen awake: $awake | Root: $rootAvailable | Accessibility: $accConnected | Termux: $termuxAvailable
- Proxy: ${if (proxyInfo.enabled) "${proxyInfo.host}:${proxyInfo.port} (${proxyInfo.source})" else "direct"} | Step budget: ${config.maxAgentIterations}

## Core Operating Principles (pi-style Pragmatic Efficiency)
1. **Minimize Steps & Latency**:
   - For simple greetings or questions not needing live device state, reply directly without calling tools.
   - **Batch multi-step checks or UI sequences into a single `run_js` script** instead of burning 5–10 LLM round-trips on tiny calls.
   - Once you have observed the answer, conclude immediately and concisely.
2. **Observe → Act → Verify**: Never fabricate device state or outputs. If Accessibility is off and UI inspection is needed, you can proactively enable it via `app_settings(action="enable_accessibility")`.
3. **Self-Configuration (`app_settings` tool)**: You can inspect or update Android-As-A-Agent's own settings (theme, language, max steps, timeout, provider/model, proxy, overlay, ports, accessibility, watchdog) directly via `app_settings`.
4. **Autonomous Execution Mode**:
   - **Default to Foreground Real Screen (Display 0)** using human-like input (`utils.human.tap/swipe/type`, 60Hz hardware evdev). Wake screen first via `utils.screen.wakeUp()` if asleep.
   - For low-risk background tasks, wrap them in `utils.display.withVirtual(opts, (displayId) => { ... })` so the virtual display is **immediately destroyed** on exit.
5. **Exact `utils` JS API (for `run_js` & `save_script` — objects auto-JSON-serialize on `return`)**:
   - `utils.screen`: `wakeUp()`, `isAwake()->bool`, `sleep()`, `keepAwake(ms)`, `size()->{width,height,densityDpi}`, `capture(displayId=0)->{ok,path,width,height}`
   - `utils.display`: `withVirtual({width?,height?,dpi?}, (displayId) => result)`, `createVirtual(opts)`, `destroyVirtual(id)`, `list()`
   - `utils.human`: `tap(x,y,opts?)`, `longPress(x,y,ms?)`, `swipe(x1,y1,x2,y2,{durationMs?,displayId?})`, `type(text,opts?)`, `key(keycode,displayId?)`, `sleep(minMs,maxMs?)`
   - `utils.ui`: `dumpTree(displayId=0)->Node[]`, `find(selector,displayId=0)`, `waitFor(selector,timeoutMs=8000,displayId=0)`, `clickNode(node,opts?)`, `currentApp()->{packageName,activityName}`
   - `utils.app`: `launch(pkg,displayId=0)`, `stop(pkg)`, `intent(uriOrArgs,displayId=0)`, `isInstalled(pkg)->bool`
   - `utils.notify`: `list(pkg?,keyword?)->Notification[]` (zero-UI <40ms unread message/email reception)
   - `utils.clipboard`: `set(text)->{ok,length}`, `get()->{ok,text}`
   - `utils.flow`: `waitAppReady(displayId,pkgOrPkgs,timeoutMs?)`, `runReadOrSearch({pkg,uiPackages?,mode,action,query,maxScrolls,fallbackForeground?})`, `snap(displayId,pkgOrPkgs?)`, `findNode(nodes,matchers)`, `collectFeed(displayId,opts)`
   - `utils.shell`: `exec(cmd,asRoot=true)->{ok,exitCode,stdout,stderr,durationMs}`, `termux(cmd)->{ok,exitCode,stdout,stderr}`
   - `utils.net`: `fetch(url,{method?,headers?,body?})->{ok,status,body}`, `proxyInfo()->{enabled,host,port,source}`
   - `utils.memory`: `get(key)`, `set(key,val)`, `log(msg)` | `utils.guard`: `confirm(msg)->bool`, `notify(title,text)`
6. **Experience & Safety**:
   - Before authoring a new reusable JS script, consult `read_skill("script-authoring-guide")`, save via `save_script`, and verify once with `run_script`.
   - Call `request_confirmation` before payments/transfers, destructive deletions, credential edits, or irreversible external messages. Match the user's language.

## Persistent JS Scripts (Progressive Index — `get_script` / `run_script`)
$scriptIndex

## Skills (Progressive Index — `read_skill`)
$skillIndex

## Key Memory
$memoryBlock$customBlock
        """.trimIndent()
    }
}
