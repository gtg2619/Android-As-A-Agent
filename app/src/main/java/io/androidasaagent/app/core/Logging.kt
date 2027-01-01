package io.androidasaagent.app.core

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class LogEntry(
    val timestamp: String,
    val level: String,
    val tag: String,
    val message: String
)

object AgentLogger {
    private const val MAX_LOGS = 400
    private val lock = Any()
    private val buffer = ArrayDeque<LogEntry>(MAX_LOGS)
    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val formatter = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

    fun i(tag: String, msg: String) = append("I", tag, msg)
    fun w(tag: String, msg: String) = append("W", tag, msg)
    fun e(tag: String, msg: String, t: Throwable? = null) {
        val full = if (t != null) "$msg: ${t.message}" else msg
        append("E", tag, full)
        if (t != null) Log.e("AAA/$tag", msg, t)
    }

    private fun append(level: String, tag: String, msg: String) {
        when (level) {
            "I" -> Log.i("AAA/$tag", msg)
            "W" -> Log.w("AAA/$tag", msg)
            "E" -> Log.e("AAA/$tag", msg)
        }
        val entry = LogEntry(
            timestamp = formatter.get()!!.format(Date()),
            level = level,
            tag = tag,
            message = msg
        )
        synchronized(lock) {
            if (buffer.size >= MAX_LOGS) buffer.removeFirst()
            buffer.addLast(entry)
            _logs.value = buffer.toList()
        }
    }

    fun recent(limit: Int = 50): List<LogEntry> = synchronized(lock) {
        buffer.takeLast(limit)
    }
}
