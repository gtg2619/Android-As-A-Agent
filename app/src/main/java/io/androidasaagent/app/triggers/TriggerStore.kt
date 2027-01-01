package io.androidasaagent.app.triggers

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class TriggerType {
    INTERVAL,               // condition = minutes (e.g., "30")
    DAILY_TIME,             // condition = "HH:mm" (e.g., "08:30")
    NOTIFICATION,           // condition = "package|keyword" (either can be empty)
    CHARGING_CONNECTED,
    CHARGING_DISCONNECTED,
    WIFI_CONNECTED
}

@Serializable
enum class TriggerActionType {
    RUN_SCRIPT,             // actionTarget = saved script name
    RUN_AGENT               // actionTarget = natural language prompt
}

@Serializable
data class AutomationTrigger(
    val id: String = "trg_" + UUID.randomUUID().toString().take(8),
    val name: String,
    val type: TriggerType,
    val condition: String = "",
    val actionType: TriggerActionType,
    val actionTarget: String,
    val enabled: Boolean = true,
    val triggerCount: Int = 0,
    val lastTriggeredAt: Long = 0L,
    val lastResult: String = ""
)

class TriggerStore(context: Context) {
    private val dbHelper = TriggerDbHelper(context)

    fun listTriggers(): List<AutomationTrigger> {
        val list = mutableListOf<AutomationTrigger>()
        dbHelper.readableDatabase.query("triggers", null, null, null, null, null, "enabled DESC, name ASC").use { c ->
            while (c.moveToNext()) {
                list.add(
                    AutomationTrigger(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        name = c.getString(c.getColumnIndexOrThrow("name")),
                        type = runCatching { TriggerType.valueOf(c.getString(c.getColumnIndexOrThrow("type"))) }
                            .getOrDefault(TriggerType.INTERVAL),
                        condition = c.getString(c.getColumnIndexOrThrow("condition")),
                        actionType = runCatching { TriggerActionType.valueOf(c.getString(c.getColumnIndexOrThrow("action_type"))) }
                            .getOrDefault(TriggerActionType.RUN_SCRIPT),
                        actionTarget = c.getString(c.getColumnIndexOrThrow("action_target")),
                        enabled = c.getInt(c.getColumnIndexOrThrow("enabled")) == 1,
                        triggerCount = c.getInt(c.getColumnIndexOrThrow("trigger_count")),
                        lastTriggeredAt = c.getLong(c.getColumnIndexOrThrow("last_triggered_at")),
                        lastResult = c.getString(c.getColumnIndexOrThrow("last_result"))
                    )
                )
            }
        }
        return list
    }

    fun saveTrigger(t: AutomationTrigger): AutomationTrigger {
        val cv = ContentValues().apply {
            put("id", t.id)
            put("name", t.name)
            put("type", t.type.name)
            put("condition", t.condition)
            put("action_type", t.actionType.name)
            put("action_target", t.actionTarget)
            put("enabled", if (t.enabled) 1 else 0)
            put("trigger_count", t.triggerCount)
            put("last_triggered_at", t.lastTriggeredAt)
            put("last_result", t.lastResult)
        }
        dbHelper.writableDatabase.insertWithOnConflict("triggers", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return t
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val cv = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        dbHelper.writableDatabase.update("triggers", cv, "id = ?", arrayOf(id))
    }

    fun recordFired(id: String, result: String) {
        val existing = listTriggers().firstOrNull { it.id == id } ?: return
        val cv = ContentValues().apply {
            put("trigger_count", existing.triggerCount + 1)
            put("last_triggered_at", System.currentTimeMillis())
            put("last_result", result.take(300))
        }
        dbHelper.writableDatabase.update("triggers", cv, "id = ?", arrayOf(id))
    }

    fun deleteTrigger(id: String): Boolean =
        dbHelper.writableDatabase.delete("triggers", "id = ?", arrayOf(id)) > 0
}

private class TriggerDbHelper(context: Context) : SQLiteOpenHelper(context, "aaa_triggers.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE triggers (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                type TEXT NOT NULL,
                condition TEXT NOT NULL DEFAULT '',
                action_type TEXT NOT NULL,
                action_target TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                trigger_count INTEGER NOT NULL DEFAULT 0,
                last_triggered_at INTEGER NOT NULL DEFAULT 0,
                last_result TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}
