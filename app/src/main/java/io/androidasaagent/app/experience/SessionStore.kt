package io.androidasaagent.app.experience

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.androidasaagent.app.agent.ChatMessageItem
import io.androidasaagent.app.agent.LlmMessage
import io.androidasaagent.app.agent.ProcessStep
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class ChatSessionSummary(
    val id: String,
    val title: String,
    val preview: String = "",
    val messageCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val lastActiveAt: Long = System.currentTimeMillis()
)

class SessionStore(context: Context) {
    private val dbHelper = SessionDbHelper(context)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }

    fun listSessions(): List<ChatSessionSummary> {
        val list = mutableListOf<ChatSessionSummary>()
        dbHelper.readableDatabase.query(
            "sessions",
            null,
            null,
            null,
            null,
            null,
            "last_active_at DESC"
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    ChatSessionSummary(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        title = c.getString(c.getColumnIndexOrThrow("title")),
                        preview = c.getString(c.getColumnIndexOrThrow("preview")),
                        messageCount = c.getInt(c.getColumnIndexOrThrow("message_count")),
                        createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
                        lastActiveAt = c.getLong(c.getColumnIndexOrThrow("last_active_at"))
                    )
                )
            }
        }
        return list
    }

    fun createSession(title: String = "新对话"): ChatSessionSummary {
        val now = System.currentTimeMillis()
        val id = "sess_" + UUID.randomUUID().toString().take(8)
        val cv = ContentValues().apply {
            put("id", id)
            put("title", title)
            put("preview", "")
            put("message_count", 0)
            put("created_at", now)
            put("last_active_at", now)
            put("llm_history_json", "[]")
        }
        dbHelper.writableDatabase.insert("sessions", null, cv)
        return ChatSessionSummary(id, title, "", 0, now, now)
    }

    fun loadMessages(sessionId: String): List<ChatMessageItem> {
        val list = mutableListOf<ChatMessageItem>()
        dbHelper.readableDatabase.query(
            "messages",
            null,
            "session_id = ?",
            arrayOf(sessionId),
            null,
            null,
            "timestamp ASC, seq ASC"
        ).use { c ->
            while (c.moveToNext()) {
                val stepsJson = c.getString(c.getColumnIndexOrThrow("steps_json"))
                val steps = runCatching { json.decodeFromString<List<ProcessStep>>(stepsJson) }.getOrDefault(emptyList())
                list.add(
                    ChatMessageItem(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        isUser = c.getInt(c.getColumnIndexOrThrow("is_user")) == 1,
                        content = c.getString(c.getColumnIndexOrThrow("content")),
                        steps = steps,
                        isStreaming = false,
                        totalDurationMs = c.getLong(c.getColumnIndexOrThrow("total_duration_ms")),
                        timestamp = c.getLong(c.getColumnIndexOrThrow("timestamp"))
                    )
                )
            }
        }
        return list
    }

    fun loadLlmHistory(sessionId: String): MutableList<LlmMessage> {
        dbHelper.readableDatabase.query(
            "sessions",
            arrayOf("llm_history_json"),
            "id = ?",
            arrayOf(sessionId),
            null,
            null,
            null
        ).use { c ->
            if (!c.moveToFirst()) return mutableListOf()
            val raw = c.getString(0).orEmpty()
            return runCatching { json.decodeFromString<List<LlmMessage>>(raw).toMutableList() }
                .getOrDefault(mutableListOf())
        }
    }

    fun saveSessionState(
        sessionId: String,
        messages: List<ChatMessageItem>,
        llmHistory: List<LlmMessage>,
        titleHint: String? = null
    ) {
        val db = dbHelper.writableDatabase
        val now = System.currentTimeMillis()
        val firstUser = messages.firstOrNull { it.isUser }?.content?.trim().orEmpty()
        val lastContent = messages.lastOrNull { it.content.isNotBlank() }?.content?.trim().orEmpty()
        val computedTitle = (titleHint ?: firstUser.take(28)).ifBlank { "新对话" }

        db.beginTransaction()
        try {
            // Upsert session metadata
            val existing = db.query("sessions", arrayOf("created_at"), "id = ?", arrayOf(sessionId), null, null, null)
            val createdAt = existing.use { if (it.moveToFirst()) it.getLong(0) else now }

            val trimmedHistory = llmHistory.takeLast(40).map { it.copy(imageBase64 = null) }
            val sCv = ContentValues().apply {
                put("id", sessionId)
                put("title", computedTitle)
                put("preview", lastContent.replace("\n", " ").take(72))
                put("message_count", messages.size)
                put("created_at", createdAt)
                put("last_active_at", now)
                put("llm_history_json", json.encodeToString(trimmedHistory))
            }
            db.insertWithOnConflict("sessions", null, sCv, SQLiteDatabase.CONFLICT_REPLACE)

            db.delete("messages", "session_id = ?", arrayOf(sessionId))
            messages.forEachIndexed { idx, m ->
                val mCv = ContentValues().apply {
                    put("id", m.id)
                    put("session_id", sessionId)
                    put("seq", idx)
                    put("is_user", if (m.isUser) 1 else 0)
                    put("content", m.content)
                    put("steps_json", json.encodeToString(m.steps))
                    put("total_duration_ms", m.totalDurationMs)
                    put("timestamp", m.timestamp)
                }
                db.insertWithOnConflict("messages", null, mCv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteSession(sessionId: String) {
        val db = dbHelper.writableDatabase
        db.delete("messages", "session_id = ?", arrayOf(sessionId))
        db.delete("sessions", "id = ?", arrayOf(sessionId))
    }

    fun renameSession(sessionId: String, newTitle: String) {
        val cv = ContentValues().apply { put("title", newTitle.trim().take(48)) }
        dbHelper.writableDatabase.update("sessions", cv, "id = ?", arrayOf(sessionId))
    }
}

private class SessionDbHelper(context: Context) : SQLiteOpenHelper(context, "aaa_sessions.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE sessions (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                preview TEXT NOT NULL DEFAULT '',
                message_count INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                last_active_at INTEGER NOT NULL,
                llm_history_json TEXT NOT NULL DEFAULT '[]'
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE messages (
                id TEXT PRIMARY KEY,
                session_id TEXT NOT NULL,
                seq INTEGER NOT NULL,
                is_user INTEGER NOT NULL,
                content TEXT NOT NULL,
                steps_json TEXT NOT NULL DEFAULT '[]',
                total_duration_ms INTEGER NOT NULL DEFAULT 0,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_messages_session ON messages(session_id, seq)")
        db.execSQL("CREATE INDEX idx_sessions_active ON sessions(last_active_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}
