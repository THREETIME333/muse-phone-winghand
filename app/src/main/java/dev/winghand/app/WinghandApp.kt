package dev.winghand.app

import dev.winghand.app.diag.WinghandLog
import android.app.Application
import android.content.ComponentCallbacks2
import android.util.Log
import dev.winghand.app.R
import dev.winghand.app.voice.ondevice.OnDeviceEngines
import dev.winghand.app.cap.phone.PhoneServices
import dev.winghand.app.cap.sandbox.AndroidSandbox
import dev.winghand.app.cap.sandbox.RuntimePreparer
import dev.winghand.app.cap.sandbox.SandboxDirs
import dev.winghand.app.cap.sandbox.SandboxOwner
import dev.winghand.app.cap.sandbox.SandboxState
import dev.winghand.app.cap.sandbox.SkillsSync
import dev.winghand.app.cap.sandbox.WorkspaceKey
import dev.winghand.app.cap.web.SiteRegistry
import dev.winghand.app.cap.web.WebOwner
import dev.winghand.app.cap.web.cdp.WebDevtools
import dev.winghand.app.capsule.AppForeground
import dev.winghand.app.capsule.CapsuleController
import dev.winghand.app.chat.ConversationDeleter
import dev.winghand.app.chat.ConversationStore
import dev.winghand.app.chat.ProjectDeleter
import dev.winghand.app.chat.ProjectEnvStore
import dev.winghand.app.chat.ProjectStore
import dev.winghand.app.chat.SharedDraftStore
import dev.winghand.app.chat.WorkspaceResolver
import dev.winghand.app.chat.chatViewModel
import dev.winghand.app.frontdesk.DeskRegistry
import dev.winghand.app.task.ConfirmationNotifier
import dev.winghand.app.core.agent.TaskState
import dev.winghand.app.core.cap.sandbox.SandboxStatus
import dev.winghand.app.core.run.Outbox
import dev.winghand.app.core.run.RunStore
import dev.winghand.app.core.model.usage.UsageLedger
import dev.winghand.app.core.workspace.SandboxTree
import dev.winghand.app.i18n.AppLanguage
import dev.winghand.app.i18n.ResourceTexts
import dev.winghand.app.i18n.UiText
import dev.winghand.app.i18n.tr
import dev.winghand.app.memory.MemoryRuntime
import dev.winghand.app.record.DetailedTraces
import dev.winghand.app.record.RunRecordStore
import dev.winghand.app.knowledge.FileRouteStore
import dev.winghand.app.settings.FeatureFlags
import dev.winghand.app.settings.ProviderStore
import dev.winghand.app.settings.proactiveTarget
import dev.winghand.app.settings.proactiveTargeted
import dev.winghand.app.task.FileChildRunStore
import dev.winghand.app.task.FileOutboxStore
import dev.winghand.app.task.FileRunStateStore
import dev.winghand.app.task.LocalChannel
import dev.winghand.app.task.RemoteTaskHub
import dev.winghand.app.task.ResourceScheduler
import dev.winghand.app.task.RunRecovery
import dev.winghand.app.task.TaskCenterState
import dev.winghand.app.task.TaskEnvironment
import dev.winghand.app.task.TaskRecovery
import dev.winghand.app.task.TaskService
import dev.winghand.app.task.TriggerOutcomes
import dev.winghand.app.task.TriggerRuntime
import dev.winghand.app.teach.TeachRuntime
import dev.winghand.app.chat.ui.ChatViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * App 容器:进程里共用的服务都在这里建一份,经各自的 Owner 接口交给安卓入口(界面、服务、广播、provider),
 * 其余代码经构造参数拿到。助手进程(HelperMain、ShellService)没有这个对象,不用这里的任何服务。
 */
class WinghandApp : Application(), WebOwner, SandboxOwner, TaskEnvironment.Owner, PhoneServices.Owner,
    MemoryRuntime.Owner, ProviderStore.Owner, FileRouteStore.Owner, TaskRecovery.Owner,
    dev.winghand.app.settings.VoiceSettings.Owner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 比页面长寿的作用域:页面销毁后仍要跑完的收尾(如通话转写写回)放这里。 */
    val appScope: CoroutineScope get() = scope

    /** 手机能力的服务:内置助手、共用的 shell 连接、配对、「去设置」提示。 */
    override val phone: PhoneServices by lazy { PhoneServices(this) }

    /** 网页标签的 DevTools 会话入口:整个进程一份;连不上时经内置助手代连。 */
    override val webDevtools: WebDevtools by lazy { WebDevtools(phone.hub::openDevtoolsSocket) }

    /** 各任务的标签池共用的标签总数上限。 */
    val resources = ResourceScheduler()
    val detailedTraces by lazy { DetailedTraces(this) }

    /** 运行记录(`files/runs/`):整个进程一份,在跑集合和目录大小缓存都记在它身上。 */
    val runRecords: RunRecordStore by lazy { RunRecordStore(this) }

    val remoteTasks by lazy { RemoteTaskHub(this) }


    /** 通话功能：设置页负责开关与凭证；CallRuntime 是本地状态与实时语音的宿主，AndroidPhoneCallPort 是交给模型的工具入口。 */
    private val callRuntime = lazy { dev.winghand.app.calls.CallRuntime(this) }
    val calls by callRuntime
    val callPort by lazy { dev.winghand.app.calls.AndroidPhoneCallPort(calls) }

    /** 手机数据工具(短信、通话记录、联系人、日历、健康、设置……)的 App 侧实现。 */
    val phoneData by lazy {
        val phone = dev.winghand.app.cap.phone.PhoneServices.of(this)
        dev.winghand.app.cap.phonedata.AndroidPhoneData(this, { phone.shellManager.commandRunner }, { phone.hub.shell.value })
    }

    /** Web 控制台读的对话与运行中任务;只读,不参与任务执行。 */
    val remoteCompanion by lazy {
        dev.winghand.app.chat.RemoteConversationReader(conversations) { taskState.runs.value }
    }

    /** 微信渠道：凭证、监听和渠道适配器整个进程一份；任务仍由 TaskService 执行。 */
    val wechat by lazy {
        dev.winghand.app.wechat.WechatRuntime(this,
            dev.winghand.app.wechat.WechatStore(java.io.File(filesDir, "wechat"),
                dev.winghand.app.settings.KeystoreKeyCipher("winghand-wechat-account")))
    }

    /** Telegram Bot channel: encrypted token, long-polling monitor, and Channel adapter. */
    val telegram by lazy {
        dev.winghand.app.telegram.TelegramRuntime(this,
            dev.winghand.app.telegram.TelegramStore(java.io.File(filesDir, "telegram"),
                dev.winghand.app.settings.KeystoreKeyCipher("winghand-telegram-account")))
    }

    /** Discord 渠道：Bot Token、Gateway 监听与渠道适配器；任务仍由 TaskService 执行。 */
    val discord by lazy { dev.winghand.app.discord.DiscordRuntime(this) }

    /** Slack 渠道：Bot/App Token、Socket Mode 监听与渠道适配器；任务仍由 TaskService 执行。 */
    val slack by lazy { dev.winghand.app.slack.SlackRuntime(this) }

    /**
     * 远程渠道登记表:按 id 找渠道、问能否解锁、启动时拉起、关闭时停下都走这里。
     * 新增渠道在这里加一行(再加设置页入口、清单里的服务、备份列表里的加密文件各一行)。
     */
    val channels by lazy {
        dev.winghand.app.channel.RemoteChannels(listOf(
            dev.winghand.app.channel.RemoteChannel(dev.winghand.app.wechat.WechatChannel.ID) { wechat },
            dev.winghand.app.channel.RemoteChannel(dev.winghand.app.telegram.TelegramChannel.ID) { telegram },
            dev.winghand.app.channel.RemoteChannel(dev.winghand.app.discord.DiscordChannel.ID) { discord },
            dev.winghand.app.channel.RemoteChannel(dev.winghand.app.slack.SlackChannel.ID) { slack },
        ))
    }

    /** 本机授权的主屏唤醒/解锁；电脑连接和无人值守定时任务共用同一条确定性流程。 */
    val deviceAccess by lazy { dev.winghand.app.device.AndroidDeviceAccess(this) { phone.hub.shell.value } }

    /**
     * 电脑连接(MCP):开关、访问令牌(和服务商的 Key 一样加密存)、监听。局域网那种默认关着;
     * USB 那种由电脑经 adb 打开,只到这次关机为止(开机编号和 shell 里 `settings get global boot_count` 读到的一样)。
     */
    val mcp by lazy {
        val settingsDir = java.io.File(filesDir, "settings")
        val settings = dev.winghand.app.settings.McpSettings(settingsDir, dev.winghand.app.settings.KeystoreKeyCipher("winghand-mcp-token"),
            migrateTaskOwner = { remoteTasks.migrateOwner(it, dev.winghand.app.core.remote.RemoteOwnership.NETWORK) })
        val history = dev.winghand.app.task.PhoneHistory(conversations, runRecords, detailedTraces.store,
            live = { remoteTasks.list(100) })
        dev.winghand.app.mcp.McpRuntime(this, settings,
            dev.winghand.app.settings.McpUsbSettings(settingsDir,
                bootId = { android.provider.Settings.Global.getString(contentResolver, android.provider.Settings.Global.BOOT_COUNT) ?: "null" },
                infoFile = { getExternalFilesDir(null)?.let { java.io.File(it, dev.winghand.app.core.mcp.McpUsb.INFO_FILE) } },
                migrateTaskOwner = { remoteTasks.migrateOwner(it, dev.winghand.app.core.remote.RemoteOwnership.USB) }),
            remoteTasks, deviceAccess,
            dev.winghand.app.settings.RelaySettings(settingsDir, dev.winghand.app.settings.KeystoreKeyCipher("winghand-remote-relay")),
            history, callPort, remoteCompanion,
            dev.winghand.app.settings.RelayOAuthStore(settingsDir, dev.winghand.app.settings.KeystoreKeyCipher("winghand-remote-oauth")))
    }
    val childRuns by lazy { FileChildRunStore(java.io.File(filesDir, "children-v3.json")) }
    /** 询问 / 自主(默认自主);手机操作「做事时」里的「自主模式」经 [approvalControl] 改。 */
    val approvals: dev.winghand.app.settings.ApprovalStore by lazy { dev.winghand.app.settings.ApprovalStore(java.io.File(filesDir, "approvals.json")) }
    /** 全局的询问 / 自主和各任务自己的那一份。 */
    val approvalControl: dev.winghand.app.settings.ApprovalControl by lazy { dev.winghand.app.settings.ApprovalControl(approvals) }

    /** 外部 MCP server 的设置(与「连接电脑」的 inbound 设置分开)。 */
    val mcpServers by lazy {
        dev.winghand.app.settings.McpServerStore(
            java.io.File(filesDir, "settings"),
            dev.winghand.app.settings.KeystoreKeyCipher("winghand-mcp-servers"),
            stdio = dev.winghand.app.core.cap.mcp.McpStdioLauncher { workspace, argv, environment ->
                val process = AndroidSandbox(this, SandboxState.get(this)).openProcess(workspace, argv, null, environment)
                object : dev.winghand.app.core.cap.mcp.McpStdioProcess {
                    override val stdin get() = process.stdin
                    override val stdout get() = process.stdout
                    override val stderr get() = process.stderr
                    override fun close() = process.close()
                }
            },
            catalog = dev.winghand.app.settings.McpCatalogAssets.load(this),
            packageProvisioner = dev.winghand.app.mcp.McpPackageManager(AndroidSandbox(this, SandboxState.get(this))),
        )
    }
    /** 已安装的插件:zip 安装、启停与只读技能;任务开始时给技能目录一份固定快照。 */
    val plugins by lazy {
        dev.winghand.app.plugin.PluginRegistry(filesDir, scope,
            log = { msg, e -> WinghandLog.w("WinghandPlugin", msg, e) })
    }

    /** 人格:命名的自定义提示词层,存在 settings 目录;不加密,不含密钥。 */
    val personas by lazy { dev.winghand.app.settings.PersonaStore(java.io.File(filesDir, "settings")) }
    override val tabBudget get() = resources.tabBudget

    /** 任务结束后留在后台接着运行的那一页;关掉时在来源对话那一轮记下原因(对话页那一轮下面显示「后台网页已关闭」)。 */
    override val pageKeeper: dev.winghand.app.cap.web.PageKeeper by lazy {
        dev.winghand.app.cap.web.PageKeeper(this, tabBudget).also { k ->
            k.onClosed = { p, reason ->
                p.runId?.let { runId ->
                    scope.launch(Dispatchers.IO) {
                        runCatching { conversations.updateTurn(p.conversationId, runId) { it.copy(keptPageClosed = reason.wire) } }
                            .onFailure { WinghandLog.w("WinghandApp", "could not note the kept page closing", it) }
                    }
                }
            }
        }
    }

    /** 记忆、个人技能、开关与结果卡片提示。 */
    override val memory: MemoryRuntime by lazy { MemoryRuntime(this) }

    /** 本机的 token 用量账本:经模型配置建出的每个模型的每次调用都记在这里。 */
    val usage: UsageLedger by lazy { UsageLedger(java.io.File(filesDir, "usage-v1.json")) }

    /** 模型配置与 Key;建出的模型都套上计量,记到 [usage]。 */
    override val providers: ProviderStore by lazy {
        ProviderStore.create(this, usage, "Winghand/${BuildConfig.VERSION_NAME}",
            proactiveUsage = usage::proactiveTokensToday,
            proactiveCalls = usage::proactiveCallsToday,
            externalConfigReferences = {
                conversations.referencedModelConfigIds() +
                    dev.winghand.app.voice.model.VoiceModelEnvironment.referencedThinkConfigIds(this)
            },
        ).also { store ->
            voiceSettings.reconcileTtsChoice(store)
            scope.launch(Dispatchers.Main.immediate) {
                store.providers.collect { voiceSettings.reconcileTtsChoice(store) }
            }
        }
    }

    /** 语音转文字的选择:整个进程一份,设置页改了输入框立刻看得到(两份实例互相看不到对方的 set)。 */
    val speech: dev.winghand.app.voice.SpeechSettings by lazy { dev.winghand.app.voice.SpeechSettings.get(this) }

    /** 语音输入的入口,输入框和悬浮胶囊共用。 */
    val voice: dev.winghand.app.voice.VoiceInput by lazy { dev.winghand.app.voice.VoiceInput(this, speech) }

    /** 用 ChatGPT 登录:跑在 App 的作用域里,期间开前台服务撑住进程(见 [dev.winghand.app.settings.ChatGptSignIns])。 */
    val chatGptSignIn by lazy {
        dev.winghand.app.settings.ChatGptSignIns(scope,
            keepAlive = { dev.winghand.app.settings.ChatGptSignInService.start(this) },
            log = { msg, e -> WinghandLog.w("WinghandChatGpt", msg, e) })
    }

    /** 经验路线。 */
    override val routes: FileRouteStore by lazy { FileRouteStore.create(this) }

    /** 异常退出后留下的系统改动的恢复;在跑的任务登记在这里。 */
    override val taskRecovery: TaskRecovery by lazy { TaskRecovery(this, phone.sharedShell) }

    /** 运行账本与送达账本:整个进程一份,任务服务和启动时的恢复共用(同一个文件不能有两份实例)。 */
    val runStore: RunStore by lazy { FileRunStateStore(java.io.File(filesDir, "runs-v3.json")) }
    // 送达账本裁剪时留着还没了结的运行善后要查的回执(见 RunRecovery.receiptsToKeep)
    val outbox: Outbox by lazy {
        Outbox(FileOutboxStore(java.io.File(filesDir, "outbox-v3.json"), kept = { RunRecovery.receiptsToKeep(runStore.all()) }))
    }

    /** 同对话下一件任务的持久队列:用户明确排队的和引导 fallback 都在这里,任务服务与界面共用。 */
    val followUpQueue: dev.winghand.app.task.FollowUpQueue by lazy {
        dev.winghand.app.task.FollowUpQueue(
            dev.winghand.app.task.FileFollowUpQueueStore(java.io.File(filesDir, "followups-v1.json")),
        )
    }

    /** 没结束的运行的善后(标中断、补送、告知):进程里只做一次,App 启动和任务服务启动都调它。 */
    val runRecovery: RunRecovery by lazy {
        val app = this
        val local = LocalChannel { _, delivery ->
            TaskService.ensureChannels(app)
            TaskService.notifyDelivery(app, delivery, TaskService.nextResultId())
        }
        val labels = dev.winghand.app.ui.ToolLabels()
        RunRecovery(runStore, outbox, { id -> if (id == LocalChannel.ID) local else channels.channelFor(id) }, object : TriggerOutcomes {
            override fun interrupted(key: String, reason: String) = TriggerRuntime.interrupted(app, key, reason)
            override fun delivered(key: String) = TriggerRuntime.delivered(app, key)
            override fun actionFailed(key: String, reason: String) = TriggerRuntime.actionFailed(app, key, reason)
        }, conversations, scope, records = runRecords.reader(), label = labels::label,
            appLabel = { dev.winghand.app.task.ConfirmationNotifier.appLabel(app, it) },
            languageTag = { dev.winghand.app.i18n.AppLanguage.resolved(app).tag },
            // 上个进程里任务等用户时发的「需要你」通知:任务已经不在,一并撤掉
            clearStaleNotices = { TaskService.clearStaleAttention(app) })
    }

    /** 站点登记表(登录过的网站等):设置页和标签池共用。 */
    override val webSites: SiteRegistry by lazy { SiteRegistry(java.io.File(filesDir, "web")) }

    /** `files/sandbox/` 的树锁:安装、重置、命令、下载、附件都在它的许可里写。 */
    override val sandboxTree = SandboxTree()

    /** 任务从 App 拿的模型来源、评测钩子、屏幕画面的开关。 */
    override val tasks = TaskEnvironment()

    /** 沙箱状态:安装服务更新的,设置页与 Agent 看到的是同一份。 */
    override val sandboxState: SandboxState by lazy { SandboxState(this) }

    /** 对话记录:整个进程一份,任务服务、聊天界面、结果卡片的按钮共用。 */
    val conversations: ConversationStore by lazy { ConversationStore(this) }

    /**
     * 电话里还没回的请示:问题写进所属会话,主人在会话里或通知里回,先到的算数。
     * 写会话放在一条单独的 IO 线上,问题和回答按先后落盘。
     */
    val ownerQuestions: dev.winghand.app.calls.OwnerQuestions by lazy {
        val io = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1)
        dev.winghand.app.calls.OwnerQuestions(
            write = { id, turn -> scope.launch(io) { runCatching { conversations.append(id, turn) } } },
            askedLine = { question, notified ->
                tr(R.string.calls_owner_ask_line, question) + if (notified) "" else "\n" + tr(R.string.calls_owner_ask_notify_off)
            },
            answeredLine = { tr(R.string.calls_owner_ask_answered) },
            withdrawnLine = { tr(R.string.calls_owner_ask_withdrawn) },
        )
    }

    /** 项目定义:整个进程一份。 */
    val projects: ProjectStore by lazy { ProjectStore(this) }

    /** 项目级环境变量(加密):项目工作区里跑的命令都带上。 */
    val projectEnv: ProjectEnvStore by lazy {
        ProjectEnvStore(
            java.io.File(filesDir, ProjectEnvStore.DIRECTORY),
            dev.winghand.app.settings.KeystoreKeyCipher(ProjectEnvStore.KEY_ALIAS),
        )
    }

    /** 沙箱工作区 [wire] 自带的环境变量:项目工作区给项目的,对话自己的工作区没有。 */
    fun workspaceEnv(wire: String): Map<String, String> =
        (WorkspaceKey.parse(wire) as? WorkspaceKey.Project)?.let { projectEnv.get(it.id) }.orEmpty()

    /** 对话编号到工作区的解析器(不依赖 [chat] 避免循环 lazy)。 */
    val workspaceResolver: WorkspaceResolver by lazy { WorkspaceResolver(conversations, projects) }

    /** 系统分享尚未发送的草稿和它的私有附件副本。 */
    val sharedDrafts: SharedDraftStore by lazy { SharedDraftStore(java.io.File(filesDir, "shared-drafts")) }

    /** 用户自己打开的终端(按工作区):只从界面进,不交给任何任务,也不写运行记录。 */
    val terminals: dev.winghand.app.terminal.TerminalHub by lazy {
        dev.winghand.app.terminal.TerminalHub(this, conversations, projects)
    }

    /** 删项目:停掉旗下对话的当前任务、删除项目内对话与项目定义,并清掉共享工作区 `p-<id>`。 */
    val projectDeleter: ProjectDeleter by lazy {
        val app = this
        ProjectDeleter(
            projects, conversations, taskState.activeConversations,
            cancelTasks = { id -> taskState.runs.value.filter { it.conversationId == id }.forEach { TaskService.cancel(app, it.key) } },
            schedulesOf = { id -> TriggerRuntime.list(app).filter { it.threadId == id }.map { it.id } },
            deleteProjectWorkspace = { pid -> SandboxDirs(app).deleteWorkspace(WorkspaceKey.Project(pid)) },
            forgetRemoteTasks = { id ->
                if (dev.winghand.app.core.remote.RemoteTaskService.isConversation(id)) remoteTasks.forget(id)
            },
            onDeleted = { pid, ids ->
                val imports = dev.winghand.app.task.DeviceImportStore.get(app)
                imports.removeWorkspace(WorkspaceKey.Project(pid).wire)
                ids.forEach(imports::removeConversation)
                projectEnv.delete(pid)
            },
        )
    }

    private val deskRegistry = lazy { DeskRegistry(this) }

    /** 每条会话一个常驻前台:聊天页、语音通话等入口从这里拿同一个前台、它的工具执行器和背景。 */
    val desks: DeskRegistry by deskRegistry

    /** 前台的一轮(回话队列、原话核对、存下这一轮):聊天页和外部入口(别的 AI)共用,同一段对话只有一个回话队列。 */
    val deskTurns: dev.winghand.app.frontdesk.DeskTurns by lazy {
        val app = this
        dev.winghand.app.frontdesk.DeskTurns(
            conversations,
            { id, words -> desks.executor(id, words) },
            { id, first -> dev.winghand.app.frontdesk.titleDeskConversation(app, id, first) },
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default),
            kotlinx.coroutines.Dispatchers.IO,
        )
    }

    /**
     * 给任务服务问的:运行 runKey 以 end 收尾时,是不是有前台正跟着这次运行、会把结局说出来(见 [DeskRegistry.reportsEnding]);
     * 是的话任务不再自己发「任务完成」。一个前台都还没建过时不为这一问去建。
     */
    val deskReportsEnding: (runKey: String, end: TaskState) -> Boolean =
        { runKey, end -> deskRegistry.isInitialized() && desks.reportsEnding(runKey, end) }

    /** 删对话(侧栏长按):停掉它的当前任务并删工作区(同项目对话保留共享工作区),保留定时任务。 */
    val conversationDeleter: ConversationDeleter by lazy {
        val app = this
        ConversationDeleter(
            conversations, taskState.activeConversations,
            forgetRemoteTasks = { id ->
                if (dev.winghand.app.core.remote.RemoteTaskService.isConversation(id)) remoteTasks.forget(id)
            },
            cancelTasks = { id -> taskState.runs.value.filter { it.conversationId == id }.forEach { TaskService.cancel(app, it.key) } },
            schedulesOf = { id -> TriggerRuntime.list(app).filter { it.threadId == id }.map { it.id } },
            deleteWorkspace = { id ->
                // 工作区里有附件、用户发来的屏幕、任务写的文件;沙箱里的命令碰得到这里,和命令、导入、重置互斥着删
                SandboxDirs(app).deleteWorkspace(WorkspaceKey.Conversation(id))
            },
            isSharedWorkspace = { id -> workspaceResolver.isShared(id) },
            onDeleted = { id ->
                dev.winghand.app.task.DeviceImportStore.get(app).removeConversation(id)
            },
        )
    }

    /** 用户发来的屏幕(跟着各自的对话存在工作区里)。 */
    val userScreens: dev.winghand.app.chat.UserScreenFiles by lazy { dev.winghand.app.chat.UserScreenFiles(this) }

    /** 应用访问(禁用了哪些 App):整个进程一份,设置页和各任务共用。 */
    val appAccess: dev.winghand.app.settings.AppAccessStore by lazy {
        dev.winghand.app.settings.AppAccessStore(java.io.File(filesDir, "app-access.json"))
    }

    // 要写在 [proactive] 前面:委托在构造时按声明顺序取
    private val proactiveLazy = lazy {
        dev.winghand.app.proactive.ProactiveRuntime.create(this,
            { dev.winghand.app.proactive.AppGate.of(appAccess.current()) },
            appAccess.state.map { dev.winghand.app.proactive.AppGate.of(it) }.distinctUntilChanged(),
            dev.winghand.app.proactive.TriageHooks(
            target = { providers.proactiveTarget() }, model = { call -> providers.proactiveTargeted(call) },
            tokensToday = { usage.proactiveTokensToday() }, callsToday = { usage.proactiveCallsToday() },
            usageVersion = { usage.version }, busy = taskState.busy,
        ),
            // 小应用的通知数据来源开着时监听要一直连着(主动能力关着、锁屏时也是)
            keepBound = { dev.winghand.app.miniapp.NoticeFeedListener.keepBound(this) },
        ) { phone.shellManager.commandRunner }
    }

    /** 主动能力:通知白名单、监听与本机收件箱。 */
    val proactive by proactiveLazy

    /** [proactive] 建过没有。通知监听在主动能力关着、又还没建过时不为通知数据来源把它建起来。 */
    val proactiveCreated: Boolean get() = proactiveLazy.isInitialized()

    /** 首页推荐任务。文件还不存在时,由界面用当前语言的内置示例初始化一次。 */
    val recommendedTasks: dev.winghand.app.settings.RecommendedTaskStore by lazy {
        dev.winghand.app.settings.RecommendedTaskStore(java.io.File(filesDir, dev.winghand.app.settings.RecommendedTaskStore.FILE))
    }

    /** 各 Run 的队列与展示状态跟 App 进程走，Service 重建时继续使用同一份。 */
    val taskState: TaskCenterState by lazy {
        TaskCenterState(getSystemService(android.app.ActivityManager::class.java).isLowRamDevice)
    }

    /** Winghand 自己的界面此刻看不看得见。 */
    val foreground = AppForeground()

    /** 自身操作的进程内 UI 请求(开 Winghand 的页/文件);任务服务发,MainActivity 处理。 */
    val selfUi = dev.winghand.app.self.SelfUi()

    /** 更新镜像:用户可增删改排序;检查更新和下载都按它走,官方 GitHub 始终兜底。 */
    /** Skydive 握手报的客户端版本;官方地址问不到时走和检查更新同一份镜像。 */
    val skydiveVersions: dev.winghand.app.core.cap.phone.skydive.SkydiveClientVersions by lazy {
        val prefs = getSharedPreferences("skydive_client", MODE_PRIVATE)
        val official = dev.winghand.app.core.cap.phone.skydive.SkydiveProtocol.CLIENT_VERSION_URL
        dev.winghand.app.core.cap.phone.skydive.SkydiveClientVersions(
            ProviderStore.shortHttp,
            urls = { (listOf(official) + dev.winghand.app.about.UpdateMirrors.candidates(official, updateMirrors.snapshot())).distinct() },
            load = { prefs.getString("version", null) },
            save = { prefs.edit().putString("version", it).apply() },
        )
    }
    val updateMirrors: dev.winghand.app.about.UpdateMirrorStore by lazy {
        dev.winghand.app.about.UpdateMirrorStore(java.io.File(filesDir, dev.winghand.app.about.UpdateMirrorStore.FILE))
    }

    /** 检查更新:查到的新版本跟进程走,侧栏、设置首页、关于页的红点看同一份。 */
    val updates: dev.winghand.app.about.UpdateChecker by lazy {
        dev.winghand.app.about.UpdateChecker(java.io.File(filesDir, "update-v1.json"), BuildConfig.VERSION_NAME,
            mirrorSettings = updateMirrors::snapshot,
            deviceAbis = dev.winghand.app.device.DeviceProfiles.identity.abis)
    }

    internal val apkUpdater by lazy {
        dev.winghand.app.about.ApkUpdater(this, mirrorSettings = updateMirrors::snapshot)
    }
    internal val automaticUpdates by lazy { dev.winghand.app.about.AutomaticUpdates(this, apkUpdater) }

    /** 浮在别的 App 上的悬浮胶囊。 */
    val capsule: CapsuleController by lazy { CapsuleController(this, taskState, foreground, resources.takeoverQueue) }

    /** Winghand 自己的朗读播放器:全进程一个,聊天里的「朗读」和设置页的测试共用。 */
    val voicePlayer by lazy { dev.winghand.app.voice.VoicePlayer(this) }
    override val voiceSettings by lazy {
        dev.winghand.app.settings.VoiceSettings(getSharedPreferences(FeatureFlags.PREFS, MODE_PRIVATE))
    }

    /** 聊天页在本机放的音频、视频、朗读和视频封面。 */
    val chatMedia by lazy { dev.winghand.app.media.ChatMedia(this) }

    /** 人工示范。onCreate 里建好；在那之前的无障碍事件不采集。 */
    lateinit var teach: TeachRuntime
        private set
    val teachReady: Boolean get() = ::teach.isInitialized

    /** 对话页的状态跟进程走:界面关了再打开,正在跑的任务的步骤还在。装配见 [chatViewModel]。 */
    val chat: ChatViewModel by lazy { chatViewModel(this) }

    /**
     * 系统内存紧张时释放本机识别模型(几百 MB),下次用到再加载。界面刚退到后台(UI_HIDDEN)不算紧张:
     * 悬浮胶囊里的语音输入还在用。
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            OnDeviceEngines.shared.release()
            dev.winghand.app.cap.phone.a11y.PhoneOcr.arabicScript?.release()
        }
    }

    override fun onCreate() {
        super.onCreate()
        // 冷启动度量:主线程上每一步的耗时,走完记进诊断信息(见 StartupTimer)
        val t = dev.winghand.app.diag.StartupTimer()
        // 最先装上:之后的启动工作出错也有记录;顺带补记系统记下的上次退出(ANR、native 崩溃、低内存),数一下是不是连着崩
        t.step("log init") { WinghandLog.init(filesDir) }
        t.step("crash guard") { dev.winghand.app.diag.CrashGuard.install(this) }
        // 发给模型的图一律转 JPEG:哪条路径没传编码器也用这一个(见 ModelImage.installed)
        dev.winghand.app.core.screen.vision.ModelImage.installed = dev.winghand.app.media.BitmapImageOps
        dev.winghand.app.cap.phone.a11y.PhoneOcr.arabicScript = dev.winghand.app.cap.phone.a11y.ArabicScriptOcr(this)
        // 环形日志定期落盘(没有新的就不写)
        scope.launch(Dispatchers.IO) {
            while (true) {
                kotlinx.coroutines.delay(LOG_FLUSH_MS)
                WinghandLog.flush()
            }
        }
        // 一次性迁移(登记表见 Migrations),按表里的顺序:先是旧语音设置搬进语音目录,要在用到目录的各处初始化之前,失败就继续走旧路径;
        // 再是以前加密存的非秘密数据(工作流、记忆、人设……)改写成明文,换手机时随系统备份带走,要在这些存储读写之前
        for (m in Migrations.at(Migrations.Stage.Startup)) t.step(m.name) { runCatching { m.run!!(this) } }
        // 清上次进程留下的东西、一次性整理:后台各自跑,一件失败不影响别的(清单见 StartupChores)
        runStartupChores(scope, startupChores())
        // 界面以外的文字(通知、服务、悬浮胶囊)按 App 语言取
        t.step("app language") { AppLanguage.applyDefaultLocale(this) }
        UiText.source = ResourceTexts { AppLanguage.resources(this) }
        // core 的任务失败、停止原因按失败码取当前语言的文案
        dev.winghand.app.core.agent.FailureTexts.localized = { dev.winghand.app.task.failureText(it) }
        // 辅助模型调用(起标题、判结局、归纳……)失败的原因记进日志
        dev.winghand.app.core.model.RoleCall.log = { WinghandLog.w("WinghandRole", it) }
        // core 里被接住不往外抛的失败(写盘、渠道投递……)记进日志
        dev.winghand.app.core.workspace.FailureLog.sink = { WinghandLog.w("WinghandFail", it) }
        dev.winghand.app.i18n.ClockFormat.uses24Hour = { android.text.format.DateFormat.is24HourFormat(this) }
        t.step("teach recover") {
            teach = TeachRuntime(this, taskState)
            teach.recover()
        }
        registerActivityLifecycleCallbacks(foreground)
        val flags = t.step("feature flags") { FeatureFlags.get(this) }
        // 设置 › 网络代理:Winghand 自己的连接从第一个请求起就按它走;SOCKS 代理的账号密码经全进程的认证器给
        t.step("net proxy") {
            dev.winghand.app.settings.NetProxyStore.get(this)
            dev.winghand.app.core.net.NetProxy.shared.installSocksAuth()
        }
        // 内置浏览器:设了代理才给 WebView 设上(读设置要解密,放到后台;没设代理不为此加载 WebView)
        scope.launch(Dispatchers.IO) { runCatching { dev.winghand.app.cap.web.WebProxy.apply(this@WinghandApp) } }
        // 设备档案要起 getprop 读系统属性:在后台先读好,按话筒(识别兼容路径)等主线程用到时不用等
        scope.launch(Dispatchers.IO) { dev.winghand.app.device.DeviceProfiles.current }
        t.step("capsule") { capsule.start() }
        // 内置助手的真实现,并开始看着助手(Winghand 进程起来后,还活着的助手会自己交接 Binder)
        t.step("shell manager") { phone.shellManager.start() }
        // 连接一可用就补上默认打开的几项能力
        t.step("phone recovery") { phone.recovery.start() }
        // 内置助手每次连上,就把手机数据的权限一次补齐
        scope.launch(Dispatchers.IO) {
            dev.winghand.app.cap.phonedata.PhoneDataAutoGrant.watch(phone.shellControl.status) { phoneData.grantAll() }
        }
        // 告诉内置助手:Winghand 被杀后要不要把它拉起来(胶囊一直显示或有任务在跑时才要)
        t.step("restore wish") {
            dev.winghand.app.cap.phone.setup.RestoreWishSync(
                phone.hub, flags.capsuleModeChanges().map { it == dev.winghand.app.capsule.CapsuleMode.Always }, taskState.busy, phone.recoverySettings.consent,
                phone.recovery.accessibility,
            ).start()
        }
        // 上次异常退出时留下的改动(App 被静音)在这里恢复
        scope.launch { taskRecovery.recover() }
        // 上次进程被杀时没结束的运行:现在就标为中断并告知,不等任务服务起来
        t.step("run recovery") { runRecovery.recover() }.let { if (it.isNotEmpty()) WinghandLog.w("WinghandTask", "${it.size} runs interrupted by process restart") }
        // 用户已绑定并打开的渠道恢复监听
        // 短时间里连着崩:先不自动拉起渠道和主动能力(它们常是被拉起后又崩的那一环);用户亲手打开 Winghand 时再补上(见 [resumeSkippedAutoStart])
        if (dev.winghand.app.diag.CrashGuard.crashLoop) skippedAutoStart = true
        else {
            t.step("channels") { channels.ensureRunning() }
            if (flags.proactive()) t.step("proactive") { proactive.start() }
        }
        // 小应用的通知数据来源开着时启用监听、请系统绑上(不看主动能力)
        scope.launch(Dispatchers.IO) { dev.winghand.app.miniapp.NoticeFeedListener.sync(this@WinghandApp) }
        // 先对一下设备时区,再排闹钟
        scope.launch(Dispatchers.IO) { runCatching { TriggerRuntime.syncTimeZone(this@WinghandApp); TriggerRuntime.rearm(this@WinghandApp) } }
        // 给电脑跑的「经 USB 连接」脚本;顺带清掉上次开机留下的 USB 连接信息
        scope.launch(Dispatchers.IO) { runCatching { mcp.writeUsbScript() }.onFailure { WinghandLog.w("WinghandMcp", "cannot write USB script", it) } }
        // 运行环境没准备好(首次启动、Winghand 升级后)就在后台准备,不联网、对用户不可见
        t.step("runtime preparer") { RuntimePreparer.ensure(this) }
        // 导入的技能的文件跟打包的脚本一起同步进沙箱
        SkillsSync.imported = { memory.skills().importedFiles() }
        // 沙箱就绪(启动时已就绪,或刚装好)就把技能目录核对一次:App 更新带来的脚本马上能用
        scope.launch {
            SandboxState.get(this@WinghandApp).status.first { it is SandboxStatus.Ready }
            val state = SandboxState.get(this@WinghandApp)
            runCatching { SkillsSync.sync(SandboxDirs(this@WinghandApp)) { state.status.value is SandboxStatus.Ready } }
        }
        val sinceProcessStart = android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
        dev.winghand.app.diag.StartupReport.last = t.finish(sinceProcessStart).also { android.util.Log.i("WinghandStartup", it.summary()) }
    }

    /** One-time legacy voice migration; builds the read-only snapshot without initializing [calls]. */
    internal fun migrateLegacyVoice() {
        val environment = dev.winghand.app.voice.model.VoiceModelEnvironment.get(this)
        val app = this
        val source = object : dev.winghand.app.voice.model.LegacyVoiceSnapshotSource {
            override fun readSnapshot() = read(strict = true)
            override fun readForProjection() = read(strict = false)

            private fun read(strict: Boolean): dev.winghand.app.voice.model.LegacyVoiceSnapshot {
                val profileStore = dev.winghand.app.calls.CallVoiceProfileStore.create(app)
                val activeProfileId = dev.winghand.app.calls.CallSettings.create(app).state.value.activeVoiceProfileId
                return dev.winghand.app.voice.model.LegacyVoiceSnapshot(
                    speech = speech.legacySnapshot(strict),
                    tts = voiceSettings.legacySnapshot(),
                    realtime = profileStore.legacySnapshot(activeProfileId, strict),
                )
            }
        }
        environment.migrateLegacy(source)
        // 没迁成时设置页还在改旧设置:旧的听写、朗读选择一变,目录里的投影跟着重算(通话的旧档案由 CallRuntime 自己通知)
        if (!environment.catalog.state.value.legacyMigrationComplete) {
            scope.launch {
                kotlinx.coroutines.flow.merge(
                    speech.choice.drop(1).map { },
                    voiceSettings.state.map { it.choice }.distinctUntilChanged().drop(1).map { },
                ).collect { runCatching { environment.projectLegacy() } }
            }
        }
    }

    /** 这次进程起来时因为连着崩跳过了自动拉起;用户亲手打开 Winghand 后由 [resumeSkippedAutoStart] 补上。 */
    @Volatile private var skippedAutoStart = false

    /** 用户亲手打开了 Winghand:启动时因为连着崩跳过的自动拉起现在补上(渠道和电脑连接由界面自己补)。 */
    fun resumeSkippedAutoStart() {
        if (!skippedAutoStart) return
        skippedAutoStart = false
        val flags = FeatureFlags.get(this)
        if (flags.proactive()) proactive.start()
    }
}

/** 环形日志多久落一次盘。 */
private const val LOG_FLUSH_MS = 5 * 60_000L
