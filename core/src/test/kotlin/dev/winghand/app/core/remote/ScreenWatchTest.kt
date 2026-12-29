package dev.winghand.app.core.remote

import dev.winghand.app.core.screen.uistate.ScreenPort
import dev.winghand.app.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class ScreenWatchTest {
    private class FakeSession(var shot: Screenshot) : ScreenRawSession {
        private val fake = FakeScreen()
        override suspend fun port(): ScreenPort = fake
        override suspend fun release() {}
        override suspend fun screenshotJpeg(): Screenshot = shot
        override fun log(tool: String, pkg: String?, code: String) {}
    }

    private fun shot(fill: Int, changedBlock: Boolean = false): Screenshot {
        val w = 48; val h = 96
        val thumb = ByteArray(w * h) { fill.toByte() }
        if (changedBlock) {
            for (y in 40..50) for (x in 10..20) thumb[y * w + x] = 255.toByte()
        }
        return Screenshot(byteArrayOf(1, 2, 3), 720, 1440, thumb, w, h)
    }

    private fun args(timeoutMs: Long): JsonObject = buildJsonObject { put("timeoutMs", timeoutMs) }

    @Test
    fun watchInitialUnchangedThenChanged() = runBlocking {
        val session = FakeSession(shot(10))
        val tools = ScreenTools(session)
        assertTrue(tools.tools.any { it.name == ScreenTools.WATCH })

        val first = tools.call(ScreenTools.WATCH, args(0))
        assertEquals("true", first["changed"]?.jsonPrimitive?.content)
        assertEquals("true", first["initial"]?.jsonPrimitive?.content)
        // Text-first default: region text + tappable snapshot, no heavy JPEG.
        assertFalse(first.containsKey("screenshotJpegBase64"))
        assertTrue(first.containsKey("regionText"))
        assertTrue(first.containsKey("changedElements"))
        assertTrue(first.containsKey("snapshotId"))

        val unchanged = tools.call(ScreenTools.WATCH, args(300))
        assertEquals("false", unchanged["changed"]?.jsonPrimitive?.content)
        assertFalse(unchanged.containsKey("screenshotJpegBase64"))

        session.shot = shot(10, changedBlock = true)
        val changed = tools.call(
            ScreenTools.WATCH,
            buildJsonObject { put("timeoutMs", 2_000); put("screenshot", true) },
        )
        assertEquals("true", changed["changed"]?.jsonPrimitive?.content)
        assertTrue(changed.containsKey("bbox"))
        // JPEG capability retained on explicit request.
        assertTrue(changed.containsKey("screenshotJpegBase64"))
        assertEquals("2", changed["seq"]?.jsonPrimitive?.content)
    }

    @Test
    fun batchChainsWatchAndCompactInOneCall() = runBlocking {
        val session = FakeSession(shot(10))
        val tools = ScreenTools(session)
        val r = tools.call(
            ScreenTools.BATCH,
            buildJsonObject {
                put("compact", true)
                putJsonArray("steps") {
                    add(buildJsonObject {
                        put("tool", ScreenTools.WATCH)
                        put("args", buildJsonObject { put("timeoutMs", 0) })
                    })
                    add(buildJsonObject {
                        put("tool", ScreenTools.TAP)
                        put("args", buildJsonObject { put("x", 10); put("y", 10) })
                        put("waitAfterMs", 1)
                    })
                }
                put("watchAfter", buildJsonObject { put("timeoutMs", 200) })
            },
        )
        assertEquals("true", r["ok"]?.jsonPrimitive?.content)
        assertEquals("2", r["executed"]?.jsonPrimitive?.content)
        assertTrue(r.containsKey("watch"))
    }
}
