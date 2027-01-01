package io.androidasaagent.app.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
data class ShellResult(
    val ok: Boolean,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val durationMs: Long
)

object RootShell {
    private const val TAG = "RootShell"
    private const val TERMUX_FILES = "/data/data/com.termux/files"
    private const val TERMUX_USR = "$TERMUX_FILES/usr"
    private const val TERMUX_HOME = "$TERMUX_FILES/home"

    @Volatile
    private var cachedTermuxUid: String? = null

    @Volatile
    private var cachedRootGranted: Boolean = false

    fun isRootAvailable(waitForPrompt: Boolean = false): Boolean {
        if (cachedRootGranted) return true
        val timeout = if (waitForPrompt) 25_000L else 6_000L
        val res = execSync("id", asRoot = true, timeoutMs = timeout)
        val ok = res.ok && res.stdout.contains("uid=0")
        if (ok) cachedRootGranted = true
        return ok
    }

    suspend fun exec(command: String, asRoot: Boolean = true, timeoutMs: Long = 30_000): ShellResult =
        withContext(Dispatchers.IO) { execSync(command, asRoot, timeoutMs) }

    fun execSync(command: String, asRoot: Boolean = true, timeoutMs: Long = 30_000): ShellResult {
        val start = System.currentTimeMillis()
        return try {
            val pb = if (asRoot) {
                ProcessBuilder("su", "-t", "0", "-c", command)
            } else {
                ProcessBuilder("/system/bin/sh", "-c", command)
            }
            val proc = pb.start()
            val outBuilder = StringBuilder()
            val errBuilder = StringBuilder()
            val tOut = Thread {
                proc.inputStream.bufferedReader().use { r ->
                    outBuilder.append(r.readText())
                }
            }.apply { start() }
            val tErr = Thread {
                proc.errorStream.bufferedReader().use { r ->
                    errBuilder.append(r.readText())
                }
            }.apply { start() }

            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return ShellResult(
                    ok = false,
                    exitCode = -1,
                    stdout = outBuilder.toString().trim(),
                    stderr = "Command timed out after ${timeoutMs}ms",
                    durationMs = System.currentTimeMillis() - start
                )
            }
            tOut.join(2000)
            tErr.join(2000)
            val code = proc.exitValue()
            ShellResult(
                ok = code == 0,
                exitCode = code,
                stdout = outBuilder.toString().trimEnd(),
                stderr = errBuilder.toString().trimEnd(),
                durationMs = System.currentTimeMillis() - start
            )
        } catch (e: Exception) {
            AgentLogger.e(TAG, "exec failed: $command", e)
            ShellResult(
                ok = false,
                exitCode = -1,
                stdout = "",
                stderr = e.message ?: "exec error",
                durationMs = System.currentTimeMillis() - start
            )
        }
    }

    fun isTermuxAvailable(): Boolean {
        val res = execSync("[ -d $TERMUX_USR/bin ] && echo YES", asRoot = true, timeoutMs = 3000)
        return res.ok && res.stdout.contains("YES")
    }

    private fun resolveTermuxUid(): String? {
        cachedTermuxUid?.let { return it }
        val res = execSync("stat -c '%u' $TERMUX_FILES 2>/dev/null", asRoot = true, timeoutMs = 3000)
        val uid = res.stdout.trim()
        if (uid.all { it.isDigit() } && uid.isNotEmpty()) {
            cachedTermuxUid = uid
            return uid
        }
        return null
    }

    /**
     * Bridges execution directly into the on-device Termux environment with Termux's exact UID,
     * PREFIX, HOME, LD_LIBRARY_PATH, and PATH so `pkg`, `python`, `node`, `git`, etc. work natively.
     */
    fun execTermuxSync(command: String, timeoutMs: Long = 60_000): ShellResult {
        val uid = resolveTermuxUid()
            ?: return ShellResult(false, -1, "", "Termux is not installed or unreadable", 0)
        val shellBin = if (execSync("[ -x $TERMUX_USR/bin/bash ] && echo 1", true, 2000).stdout.contains("1")) {
            "$TERMUX_USR/bin/bash"
        } else {
            "$TERMUX_USR/bin/sh"
        }
        val escaped = command.replace("'", "'\"'\"'")
        val wrapped = buildString {
            append("su -g $uid -G $uid -G 3003 -G 3004 -G 9997 $uid -c '")
            append("export PREFIX=$TERMUX_USR; ")
            append("export HOME=$TERMUX_HOME; ")
            append("export TMPDIR=$TERMUX_USR/tmp; ")
            append("export LD_LIBRARY_PATH=$TERMUX_USR/lib; ")
            append("export PATH=$TERMUX_USR/bin:/system/bin:/system/xbin; ")
            append("mkdir -p \$TMPDIR \$HOME; cd \$HOME; ")
            append("$shellBin -c \"$escaped\"'")
        }
        // Use a safer temp script file to avoid double-quoting edge cases in user commands
        val tmpScript = "$TERMUX_USR/tmp/aaa_termux_${System.nanoTime()}.sh"
        val writeCmd = "mkdir -p $TERMUX_USR/tmp && cat <<'__AAA_EOF__' > $tmpScript\n$command\n__AAA_EOF__\nchmod 700 $tmpScript && chown $uid:$uid $tmpScript"
        val wRes = execSync(writeCmd, asRoot = true, timeoutMs = 5000)
        if (!wRes.ok) {
            return execSync(wrapped, asRoot = true, timeoutMs = timeoutMs)
        }
        val runCmd = buildString {
            append("su -g $uid -G $uid -G 3003 -G 3004 -G 9997 $uid -c '")
            append("export PREFIX=$TERMUX_USR; ")
            append("export HOME=$TERMUX_HOME; ")
            append("export TMPDIR=$TERMUX_USR/tmp; ")
            append("export LD_LIBRARY_PATH=$TERMUX_USR/lib; ")
            append("export PATH=$TERMUX_USR/bin:/system/bin:/system/xbin; ")
            append("cd $TERMUX_HOME; $shellBin $tmpScript'")
            append("; EC=\$?; rm -f $tmpScript; exit \$EC")
        }
        return execSync(runCmd, asRoot = true, timeoutMs = timeoutMs)
    }

    suspend fun execTermux(command: String, timeoutMs: Long = 60_000): ShellResult =
        withContext(Dispatchers.IO) { execTermuxSync(command, timeoutMs) }

    fun writeRootFile(path: String, content: String, mode: String = "644"): ShellResult {
        val dir = File(path).parent ?: "/"
        val cmd = "mkdir -p '$dir' && cat <<'__AAA_FILE_EOF__' > '$path'\n$content\n__AAA_FILE_EOF__\nchmod $mode '$path'"
        return execSync(cmd, asRoot = true, timeoutMs = 5000)
    }

    /**
     * Proactively enables the app's AccessibilityService via Root secure settings without
     * clobbering any other already-enabled accessibility services on the device.
     */
    fun enableAccessibilityService(packageName: String, serviceClassName: String): Pair<Boolean, String> {
        val component = "$packageName/$serviceClassName"
        val curRes = execSync("settings get secure enabled_accessibility_services", asRoot = true, timeoutMs = 3000)
        val existing = curRes.stdout.trim().takeIf { it.isNotBlank() && it != "null" }.orEmpty()
        val parts = existing.split(":").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        if (!parts.contains(component)) {
            parts.add(component)
        }
        val joined = parts.joinToString(":")
        val r1 = execSync("settings put secure enabled_accessibility_services '$joined'", asRoot = true, timeoutMs = 3000)
        val r2 = execSync("settings put secure accessibility_enabled 1", asRoot = true, timeoutMs = 3000)
        val ok = r1.ok && r2.ok
        AgentLogger.i(TAG, "enableAccessibilityService($component): ok=$ok")
        return ok to if (ok) "Accessibility enabled ($component)" else (r1.stderr.ifBlank { r2.stderr })
    }
}
