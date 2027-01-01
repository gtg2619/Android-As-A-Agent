package io.androidasaagent.app.triggers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerMatcherTest {

    @Test
    fun matchesPackageAndMultiAlias() {
        val cond = "com.tencent.mobileqq|123456789,Alice"
        assertTrue(TriggerEngine.matchesNotification(cond, "com.tencent.mobileqq", "Alice", "hello"))
        assertTrue(TriggerEngine.matchesNotification(cond, "com.tencent.mobileqq", "Friend", "msg", "uin=123456789"))
        assertFalse(TriggerEngine.matchesNotification(cond, "com.tencent.mm", "Alice", "hello"))
        assertFalse(TriggerEngine.matchesNotification(cond, "com.tencent.mobileqq", "Bob", "hello"))
    }

    @Test
    fun matchesUnicodeStyledNicknameViaNfkc() {
        // Mathematical Italic "Hello" normalizes to ASCII "Hello" under NFKC
        val styled = "\uD835\uDC3B\uD835\uDC52\uD835\uDC59\uD835\uDC59\uD835\uDC5C"
        val cond = "com.tencent.mobileqq|999999,Hello"
        assertTrue(TriggerEngine.matchesNotification(cond, "com.tencent.mobileqq", styled, "ping"))
    }

    @Test
    fun emptyPackageOrKeywordActsAsWildcard() {
        assertTrue(TriggerEngine.matchesNotification("|OTP", "com.example.sms", "Bank", "Your OTP is 123456"))
        assertTrue(TriggerEngine.matchesNotification("com.example.sms|", "com.example.sms", "Any", "Message"))
        assertFalse(TriggerEngine.matchesNotification("com.example.sms|", "com.other.app", "Any", "Message"))
    }
}
