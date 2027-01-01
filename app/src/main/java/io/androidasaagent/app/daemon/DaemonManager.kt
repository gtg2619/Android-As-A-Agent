package io.androidasaagent.app.daemon

import android.content.Context
import io.androidasaagent.app.core.AgentLogger
import io.androidasaagent.app.core.AppConfig
import io.androidasaagent.app.core.RootShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
data class PortServiceStatus(
    val rootAvailable: Boolean,
    val watchdogRunning: Boolean,
    val serviceDInstalled: Boolean,
    val lanFirewallActive: Boolean,
    val lanIp: String,
    val adbListening: Boolean,
    val adbPort: Int,
    val sshdListening: Boolean,
    val sshdPort: Int,
    val sshdBackend: String,
    val agentListening: Boolean,
    val agentPort: Int,
    val termuxAvailable: Boolean,
    val sshKeyCount: Int
)

class DaemonManager(
    private val context: Context,
    private val config: AppConfig
) {
    companion object {
        private const val TAG = "DaemonManager"
        const val BASE_DIR = "/data/adb/android_agent"
        const val SERVICE_D_SCRIPT = "/data/adb/service.d/99-android-as-a-agent.sh"
        const val WATCHDOG_SCRIPT = "$BASE_DIR/watchdog.sh"
        const val CONFIG_ENV = "$BASE_DIR/config.env"
        const val AUTH_KEYS = "$BASE_DIR/ssh/authorized_keys"
    }

    suspend fun installAndSyncWatchdog(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!RootShell.isRootAvailable(waitForPrompt = true)) {
            return@withContext false to "Root (su) 授权被拒绝或超时，请在 Root 管理器中允许本应用获取超级用户权限并开启后台弹窗后重试。"
        }

        val serviceDContent = context.assets.open("daemon/99-android-as-a-agent.sh").bufferedReader().use { it.readText() }
        val watchdogContent = context.assets.open("daemon/watchdog.sh").bufferedReader().use { it.readText() }

        val r1 = RootShell.writeRootFile(WATCHDOG_SCRIPT, watchdogContent, "755")
        val r2 = RootShell.writeRootFile(SERVICE_D_SCRIPT, serviceDContent, "755")
        val r3 = writeConfigEnv()

        if (!r1.ok || !r2.ok || !r3.ok) {
            val err = "Install failed: watchdog=${r1.stderr} service.d=${r2.stderr} conf=${r3.stderr}"
            AgentLogger.e(TAG, err)
            return@withContext false to err
        }

        // Restart watchdog cleanly so new config applies immediately
        val restartCmd = """
            if [ -f $BASE_DIR/run/watchdog.pid ]; then
              kill $(cat $BASE_DIR/run/watchdog.pid 2>/dev/null) 2>/dev/null || true
              rm -f $BASE_DIR/run/watchdog.pid
            fi
            nohup /system/bin/sh $WATCHDOG_SCRIPT >> $BASE_DIR/logs/watchdog.log 2>&1 </dev/null &
            sleep 1
            cat $BASE_DIR/run/watchdog.pid 2>/dev/null
        """.trimIndent()
        val r4 = RootShell.execSync(restartCmd, asRoot = true, timeoutMs = 10_000)
        AgentLogger.i(TAG, "Watchdog installed & started pid=${r4.stdout.trim()}")
        true to "Watchdog active (pid=${r4.stdout.trim()})"
    }

    fun writeConfigEnv(): io.androidasaagent.app.core.ShellResult {
        val env = """
            ADB_ENABLED=${if (config.adbEnabled) 1 else 0}
            ADB_PORT=${config.adbPort}
            SSHD_ENABLED=${if (config.sshdEnabled) 1 else 0}
            SSHD_PORT=${config.sshdPort}
            AGENT_ENABLED=${if (config.agentPortEnabled) 1 else 0}
            AGENT_PORT=${config.agentPort}
            APP_PKG=${context.packageName}
        """.trimIndent()
        return RootShell.writeRootFile(CONFIG_ENV, env, "644")
    }

    suspend fun bootstrapTermuxOpenSsh(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!RootShell.isTermuxAvailable()) {
            return@withContext false to "Termux is not installed"
        }
        AgentLogger.i(TAG, "Installing openssh inside Termux for SSHD backend...")
        val res = RootShell.execTermuxSync("DEBIAN_FRONTEND=noninteractive apt-get update -y && DEBIAN_FRONTEND=noninteractive apt-get install -y -o Dpkg::Options::=\"--force-confold\" openssl openssh", timeoutMs = 180_000)
        if (!res.ok) {
            return@withContext false to "Termux pkg install openssh failed: ${res.stderr.ifBlank { res.stdout }.take(400)}"
        }
        // Trigger watchdog cycle by restarting it
        installAndSyncWatchdog()
        true to "Termux OpenSSH installed and SSHD started on 0.0.0.0:${config.sshdPort}"
    }

    suspend fun listAuthorizedKeys(): List<String> = withContext(Dispatchers.IO) {
        val res = RootShell.execSync("cat $AUTH_KEYS 2>/dev/null", asRoot = true, timeoutMs = 3000)
        if (!res.ok) return@withContext emptyList()
        res.stdout.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
    }

    suspend fun addAuthorizedKey(pubKey: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val clean = pubKey.trim()
        if (!clean.startsWith("ssh-") && !clean.startsWith("ecdsa-")) {
            return@withContext false to "Invalid SSH public key format (expected ssh-ed25519 / ssh-rsa / ecdsa-...)"
        }
        val existing = listAuthorizedKeys()
        if (existing.contains(clean)) {
            return@withContext true to "Key already authorized"
        }
        val updated = (existing + clean).joinToString("\n")
        val r = RootShell.writeRootFile(AUTH_KEYS, updated, "600")
        RootShell.execSync("chmod 700 $BASE_DIR/ssh 2>/dev/null", asRoot = true, timeoutMs = 2000)
        if (r.ok) true to "SSH public key added (${existing.size + 1} total)" else false to r.stderr
    }

    suspend fun removeAuthorizedKey(pubKey: String): Boolean = withContext(Dispatchers.IO) {
        val remaining = listAuthorizedKeys().filterNot { it == pubKey.trim() }
        RootShell.writeRootFile(AUTH_KEYS, remaining.joinToString("\n"), "600").ok
    }

    suspend fun uninstallServiceD(): Boolean = withContext(Dispatchers.IO) {
        val cmd = """
            rm -f $SERVICE_D_SCRIPT
            if [ -f $BASE_DIR/run/watchdog.pid ]; then
              kill $(cat $BASE_DIR/run/watchdog.pid 2>/dev/null) 2>/dev/null || true
              rm -f $BASE_DIR/run/watchdog.pid
            fi
            if [ -f $BASE_DIR/run/sshd.pid ]; then
              kill $(cat $BASE_DIR/run/sshd.pid 2>/dev/null) 2>/dev/null || true
              rm -f $BASE_DIR/run/sshd.pid
            fi
            iptables -D INPUT -j AAA_LAN_GUARD 2>/dev/null || true
            iptables -F AAA_LAN_GUARD 2>/dev/null || true
            iptables -X AAA_LAN_GUARD 2>/dev/null || true
            ip6tables -D INPUT -j AAA_LAN_GUARD 2>/dev/null || true
            ip6tables -F AAA_LAN_GUARD 2>/dev/null || true
            ip6tables -X AAA_LAN_GUARD 2>/dev/null || true
        """.trimIndent()
        RootShell.execSync(cmd, asRoot = true, timeoutMs = 5000).ok
    }

    suspend fun probeStatus(): PortServiceStatus = withContext(Dispatchers.IO) {
        val hasRoot = RootShell.isRootAvailable()
        val ssOut = if (hasRoot) {
            RootShell.execSync("ss -tlnp 2>/dev/null", asRoot = true, timeoutMs = 4000).stdout
        } else ""

        val watchdogAlive = if (hasRoot) {
            val r = RootShell.execSync(
                "[ -f $BASE_DIR/run/watchdog.pid ] && kill -0 \$(cat $BASE_DIR/run/watchdog.pid) 2>/dev/null && echo YES",
                asRoot = true, timeoutMs = 3000
            )
            r.stdout.contains("YES")
        } else false

        val serviceD = if (hasRoot) {
            RootShell.execSync("[ -x $SERVICE_D_SCRIPT ] && echo YES", asRoot = true, timeoutMs = 2000).stdout.contains("YES")
        } else false

        val firewall = if (hasRoot) {
            RootShell.execSync("iptables -L AAA_LAN_GUARD -n 2>/dev/null | grep -q DROP && echo YES", asRoot = true, timeoutMs = 3000).stdout.contains("YES")
        } else false

        val lanIp = resolveLanIp()

        val sshBackend = when {
            hasRoot && RootShell.execSync("[ -x $BASE_DIR/bin/dropbear ] && echo 1", true, 2000).stdout.contains("1") -> "dropbear"
            hasRoot && RootShell.execSync("[ -x /data/data/com.termux/files/usr/bin/sshd ] && echo 1", true, 2000).stdout.contains("1") -> "termux-openssh"
            else -> "not-installed"
        }

        val adbPort = config.adbPort
        val sshdPort = config.sshdPort
        val agentPort = config.agentPort

        PortServiceStatus(
            rootAvailable = hasRoot,
            watchdogRunning = watchdogAlive,
            serviceDInstalled = serviceD,
            lanFirewallActive = firewall,
            lanIp = lanIp,
            adbListening = ssOut.contains(":$adbPort "),
            adbPort = adbPort,
            sshdListening = ssOut.contains(":$sshdPort "),
            sshdPort = sshdPort,
            sshdBackend = sshBackend,
            agentListening = ssOut.contains(":$agentPort "),
            agentPort = agentPort,
            termuxAvailable = RootShell.isTermuxAvailable(),
            sshKeyCount = if (hasRoot) listAuthorizedKeys().size else 0
        )
    }

    private fun resolveLanIp(): String {
        return runCatching {
            val ifaces = java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val candidates = ifaces.filter { it.isUp && !it.isLoopback }
                .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            for (ni in candidates) {
                for (addr in ni.inetAddresses.toList()) {
                    if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress ?: continue
                    }
                }
            }
            "127.0.0.1"
        }.getOrDefault("127.0.0.1")
    }
}
