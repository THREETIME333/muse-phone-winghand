package dev.winghand.app.core.learn.memory

import dev.winghand.app.core.agent.AgentLoop
import dev.winghand.app.core.agent.FakeModel
import dev.winghand.app.core.assembly.toolDispatcher
import dev.winghand.app.core.run.GUEST_VERBS
import dev.winghand.app.core.run.RunId
import dev.winghand.app.core.run.RunSpec
import dev.winghand.app.core.testing.answerReply
import dev.winghand.app.core.testing.assertAnswered
import dev.winghand.app.core.tool.FakeScreen
import dev.winghand.app.core.tool.ToolDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

/** 群里不是主人在说话(只聊天)的一轮:即使调用方把主人的记忆递进来,也只剩不碰主人数据的通用工具,没有任何屏。 */
class GuestRunToolsTest {
    private val owner = RunSpec(RunId("r"), "goal", "c")
    private fun names(d: ToolDispatcher) = d.definitions().map { it.name }.toSet()
    private fun guest() = toolDispatcher(FakeScreen(), memory = memStore(), utterances = UserUtterances(), runSpec = owner.copy(guest = true))

    @Test fun guestRunKeepsOnlyWhitelistedGeneralTools() {
        val ownerTools = names(toolDispatcher(FakeScreen(), memory = memStore(), utterances = UserUtterances(), runSpec = owner))
        assertTrue("memory_save" in ownerTools)

        val guest = guest()
        val verbs = guest.definitions().map { guest.index.verb(it.name) }
        assertTrue("guest tools: ${names(guest)}", verbs.isNotEmpty() && verbs.all { it in GUEST_VERBS })
    }

    @Test fun guestRunWithoutAnyScreenStillAnswers() = runTest {
        assertAnswered("你好", AgentLoop(FakeModel(answerReply("你好")), guest(), "B").run("在吗"))
    }
}
