package io.androidasaagent.app.device

import android.content.Context
import io.androidasaagent.app.core.RootShell
import kotlinx.serialization.Serializable

@Serializable
data class AppActionResult(
    val ok: Boolean,
    val detail: String = ""
)

class AppLauncher(private val context: Context) {
    fun isInstalled(pkg: String): Boolean {
        return runCatching {
            context.packageManager.getPackageInfo(pkg, 0)
            true
        }.getOrDefault(false)
    }

    fun launch(pkg: String, displayId: Int = 0): AppActionResult {
        // Fast in-memory PackageManager resolution (<1ms) avoids spawning an extra root shell process
        val fastComponent = runCatching {
            context.packageManager.getLaunchIntentForPackage(pkg)?.component?.flattenToShortString()
        }.getOrNull().orEmpty()

        val resolve = fastComponent.ifBlank {
            RootShell.execSync(
                "cmd package resolve-activity --brief -c android.intent.category.LAUNCHER '$pkg' | tail -n 1",
                asRoot = true,
                timeoutMs = 3000
            ).stdout.trim()
        }

        val cmd = if (resolve.contains("/") && !resolve.startsWith("No ")) {
            if (displayId > 0) {
                "am start --display $displayId -n '$resolve'"
            } else {
                "am start -n '$resolve'"
            }
        } else {
            "monkey -p '$pkg' -c android.intent.category.LAUNCHER 1"
        }
        val res = RootShell.execSync(cmd, asRoot = true, timeoutMs = 5000)
        return AppActionResult(res.ok, res.stdout.ifBlank { res.stderr })
    }

    fun stop(pkg: String): AppActionResult {
        val res = RootShell.execSync("am force-stop '$pkg'", asRoot = true, timeoutMs = 3000)
        return AppActionResult(res.ok, res.stderr.ifBlank { "Stopped $pkg" })
    }

    fun intent(uriOrArgs: String, displayId: Int = 0): AppActionResult {
        val dFlag = if (displayId > 0) "--display $displayId" else ""
        val cmd = if (uriOrArgs.startsWith("http://") || uriOrArgs.startsWith("https://") || uriOrArgs.contains("://")) {
            "am start $dFlag -a android.intent.action.VIEW -d '$uriOrArgs'"
        } else {
            "am start $dFlag $uriOrArgs"
        }
        val res = RootShell.execSync(cmd, asRoot = true, timeoutMs = 5000)
        return AppActionResult(res.ok, res.stdout.ifBlank { res.stderr })
    }
}
