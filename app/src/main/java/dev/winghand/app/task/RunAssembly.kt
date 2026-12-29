package dev.winghand.app.task

import android.os.IBinder
import android.util.DisplayMetrics
import dev.winghand.app.browser.PageLoans
import dev.winghand.app.cap.phone.a11y.LazyPhoneScreen
import dev.winghand.app.cap.web.WebStack
import dev.winghand.app.cap.web.WebTab
import dev.winghand.app.core.device.access.AppAccessDenied
import dev.winghand.app.core.agent.SpeedFlags
import dev.winghand.app.core.cap.phone.AppPacePlan
import dev.winghand.app.core.model.decision.DecisionModel
import dev.winghand.app.core.learn.knowledge.GuideCatalog
import dev.winghand.app.core.learn.knowledge.KnowledgeStore
import dev.winghand.app.core.learn.memory.MemoryStore
import dev.winghand.app.core.learn.memory.ProfileEntry
import dev.winghand.app.core.learn.memory.TaskMemoryStore
import dev.winghand.app.core.learn.memory.UserUtterances
import dev.winghand.app.core.model.ChatModel
import dev.winghand.app.core.run.record.RunSink
import dev.winghand.app.core.run.ResourceScope
import dev.winghand.app.core.run.trace.RunTrace
import dev.winghand.app.core.model.usage.RunUsageTally
import dev.winghand.app.core.model.usage.RunCost
import dev.winghand.app.core.run.RunSpec
import dev.winghand.app.core.tool.ToolDispatcher
import dev.winghand.app.core.screen.user.UserScreenSource
import dev.winghand.app.record.DetailedTraces
import dev.winghand.app.record.RunHandle
import dev.winghand.app.record.RunRecordStore
import dev.winghand.app.settings.MemorySwitches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 一次运行装配过程中各阶段共用、收尾时要放掉的状态。
 * 各阶段([assembleModels]、[assemblePhone]…)把建好的东西记在这里;不经「建完再记到变量」,取消落在中间也不会漏。
 */
internal class RunAssembly(
    val traces: DetailedTraces,
    // 任务期间的旁路协程(助手连接状态、静音与挪走监视、状态发布),任务结束一并取消
    val side: CoroutineScope,
) {
    // 虚拟屏、网页显示等:建好当场归它,收尾时一起放掉
    val resources = ResourceScope()
    val traceTicket = traces.ticket()
    // 这次运行里经计量的模型请求(含旁路调用),收尾时记进运行记录;费用总是记,算得出价格时任务详情里写出来
    val tally = RunUsageTally(cost = RunCost())
    // 手机一侧(内置助手、无障碍、虚拟屏)第一次 launch_app 时才接上:只用网页、沙箱的任务不需要它们
    var connection: dev.winghand.app.cap.phone.shell.ShellBinding? = null
    var watcher: DeviceStateWatcher? = null
    // 询问 / 自主:开工时取一份,换「自主模式」时跟着变;收尾时交还
    var approval: dev.winghand.app.settings.RunApproval? = null
    var mute: AudioMute? = null
    // 模型标下的任务结束时各 App 的去留(在手机端口上);收尾时交给内置助手
    var afterTask: dev.winghand.app.core.screen.uistate.AfterTaskMarks? = null
    var shellDeath: IBinder.DeathRecipient? = null
    var shellBinder: IBinder? = null
    var record: RunHandle? = null
    var runRecords: RunRecordStore? = null
    // 第一次打开网址时才建;没建过就不用关
    var webStack: WebStack? = null
    // 当前界面(手机/网页)要看分发器;画中画的画面来源随它切换
    var dispatcher: ToolDispatcher? = null
    var mcpEvents: AutoCloseable? = null
    var liveFeed: AutoCloseable? = null
    // 应用访问边界:工具和预览画面共用一份(接手机端口时建),窗口没变时核对结果直接沿用,预览不必每一帧都问窗口
    var accessGuard: dev.winghand.app.core.screen.uistate.AppAccessScreenPort? = null

    suspend fun previewAllowed(): Boolean {
        val guard = accessGuard ?: return false
        return try {
            guard.checkAppAccess()
            true
        } catch (e: CancellationException) { throw e }
        catch (_: AppAccessDenied) { false }
    }
}

internal class RunModels(
    val model: ChatModel,
    // 用户在浏览器页上对着一页问的:那一页借给这个任务当当前网页标签
    val pageLoan: PageLoans.Loan<WebTab>?,
    val light: ChatModel?,
    val decision: DecisionModel?,
    val routedLight: ChatModel?,
    val vision: ChatModel?,
    val visionFallbacks: List<ChatModel>,
    val lightFallbacks: List<ChatModel>,
    val mainFallbacks: List<ChatModel>,
    val knowledge: KnowledgeStore,
    val skills: GuideCatalog,
)

internal class RunPhone(
    val appAccess: dev.winghand.app.settings.AppAccessStore,
    val metrics: DisplayMetrics,
    val pace: AppPacePlan,
    val shellUp: MutableStateFlow<Boolean>,
    val states: DeviceStateWatcher,
    val phoneScreen: LazyPhoneScreen,
    val accessedPhone: dev.winghand.app.core.screen.uistate.AppAccessScreenPort,
)

internal class RunRecord(val sink: RunSink, val trace: RunTrace?)

internal class RunMemory(
    val apps: List<Pair<String, String>>,
    val speed: SpeedFlags,
    val switches: MemorySwitches,
    val memory: MemoryStore?,
    val taskMemory: TaskMemoryStore?,
    val profileSnapshot: List<ProfileEntry>,
    val utterances: UserUtterances,
    val catalog: GuideCatalog,
)

internal class RunPrompt(val userScreens: UserScreenSource, val basePrompt: String, val personaLabel: String?, val runSpec: RunSpec)

internal class RunTools(val runApproval: dev.winghand.app.settings.RunApproval, val promptHook: dev.winghand.app.plugin.PluginPromptHook, val tools: ToolDispatcher)
