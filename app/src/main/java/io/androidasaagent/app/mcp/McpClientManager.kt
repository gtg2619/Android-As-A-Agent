package io.androidasaagent.app.mcp

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.androidasaagent.app.agent.ToolSpec
import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.core.AppConfig
import io.androidasaagent.app.core.ProxyDetector
import io.androidasaagent.app.core.ProxyInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.util.UUID

@Serializable
data class ExternalMcpServer(
    val id: String = "mcp_" + UUID.randomUUID().toString().take(8),
    val name: String,
    val url: String,
    val authToken: String = "",
    val enabled: Boolean = true,
    val tools: List<ToolSpec> = emptyList(),
    val lastSyncStatus: String = "Not synced",
    val lastSyncedAt: Long = 0L
)

/**
 * Bidirectional MCP Client (P0-5): connects to external Streamable HTTP MCP Servers
 * (LAN PC, cloud tools, GitHub/Notion MCP gateways) and exposes their tools directly to the Agent.
 */
class McpClientManager(
    private val context: Context,
    private val config: AppConfig
) {
    companion object {
        private const val TAG = "McpClient"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private val dbHelper = McpClientDbHelper(context)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }

    fun listServers(): List<ExternalMcpServer> {
        val out = mutableListOf<ExternalMcpServer>()
        dbHelper.readableDatabase.query("mcp_servers", null, null, null, null, null, "name ASC").use { c ->
            while (c.moveToNext()) {
                val toolsJson = c.getString(c.getColumnIndexOrThrow("tools_json"))
                val tools = runCatching { json.decodeFromString<List<ToolSpec>>(toolsJson) }.getOrDefault(emptyList())
                out.add(
                    ExternalMcpServer(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        name = c.getString(c.getColumnIndexOrThrow("name")),
                        url = c.getString(c.getColumnIndexOrThrow("url")),
                        authToken = c.getString(c.getColumnIndexOrThrow("auth_token")),
                        enabled = c.getInt(c.getColumnIndexOrThrow("enabled")) == 1,
                        tools = tools,
                        lastSyncStatus = c.getString(c.getColumnIndexOrThrow("last_sync_status")),
                        lastSyncedAt = c.getLong(c.getColumnIndexOrThrow("last_synced_at"))
                    )
                )
            }
        }
        return out
    }

    fun saveServer(server: ExternalMcpServer): ExternalMcpServer {
        val cv = ContentValues().apply {
            put("id", server.id)
            put("name", server.name.trim())
            put("url", server.url.trim())
            put("auth_token", server.authToken.trim())
            put("enabled", if (server.enabled) 1 else 0)
            put("tools_json", json.encodeToString(server.tools))
            put("last_sync_status", server.lastSyncStatus)
            put("last_synced_at", server.lastSyncedAt)
        }
        dbHelper.writableDatabase.insertWithOnConflict("mcp_servers", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return server
    }

    fun deleteServer(id: String): Boolean =
        dbHelper.writableDatabase.delete("mcp_servers", "id = ?", arrayOf(id)) > 0

    fun setEnabled(id: String, enabled: Boolean) {
        val cv = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        dbHelper.writableDatabase.update("mcp_servers", cv, "id = ?", arrayOf(id))
    }

    /**
     * Returns all external MCP tools prefixed as `mcp_<serverSlug>__<toolName>`.
     */
    fun exposedToolSpecs(): List<ToolSpec> {
        val out = mutableListOf<ToolSpec>()
        for (srv in listServers().filter { it.enabled }) {
            val slug = slugify(srv.name)
            for (t in srv.tools) {
                out.add(
                    t.copy(
                        name = "mcp_${slug}__${t.name}",
                        description = "[MCP:${srv.name}] ${t.description}"
                    )
                )
            }
        }
        return out
    }

    suspend fun syncServerTools(serverId: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val srv = listServers().firstOrNull { it.id == serverId }
            ?: return@withContext false to "Server not found"
        try {
            // 1) MCP initialize handshake
            val initBody = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 1)
                put("method", "initialize")
                put("params", buildJsonObject {
                    put("protocolVersion", "2025-03-26")
                    put("capabilities", buildJsonObject {})
                    put("clientInfo", buildJsonObject {
                        put("name", "Android-As-A-Agent")
                        put("version", "0.2.0")
                    })
                })
            }.toString()
            postRpc(srv, initBody)

            // 2) List tools
            val listBody = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 2)
                put("method", "tools/list")
                put("params", buildJsonObject {})
            }.toString()
            val raw = postRpc(srv, listBody)
            val root = json.parseToJsonElement(raw).jsonObject
            val err = root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
            if (err != null) {
                saveServer(srv.copy(lastSyncStatus = "RPC Error: $err", lastSyncedAt = System.currentTimeMillis()))
                return@withContext false to "RPC Error: $err"
            }
            val arr = root["result"]?.jsonObject?.get("tools")?.jsonArray ?: emptyList()
            val parsed = arr.mapNotNull { el ->
                val obj = el.jsonObject
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val schema = obj["inputSchema"]?.jsonObject ?: buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {})
                }
                ToolSpec(name = name, description = desc, parametersSchema = schema)
            }
            saveServer(
                srv.copy(
                    tools = parsed,
                    lastSyncStatus = "Synced ${parsed.size} tools",
                    lastSyncedAt = System.currentTimeMillis()
                )
            )
            AgentLogger.i(TAG, "Synced ${parsed.size} tools from external MCP '${srv.name}'")
            true to "Synced ${parsed.size} tools from ${srv.name}"
        } catch (e: Exception) {
            val msg = e.message ?: "sync failed"
            saveServer(srv.copy(lastSyncStatus = "Failed: $msg", lastSyncedAt = System.currentTimeMillis()))
            AgentLogger.e(TAG, "Sync failed for ${srv.name}", e)
            false to msg
        }
    }

    suspend fun callExternalTool(prefixedName: String, argumentsJson: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val body = prefixedName.removePrefix("mcp_")
        val sep = body.indexOf("__")
        if (sep <= 0) return@withContext false to "Invalid MCP tool name: $prefixedName"
        val slug = body.substring(0, sep)
        val rawToolName = body.substring(sep + 2)
        val srv = listServers().firstOrNull { it.enabled && slugify(it.name) == slug }
            ?: return@withContext false to "External MCP server '$slug' not found or disabled"

        return@withContext try {
            val argsEl = runCatching { json.parseToJsonElement(argumentsJson) }.getOrDefault(buildJsonObject {})
            val rpc = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", System.currentTimeMillis())
                put("method", "tools/call")
                put("params", buildJsonObject {
                    put("name", rawToolName)
                    put("arguments", argsEl)
                })
            }.toString()
            val raw = postRpc(srv, rpc)
            val root = json.parseToJsonElement(raw).jsonObject
            root["error"]?.let { return@withContext false to it.toString() }
            val result = root["result"]?.jsonObject
            val isError = result?.get("isError")?.jsonPrimitive?.contentOrNull == "true"
            val text = result?.get("content")?.jsonArray?.mapNotNull {
                it.jsonObject["text"]?.jsonPrimitive?.contentOrNull
            }?.joinToString("\n")?.ifBlank { result.toString() } ?: raw
            (!isError) to text
        } catch (e: Exception) {
            false to "MCP call failed: ${e.message}"
        }
    }

    private suspend fun postRpc(srv: ExternalMcpServer, payload: String): String {
        val isLan = isLocalOrPrivateUrl(srv.url)
        val proxyInfo = if (isLan) ProxyInfo(false, source = "lan_direct") else ProxyDetector.detect(context, config)
        val client = ProxyDetector.buildOkHttpClient(proxyInfo, timeoutSec = 45)
        val rb = Request.Builder()
            .url(srv.url)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .post(payload.toRequestBody(JSON_MEDIA))
        if (srv.authToken.isNotBlank()) {
            rb.header("Authorization", "Bearer ${srv.authToken}")
        }
        client.newCall(rb.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}: ${body.take(300)}")
            }
            // Support servers responding with SSE data line
            if (body.trimStart().startsWith("data:") || body.contains("\ndata:")) {
                val lastData = body.lineSequence()
                    .filter { it.startsWith("data:") }
                    .map { it.removePrefix("data:").trim() }
                    .lastOrNull { it.startsWith("{") }
                if (lastData != null) return lastData
            }
            return body
        }
    }

    private fun isLocalOrPrivateUrl(url: String): Boolean {
        val host = runCatching { URI(url).host.orEmpty() }.getOrDefault("")
        return host == "localhost" || host == "127.0.0.1" || host.startsWith("192.168.") ||
            host.startsWith("10.") || host.startsWith("100.") || host.matches(Regex("""^172\.(1[6-9]|2\d|3[01])\..*"""))
    }

    private fun slugify(name: String): String =
        name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "srv" }
}

private class McpClientDbHelper(context: Context) : SQLiteOpenHelper(context, "aaa_mcp_clients.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE mcp_servers (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                url TEXT NOT NULL,
                auth_token TEXT NOT NULL DEFAULT '',
                enabled INTEGER NOT NULL DEFAULT 1,
                tools_json TEXT NOT NULL DEFAULT '[]',
                last_sync_status TEXT NOT NULL DEFAULT '',
                last_synced_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}
