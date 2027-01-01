package io.androidasaagent.app.core

import android.content.Context
import android.net.ConnectivityManager
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.TimeUnit

@Serializable
data class ProxyInfo(
    val enabled: Boolean,
    val host: String = "",
    val port: Int = 0,
    val source: String = "direct"
)

object ProxyDetector {
    private const val TAG = "ProxyDetector"
    private val KNOWN_PROXY_PROCESSES = listOf(
        "clash", "flclash", "mihomo", "v2ray", "xray", "sing-box", "nekobox", "shadowsocks", "sagernet"
    )
    private val COMMON_LOCAL_PORTS = listOf(7890, 7897, 7891, 10808, 10809, 2080, 1080, 8080)

    suspend fun detect(context: Context, config: AppConfig): ProxyInfo = withContext(Dispatchers.IO) {
        when (config.proxyMode) {
            ProxyMode.DIRECT -> return@withContext ProxyInfo(enabled = false, source = "manual_direct")
            ProxyMode.MANUAL -> {
                val h = config.manualProxyHost
                val p = config.manualProxyPort
                return@withContext if (h.isNotBlank() && p in 1..65535) {
                    ProxyInfo(enabled = true, host = h, port = p, source = "manual")
                } else {
                    ProxyInfo(enabled = false, source = "manual_invalid")
                }
            }
            ProxyMode.AUTO -> Unit
        }

        // 1) Android ConnectivityManager defaultProxy (Wi-Fi / VPN HTTP proxy)
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val proxy = cm?.defaultProxy
            if (proxy != null && !proxy.host.isNullOrBlank() && proxy.port > 0) {
                return@withContext ProxyInfo(true, proxy.host!!, proxy.port, "system_default_proxy")
            }
        }

        // 2) Settings.Global.HTTP_PROXY
        runCatching {
            val globalProxy = Settings.Global.getString(context.contentResolver, Settings.Global.HTTP_PROXY)
            if (!globalProxy.isNullOrBlank() && globalProxy.contains(":")) {
                val (h, pStr) = globalProxy.split(":", limit = 2)
                val p = pStr.toIntOrNull() ?: 0
                if (h.isNotBlank() && p in 1..65535 && p != 0) {
                    return@withContext ProxyInfo(true, h, p, "settings_global_http_proxy")
                }
            }
        }

        // 3) Root ss -tlnp probe for local proxy apps (e.g., 127.0.0.1:7890)
        runCatching {
            val res = RootShell.exec("ss -tlnp 2>/dev/null || netstat -tlnp 2>/dev/null", asRoot = true, timeoutMs = 4000)
            if (res.ok) {
                val regex = Regex("""(127\.0\.0\.1|0\.0\.0\.0|\[::1\]|\*):(\d+)""")
                for (line in res.stdout.lineSequence()) {
                    val lower = line.lowercase()
                    if (KNOWN_PROXY_PROCESSES.any { lower.contains(it) }) {
                        val m = regex.find(line)
                        val port = m?.groupValues?.getOrNull(2)?.toIntOrNull()
                        if (port != null && port in 1..65535 && isTcpOpen("127.0.0.1", port)) {
                            return@withContext ProxyInfo(true, "127.0.0.1", port, "root_socket_probe")
                        }
                    }
                }
            }
        }

        // 4) Fast TCP probe of well-known local proxy ports
        for (port in COMMON_LOCAL_PORTS) {
            if (isTcpOpen("127.0.0.1", port)) {
                return@withContext ProxyInfo(true, "127.0.0.1", port, "local_port_probe:$port")
            }
        }

        ProxyInfo(enabled = false, source = "auto_direct")
    }

    fun buildOkHttpClient(proxyInfo: ProxyInfo, timeoutSec: Long = 90): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
        if (proxyInfo.enabled && proxyInfo.host.isNotBlank() && proxyInfo.port in 1..65535) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxyInfo.host, proxyInfo.port)))
            AgentLogger.i(TAG, "OkHttp using proxy ${proxyInfo.host}:${proxyInfo.port} (${proxyInfo.source})")
        }
        return builder.build()
    }

    private fun isTcpOpen(host: String, port: Int, timeoutMs: Int = 250): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), timeoutMs)
            true
        }
    }.getOrDefault(false)
}
