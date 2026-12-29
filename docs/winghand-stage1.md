```markdown
# Winghand 阶段 1：原始屏幕控制

阶段 1 提供可由远程客户端调用的 Android 屏幕操作。开启
`WinghandSettings.rawControl` 且设备访问获授权时，服务暴露 `screen_*`
工具，以及对应的 `POST /screen/*` 路由。关闭开关后，新请求不再获得这些工具。

这是原始控制接口。调用方负责决定操作内容、处理失败，并在需要时交还用户处理。
服务在点击和输入前执行规则拦截，但规则不能识别所有敏感页面。

## 工具

| 工具 | 参数 | 行为 |
| --- | --- | --- |
| `screen_ensure` | `{}` | 准备显示；成功时返回 `display: "ready"`。 |
| `screen_launch` | `package`，可选 `cold` | 按 Android 包名打开 App。包名必须符合 `^[A-Za-z][\w]*(\.[A-Za-z][\w]*)+$`。 |
| `screen_observe` | 可选 `full`、`screenshot` | 获取无障碍元素。默认返回相对上次观察的差异；首次或 `full: true` 返回 `elements`。 |
| `screen_tap` | `ref` 和 `snapshotId`，或 `x` 和 `y` | 按引用点击，或按像素坐标点击。提供 `ref` 时优先使用引用。 |
| `screen_swipe` | `x1`、`y1`、`x2`、`y2`，可选 `durationMs` | 按像素坐标滑动。 |
| `screen_type` | `text`，可选 `ref` 和 `snapshotId` | 向指定元素或当前焦点输入文字。 |
| `screen_key` | `key: "back" \| "home" \| "enter"` | 按返回、主页或回车。 |
| `screen_batch` | `steps: [{tool, args}, ...]` | 顺序执行；第一步失败时停止并返回 `stoppedAt`，下标从 0 开始。不能嵌套 batch。 |
| `screen_release` | `{}` | 释放显示与 shell 会话，并清除观察差异缓存。 |

HTTP 路由分别为 `/screen/ensure`、`/screen/launch`、`/screen/observe`、
`/screen/tap`、`/screen/swipe`、`/screen/type`、`/screen/key`、
`/screen/batch` 和 `/screen/release`，均使用 POST。

元素的 `bounds` 是 0–999 的归一化坐标，而点击和滑动参数是**像素坐标**。
将边界中心近似换算为像素时，可使用
`x = bounds中心 / 999 * width`，`y = bounds中心 / 999 * height`。
建议优先使用 `ref` 和观察结果中的 `snapshotId`，并在界面变化后重新观察。

观察结果包含 `snapshotId`、`package`、屏幕宽高、`changedDuringRead`
和 `protected`。元素包括 `ref`、`role`、`name`、`bounds`、
`clickable`、`editable`、`focused`、`password` 和 `placeholder`；
密码元素的 `name` 为空。结果不包含完整窗口树。

仅当 `screenshot: true` 时获取 JPEG，并返回 Base64 与字节数。
截图可能包含敏感信息，应由调用方妥善处理。短边大于 720 像素时先缩放；
编码依次尝试 JPEG 质量 70、50，仍大于 256 KiB 时将尺寸减半后重压。
最后一次重压不保证一定小于 256 KiB。

## 返回值与计数

正常操作返回 `ok: true`；失败返回 `ok: false` 和 `error`。
硬拦返回 `error: "handoff_required"` 和 `category`。
参数类型错误作为远程工具参数错误抛出。

每个结果包含 `counters`：

- `steps`：动作工具执行次数；`ensure` 和 `observe` 不计，batch 内每步分别计数。
- `observeBytes`：观察响应 JSON 的近似累计字节数。
- `screenshots`：请求截图的观察次数。

计数和观察差异缓存在同一 `ScreenTools` 实例中跨请求保留。
所有调用由该实例的互斥锁串行化；硬拦使用的快照与后续动作处于同一个锁内。
外部 App 仍可能自行改变界面，锁不能冻结系统界面。

## 硬拦与交接

点击和输入前读取 `peek()`，按以下顺序检查：

1. 受保护、截图读取出错，或有窗口但元素为空且已知 App 不可读：
   `unreadable`。
2. 有密码元素持有焦点，或输入目标是密码元素：`password`。
3. 屏上有验证码文字时拦截输入；点击目标命中验证码文字时拦截点击：`otp`。
4. 屏上同时出现金额和支付文字时拦截点击与输入；点击目标本身命中支付文字时也拦截：`payment`。
5. 屏上有生物识别或身份验证文字时拦截点击与输入：`biometric`。

规则关键词和金额正则位于 `ScreenTools` 的 companion object：
`OTP_WORDS`、`PAYMENT_WORDS`、`BIOMETRIC_WORDS` 和 `AMOUNT_REGEX`。
可按产品需要调整。匹配只覆盖可读的无障碍文本，不是完整的安全边界。
调用方收到 `handoff_required` 后应停止自动处理，让用户自行处理。

## 日志与生命周期

`filesDir/winghand-ops.log` 每行记录时间戳、工具名、当前已知包名和结果代码。
硬拦代码为 `handoff_required:<category>`。日志不记录输入文本、截图或屏幕内容。
文件超过 1 MiB 时保留尾部约 256 KiB 的完整行。

完成操作后调用 `screen_release` 释放虚拟显示和共享 shell。
释放会清除 diff 基线；下一次观察返回完整元素表。计数不会因释放而清零。

## 与模型任务并发的风险

`AndroidScreen` 默认 `checkOtherTasks=false`，而任务的 App 预留默认开启。
原始会话与模型任务同时运行时，可能争用同一 App，导致界面被移动、
状态混乱或动作落在意外页面。阶段 1 不应并发运行两者：
可不配置模型，或关闭自主任务后再使用原始控制；使用完毕后释放会话。
该阶段不改动模型任务的装配或 App 预留机制。
```

## 连接与鉴权（自建网关，不走 Tailscale）

Winghand 不走手机 Tailscale（与 Karing 抢 VPN 槽）。阶段 1 走自建网关：
复用上游 relay 传输层（`RelayClient`/`RelayGateway` 零改动），手机主动外连
小缘侧网关（跳板机/VM），网关只转发 `/mcp` 与 `/api/v1`，原始工具经这两条
现成路径到达。Winghand 只用 `screen_*` 原始工具面；上游
`winghand_send/read/file` 派活工具保留但不作为 Winghand 通道。

双向认证复用现有机制：手机 access token（设置页生成、加密存手机、
`regenerate` 轮换旧的当场失效）+ relay 配对凭证（网关地址与配对走
`RelaySettings` 配置，地址与 token 不进仓库）。小缘侧 token 只存 600 权限
本地文件。网关能读转发内容，落点必须是自己的机器。

调用示例（地址与 token 为占位符）：

```http
POST https://<gateway>/api/v1/screen/observe
Authorization: Bearer <token>
Content-Type: application/json

{"full": true}
```

```json
{"jsonrpc":"2.0","id":1,"method":"tools/call",
 "params":{"name":"screen_launch","arguments":{"package":"com.example.app"}}}
```
（MCP 走 `POST https://<gateway>/mcp`，同带 Bearer token。）

## 开关与停用

原始操控默认关。开关文件 `settings/winghand.json`（App 私有目录）：
`{"rawControl": true}` 开、`false` 关；每次请求现读，关后下一次请求
`screen_*` 工具即消失。关闭前先调 `screen_release` 释放虚拟屏与 shell
会话（关开关本身不自动释放已建会话）。设置 UI 开关与「让AI用Winghand」
文案为后续轮次，本轮代码优先。

## 构建与真机验收顺序

VM 环境 Gradle 下不了依赖，本阶段代码未编译。笔记本增量构建：
`./gradlew assemblePerf`，同签名覆盖装机后：开 rawControl →
`screen_ensure` → `screen_launch` 计算器（包名以真机为准）→
`screen_observe` 记录回包字节 → `screen_tap` 历史记录按钮 ref →
`screen_release`；主人主屏并行使用，确认不抢焦点。付款/密码/验证码
界面出现时应回 `handoff_required`，主人自己点。

## diff 清单（阶段 1）

| 文件 | 改动 | 为什么 | 冲突面 |
|---|---|---|---|
| core/.../remote/ScreenTools.kt | 新增约 490 行 | 原始工具面+硬拦+diff+记账 | 无（新文件） |
| app/.../mcp/WinghandScreenSession.kt | 新增约 155 行 | 单会话适配 AndroidScreen、截图 JPEG、操作日志 | 无（新文件） |
| app/.../settings/WinghandSettings.kt | 新增约 45 行 | rawControl 开关默认关 | 无（新文件） |
| core/.../remote/PhoneTools.kt | +约 15 行 | 挂 screen 工具与 /screen/* 路由 | 低 |
| core/.../remote/RemoteEndpoints.kt | +2 行 | screen 供应商注入、同 deviceAccess 门 | 低 |
| core/.../mcp/McpRpc.kt | +约 25 行 | MCP 合并 phone 工具进 list/call | 低 |
| app/.../mcp/McpRuntime.kt | +4 行 | 装配 settings+session | 低 |
| res 图标三件 | 前景 PNG 新增、ic_launcher.xml、底色改白 | W 变体定版 | 低 |
| docs/winghand-stage1.md | 新增 | 接口文档 | 无 |

未改：模型循环、执行层本体（AndroidScreen/ScreenSession/Shell*Ops）、
manifest 权限声明、relay 网关。事件推送未做（observe diff + 低频调用
代替，`ScreenPort.uiChanges/nextEvent` 预留，后续轮次接 relay 推送）。
