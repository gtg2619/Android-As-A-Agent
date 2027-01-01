package io.androidasaagent.app.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGuardTest {

    @Test
    fun blocksDestructiveRootCommands() {
        assertTrue(SafetyGuard.isDestructiveCommand("rm -rf /data"))
        assertTrue(SafetyGuard.isDestructiveCommand("dd if=/dev/zero of=/dev/block/sda"))
        assertTrue(SafetyGuard.isDestructiveCommand("reboot bootloader"))
        assertTrue(SafetyGuard.isDestructiveCommand("magisk --remove-modules"))
    }

    @Test
    fun allowsReadOnlyAndNormalShellCommands() {
        assertFalse(SafetyGuard.isDestructiveCommand("ss -tlnp"))
        assertFalse(SafetyGuard.isDestructiveCommand("dumpsys notification --noredact"))
        assertFalse(SafetyGuard.isDestructiveCommand("rm -f /data/local/tmp/aaa_ui_dump.xml"))
    }

    @Test
    fun detectsRiskyPaymentLabels() {
        assertTrue(SafetyGuard.isRiskyUiLabel("确认支付 ¥99.00"))
        assertTrue(SafetyGuard.isRiskyUiLabel("Confirm Payment"))
        assertFalse(SafetyGuard.isRiskyUiLabel("Search messages"))
    }
}
