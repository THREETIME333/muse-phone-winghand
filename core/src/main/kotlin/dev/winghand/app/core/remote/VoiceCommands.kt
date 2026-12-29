package dev.winghand.app.core.remote

import kotlinx.coroutines.delay

/**
 * 边说边做:用户语音实时指挥的指令队列。
 *
 * 手机端连续听写,每句定稿入队;云端 agent 用 voice_poll 长轮询取指令、边执行边继续听。
 * 打断:说出「停/等一下/别…/改成…」一类话,代次 generation +1、未执行指令清空,
 * agent 看到 generation 变了就放弃当前计划,按新指令走。操作能力不削弱:
 * 队列只是把话递过去,执行仍走全部 screen_* 工具。
 */
class VoiceCommandQueue {
    data class Command(val seq: Long, val generation: Long, val text: String, val interrupt: Boolean, val atMs: Long)

    data class Snapshot(
        val generation: Long,
        val listening: Boolean,
        val partial: String,
        val commands: List<Command>,
        val lastSeq: Long,
    )

    private val lock = Any()
    private val queue = ArrayDeque<Command>()
    private var seq = 0L
    private var generation = 0L
    private var listening = false
    private var partial = ""

    fun setListening(on: Boolean) = synchronized(lock) {
        listening = on
        if (!on) partial = ""
    }

    /** 正在说的半句(还没定稿),给 agent 和界面看;含打断词时立刻打断,不等定稿。 */
    fun offerPartial(text: String) {
        synchronized(lock) { partial = text }
        if (isInterrupt(text)) interrupt()
    }

    /** 一句定稿入队。打断句先清队列升代次,再作为新一代第一条入队。 */
    fun offer(text: String, nowMs: Long = System.currentTimeMillis()): Command? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val interrupt = isInterrupt(clean)
        if (interrupt) interrupt()
        return synchronized(lock) {
            partial = ""
            val cmd = Command(++seq, generation, clean, interrupt, nowMs)
            queue.addLast(cmd)
            while (queue.size > MAX_PENDING) queue.removeFirst()
            cmd
        }
    }

    private var lastInterruptMs = 0L

    /** 立刻打断:代次+1,未执行指令全清。1.5 秒内重复触发(半句反复报)只升一次。 */
    fun interrupt(nowMs: Long = System.currentTimeMillis()): Long = synchronized(lock) {
        if (nowMs - lastInterruptMs < 1_500 && lastInterruptMs != 0L) return generation
        lastInterruptMs = nowMs
        queue.clear()
        ++generation
    }

    fun snapshot(afterSeq: Long = 0): Snapshot = synchronized(lock) {
        Snapshot(generation, listening, partial, queue.filter { it.seq > afterSeq }, seq)
    }

    /** 长轮询:有新指令或代次变化立刻回;超时回当前快照(几十字节,无指令)。 */
    suspend fun poll(afterSeq: Long, afterGeneration: Long, timeoutMs: Long): Snapshot {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(0, MAX_TIMEOUT_MS)
        while (true) {
            val snap = snapshot(afterSeq)
            if (snap.commands.isNotEmpty() || snap.generation != afterGeneration) return snap
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return snap
            delay(minOf(left, 120))
        }
    }

    companion object {
        const val MAX_PENDING = 20
        const val MAX_TIMEOUT_MS = 25_000L
        private val INTERRUPT_WORDS = listOf(
            "停", "等一下", "等等", "别", "不要", "改成", "换成", "不是", "取消", "stop", "wait", "cancel",
        )

        fun isInterrupt(text: String): Boolean {
            val t = text.trim().lowercase()
            if (t.isEmpty()) return false
            // 「停」只认句首或整句,免得「停留」之类误伤;其余词出现即打断。
            if (t == "停" || t.startsWith("停，") || t.startsWith("停,") || t.startsWith("停下")) return true
            return INTERRUPT_WORDS.drop(1).any { t.contains(it) }
        }
    }
}

/** 全 App 共用一条队列:界面往里说,relay 的 voice_poll 往外取。 */
object VoiceCommands {
    val queue = VoiceCommandQueue()
}
