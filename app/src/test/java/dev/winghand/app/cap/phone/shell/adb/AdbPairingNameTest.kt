package dev.winghand.app.cap.phone.shell.adb

import org.junit.Assert.assertEquals
import org.junit.Test

class AdbPairingNameTest {
    private val appId = "dev.winghand.app"

    @Test
    fun defaultPackageKeepsOriginalName() {
        assertEquals("winghand@Pixel 8", adbPairingName(appId, "Pixel 8"))
        assertEquals("winghand@", adbPairingName(appId, ""))
    }

    @Test
    fun sideBySideInstallsIncludeThePackageSuffix() {
        assertEquals("winghand-dev@Pixel 8", adbPairingName("$appId.dev", "Pixel 8"))
        assertEquals("winghand-logs@Pixel 8", adbPairingName("$appId.logs", "Pixel 8"))
        assertEquals("winghand-qa.beta@Pixel 8", adbPairingName("$appId.qa.beta", "Pixel 8"))
        assertEquals("winghand-dev@", adbPairingName("$appId.dev", ""))
    }
}
