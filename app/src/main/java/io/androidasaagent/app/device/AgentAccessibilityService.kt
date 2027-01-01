package io.androidasaagent.app.device

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.androidasaagent.app.core.AgentLogger

class AgentAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAG = "AccessibilityBridge"
        @Volatile
        var instance: AgentAccessibilityService? = null
            private set

        @Volatile
        var lastPackageName: String = ""
            private set

        @Volatile
        var lastClassName: String = ""
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AgentLogger.i(TAG, "AccessibilityService connected (multi-display enabled)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.packageName?.toString()?.takeIf { it.isNotBlank() }?.let { lastPackageName = it }
            event.className?.toString()?.takeIf { it.isNotBlank() }?.let { lastClassName = it }
        }
    }

    override fun onInterrupt() {
        AgentLogger.w(TAG, "AccessibilityService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
        AgentLogger.i(TAG, "AccessibilityService destroyed")
    }

    /**
     * Dumps live UI hierarchy from either Display 0 (foreground) or any background Virtual Display
     * (displayId > 0) using Android 11+ `windowsOnAllDisplays` in <10ms.
     */
    fun dumpNodes(displayId: Int = 0, maxNodes: Int = 260): List<UiNodeInfo> {
        val result = mutableListOf<UiNodeInfo>()
        val roots = collectRootsForDisplay(displayId)
        if (roots.isEmpty()) return result

        fun traverse(node: AccessibilityNodeInfo) {
            if (result.size >= maxNodes) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            val viewId = node.viewIdResourceName.orEmpty()
            val cls = node.className?.toString().orEmpty()
            val useful = text.isNotEmpty() || desc.isNotEmpty() || viewId.isNotEmpty() || node.isClickable || node.isEditable
            if (useful && rect.width() > 0 && rect.height() > 0) {
                result.add(
                    UiNodeInfo(
                        index = result.size,
                        text = text,
                        desc = desc,
                        id = viewId,
                        className = cls,
                        packageName = node.packageName?.toString().orEmpty(),
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        bounds = UiBounds(rect.left, rect.top, rect.right, rect.bottom)
                    )
                )
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                traverse(child)
                @Suppress("DEPRECATION")
                child.recycle()
            }
        }

        for (root in roots) {
            traverse(root)
            @Suppress("DEPRECATION")
            root.recycle()
        }
        return result
    }

    private fun collectRootsForDisplay(displayId: Int): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val perDisplay = runCatching { windowsOnAllDisplays.get(displayId) }.getOrNull().orEmpty()
            // Prefer application windows first so main app content appears before overlays/system bars
            val sorted = perDisplay.sortedBy { if (it.type == AccessibilityWindowInfo.TYPE_APPLICATION) 0 else 1 }
            for (w in sorted) {
                if (w.type == AccessibilityWindowInfo.TYPE_SYSTEM && displayId > 0) continue
                w.root?.let { roots.add(it) }
            }
        }
        if (roots.isEmpty() && displayId == 0) {
            rootInActiveWindow?.let { roots.add(it) }
        }
        return roots
    }

    fun setFocusedText(text: String, displayId: Int = 0): Boolean {
        val roots = collectRootsForDisplay(displayId)
        var fallbackEditable: AccessibilityNodeInfo? = null

        fun findEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isEditable && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                val hit = findEditable(child)
                if (hit != null) {
                    if (hit !== child) {
                        @Suppress("DEPRECATION")
                        child.recycle()
                    }
                    return hit
                }
                @Suppress("DEPRECATION")
                child.recycle()
            }
            return null
        }

        for (root in roots) {
            try {
                val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (focused != null) {
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                    }
                    val ok = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    @Suppress("DEPRECATION")
                    focused.recycle()
                    if (ok) {
                        @Suppress("DEPRECATION")
                        fallbackEditable?.recycle()
                        return true
                    }
                }
                if (fallbackEditable == null) {
                    fallbackEditable = findEditable(root)
                }
            } finally {
                @Suppress("DEPRECATION")
                root.recycle()
            }
        }

        // Virtual displays often don't set FOCUS_INPUT via IME; target the first visible editable node directly
        fallbackEditable?.let { ed ->
            try {
                ed.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                return ed.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            } finally {
                @Suppress("DEPRECATION")
                ed.recycle()
            }
        }
        return false
    }

    fun performImeEnter(displayId: Int = 0): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val roots = collectRootsForDisplay(displayId)
        for (root in roots) {
            try {
                val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (focused != null) {
                    val ok = focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    @Suppress("DEPRECATION")
                    focused.recycle()
                    if (ok) return true
                }
            } finally {
                @Suppress("DEPRECATION")
                root.recycle()
            }
        }
        return false
    }
}
