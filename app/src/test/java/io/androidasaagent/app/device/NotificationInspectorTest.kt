package io.androidasaagent.app.device

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationInspectorTest {

    private val sampleDump = """
        NotificationRecord(0x1a2b: pkg=com.tencent.mobileqq user=UserHandle{0} id=100 tag=null key=0|com.tencent.mobileqq|100 channel=CHANNEL_ID_SHOW_BADGE)
          android.title=String (Alice)
          android.text=String (Meet at 6pm?)
        NotificationRecord(0x3c4d: pkg=com.google.android.gm user=UserHandle{0} id=200 tag=null key=0|com.google.android.gm|200 channel=mail)
          android.title=String (GitHub)
          android.text=String (New release)
          android.bigText=String (New release v0.1.0 is ready to ship)
          android.subText=String (inbox)
    """.trimIndent()

    @Test
    fun parsesAllRecordsAndPrefersBigText() {
        val list = NotificationInspector.parseDumpsys(sampleDump)
        assertEquals(2, list.size)
        assertEquals("com.tencent.mobileqq", list[0].packageName)
        assertEquals("Alice", list[0].title)
        assertEquals("Meet at 6pm?", list[0].text)
        assertEquals("CHANNEL_ID_SHOW_BADGE", list[0].channel)

        assertEquals("com.google.android.gm", list[1].packageName)
        assertEquals("New release v0.1.0 is ready to ship", list[1].text)
        assertEquals("inbox", list[1].subText)
    }

    @Test
    fun filtersByPackageAndKeyword() {
        val qqOnly = NotificationInspector.parseDumpsys(sampleDump, pkgFilter = "com.tencent.mobileqq")
        assertEquals(1, qqOnly.size)
        assertEquals("Alice", qqOnly[0].title)

        val kwOnly = NotificationInspector.parseDumpsys(sampleDump, keyword = "v0.1.0")
        assertEquals(1, kwOnly.size)
        assertEquals("com.google.android.gm", kwOnly[0].packageName)
    }
}
