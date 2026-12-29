package dev.winghand.app.diag

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WinghandLogTest {
    private val files = Files.createTempDirectory("files").toFile()
    private val forwarded = mutableListOf<String>()

    @Before fun setUp() {
        WinghandLog.clearForTest()
        WinghandLog.logcat = { level, tag, msg, _ -> forwarded += "$level/$tag: $msg" }
    }

    @After fun tearDown() = WinghandLog.clearForTest()

    /** 照常转给 logcat,同时留在环里;满了丢最旧的。 */
    @Test fun keepsTheNewestEntriesAndStillForwards() {
        repeat(WinghandLog.CAPACITY + 10) { WinghandLog.w("T", "#$it") }
        WinghandLog.e("T", "bad", IllegalStateException("boom"))
        val recent = WinghandLog.recent()
        assertEquals(WinghandLog.CAPACITY, recent.size)
        assertTrue(recent.first(), recent.first().endsWith("W/T: #11"))
        assertTrue(recent.last(), recent.last().contains("E/T: bad | java.lang.IllegalStateException: boom"))
        assertEquals("E/T: bad", forwarded.last())
    }

    /** 落到 files/logs/recent.log;下个进程起来时上次的那份改名成 previous.log。 */
    @Test fun flushWritesRecentAndInitKeepsThePreviousRun() {
        WinghandLog.init(files)
        WinghandLog.w("T", "before crash")
        WinghandLog.flush()
        val logs = File(files, WinghandLog.DIR)
        assertTrue(File(logs, WinghandLog.RECENT).readText().contains("before crash"))
        WinghandLog.init(files)
        assertTrue(File(logs, WinghandLog.PREVIOUS).readText().contains("before crash"))
        assertTrue(WinghandLog.files().any { it.name == WinghandLog.PREVIOUS })
    }
}
