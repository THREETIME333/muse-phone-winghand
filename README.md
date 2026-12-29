# Winghand

![Winghand](docs/assets/readme-header.png)

**让云端 AI 智能体（如 Muse）直接操控你的安卓手机——第二屏后台运行，主屏永远是你的。**

Winghand 在手机上起一个原始工具层（MCP）：智能体通过 `screen_ensure / launch / observe / tap / swipe / type / key / batch / release` 9 个工具，在后台虚拟屏上打开 App、读界面、点击输入；你同时正常用主屏，互不抢焦点。手机主动外连自建中继网关，出门用流量也能连，不需要手机开 VPN/Tailscale。

## 特性
- 原始工具层：共 27 个 MCP 工具，含 screen_* 9 件；observe 默认返回精简可点元素表 + diff，省流量
- 第二屏操控：后台虚拟屏执行，主屏不被占用
- 心跳保活：中继长连 + 心跳，掉线自动重连
- OCR 兜底：无障碍读不到元素时自动截图 + 本地 OCR 定位
- 边说边做：主界面开「边说边做」连续听写，智能体用 `voice_poll` 长轮询取语音指令边执行边听；说「停/等一下/改成…」立刻打断改口（generation 变化即放弃当前计划）
- 安全硬拦：付款、密码、验证码、生物识别界面直接拒绝并交还本人（handoff_required）

## 和 Muse 怎么接
1. 手机装 Winghand，开启无障碍与所需权限，打开「原始操控」开关
2. 部署中继网关（`companions/relay/`，Go 单二进制或 Docker），配好自己的域名与证书
3. 手机填网关地址 + 配对码配对，开启「允许远程访问」
4. Muse 侧把网关 `/mcp` 地址与 access token 配进 MCP 客户端，即可调用 screen_* 工具

配置示例见 `winghand.example.json`，复制为私有配置后填自己的值，切勿把真实 token 提交进仓库。

## 安全边界
- 付款、转账、密码、验证码、生物识别：硬拦，永远由机主本人操作
- 建议：聊天类 App 是否允许智能体操作由机主自定（例如微信只走只读巡查、不走手机操控）
- 网关是转发终点，能看到转发内容，请部署在自己的机器上；owner key 与 access token 只存本机 600 权限文件

## 构建
Android Studio 打开本仓库，或 `./gradlew assemblePerf`（需 Android SDK，`local.properties` 自行配置 sdk.dir）。

## 致谢与许可
Winghand 基于开源项目 Mika（https://github.com/wangzan101/Mika，作者 wangzan101）改造，保留其整体框架，新增原始工具层、第二屏会话、心跳与 OCR 兜底。本项目遵循 Apache License 2.0，见 LICENSE 与 NOTICE。
