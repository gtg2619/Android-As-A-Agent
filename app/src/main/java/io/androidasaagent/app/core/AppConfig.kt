package io.androidasaagent.app.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
enum class LlmProvider(val displayName: String, val defaultBaseUrl: String, val defaultModel: String) {
    GEMINI("Gemini", "https://generativelanguage.googleapis.com", "gemini-2.5-flash"),
    OPENAI("GPT (OpenAI)", "https://api.openai.com/v1", "gpt-4.1-mini"),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat")
}

@Serializable
enum class ProxyMode { AUTO, MANUAL, DIRECT }

@Serializable
enum class ThemeMode { SYSTEM, LIGHT, DARK, AMOLED }

@Serializable
enum class AccentTheme { CYAN, INDIGO, EMERALD, AMBER }

@Serializable
enum class AppLanguage { SYSTEM, ZH, EN }

class AppConfig(context: Context) {
    private val prefs = context.getSharedPreferences("aaa_config", Context.MODE_PRIVATE)
    private val secretBox = KeystoreSecretBox("aaa_master_aes_key")

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private fun notifyChanged() {
        _revision.value += 1
    }

    var activeProvider: LlmProvider
        get() = runCatching {
            LlmProvider.valueOf(prefs.getString("active_provider", LlmProvider.GEMINI.name)!!)
        }.getOrDefault(LlmProvider.GEMINI)
        set(value) { prefs.edit().putString("active_provider", value.name).apply(); notifyChanged() }

    fun getApiKey(provider: LlmProvider): String {
        val enc = prefs.getString("enc_key_${provider.name}", null) ?: return ""
        return secretBox.decrypt(enc).orEmpty()
    }

    fun setApiKey(provider: LlmProvider, key: String) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) {
            prefs.edit().remove("enc_key_${provider.name}").apply()
        } else {
            prefs.edit().putString("enc_key_${provider.name}", secretBox.encrypt(trimmed)).apply()
        }
    }

    fun getModel(provider: LlmProvider): String =
        prefs.getString("model_${provider.name}", provider.defaultModel) ?: provider.defaultModel

    fun setModel(provider: LlmProvider, model: String) {
        prefs.edit().putString("model_${provider.name}", model.trim().ifEmpty { provider.defaultModel }).apply()
    }

    fun getBaseUrl(provider: LlmProvider): String =
        prefs.getString("baseurl_${provider.name}", provider.defaultBaseUrl) ?: provider.defaultBaseUrl

    fun setBaseUrl(provider: LlmProvider, url: String) {
        prefs.edit().putString("baseurl_${provider.name}", url.trim().ifEmpty { provider.defaultBaseUrl }).apply()
    }

    var proxyMode: ProxyMode
        get() = runCatching {
            ProxyMode.valueOf(prefs.getString("proxy_mode", ProxyMode.AUTO.name)!!)
        }.getOrDefault(ProxyMode.AUTO)
        set(value) = prefs.edit().putString("proxy_mode", value.name).apply()

    var manualProxyHost: String
        get() = prefs.getString("manual_proxy_host", "127.0.0.1") ?: "127.0.0.1"
        set(value) = prefs.edit().putString("manual_proxy_host", value.trim()).apply()

    var manualProxyPort: Int
        get() = prefs.getInt("manual_proxy_port", 7890)
        set(value) = prefs.edit().putInt("manual_proxy_port", value).apply()

    var adbEnabled: Boolean
        get() = prefs.getBoolean("adb_enabled", true)
        set(value) = prefs.edit().putBoolean("adb_enabled", value).apply()

    var adbPort: Int
        get() = prefs.getInt("adb_port", 5555)
        set(value) = prefs.edit().putInt("adb_port", value).apply()

    var sshdEnabled: Boolean
        get() = prefs.getBoolean("sshd_enabled", true)
        set(value) = prefs.edit().putBoolean("sshd_enabled", value).apply()

    var sshdPort: Int
        get() = prefs.getInt("sshd_port", 2222)
        set(value) = prefs.edit().putInt("sshd_port", value).apply()

    var agentPortEnabled: Boolean
        get() = prefs.getBoolean("agent_port_enabled", true)
        set(value) = prefs.edit().putBoolean("agent_port_enabled", value).apply()

    var agentPort: Int
        get() = prefs.getInt("agent_port", 18765)
        set(value) = prefs.edit().putInt("agent_port", value).apply()

    var autoWakeScreen: Boolean
        get() = prefs.getBoolean("auto_wake_screen", true)
        set(value) = prefs.edit().putBoolean("auto_wake_screen", value).apply()

    var requireRiskyConfirmation: Boolean
        get() = prefs.getBoolean("require_risky_confirmation", true)
        set(value) = prefs.edit().putBoolean("require_risky_confirmation", value).apply()

    var overlayEnabled: Boolean
        get() = prefs.getBoolean("overlay_enabled", true)
        set(value) = prefs.edit().putBoolean("overlay_enabled", value).apply()

    var overlayAutoHideRisky: Boolean
        get() = prefs.getBoolean("overlay_auto_hide_risky", true)
        set(value) = prefs.edit().putBoolean("overlay_auto_hide_risky", value).apply()

    var themeMode: ThemeMode
        get() = runCatching { ThemeMode.valueOf(prefs.getString("theme_mode", ThemeMode.SYSTEM.name)!!) }
            .getOrDefault(ThemeMode.SYSTEM)
        set(value) { prefs.edit().putString("theme_mode", value.name).apply(); notifyChanged() }

    var accentTheme: AccentTheme
        get() = runCatching { AccentTheme.valueOf(prefs.getString("accent_theme", AccentTheme.CYAN.name)!!) }
            .getOrDefault(AccentTheme.CYAN)
        set(value) { prefs.edit().putString("accent_theme", value.name).apply(); notifyChanged() }

    var appLanguage: AppLanguage
        get() = runCatching { AppLanguage.valueOf(prefs.getString("app_language", AppLanguage.SYSTEM.name)!!) }
            .getOrDefault(AppLanguage.SYSTEM)
        set(value) { prefs.edit().putString("app_language", value.name).apply(); notifyChanged() }

    // ---------- Agent Execution Parameters ----------

    var maxAgentIterations: Int
        get() = prefs.getInt("max_agent_iterations", 32).coerceIn(4, 100)
        set(value) { prefs.edit().putInt("max_agent_iterations", value.coerceIn(4, 100)).apply(); notifyChanged() }

    var toolTimeoutSec: Int
        get() = prefs.getInt("tool_timeout_sec", 60).coerceIn(10, 300)
        set(value) { prefs.edit().putInt("tool_timeout_sec", value.coerceIn(10, 300)).apply(); notifyChanged() }

    var maxHistoryMessages: Int
        get() = prefs.getInt("max_history_messages", 24).coerceIn(6, 80)
        set(value) { prefs.edit().putInt("max_history_messages", value.coerceIn(6, 80)).apply(); notifyChanged() }

    var toolOutputMaxChars: Int
        get() = prefs.getInt("tool_output_max_chars", 6000).coerceIn(1500, 24000)
        set(value) { prefs.edit().putInt("tool_output_max_chars", value.coerceIn(1500, 24000)).apply(); notifyChanged() }

    var customSystemPrompt: String
        get() = prefs.getString("custom_system_prompt", "").orEmpty()
        set(value) { prefs.edit().putString("custom_system_prompt", value.trim()).apply(); notifyChanged() }

    fun touch() = notifyChanged()

    val mcpToken: String
        get() {
            val existing = prefs.getString("enc_mcp_token", null)?.let { secretBox.decrypt(it) }
            if (!existing.isNullOrBlank()) return existing
            val bytes = ByteArray(24)
            SecureRandom().nextBytes(bytes)
            val token = "aaa_" + bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString("enc_mcp_token", secretBox.encrypt(token)).apply()
            return token
        }

    fun regenerateMcpToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val token = "aaa_" + bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString("enc_mcp_token", secretBox.encrypt(token)).apply()
        return token
    }
}

private class KeystoreSecretBox(private val alias: String) {
    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String? = runCatching {
        val parts = encoded.split(":")
        if (parts.size != 2) return null
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ct = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ct), Charsets.UTF_8)
    }.getOrNull()
}
