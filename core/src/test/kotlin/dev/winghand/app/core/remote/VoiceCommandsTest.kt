package dev.winghand.app.core.remote

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCommandsTest {
    @Test fun offerAndPoll() = runBlocking {
        val q = VoiceCommandQueue()
        q.offer("打开计算器", 1)
        q.offer("点数字七", 2)
        val snap = q.poll(0, -1, 0)
        assertEquals(2, snap.commands.size)
        assertEquals("打开计算器", snap.commands[0].text)
        assertEquals(2L, snap.lastSeq)
    }

    @Test fun interruptClearsPendingAndBumpsGeneration() = runBlocking {
        val q = VoiceCommandQueue()
        q.offer("打开计算器", 1)
        val gen = q.snapshot().generation
        q.offer("等一下，改成打开时钟", 10_000)
        val snap = q.poll(0, gen, 0)
        assertTrue(snap.generation > gen)
        assertEquals(1, snap.commands.size)
        assertTrue(snap.commands[0].interrupt)
    }

    @Test fun partialInterruptIsThrottled() {
        val q = VoiceCommandQueue()
        q.offerPartial("停")
        val gen = q.snapshot().generation
        q.offerPartial("停一下")
        assertEquals(gen, q.snapshot().generation)
    }

    @Test fun pollTimeoutReturnsEmpty() = runBlocking {
        val q = VoiceCommandQueue()
        val snap = q.poll(0, 0, 50)
        assertTrue(snap.commands.isEmpty())
    }
}
