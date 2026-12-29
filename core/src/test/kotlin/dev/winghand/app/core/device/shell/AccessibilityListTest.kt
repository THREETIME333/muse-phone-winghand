package dev.winghand.app.core.device.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityListTest {
    private val winghand = PermissionCommands.accessibilityService("dev.winghand.app")
    private val winghandLong = "dev.winghand.app/dev.winghand.app.a11y.WinghandAccessibilityService"
    private val other = "com.example.reader/.ReaderService"
    private val other2 = "org.sample.keys/org.sample.keys.KeyService"

    @Test
    fun emptyOrUnsetValues() {
        listOf(null, "", "   ", "null", "null\n", ":", " : ").forEach { raw ->
            assertEquals("raw=$raw", emptyList<String>(), AccessibilityList.entries(raw))
            assertFalse(AccessibilityList.contains(raw, winghand))
            assertEquals(winghand, AccessibilityList.with(raw, winghand))
            assertEquals("", AccessibilityList.without(raw, winghand))
        }
    }

    @Test
    fun appendKeepsOtherServicesInOrder() {
        assertEquals("$other:$winghand", AccessibilityList.with(other, winghand))
        assertEquals("$other:$other2:$winghand", AccessibilityList.with("$other:$other2\n", winghand))
    }

    @Test
    fun alreadyPresentIsNotDuplicated() {
        assertEquals("$other:$winghand", AccessibilityList.with("$other:$winghand", winghand))
        // 系统里存的是完整类名写法,也算已经有了
        assertEquals("$winghandLong:$other", AccessibilityList.with("$winghandLong:$other", winghand))
        assertTrue(AccessibilityList.contains(winghandLong, winghand))
    }

    @Test
    fun removeKeepsOthersAndHandlesBothSpellings() {
        assertEquals("$other:$other2", AccessibilityList.without("$other:$winghand:$other2", winghand))
        assertEquals(other, AccessibilityList.without("$winghandLong:$other", winghand))
        assertEquals(other, AccessibilityList.without(other, winghand))
        assertEquals("", AccessibilityList.without(winghand, winghand))
    }

    @Test
    fun strayColonsAndSpacesAreCleanedUp() {
        assertEquals("$other:$other2:$winghand", AccessibilityList.with(":$other:: $other2 :", winghand))
        assertEquals("$other:$other2", AccessibilityList.without("$other::$winghand:$other2:", winghand))
    }

    @Test
    fun differentServiceOfSamePackageIsNotConfused() {
        val sibling = "dev.winghand.app/.a11y.OtherService"
        assertFalse(AccessibilityList.contains(sibling, winghand))
        assertEquals(sibling, AccessibilityList.without("$sibling:$winghand", winghand))
    }
}
