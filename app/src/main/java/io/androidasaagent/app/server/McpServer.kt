package io.androidasaagent.app.server

import io.androidasaagent.app.BuildConfig
import io.androidasaagent.app.agent.AgentOrchestrator
import io.androidasaagent.app.agent.ToolRegistry
import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.core.AppConfig
import io.androidasaagent.app.daemon.DaemonManager
import io.androidasaagent.app.experience.ExperienceStore
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.sse.SSE
import io.ktor.server.sse.sse
import io.ktor.sse.ServerSentEvent
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Persistent LAN Agent Gateway implementing the Model Context Protocol (MCP) 2025-03-26 spec:
 * - POST /mcp           : Streamable HTTP MCP JSON-RPC 2.0 endpoint
 * - GET  /mcp/sse       : Legacy SSE MCP transport stream
 * - POST /mcp/messages  : Legacy SSE MCP client->server message endpoint
 * - GET  /health        : Lightweight health check
 * - POST /api/chat      : Conversational Agent invocation over LAN
 * - GET  /api/ports     : Live status of ADB, SSHD, Agent MCP, and Watchdog
 *
 * Network access is strictly limited to LAN/loopback by Root iptables (AAA_LAN_GUARD)
 * AND protected by Bearer Token authentication.
 */
class McpServer(
    private val config: AppConfig,
    private val toolRegistry: ToolRegistry,
    private val experienceStore: ExperienceStore,
    private val daemonManager: DaemonManager,
    private val orchestrator: AgentOrchestrator
) {
    companion object {
        private const val TAG = "McpServer"
        private const val MCP_PROTOCOL_VERSION = "2025-03-26"
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }
    private var server: EmbeddedServer<*, *>? = null
    private val sseSessions = ConcurrentHashMap<String, Channel<String>>()

    @Volatile
    var isRunning: Boolean = false
        private set

    fun start() {
        if (isRunning) return
        val port = config.agentPort
        try {
            server = embeddedServer(CIO, host = "0.0.0.0", port = port) {
                install(CORS) {
                    anyHost()
                    allowMethod(HttpMethod.Get)
                    allowMethod(HttpMethod.Post)
                    allowMethod(HttpMethod.Options)
                    allowHeader(HttpHeaders.Authorization)
                    allowHeader(HttpHeaders.ContentType)
                    allowHeader("Mcp-Session-Id")
                }
                install(SSE)

                routing {
                    get("/health") {
                        call.respondText(
                            """{"ok":true,"service":"Android-As-A-Agent","mcp":true,"port":$port}""",
                            ContentType.Application.Json
                        )
                    }

                    // Streamable HTTP MCP endpoint
                    post("/mcp") {
                        if (!checkAuth(call)) return@post
                        val body = call.receiveText()
                        val reply = handleJsonRpc(body)
                        if (reply == null) {
                            call.respondText("", ContentType.Application.Json, HttpStatusCode.Accepted)
                        } else {
                            call.respondText(reply, ContentType.Application.Json)
                        }
                    }

                    // Legacy SSE MCP transport
                    sse("/mcp/sse") {
                        val token = call.request.headers["Authorization"]?.removePrefix("Bearer ")?.trim()
                            ?: call.request.queryParameters["token"]
                        if (token != config.mcpToken) {
                            send(ServerSentEvent(data = """{"error":"Unauthorized"}""", event = "error"))
                            return@sse
                        }
                        val sessionId = UUID.randomUUID().toString()
                        val ch = Channel<String>(capacity = 32)
                        sseSessions[sessionId] = ch
                        try {
                            send(ServerSentEvent(data = "/mcp/messages?sessionId=$sessionId", event = "endpoint"))
                            for (msg in ch) {
                                send(ServerSentEvent(data = msg, event = "message"))
                            }
                        } finally {
                            sseSessions.remove(sessionId)
                            ch.close()
                        }
                    }

                    post("/mcp/messages") {
                        if (!checkAuth(call)) return@post
                        val sessionId = call.request.queryParameters["sessionId"].orEmpty()
                        val body = call.receiveText()
                        val reply = handleJsonRpc(body)
                        if (reply != null) {
                            sseSessions[sessionId]?.trySend(reply)
                        }
                        call.respondText("""{"accepted":true}""", ContentType.Application.Json, HttpStatusCode.Accepted)
                    }

                    // Companion LAN REST APIs
                    get("/api/ports") {
                        if (!checkAuth(call)) return@get
                        call.respondText(json.encodeToString(daemonManager.probeStatus()), ContentType.Application.Json)
                    }

                    get("/api/scripts") {
                        if (!checkAuth(call)) return@get
                        call.respondText(
                            json.encodeToString(experienceStore.listScripts(includeCode = false)),
                            ContentType.Application.Json
                        )
                    }

                    post("/api/chat") {
                        if (!checkAuth(call)) return@post
                        val body = call.receiveText()
                        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                        val prompt = obj?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (prompt.isBlank()) {
                            call.respondText("""{"error":"Missing message"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val turn = orchestrator.runTurn(prompt)
                        call.respondText(json.encodeToString(turn), ContentType.Application.Json)
                    }
                }
            }.start(wait = false)
            isRunning = true
            AgentLogger.i(TAG, "MCP & Agent LAN server listening on port $port")
        } catch (e: Exception) {
            AgentLogger.e(TAG, "Failed to start MCP server on port $port", e)
            isRunning = false
        }
    }

    fun stop() {
        runCatching { server?.stop(500, 1500) }
        server = null
        isRunning = false
        AgentLogger.i(TAG, "MCP server stopped")
    }

    private suspend fun checkAuth(call: ApplicationCall): Boolean {
        val bearer = call.request.headers["Authorization"]?.removePrefix("Bearer ")?.trim()
        val queryToken = call.request.queryParameters["token"]
        if (bearer == config.mcpToken || queryToken == config.mcpToken) return true
        call.respondText(
            """{"error":"Unauthorized: provide Authorization: Bearer <token>"}""",
            ContentType.Application.Json,
            HttpStatusCode.Unauthorized
        )
        return false
    }

    private suspend fun handleJsonRpc(raw: String): String? {
        val req = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return rpcError(JsonNull, -32700, "Parse error")

        val id: JsonElement = req["id"] ?: JsonNull
        val method = req["method"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val params = req["params"]?.jsonObject ?: buildJsonObject {}

        // Notifications have no id and expect no response body
        if (method.startsWith("notifications/")) return null

        return when (method) {
            "initialize" -> {
                val result = buildJsonObject {
                    put("protocolVersion", MCP_PROTOCOL_VERSION)
                    put("capabilities", buildJsonObject {
                        put("tools", buildJsonObject { put("listChanged", true) })
                        put("resources", buildJsonObject { put("listChanged", true) })
                    })
                    put("serverInfo", buildJsonObject {
                        put("name", "Android-As-A-Agent")
                        put("version", BuildConfig.VERSION_NAME)
                    })
                }
                rpcResult(id, result)
            }

            "ping" -> rpcResult(id, buildJsonObject {})

            "tools/list" -> {
                val toolsArr = buildJsonArray {
                    for (t in toolRegistry.allSpecs()) {
                        add(buildJsonObject {
                            put("name", t.name)
                            put("description", t.description)
                            put("inputSchema", t.parametersSchema)
                        })
                    }
                }
                rpcResult(id, buildJsonObject { put("tools", toolsArr) })
            }

            "tools/call" -> {
                val toolName = params["name"]?.jsonPrimitive?.contentOrNull
                    ?: return rpcError(id, -32602, "Missing tool name")
                val argsObj = params["arguments"]?.jsonObject ?: buildJsonObject {}
                val exec = toolRegistry.execute(toolName, argsObj.toString())
                val result = buildJsonObject {
                    put("isError", !exec.ok)
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", exec.output)
                        })
                    })
                }
                rpcResult(id, result)
            }

            "resources/list" -> {
                val resArr = buildJsonArray {
                    for (s in experienceStore.listScripts(includeCode = false)) {
                        add(buildJsonObject {
                            put("uri", "aaa://scripts/${s.name}")
                            put("name", "script:${s.name}")
                            put("description", s.description)
                            put("mimeType", "application/javascript")
                        })
                    }
                    for (sk in experienceStore.listSkillSummaries()) {
                        add(buildJsonObject {
                            put("uri", "aaa://skills/${sk.name}")
                            put("name", "skill:${sk.name}")
                            put("description", sk.description)
                            put("mimeType", "text/markdown")
                        })
                    }
                }
                rpcResult(id, buildJsonObject { put("resources", resArr) })
            }

            "resources/read" -> {
                val uri = params["uri"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val text = when {
                    uri.startsWith("aaa://scripts/") -> experienceStore.getScript(uri.removePrefix("aaa://scripts/"))?.code
                    uri.startsWith("aaa://skills/") -> experienceStore.readSkill(uri.removePrefix("aaa://skills/"))
                    else -> null
                } ?: return rpcError(id, -32602, "Resource not found: $uri")

                val mime = if (uri.startsWith("aaa://scripts/")) "application/javascript" else "text/markdown"
                rpcResult(id, buildJsonObject {
                    put("contents", buildJsonArray {
                        add(buildJsonObject {
                            put("uri", uri)
                            put("mimeType", mime)
                            put("text", text)
                        })
                    })
                })
            }

            else -> rpcError(id, -32601, "Method not found: $method")
        }
    }

    private fun rpcResult(id: JsonElement, result: JsonObject): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }.toString()

    private fun rpcError(id: JsonElement, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("error", buildJsonObject {
            put("code", code)
            put("message", message)
        })
    }.toString()
}
