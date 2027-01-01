package io.androidasaagent.app.device

import io.androidasaagent.app.core.RootShell
import kotlinx.serialization.Serializable
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader

@Serializable
data class UiBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

@Serializable
data class UiNodeInfo(
    val index: Int,
    val text: String = "",
    val desc: String = "",
    val id: String = "",
    val className: String = "",
    val packageName: String = "",
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val bounds: UiBounds
)

@Serializable
data class UiSelector(
    val text: String? = null,
    val textContains: String? = null,
    val desc: String? = null,
    val descContains: String? = null,
    val id: String? = null,
    val className: String? = null,
    val clickable: Boolean? = null
)

@Serializable
data class CurrentAppInfo(
    val packageName: String,
    val activityName: String,
    val source: String
)

class UiTreeInspector {
    fun dumpTree(displayId: Int = 0): List<UiNodeInfo> {
        // Priority 1: Live AccessibilityService (sub-10ms, zero disk I/O, supports multi-display)
        val acc = AgentAccessibilityService.instance
        if (acc != null) {
            // Never fall through to `uiautomator dump` when AccessibilityService is connected:
            // uiautomator only dumps display 0, takes 2-4s, and temporarily disconnects AccessibilityService!
            return acc.dumpNodes(displayId)
        }

        // Virtual displays cannot be dumped by `uiautomator dump` (it always captures display 0)
        if (displayId > 0) return emptyList()

        // Priority 2: Root uiautomator XML dump fallback (only when AccessibilityService is disconnected)
        val tmpPath = "/data/local/tmp/aaa_ui_dump.xml"
        val res = RootShell.execSync(
            "uiautomator dump $tmpPath >/dev/null 2>&1 && cat $tmpPath && rm -f $tmpPath",
            asRoot = true,
            timeoutMs = 8000
        )
        if (!res.ok || res.stdout.isBlank()) return emptyList()
        return parseUiAutomatorXml(res.stdout)
    }

    fun findAll(selector: UiSelector, displayId: Int = 0): List<UiNodeInfo> {
        return dumpTree(displayId).filter { node ->
            (selector.text == null || node.text == selector.text) &&
                (selector.textContains == null || node.text.contains(selector.textContains, ignoreCase = true)) &&
                (selector.desc == null || node.desc == selector.desc) &&
                (selector.descContains == null || node.desc.contains(selector.descContains, ignoreCase = true)) &&
                (selector.id == null || node.id.endsWith(selector.id) || node.id == selector.id) &&
                (selector.className == null || node.className.contains(selector.className)) &&
                (selector.clickable == null || node.clickable == selector.clickable)
        }
    }

    fun find(selector: UiSelector, displayId: Int = 0): UiNodeInfo? = findAll(selector, displayId).firstOrNull()

    fun currentApp(): CurrentAppInfo {
        val res = RootShell.execSync(
            "dumpsys activity activities 2>/dev/null | grep -E 'mResumedActivity|topResumedActivity' | head -n 1",
            asRoot = true,
            timeoutMs = 3000
        )
        val m = Regex("""([a-zA-Z0-9._]+)/([a-zA-Z0-9._$]+)""").find(res.stdout)
        if (m != null) {
            return CurrentAppInfo(m.groupValues[1], m.groupValues[2], "dumpsys_activity")
        }
        return CurrentAppInfo(
            packageName = AgentAccessibilityService.lastPackageName,
            activityName = AgentAccessibilityService.lastClassName,
            source = "accessibility"
        )
    }

    private fun parseUiAutomatorXml(xml: String): List<UiNodeInfo> {
        val nodes = mutableListOf<UiNodeInfo>()
        val boundsRegex = Regex("""\[(\d+),(\d+)]\[(\d+),(\d+)]""")
        runCatching {
            val parser = XmlPullParserFactory.newInstance().newPullParser()
            parser.setInput(StringReader(xml))
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG && parser.name == "node") {
                    val text = parser.getAttributeValue(null, "text").orEmpty()
                    val desc = parser.getAttributeValue(null, "content-desc").orEmpty()
                    val resId = parser.getAttributeValue(null, "resource-id").orEmpty()
                    val cls = parser.getAttributeValue(null, "class").orEmpty()
                    val pkg = parser.getAttributeValue(null, "package").orEmpty()
                    val clickable = parser.getAttributeValue(null, "clickable") == "true"
                    val scrollable = parser.getAttributeValue(null, "scrollable") == "true"
                    val boundsStr = parser.getAttributeValue(null, "bounds").orEmpty()
                    val bm = boundsRegex.find(boundsStr)
                    if (bm != null && (text.isNotEmpty() || desc.isNotEmpty() || resId.isNotEmpty() || clickable)) {
                        val b = UiBounds(
                            bm.groupValues[1].toInt(),
                            bm.groupValues[2].toInt(),
                            bm.groupValues[3].toInt(),
                            bm.groupValues[4].toInt()
                        )
                        if (b.right > b.left && b.bottom > b.top) {
                            nodes.add(
                                UiNodeInfo(
                                    index = nodes.size,
                                    text = text,
                                    desc = desc,
                                    id = resId,
                                    className = cls,
                                    packageName = pkg,
                                    clickable = clickable,
                                    editable = cls.contains("EditText"),
                                    scrollable = scrollable,
                                    bounds = b
                                )
                            )
                        }
                    }
                }
                eventType = parser.next()
            }
        }
        return nodes
    }
}
