package io.androidasaagent.app.experience

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.androidasaagent.app.core.AgentLogger
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class SavedScript(
    val name: String,
    val description: String,
    val tags: String = "",
    val appPackage: String = "",
    val executionMode: String = "foreground", // foreground | virtual_on_demand | cli
    val version: Int = 1,
    val runCount: Int = 0,
    val successCount: Int = 0,
    val avgDurationMs: Long = 0,
    val updatedAt: Long = System.currentTimeMillis(),
    val code: String = ""
)

@Serializable
data class SkillSummary(
    val name: String,
    val description: String,
    val triggers: String = "",
    val updatedAt: Long = 0
)

@Serializable
data class EpisodeRecord(
    val id: Long = 0,
    val goal: String,
    val outcome: String,
    val success: Boolean,
    val stepsSummary: String,
    val lessons: String,
    val createdAt: Long = System.currentTimeMillis()
)

class ExperienceStore(private val context: Context) {
    companion object {
        private const val TAG = "ExperienceStore"
    }

    private val rootDir = File(context.filesDir, "experience").apply { mkdirs() }
    private val scriptsDir = File(rootDir, "scripts").apply { mkdirs() }
    private val scriptVersionsDir = File(rootDir, "script_versions").apply { mkdirs() }
    private val skillsDir = File(rootDir, "skills").apply { mkdirs() }
    private val dbHelper = ExperienceDbHelper(context)

    init {
        seedBuiltInsIfEmpty()
    }

    // ---------- Persistent JS Scripts ----------

    fun listScripts(includeCode: Boolean = false): List<SavedScript> {
        val db = dbHelper.readableDatabase
        val list = mutableListOf<SavedScript>()
        db.query("scripts", null, null, null, null, null, "success_count DESC, updated_at DESC").use { c ->
            while (c.moveToNext()) {
                val name = c.getString(c.getColumnIndexOrThrow("name"))
                val code = if (includeCode) readScriptCode(name) else ""
                list.add(
                    SavedScript(
                        name = name,
                        description = c.getString(c.getColumnIndexOrThrow("description")),
                        tags = c.getString(c.getColumnIndexOrThrow("tags")),
                        appPackage = c.getString(c.getColumnIndexOrThrow("app_package")),
                        executionMode = c.getString(c.getColumnIndexOrThrow("execution_mode")),
                        version = c.getInt(c.getColumnIndexOrThrow("version")),
                        runCount = c.getInt(c.getColumnIndexOrThrow("run_count")),
                        successCount = c.getInt(c.getColumnIndexOrThrow("success_count")),
                        avgDurationMs = c.getLong(c.getColumnIndexOrThrow("avg_duration_ms")),
                        updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at")),
                        code = code
                    )
                )
            }
        }
        return list
    }

    fun getScript(name: String): SavedScript? {
        val clean = sanitizeName(name)
        val db = dbHelper.readableDatabase
        db.query("scripts", null, "name = ?", arrayOf(clean), null, null, null).use { c ->
            if (!c.moveToFirst()) return null
            return SavedScript(
                name = clean,
                description = c.getString(c.getColumnIndexOrThrow("description")),
                tags = c.getString(c.getColumnIndexOrThrow("tags")),
                appPackage = c.getString(c.getColumnIndexOrThrow("app_package")),
                executionMode = c.getString(c.getColumnIndexOrThrow("execution_mode")),
                version = c.getInt(c.getColumnIndexOrThrow("version")),
                runCount = c.getInt(c.getColumnIndexOrThrow("run_count")),
                successCount = c.getInt(c.getColumnIndexOrThrow("success_count")),
                avgDurationMs = c.getLong(c.getColumnIndexOrThrow("avg_duration_ms")),
                updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at")),
                code = readScriptCode(clean)
            )
        }
    }

    fun saveScript(
        name: String,
        code: String,
        description: String,
        tags: String = "",
        appPackage: String = "",
        executionMode: String = "foreground"
    ): SavedScript {
        val clean = sanitizeName(name)
        val existing = getScript(clean)
        val nextVersion = (existing?.version ?: 0) + 1
        val now = System.currentTimeMillis()

        // Archive previous version if updating
        if (existing != null && existing.code.isNotBlank()) {
            File(scriptVersionsDir, "${clean}_v${existing.version}.js").writeText(existing.code)
        }
        File(scriptsDir, "$clean.js").writeText(code)

        val cv = ContentValues().apply {
            put("name", clean)
            put("description", description)
            put("tags", tags)
            put("app_package", appPackage)
            put("execution_mode", executionMode)
            put("version", nextVersion)
            put("run_count", existing?.runCount ?: 0)
            put("success_count", existing?.successCount ?: 0)
            put("avg_duration_ms", existing?.avgDurationMs ?: 0L)
            put("updated_at", now)
        }
        dbHelper.writableDatabase.insertWithOnConflict("scripts", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        AgentLogger.i(TAG, "Saved script '$clean' v$nextVersion (${code.length} chars)")
        return getScript(clean)!!
    }

    fun recordScriptRun(name: String, success: Boolean, durationMs: Long) {
        val clean = sanitizeName(name)
        val existing = getScript(clean) ?: return
        val runs = existing.runCount + 1
        val succ = existing.successCount + if (success) 1 else 0
        val avg = if (existing.runCount == 0) durationMs else ((existing.avgDurationMs * existing.runCount) + durationMs) / runs
        val cv = ContentValues().apply {
            put("run_count", runs)
            put("success_count", succ)
            put("avg_duration_ms", avg)
        }
        dbHelper.writableDatabase.update("scripts", cv, "name = ?", arrayOf(clean))
    }

    fun deleteScript(name: String): Boolean {
        val clean = sanitizeName(name)
        File(scriptsDir, "$clean.js").delete()
        return dbHelper.writableDatabase.delete("scripts", "name = ?", arrayOf(clean)) > 0
    }

    private fun readScriptCode(cleanName: String): String {
        val f = File(scriptsDir, "$cleanName.js")
        return if (f.exists()) f.readText() else ""
    }

    // ---------- Progressive-Disclosure Skills (SKILL.md) ----------

    fun listSkillSummaries(): List<SkillSummary> {
        val list = mutableListOf<SkillSummary>()
        dbHelper.readableDatabase.query("skills", null, null, null, null, null, "updated_at DESC").use { c ->
            while (c.moveToNext()) {
                list.add(
                    SkillSummary(
                        name = c.getString(c.getColumnIndexOrThrow("name")),
                        description = c.getString(c.getColumnIndexOrThrow("description")),
                        triggers = c.getString(c.getColumnIndexOrThrow("triggers")),
                        updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at"))
                    )
                )
            }
        }
        return list
    }

    fun readSkill(name: String): String? {
        val clean = sanitizeName(name)
        val f = File(File(skillsDir, clean), "SKILL.md")
        return if (f.exists()) f.readText() else null
    }

    fun saveSkill(name: String, description: String, content: String, triggers: String = ""): SkillSummary {
        val clean = sanitizeName(name)
        val dir = File(skillsDir, clean).apply { mkdirs() }
        File(dir, "SKILL.md").writeText(content)
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("name", clean)
            put("description", description)
            put("triggers", triggers)
            put("updated_at", now)
        }
        dbHelper.writableDatabase.insertWithOnConflict("skills", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        AgentLogger.i(TAG, "Saved skill '$clean'")
        return SkillSummary(clean, description, triggers, now)
    }

    // ---------- Key-Value Semantic Memory & Episodic History ----------

    fun getMemory(key: String): String? {
        dbHelper.readableDatabase.query("memory_kv", arrayOf("value"), "key = ?", arrayOf(key), null, null, null).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    fun setMemory(key: String, value: String) {
        val cv = ContentValues().apply {
            put("key", key)
            put("value", value)
            put("updated_at", System.currentTimeMillis())
        }
        dbHelper.writableDatabase.insertWithOnConflict("memory_kv", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun listMemory(limit: Int = 50): Map<String, String> {
        val out = linkedMapOf<String, String>()
        dbHelper.readableDatabase.query("memory_kv", arrayOf("key", "value"), null, null, null, null, "updated_at DESC", "$limit").use { c ->
            while (c.moveToNext()) {
                out[c.getString(0)] = c.getString(1)
            }
        }
        return out
    }

    fun addEpisode(goal: String, outcome: String, success: Boolean, stepsSummary: String, lessons: String) {
        val cv = ContentValues().apply {
            put("goal", goal)
            put("outcome", outcome)
            put("success", if (success) 1 else 0)
            put("steps_summary", stepsSummary)
            put("lessons", lessons)
            put("created_at", System.currentTimeMillis())
        }
        dbHelper.writableDatabase.insert("episodes", null, cv)
    }

    fun searchEpisodes(query: String, limit: Int = 6): List<EpisodeRecord> {
        val q = "%${query.trim()}%"
        val list = mutableListOf<EpisodeRecord>()
        dbHelper.readableDatabase.query(
            "episodes",
            null,
            "goal LIKE ? OR lessons LIKE ? OR steps_summary LIKE ?",
            arrayOf(q, q, q),
            null, null,
            "created_at DESC",
            "$limit"
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    EpisodeRecord(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        goal = c.getString(c.getColumnIndexOrThrow("goal")),
                        outcome = c.getString(c.getColumnIndexOrThrow("outcome")),
                        success = c.getInt(c.getColumnIndexOrThrow("success")) == 1,
                        stepsSummary = c.getString(c.getColumnIndexOrThrow("steps_summary")),
                        lessons = c.getString(c.getColumnIndexOrThrow("lessons")),
                        createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"))
                    )
                )
            }
        }
        return list
    }

    private fun sanitizeName(name: String): String =
        name.trim().lowercase().replace(Regex("[^a-z0-9_\\-]"), "_").ifEmpty { "script" }

    private fun seedBuiltInsIfEmpty() {
        if (listScripts().isEmpty()) {
            saveScript(
                name = "wake_and_inspect",
                description = "Wake up screen if asleep and return current foreground app + top interactive UI elements.",
                tags = "screen,ui,inspect,foreground",
                executionMode = "foreground",
                code = """
                    // Ensure foreground screen is awake
                    if (!utils.screen.isAwake()) {
                      utils.screen.wakeUp();
                      utils.human.sleep(300, 500);
                    }
                    const app = utils.ui.currentApp();
                    const nodes = utils.ui.dumpTree(0).slice(0, 35).map(n => ({
                      text: n.text,
                      desc: n.desc,
                      id: n.id,
                      clickable: n.clickable,
                      center: [Math.round((n.bounds.left + n.bounds.right)/2), Math.round((n.bounds.top + n.bounds.bottom)/2)]
                    }));
                    JSON.stringify({ awake: utils.screen.isAwake(), app, nodeCount: nodes.length, nodes });
                """.trimIndent()
            )
            saveScript(
                name = "human_scroll_read",
                description = "Human-like curved swipe scrolling on foreground screen to read visible text items.",
                tags = "ui,scroll,human,foreground",
                executionMode = "foreground",
                code = """
                    // Params: args.pages (default 2)
                    const pages = (typeof args !== 'undefined' && args.pages) ? Number(args.pages) : 2;
                    if (!utils.screen.isAwake()) utils.screen.wakeUp();
                    const sz = utils.screen.size();
                    const collected = [];
                    for (let i = 0; i < pages; i++) {
                      const texts = utils.ui.dumpTree(0).map(n => n.text).filter(Boolean);
                      collected.push({ page: i + 1, sample: texts.slice(0, 15) });
                      if (i < pages - 1) {
                        utils.human.swipe(
                          Math.round(sz.width * 0.52), Math.round(sz.height * 0.76),
                          Math.round(sz.width * 0.48), Math.round(sz.height * 0.28),
                          { durationMs: 380 }
                        );
                        utils.human.sleep(650, 1100);
                      }
                    }
                    JSON.stringify({ ok: true, pages: collected });
                """.trimIndent()
            )
            saveScript(
                name = "virtual_bg_template",
                description = "Safe on-demand background Virtual Display template: creates display, launches target pkg, captures screenshot, immediately destroys display.",
                tags = "virtual_display,background,template",
                executionMode = "virtual_on_demand",
                code = """
                    // Params: args.pkg (default com.android.settings)
                    const pkg = (typeof args !== 'undefined' && args.pkg) ? String(args.pkg) : 'com.android.settings';
                    const result = utils.display.withVirtual({ width: 720, height: 1600, dpi: 320 }, (displayId) => {
                      const launched = utils.app.launch(pkg, displayId);
                      utils.human.sleep(1200, 1600);
                      const shot = utils.screen.capture(displayId);
                      return { displayId, launched, shot };
                    });
                    // Virtual display is guaranteed destroyed here
                    JSON.stringify({ ok: true, result, remainingVirtualDisplays: utils.display.list().length });
                """.trimIndent()
            )
        }

        if (listSkillSummaries().isEmpty()) {
            saveSkill(
                name = "android-ui-human-automation",
                description = "Playbook for writing fast, low-risk, human-like UI automation JS scripts using utils.*",
                triggers = "ui,tap,swipe,script,virtual display,human",
                content = """
                    # Android UI Human-Like Automation Skill

                    ## Decision Rules
                    1. **Default Foreground**: Run on Display 0 unless the task is explicitly safe for background execution (non-financial, non-anti-fraud utility/info tasks).
                    2. **Active Wake-up**: Before foreground UI actions, check `utils.screen.isAwake()`. If false, call `utils.screen.wakeUp()`.
                    3. **On-Demand Virtual Display**: Always wrap background virtual screen tasks inside `utils.display.withVirtual(opts, (displayId) => { ... })` so the display is destroyed immediately upon exit. Never leave idle virtual displays running.
                    4. **Human-Like Primitives**:
                       - Prefer `utils.ui.waitFor({ textContains: "..." }, 8000)` + `utils.ui.clickNode(node)` over hardcoded coordinates.
                       - Always insert realistic pauses via `utils.human.sleep(300, 850)` between steps.
                       - Use `utils.human.swipe(x1, y1, x2, y2, { durationMs: 360 })` (Bezier curved hardware evdev swipe).
                    5. **Crystallize Reusable Workflows**: Once a multi-step UI flow succeeds, save it via `save_script` with clear `args` parameters so future invocations run in milliseconds with zero extra vision tokens.
                """.trimIndent()
            )
            saveSkill(
                name = "termux-and-system-ops",
                description = "Playbook for bridging Termux CLI tools, Root system control, and proxy-aware network ops.",
                triggers = "termux,shell,root,proxy,port,ssh,adb",
                content = """
                    # Termux & System Operations Skill

                    1. Use `utils.shell.termux("...")` or the `termux_exec` tool to leverage installed Linux packages inside `com.termux` without bloating the Android APK.
                    2. Use `utils.shell.exec("...", true)` for Root system inspection (`dumpsys`, `pm`, `am`, `settings`, `ss`, `iptables`).
                    3. Network calls via `utils.net.fetch(url)` automatically inherit the detected on-device proxy (e.g., `127.0.0.1:7890`).
                    4. Never run destructive system commands (`rm -rf /`, partition flashing, disabling SELinux) without explicit user confirmation via `request_confirmation`.
                """.trimIndent()
            )
        }
        if (readSkill("script-authoring-guide") == null) {
            saveSkill(
                name = "script-authoring-guide",
                description = "Standard guide for authoring reliable, human-like, reusable JS experience scripts with utils.*",
                triggers = "save_script,write script,create script,experience script,经验脚本,写脚本,自动化脚本",
                content = """
                    # 经验脚本撰写指引 (Experience Script Authoring Guide)

                    当你为某项可复用任务（尤其是 App 仿人 UI 操作）编写并沉淀持久化 JS 脚本时，请严格遵循以下工程规范：

                    ## 1. 脚本结构与参数约定
                    - **命名**：使用清晰的 `snake_case`，如 `app_search_feed`、`inbox_check_unread`。
                    - **参数化**：所有可变输入统一从全局 `args` 对象读取，并提供安全默认值：
                      ```js
                      const query = String((args && args.query) || "").trim();
                      const maxScrolls = Number((args && args.maxScrolls) || 2);
                      ```
                    - **返回值**：可直接 `return { ok: true, ... }`（引擎会自动 JSON 序列化），包含结构化结果、采集到的条目数组以及诊断信息，便于后续 Agent 消费。

                    ## 2. 执行模式与主动唤醒
                    - **社交/内容/电商/金融等高风控或 `FLAG_SECURE` App**：**默认在前台真实主屏 (`displayId = 0`) 执行**，严禁放入虚拟屏，敏感界面不落盘截屏。
                    - **主动唤醒**：前台 UI 操作开头必须检查：
                      ```js
                      if (!utils.screen.isAwake()) {
                        utils.screen.wakeUp();
                        utils.human.sleep(400, 700);
                      }
                      ```
                    - **安全后台工具类任务**：可在脚本内使用 `utils.display.withVirtual(opts, (displayId) => { ... })`，确保结束即毁；若仅需查看未读通知，优先 `utils.notify.list(pkg, keyword)` 零界面直读。

                    ## 3. 仿人快速操作与健壮控件定位
                    - **先等就绪再点击**：优先使用 `utils.flow.waitAppReady(displayId, pkg)` + `utils.ui.waitFor({ textContains / descContains / id }, timeoutMs)` + `utils.ui.clickNode(node)`；仅在无障碍节点缺失时按屏幕比例 `utils.screen.size()` 计算坐标。
                    - **自然节奏**：页面切换与操作之间通过 `utils.human.sleep(minMs, maxMs)` 保持自然节奏；滑动使用 `utils.human.swipe(x1, y1, x2, y2, { durationMs: 320 })`。
                    - **通用检索/阅读脚手架**：可直接复用 `utils.flow.runReadOrSearch({ pkg, mode, action, query, maxScrolls, searchMatchers })` 减少重复代码。

                    ## 4. 先实测、再定稿
                    - 写入脚本后，务必用 `run_script` 实际运行一次验证：如果某选择器未命中，检查实际 `utils.ui.dumpTree(displayId)` 节点，修正后通过 `save_script` 迭代新版本，直到稳定跑通。
                """.trimIndent()
            )
        }
    }
}

private class ExperienceDbHelper(context: Context) : SQLiteOpenHelper(context, "aaa_experience.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE scripts (
                name TEXT PRIMARY KEY,
                description TEXT NOT NULL,
                tags TEXT NOT NULL DEFAULT '',
                app_package TEXT NOT NULL DEFAULT '',
                execution_mode TEXT NOT NULL DEFAULT 'foreground',
                version INTEGER NOT NULL DEFAULT 1,
                run_count INTEGER NOT NULL DEFAULT 0,
                success_count INTEGER NOT NULL DEFAULT 0,
                avg_duration_ms INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE skills (
                name TEXT PRIMARY KEY,
                description TEXT NOT NULL,
                triggers TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE memory_kv (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE episodes (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                goal TEXT NOT NULL,
                outcome TEXT NOT NULL,
                success INTEGER NOT NULL,
                steps_summary TEXT NOT NULL,
                lessons TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}
