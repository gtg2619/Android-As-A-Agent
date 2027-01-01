package io.androidasaagent.app.device

import io.androidasaagent.app.core.RootShell
import kotlinx.serialization.Serializable

@Serializable
data class ActiveNotification(
    val packageName: String,
    val title: String,
    val text: String,
    val subText: String = "",
    val channel: String = ""
)

/**
 * Zero-UI active notification reader (<40ms).
 * Reads incoming unread messages/emails/alerts across all apps without opening screens or waking apps.
 */
object NotificationInspector {
    private val RECORD_REGEX = Regex("""NotificationRecord\([^:]+:\s*pkg=([^\s]+)""")
    private val CHANNEL_REGEX = Regex("""channel=([^\s)]+)""")
    private val TITLE_REGEX = Regex("""android\.title=String \((.*)\)$""")
    private val TEXT_REGEX = Regex("""android\.text=String \((.*)\)$""")
    private val BIG_TEXT_REGEX = Regex("""android\.bigText=String \((.*)\)$""")
    private val SUB_TEXT_REGEX = Regex("""android\.subText=String \((.*)\)$""")

    fun listActive(pkgFilter: String? = null, keyword: String? = null, limit: Int = 40): List<ActiveNotification> {
        val res = RootShell.execSync(
            "dumpsys notification --noredact 2>/dev/null | grep -E 'NotificationRecord\\(|android\\.(title|text|bigText|subText)=String'",
            asRoot = true,
            timeoutMs = 5000
        )
        if (!res.ok || res.stdout.isBlank()) return emptyList()
        return parseDumpsys(res.stdout, pkgFilter, keyword, limit)
    }

    internal fun parseDumpsys(
        rawOutput: String,
        pkgFilter: String? = null,
        keyword: String? = null,
        limit: Int = 40
    ): List<ActiveNotification> {
        if (rawOutput.isBlank()) return emptyList()

        val items = mutableListOf<ActiveNotification>()
        var curPkg = ""
        var curChannel = ""
        var curTitle = ""
        var curText = ""
        var curBigText = ""
        var curSub = ""

        fun flush() {
            val body = curBigText.ifBlank { curText }
            if (curPkg.isNotBlank() && (curTitle.isNotBlank() || body.isNotBlank())) {
                val pkgMatch = pkgFilter.isNullOrBlank() || curPkg.equals(pkgFilter, ignoreCase = true) || curPkg.contains(pkgFilter, ignoreCase = true)
                val kwMatch = keyword.isNullOrBlank() ||
                    curTitle.contains(keyword, ignoreCase = true) ||
                    body.contains(keyword, ignoreCase = true) ||
                    curSub.contains(keyword, ignoreCase = true)
                if (pkgMatch && kwMatch) {
                    items.add(
                        ActiveNotification(
                            packageName = curPkg,
                            title = curTitle,
                            text = body,
                            subText = curSub,
                            channel = curChannel
                        )
                    )
                }
            }
            curPkg = ""
            curChannel = ""
            curTitle = ""
            curText = ""
            curBigText = ""
            curSub = ""
        }

        for (rawLine in rawOutput.lineSequence()) {
            val line = rawLine.trim()
            val rec = RECORD_REGEX.find(line)
            if (rec != null) {
                flush()
                curPkg = rec.groupValues[1]
                curChannel = CHANNEL_REGEX.find(line)?.groupValues?.getOrNull(1).orEmpty()
                continue
            }
            TITLE_REGEX.find(line)?.let { curTitle = it.groupValues[1].trim() }
            TEXT_REGEX.find(line)?.let { curText = it.groupValues[1].trim() }
            BIG_TEXT_REGEX.find(line)?.let { curBigText = it.groupValues[1].trim() }
            SUB_TEXT_REGEX.find(line)?.let { curSub = it.groupValues[1].trim() }
        }
        flush()
        return items.distinctBy { "${it.packageName}|${it.title}|${it.text}" }.take(limit)
    }
}
