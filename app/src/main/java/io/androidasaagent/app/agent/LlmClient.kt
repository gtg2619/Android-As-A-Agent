package io.androidasaagent.app.agent

import android.content.Context
import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.core.AppConfig
import io.androidasaagent.app.core.LlmProvider
import io.androidasaagent.app.core.ProxyDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
data class ToolSpec(
    val name: String,
    val description: String,
    val parametersSchema: JsonObject
)

@Serializable
data class ToolCallRequest(
    val id: String,
    val name: String,
    val argumentsJson: String
)

@Serializable
data class LlmMessage(
    val role: String, // "system" | "user" | "assistant" | "tool"
    val content: String = "",
    val reasoningContent: String = "",
    val toolCalls: List<ToolCallRequest> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    val imageBase64: String? = null,
    val imageMimeType: String = "image/jpeg"
)

data class LlmResponse(
    val text: String,
    val reasoning: String = "",
    val toolCalls: List<ToolCallRequest> = emptyList(),
    val error: String? = null
)

interface StreamListener {
    fun onTextDelta(delta: String) {}
    fun onReasoningDelta(delta: String) {}
}

class LlmClient(
    private val context: Context,
    private val config: AppConfig
) {
    companion object {
        private const val TAG = "LlmClient"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun ping(providerOverride: LlmProvider? = null): Triple<Boolean, Long, String> = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val res = chatStream(
            systemPrompt = "Reply with OK only.",
            messages = listOf(LlmMessage(role = "user", content = "ping")),
            tools = emptyList(),
            providerOverride = providerOverride
        )
        val dur = System.currentTimeMillis() - t0
        if (res.error != null) {
            Triple(false, dur, res.error)
        } else {
            Triple(true, dur, res.text.take(60).ifBlank { "OK" })
        }
    }

    suspend fun chatStream(
        systemPrompt: String,
        messages: List<LlmMessage>,
        tools: List<ToolSpec>,
        providerOverride: LlmProvider? = null,
        listener: StreamListener? = null
    ): LlmResponse = withContext(Dispatchers.IO) {
        val provider = providerOverride ?: config.activeProvider
        val apiKey = config.getApiKey(provider)
        if (apiKey.isBlank()) {
            return@withContext LlmResponse(
                text = "",
                error = "未配置 ${provider.displayName} API Key，请前往 Settings 配置。"
            )
        }
        val model = config.getModel(provider)
        val baseUrl = config.getBaseUrl(provider).trimEnd('/')
        val proxyInfo = ProxyDetector.detect(context, config)
        val client = ProxyDetector.buildOkHttpClient(proxyInfo, timeoutSec = 120)

        var lastErr: Exception? = null
        for (attempt in 0..1) {
            try {
                val res = when (provider) {
                    LlmProvider.GEMINI -> callGeminiStream(client, baseUrl, model, apiKey, systemPrompt, messages, tools, listener)
                    LlmProvider.OPENAI, LlmProvider.DEEPSEEK ->
                        callOpenAiCompatibleStream(client, baseUrl, model, apiKey, systemPrompt, messages, tools, listener)
                }
                // Graceful fallback if a text-only model rejects multimodal image_url parts
                if (res.error != null && messages.any { !it.imageBase64.isNullOrBlank() } &&
                    (res.error.contains("image", ignoreCase = true) || res.error.contains("multimodal", ignoreCase = true) || res.error.contains("HTTP 400"))
                ) {
                    AgentLogger.w(TAG, "Model rejected image payload; retrying as text-only fallback")
                    val textOnly = messages.map { m ->
                        if (!m.imageBase64.isNullOrBlank()) {
                            m.copy(
                                content = m.content + "\n[Note: Current model does not accept raw image attachments; rely on UI tree or switch to Gemini/GPT-4o for VLM vision.]",
                                imageBase64 = null
                            )
                        } else m
                    }
                    return@withContext when (provider) {
                        LlmProvider.GEMINI -> callGeminiStream(client, baseUrl, model, apiKey, systemPrompt, textOnly, tools, listener)
                        LlmProvider.OPENAI, LlmProvider.DEEPSEEK ->
                            callOpenAiCompatibleStream(client, baseUrl, model, apiKey, systemPrompt, textOnly, tools, listener)
                    }
                }
                return@withContext res
            } catch (e: java.io.IOException) {
                lastErr = e
                AgentLogger.w(TAG, "${provider.displayName} transient network error (attempt ${attempt + 1}): ${e.message}")
                if (attempt == 0) Thread.sleep(600)
            } catch (e: Exception) {
                AgentLogger.e(TAG, "${provider.displayName} request error", e)
                return@withContext LlmResponse(text = "", error = "${provider.displayName} 请求异常: ${e.message}")
            }
        }
        LlmResponse(text = "", error = "${provider.displayName} 网络异常: ${lastErr?.message}")
    }

    private fun callOpenAiCompatibleStream(
        client: okhttp3.OkHttpClient,
        baseUrl: String,
        model: String,
        apiKey: String,
        systemPrompt: String,
        messages: List<LlmMessage>,
        tools: List<ToolSpec>,
        listener: StreamListener?
    ): LlmResponse {
        val msgArray = buildJsonArray {
            add(buildJsonObject {
                put("role", "system")
                put("content", systemPrompt)
            })
            for (m in messages) {
                add(buildJsonObject {
                    put("role", m.role)
                    if (m.role == "tool") {
                        put("tool_call_id", m.toolCallId ?: "call_0")
                        put("content", m.content)
                    } else if (m.role == "assistant" && m.toolCalls.isNotEmpty()) {
                        put("content", m.content)
                        if (m.reasoningContent.isNotBlank()) {
                            put("reasoning_content", m.reasoningContent)
                        }
                        put("tool_calls", buildJsonArray {
                            for (tc in m.toolCalls) {
                                add(buildJsonObject {
                                    put("id", tc.id)
                                    put("type", "function")
                                    put("function", buildJsonObject {
                                        put("name", tc.name)
                                        put("arguments", tc.argumentsJson)
                                    })
                                })
                            }
                        })
                    } else if (m.role == "user" && !m.imageBase64.isNullOrBlank()) {
                        put("content", buildJsonArray {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", m.content.ifBlank { "Analyze this Android screenshot." })
                            })
                            add(buildJsonObject {
                                put("type", "image_url")
                                put("image_url", buildJsonObject {
                                    put("url", "data:${m.imageMimeType};base64,${m.imageBase64}")
                                })
                            })
                        })
                    } else {
                        put("content", m.content)
                    }
                })
            }
        }

        val payload = buildJsonObject {
            put("model", model)
            put("messages", msgArray)
            put("stream", true)
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    for (t in tools) {
                        add(buildJsonObject {
                            put("type", "function")
                            put("function", buildJsonObject {
                                put("name", t.name)
                                put("description", t.description)
                                put("parameters", t.parametersSchema)
                            })
                        })
                    }
                })
                put("tool_choice", "auto")
            }
        }

        val req = Request.Builder()
            .url("$baseUrl/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "text/event-stream")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val bodyStr = resp.body?.string().orEmpty()
                return LlmResponse(text = "", error = "HTTP ${resp.code}: ${bodyStr.take(500)}")
            }
            val contentType = resp.header("Content-Type").orEmpty()
            // Handle gateways that ignore stream=true and return plain JSON
            if (contentType.contains("application/json", ignoreCase = true)) {
                val bodyStr = resp.body?.string().orEmpty()
                return parseOpenAiSingleJson(bodyStr, listener)
            }

            val textBuf = StringBuilder()
            val reasonBuf = StringBuilder()
            val tcIds = linkedMapOf<Int, String>()
            val tcNames = linkedMapOf<Int, StringBuilder>()
            val tcArgs = linkedMapOf<Int, StringBuilder>()

            resp.body?.source()?.let { source ->
                while (!source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data.isEmpty() || data == "[DONE]") continue

                    val chunk = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                    val delta = chunk["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("delta")?.jsonObject ?: continue

                    delta["content"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { d ->
                        textBuf.append(d)
                        listener?.onTextDelta(d)
                    }
                    delta["reasoning_content"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { r ->
                        reasonBuf.append(r)
                        listener?.onReasoningDelta(r)
                    }
                    delta["tool_calls"]?.jsonArray?.forEach { el ->
                        val obj = el.jsonObject
                        val idx = obj["index"]?.jsonPrimitive?.intOrNull ?: 0
                        obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { tcIds[idx] = it }
                        val fn = obj["function"]?.jsonObject
                        fn?.get("name")?.jsonPrimitive?.contentOrNull?.let { n ->
                            tcNames.getOrPut(idx) { StringBuilder() }.append(n)
                        }
                        fn?.get("arguments")?.jsonPrimitive?.contentOrNull?.let { a ->
                            tcArgs.getOrPut(idx) { StringBuilder() }.append(a)
                        }
                    }
                }
            }

            val calls = tcNames.keys.sorted().mapNotNull { idx ->
                val name = tcNames[idx]?.toString().orEmpty()
                if (name.isBlank()) return@mapNotNull null
                ToolCallRequest(
                    id = tcIds[idx] ?: "call_${System.nanoTime()}_$idx",
                    name = name,
                    argumentsJson = tcArgs[idx]?.toString()?.ifBlank { "{}" } ?: "{}"
                )
            }
            return LlmResponse(
                text = textBuf.toString(),
                reasoning = reasonBuf.toString(),
                toolCalls = calls
            )
        }
    }

    private fun parseOpenAiSingleJson(bodyStr: String, listener: StreamListener?): LlmResponse {
        val root = json.parseToJsonElement(bodyStr).jsonObject
        val msg = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
            ?: return LlmResponse(text = "", error = "Empty response choices")
        val text = msg["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val reasoning = msg["reasoning_content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (reasoning.isNotBlank()) listener?.onReasoningDelta(reasoning)
        if (text.isNotBlank()) listener?.onTextDelta(text)
        val toolCalls = msg["tool_calls"]?.jsonArray?.mapIndexedNotNull { idx, el ->
            val obj = el.jsonObject
            val fn = obj["function"]?.jsonObject ?: return@mapIndexedNotNull null
            val name = fn["name"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
            val args = fn["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}"
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "call_$idx"
            ToolCallRequest(id = id, name = name, argumentsJson = args)
        }.orEmpty()
        return LlmResponse(text = text, reasoning = reasoning, toolCalls = toolCalls)
    }

    private fun callGeminiStream(
        client: okhttp3.OkHttpClient,
        baseUrl: String,
        model: String,
        apiKey: String,
        systemPrompt: String,
        messages: List<LlmMessage>,
        tools: List<ToolSpec>,
        listener: StreamListener?
    ): LlmResponse {
        val contents = buildJsonArray {
            for (m in messages) {
                when (m.role) {
                    "user" -> add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            if (m.content.isNotBlank()) {
                                add(buildJsonObject { put("text", m.content) })
                            }
                            if (!m.imageBase64.isNullOrBlank()) {
                                add(buildJsonObject {
                                    put("inlineData", buildJsonObject {
                                        put("mimeType", m.imageMimeType)
                                        put("data", m.imageBase64)
                                    })
                                })
                            }
                        })
                    })
                    "assistant" -> add(buildJsonObject {
                        put("role", "model")
                        put("parts", buildJsonArray {
                            if (m.content.isNotBlank()) add(buildJsonObject { put("text", m.content) })
                            for (tc in m.toolCalls) {
                                val argsObj: JsonElement = runCatching { json.parseToJsonElement(tc.argumentsJson) }
                                    .getOrDefault(buildJsonObject {})
                                add(buildJsonObject {
                                    put("functionCall", buildJsonObject {
                                        put("name", tc.name)
                                        put("args", argsObj)
                                    })
                                })
                            }
                        })
                    })
                    "tool" -> add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject {
                                put("functionResponse", buildJsonObject {
                                    put("name", m.toolName ?: "tool")
                                    put("response", buildJsonObject { put("result", m.content) })
                                })
                            })
                        })
                    })
                }
            }
        }

        val payload = buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray { add(buildJsonObject { put("text", systemPrompt) }) })
            })
            put("contents", contents)
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    add(buildJsonObject {
                        put("functionDeclarations", buildJsonArray {
                            for (t in tools) {
                                add(buildJsonObject {
                                    put("name", t.name)
                                    put("description", t.description)
                                    put("parameters", stripUnsupportedGeminiSchemaFields(t.parametersSchema))
                                })
                            }
                        })
                    })
                })
            }
        }

        val url = "$baseUrl/v1beta/models/$model:streamGenerateContent?alt=sse&key=$apiKey"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "text/event-stream")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val bodyStr = resp.body?.string().orEmpty()
                return LlmResponse(text = "", error = "Gemini HTTP ${resp.code}: ${bodyStr.take(500)}")
            }
            val textBuf = StringBuilder()
            val thoughtBuf = StringBuilder()
            val toolCalls = mutableListOf<ToolCallRequest>()

            resp.body?.source()?.let { source ->
                while (!source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data.isEmpty() || data == "[DONE]") continue
                    val root = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                    val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("content")?.jsonObject
                        ?.get("parts")?.jsonArray ?: continue

                    parts.forEachIndexed { idx, el ->
                        val obj = el.jsonObject
                        val isThought = obj["thought"]?.jsonPrimitive?.contentOrNull == "true"
                        obj["text"]?.jsonPrimitive?.contentOrNull?.let { t ->
                            if (isThought) {
                                thoughtBuf.append(t)
                                listener?.onReasoningDelta(t)
                            } else {
                                textBuf.append(t)
                                listener?.onTextDelta(t)
                            }
                        }
                        obj["functionCall"]?.jsonObject?.let { fc ->
                            val name = fc["name"]?.jsonPrimitive?.contentOrNull ?: return@let
                            val args = fc["args"]?.toString() ?: "{}"
                            toolCalls.add(ToolCallRequest("gem_${System.nanoTime()}_$idx", name, args))
                        }
                    }
                }
            }

            return LlmResponse(
                text = textBuf.toString(),
                reasoning = thoughtBuf.toString(),
                toolCalls = toolCalls
            )
        }
    }

    private fun stripUnsupportedGeminiSchemaFields(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.filterKeys { it != "additionalProperties" && it != "\$schema" }
                .mapValues { (_, v) -> stripUnsupportedGeminiSchemaFields(v) }
        )
        is JsonArray -> JsonArray(element.map { stripUnsupportedGeminiSchemaFields(it) })
        is JsonPrimitive -> element
    }
}
