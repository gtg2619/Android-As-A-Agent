package io.androidasaagent.app.device

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Thread-safe Android system clipboard helper.
 * Dispatches ClipboardManager operations onto the main looper so background threads
 * (QuickJS scripts, MCP requests, TriggerEngine coroutines) can safely read/write clipboard text.
 */
object ClipboardHelper {
    private const val TIMEOUT_SEC = 2L

    fun setText(context: Context, text: String, label: String = "Android-As-A-Agent"): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(label, text))
                true
            }.getOrDefault(false)
        }
        var ok = false
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            ok = runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(label, text))
                true
            }.getOrDefault(false)
            latch.countDown()
        }
        latch.await(TIMEOUT_SEC, TimeUnit.SECONDS)
        return ok
    }

    fun getText(context: Context): String {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            }.getOrDefault("")
        }
        var out = ""
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            out = runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            }.getOrDefault("")
            latch.countDown()
        }
        latch.await(TIMEOUT_SEC, TimeUnit.SECONDS)
        return out
    }
}
