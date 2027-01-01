package io.androidasaagent.app.agent

import android.content.Context
import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.core.AppConfig
import io.androidasaagent.app.core.ProxyDetector
import io.androidasaagent.app.core.RootShell
import io.androidasaagent.app.device.UiTreeInspector
import io.androidasaagent.app.device.VirtualDisplayManager
import io.androidasaagent.app.experience.ChatSessionSummary
import io.androidasaagent.app.experience.ExperienceStore
import io.androidasaagent.app.experience.SessionStore
import io.androidasaagent.app.ui.overlay.FloatingOverlayController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class StepKind { THINKING, TOOL_CALL, SCRIPT, VISION, STATUS, ERROR }

@Serializable
enum class StepStatus { RUNNING, DONE, ERROR }

@Serializable
data class ProcessStep(
    val id: String = UUID.randomUUID().toString().take(8),
    val kind: StepKind,
    val title: String,
    val subtitle: String = "",
    val detail: String = "",
    val status: StepStatus = StepStatus.RUNNING,
    val durationMs: Long = 0L
)

@Serializable
data class ChatMessageItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val isUser: Boolean,
    val content: String = "",
    val steps: List<ProcessStep> = emptyList(),
    val isStreaming: Boolean = false,
    val liveFocus: String = "",
    val totalDurationMs: Long = 0L,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Multi-session persistent Conversational Agent Orchestrator with:
 * - SQLite multi-session persistence sorted by lastActiveAt DESC (P0-3)
 * - Real SSE streaming of both reasoning_content and answer text (P0-3)
 * - Multimodal VLM image injection from vision_inspect_screen (P0-1)
 * - Global floating emergency-stop overlay sync (P0-2)
 */
class AgentOrchestrator(
    private val context: Context,
    private val config: AppConfig,
    private val llmClient: LlmClient,
    private val systemPromptBuilder: SystemPromptBuilder,
    private val toolRegistry: ToolRegistry,
    private val experienceStore: ExperienceStore,
    private val sessionStore: SessionStore,
    private val uiTreeInspector: UiTreeInspector,
    private val virtualDisplayManager: VirtualDisplayManager
) {
    companion object {
        private const val TAG = "AgentOrchestrator"
    }

    var overlayController: FloatingOverlayController? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _sessions = MutableStateFlow<List<ChatSessionSummary>>(emptyList())
    val sessions: StateFlow<List<ChatSessionSummary>> = _sessions.asStateFlow()

    private val _activeSessionId = MutableStateFlow("")
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMessageItem>>(emptyList())
    val messages: StateFlow<List<ChatMessageItem>> = _messages.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val llmHistory = mutableListOf<LlmMessage>()
    private var activeJob: Job? = null

    init {
        val existing = sessionStore.listSessions()
        if (existing.isEmpty()) {
            val s = sessionStore.createSession()
            _sessions.value = listOf(s)
            _activeSessionId.value = s.id
        } else {
            _sessions.value = existing
            selectSession(existing.first().id)
        }
    }

    fun newSession(): String {
        cancelActive()
        val created = sessionStore.createSession()
        _activeSessionId.value = created.id
        _messages.value = emptyList()
        llmHistory.clear()
        refreshSessions()
        return created.id
    }

    fun selectSession(sessionId: String) {
        if (_activeSessionId.value == sessionId && _messages.value.isNotEmpty()) return
        cancelActive()
        _activeSessionId.value = sessionId
        _messages.value = sessionStore.loadMessages(sessionId)
        llmHistory.clear()
        llmHistory.addAll(sessionStore.loadLlmHistory(sessionId))
    }

    fun deleteSession(sessionId: String) {
        if (_activeSessionId.value == sessionId) {
            cancelActive()
        }
        sessionStore.deleteSession(sessionId)
        val remaining = sessionStore.listSessions()
        if (remaining.isEmpty()) {
            val fresh = sessionStore.createSession()
            _sessions.value = listOf(fresh)
            _activeSessionId.value = fresh.id
            _messages.value = emptyList()
            llmHistory.clear()
        } else {
            _sessions.value = remaining
            if (_activeSessionId.value == sessionId) {
                selectSession(remaining.first().id)
            }
        }
    }

    fun clearCurrentSession() {
        cancelActive()
        val id = _activeSessionId.value
        _messages.value = emptyList()
        llmHistory.clear()
        if (id.isNotBlank()) {
            sessionStore.saveSessionState(id, emptyList(), emptyList(), titleHint = "新对话")
            refreshSessions()
        }
    }

    fun cancelActive() {
        activeJob?.cancel()
        activeJob = null
        _isBusy.value = false
        virtualDisplayManager.destroyAll()
        overlayController?.hide()
    }

    fun sendUserMessage(userText: String) {
        val trimmed = userText.trim()
        if (trimmed.isEmpty() || _isBusy.value) return
        activeJob = scope.launch { runTurn(trimmed) }
    }

    private fun refreshSessions() {
        _sessions.value = sessionStore.listSessions()
    }

    suspend fun runTurn(userText: String): ChatMessageItem {
        val turnStart = System.currentTimeMillis()
        _isBusy.value = true
        val sessionId = _activeSessionId.value.ifBlank { newSession() }

        val userItem = ChatMessageItem(isUser = true, content = userText)
        val assistantId = UUID.randomUUID().toString().take(8)
        val assistantPlaceholder = ChatMessageItem(
            id = assistantId,
            isUser = false,
            isStreaming = true,
            liveFocus = "Preparing device context..."
        )
        _messages.update { it + userItem + assistantPlaceholder }
        llmHistory.add(LlmMessage(role = "user", content = userText))

        val stepSummaries = mutableListOf<String>()
        var finalAnswer = ""
        var succeeded = true

        try {
            val proxy = ProxyDetector.detect(context, config)
            val systemPrompt = systemPromptBuilder.build(
                proxyInfo = proxy,
                termuxAvailable = RootShell.isTermuxAvailable(),
                rootAvailable = RootShell.isRootAvailable()
            )
            val tools = toolRegistry.allSpecs()
            val maxIter = config.maxAgentIterations
            val maxHist = config.maxHistoryMessages
            val maxToolChars = config.toolOutputMaxChars

            for (iter in 1..maxIter) {
                val focusText = "Reasoning (${config.activeProvider.displayName} · step $iter/$maxIter)..."
                updateAssistant(assistantId) { it.copy(liveFocus = focusText) }
                updateOverlayIfBackground(focusText)

                val llmStart = System.currentTimeMillis()
                var thinkingStepId: String? = null
                val liveReasoning = StringBuilder()
                val liveText = StringBuilder()

                // Keep sliding context window clean and never split an assistant tool_call from its tool result
                val windowMessages = buildContextWindow(llmHistory, maxHist)

                val resp = llmClient.chatStream(
                    systemPrompt = systemPrompt,
                    messages = windowMessages,
                    tools = tools,
                    listener = object : StreamListener {
                        override fun onReasoningDelta(delta: String) {
                            liveReasoning.append(delta)
                            if (thinkingStepId == null) {
                                val sid = UUID.randomUUID().toString().take(8)
                                thinkingStepId = sid
                                appendStep(
                                    assistantId,
                                    ProcessStep(
                                        id = sid,
                                        kind = StepKind.THINKING,
                                        title = "Thought Process",
                                        subtitle = liveReasoning.toString().lineSequence().firstOrNull()?.take(80).orEmpty(),
                                        detail = liveReasoning.toString(),
                                        status = StepStatus.RUNNING
                                    )
                                )
                            } else if (liveReasoning.length % 12 == 0 || delta.contains("\n")) {
                                val sid = thinkingStepId ?: return
                                updateStep(assistantId, sid) { st ->
                                    st.copy(
                                        subtitle = liveReasoning.toString().lineSequence().firstOrNull()?.take(80).orEmpty(),
                                        detail = liveReasoning.toString()
                                    )
                                }
                            }
                        }

                        override fun onTextDelta(delta: String) {
                            liveText.append(delta)
                            updateAssistant(assistantId) { it.copy(content = liveText.toString()) }
                        }
                    }
                )
                val llmDur = System.currentTimeMillis() - llmStart

                // Finalize streaming Thought step if one was created
                thinkingStepId?.let { sid ->
                    updateStep(assistantId, sid) { st ->
                        st.copy(
                            subtitle = resp.reasoning.lineSequence().firstOrNull()?.take(80).orEmpty(),
                            detail = resp.reasoning,
                            status = StepStatus.DONE,
                            durationMs = llmDur
                        )
                    }
                } ?: run {
                    if (resp.reasoning.isNotBlank()) {
                        appendStep(
                            assistantId,
                            ProcessStep(
                                kind = StepKind.THINKING,
                                title = "Thought Process",
                                subtitle = resp.reasoning.lineSequence().firstOrNull()?.take(80).orEmpty(),
                                detail = resp.reasoning,
                                status = StepStatus.DONE,
                                durationMs = llmDur
                            )
                        )
                    }
                }

                if (resp.error != null) {
                    succeeded = false
                    appendStep(
                        assistantId,
                        ProcessStep(
                            kind = StepKind.ERROR,
                            title = "Model Error (${config.activeProvider.displayName})",
                            subtitle = resp.error.take(120),
                            detail = resp.error,
                            status = StepStatus.ERROR,
                            durationMs = llmDur
                        )
                    )
                    finalAnswer = resp.error
                    break
                }

                if (resp.toolCalls.isEmpty()) {
                    finalAnswer = resp.text.ifBlank { "(No response text)" }
                    llmHistory.add(LlmMessage(role = "assistant", content = finalAnswer))
                    break
                }

                // Assistant emitted intermediate commentary before tool calls — move it into a step and clear live bubble
                if (resp.text.isNotBlank()) {
                    appendStep(
                        assistantId,
                        ProcessStep(
                            kind = StepKind.THINKING,
                            title = "Plan & Decision",
                            subtitle = resp.text.lineSequence().firstOrNull()?.take(90).orEmpty(),
                            detail = resp.text,
                            status = StepStatus.DONE,
                            durationMs = llmDur
                        )
                    )
                    updateAssistant(assistantId) { it.copy(content = "") }
                }

                llmHistory.add(
                    LlmMessage(
                        role = "assistant",
                        content = resp.text,
                        reasoningContent = resp.reasoning,
                        toolCalls = resp.toolCalls
                    )
                )

                var pendingVisionImage: String? = null

                for (tc in resp.toolCalls) {
                    val stepId = UUID.randomUUID().toString().take(8)
                    val kind = when {
                        tc.name == "run_js" || tc.name == "run_script" || tc.name == "save_script" -> StepKind.SCRIPT
                        tc.name == "vision_inspect_screen" || tc.name == "screen_capture" -> StepKind.VISION
                        else -> StepKind.TOOL_CALL
                    }
                    val stepFocus = "Running ${tc.name}..."
                    updateAssistant(assistantId) {
                        it.copy(
                            liveFocus = stepFocus,
                            steps = it.steps + ProcessStep(
                                id = stepId,
                                kind = kind,
                                title = tc.name,
                                subtitle = tc.argumentsJson.take(90),
                                detail = "Input:\n${tc.argumentsJson}",
                                status = StepStatus.RUNNING
                            )
                        )
                    }
                    updateOverlayIfBackground(stepFocus)

                    val t0 = System.currentTimeMillis()
                    val toolRes = toolRegistry.execute(tc.name, tc.argumentsJson)
                    val dur = System.currentTimeMillis() - t0
                    stepSummaries.add("${tc.name}(ok=${toolRes.ok}, ${dur}ms)")

                    if (!toolRes.attachedImageBase64.isNullOrBlank()) {
                        pendingVisionImage = toolRes.attachedImageBase64
                    }

                    updateStep(assistantId, stepId) { st ->
                        st.copy(
                            status = if (toolRes.ok) StepStatus.DONE else StepStatus.ERROR,
                            durationMs = dur,
                            detail = "Input:\n${tc.argumentsJson}\n\nOutput (${dur}ms):\n${toolRes.output.take(4000)}"
                        )
                    }

                    llmHistory.add(
                        LlmMessage(
                            role = "tool",
                            content = toolRes.output.take(maxToolChars),
                            toolCallId = tc.id,
                            toolName = tc.name
                        )
                    )
                }

                // P0-1: Inject captured screenshot as multimodal user turn for VLM analysis
                if (!pendingVisionImage.isNullOrBlank()) {
                    llmHistory.add(
                        LlmMessage(
                            role = "user",
                            content = "Here is the live screenshot captured by vision_inspect_screen. Inspect it carefully and continue the task.",
                            imageBase64 = pendingVisionImage,
                            imageMimeType = "image/jpeg"
                        )
                    )
                }
            }

            if (finalAnswer.isBlank()) {
                finalAnswer = "已达到单轮最大执行步数 ($maxIter)，可在「设置 → Agent 参数」调大步数上限，或展开上方步骤查看详情。"
            }
        } catch (ce: CancellationException) {
            succeeded = false
            finalAnswer = "任务已由用户中断。"
            appendStep(assistantId, ProcessStep(kind = StepKind.STATUS, title = "Cancelled", status = StepStatus.ERROR))
        } catch (e: Exception) {
            succeeded = false
            AgentLogger.e(TAG, "Turn failed", e)
            finalAnswer = "执行异常: ${e.message}"
            appendStep(
                assistantId,
                ProcessStep(kind = StepKind.ERROR, title = "Runtime Exception", detail = e.stackTraceToString().take(1500), status = StepStatus.ERROR)
            )
        } finally {
            val totalDur = System.currentTimeMillis() - turnStart
            val replyCompletedAt = System.currentTimeMillis()
            updateAssistant(assistantId) {
                it.copy(
                    content = finalAnswer,
                    isStreaming = false,
                    liveFocus = "",
                    totalDurationMs = totalDur,
                    timestamp = replyCompletedAt
                )
            }
            overlayController?.hide()

            // Persist session & messages to SQLite so sessions stay sorted by lastActiveAt DESC
            sessionStore.saveSessionState(sessionId, _messages.value, llmHistory.toList())
            refreshSessions()

            if (stepSummaries.isNotEmpty()) {
                experienceStore.addEpisode(
                    goal = userText.take(240),
                    outcome = finalAnswer.take(300),
                    success = succeeded,
                    stepsSummary = stepSummaries.joinToString(" -> "),
                    lessons = ""
                )
            }
            _isBusy.value = false
        }

        return _messages.value.last { it.id == assistantId }
    }

    private fun buildContextWindow(history: List<LlmMessage>, maxMessages: Int): List<LlmMessage> {
        if (history.size <= maxMessages) return history.toList()
        var start = history.size - maxMessages
        // Advance start until it begins on a clean user message so tool_call/tool pairs are never orphaned
        while (start < history.size - 1 && history[start].role != "user") {
            start++
        }
        return history.subList(start, history.size).toList()
    }

    private fun updateOverlayIfBackground(text: String) {
        val ov = overlayController ?: return
        val curPkg = runCatching { uiTreeInspector.currentApp().packageName }.getOrDefault("")
        if (curPkg.isNotBlank() && curPkg != context.packageName) {
            ov.showOrUpdate(text, curPkg)
        } else {
            ov.hide()
        }
    }

    private fun updateAssistant(id: String, transform: (ChatMessageItem) -> ChatMessageItem) {
        _messages.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private fun appendStep(assistantId: String, step: ProcessStep) {
        updateAssistant(assistantId) { it.copy(steps = it.steps + step) }
    }

    private fun updateStep(assistantId: String, stepId: String, transform: (ProcessStep) -> ProcessStep) {
        updateAssistant(assistantId) { msg ->
            msg.copy(steps = msg.steps.map { if (it.id == stepId) transform(it) else it })
        }
    }
}
