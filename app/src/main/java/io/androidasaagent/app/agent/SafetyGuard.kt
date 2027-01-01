package io.androidasaagent.app.agent

import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.core.AppConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

data class PendingConfirmation(
    val id: String,
    val title: String,
    val detail: String,
    val riskLevel: String = "HIGH"
)

class SafetyGuard(private val config: AppConfig) {
    companion object {
        private const val TAG = "SafetyGuard"
        private val DESTRUCTIVE_SHELL_PATTERNS = listOf(
            Regex("""rm\s+-rf\s+/(\s|$|data|system|vendor)"""),
            Regex("""\bdd\s+if=.*of=/dev/block"""),
            Regex("""\bmkfs\."""),
            Regex("""\breboot\s+bootloader"""),
            Regex("""\bmagisk\s+--remove-modules""")
        )
        private val RISKY_UI_KEYWORDS = listOf("确认支付", "立即付款", "确认转账", "Pay Now", "Confirm Payment", "删除账号")

        fun isDestructiveCommand(cmd: String): Boolean =
            DESTRUCTIVE_SHELL_PATTERNS.any { it.containsMatchIn(cmd) }

        fun isRiskyUiLabel(text: String): Boolean =
            RISKY_UI_KEYWORDS.any { text.contains(it, ignoreCase = true) }
    }

    private val _pending = MutableStateFlow<PendingConfirmation?>(null)
    val pending: StateFlow<PendingConfirmation?> = _pending.asStateFlow()

    @Volatile
    private var currentDeferred: CompletableDeferred<Boolean>? = null

    fun isDestructiveShell(cmd: String): Boolean = isDestructiveCommand(cmd)

    fun isRiskyUiText(text: String): Boolean = isRiskyUiLabel(text)

    suspend fun requestConfirmation(title: String, detail: String, timeoutMs: Long = 90_000L): Boolean {
        if (!config.requireRiskyConfirmation) return true
        val id = UUID.randomUUID().toString().take(8)
        val deferred = CompletableDeferred<Boolean>()
        currentDeferred = deferred
        _pending.value = PendingConfirmation(id = id, title = title, detail = detail)
        AgentLogger.w(TAG, "Awaiting user confirmation [$id]: $title")
        val approved = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        if (_pending.value?.id == id) {
            _pending.value = null
        }
        currentDeferred = null
        AgentLogger.i(TAG, "Confirmation [$id] resolved: approved=$approved")
        return approved
    }

    fun resolve(id: String, approved: Boolean) {
        if (_pending.value?.id == id) {
            currentDeferred?.complete(approved)
            _pending.value = null
        }
    }
}
