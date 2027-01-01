# Theta PC Agents 插件 (`theta-plugin-pc-agents`)

面向 **Theta**（SDK API Level 2）的 **Codex & Antigravity** 远程操控插件。无需部署 HAPI 或云端中转，支持**自动借道 PC Bridge TLS 1.3 加密隧道（Windows 零开端口）**、**Tailscale 直连**以及 **Codex 原生 WebSocket 直连**三种连接方式。

## Theta 原生聊天

从侧栏选择电脑会话，或在「全部会话」「新建电脑会话」中进入会话。消息、思考、工具、输入和审批使用 Theta 的原生界面。右栏保留本回合 Diff、全部会话与桌面视图，模型及推理强度从标题或输入区选择。Codex 桌面写锁生效时只能追踪和阅读。不同主机、引擎、配置及会话的草稿分别保存在插件进程内。

旧版宿主的独立会话页也按轮次展示步骤。截图、命令和文件变更默认各占一行。收到本轮首段非空回复时，已结束的连续步骤会合并为单行摘要，并标出失败次数。点摘要可展开，再点具体步骤查看输出。流式续写保留手动展开的详情。运行中、结果未知的调用和待审批请求继续显示。

开发构建需要先在提供 `RemoteSessionProvider` 的 Theta 仓库执行 `./gradlew :sdk:publishToMavenLocal`。使用相同的 Maven 本地目录构建两个仓库。

## 核心能力

- **双引擎官方原生协议**：
  - **Codex**：`codex app-server` v2（双向 JSON-RPC 2.0），支持 `thread/list`、`thread/loaded/list`、`thread/read`、`thread/start`、`thread/resume`、`turn/start`、运行中插话 `turn/steer`、`turn/interrupt` 以及命令 / 文件 / 权限 / 问答四类交互审批。
  - **Antigravity / 通用 ACP**：标准 Agent Client Protocol (`agy acp --stdio`)，支持历史列表、`session/load` 回放、`session/new`、`session/prompt`、`session/cancel`、模型切换与 `session/request_permission` 审批；可在 Windows `config.json` 中添加任意 ACP Agent。
- **兼容 Windows 双桌面端**：
  - **Codex 桌面端**：与桥接共用 `%USERPROFILE%\.codex\` 会话库。空闲历史会话可直接在手机原生续聊；桌面端正在占用的会话自动降级为只读 rollout JSONL 实时追踪，避免写锁冲突，桌面端释放锁后自动解锁续聊。
  - **Antigravity 桌面端 (App 2.0)**：内置一键打开官方 Remote Control（复用 Theta `BrowserBridge` 持久化 Cookie），接管桌面端 GUI 活会话与审批弹窗。
- **跨端 AI 编排工具**：注册 6 个标准 Theta Tool（`pc_agent_hosts`、`pc_agent_sessions`、`pc_agent_start`、`pc_agent_send`、`pc_agent_read`、`pc_agent_control`），手机上的 Theta AI（含语音、悬浮球与定时任务）可直接指挥电脑干活。
- **复用成熟组件**：
  - Android 侧使用 `OkHttp 5.5.1`（Apache-2.0）处理 HTTP / WebSocket 与心跳重连；
  - Windows 桥接侧使用 Node.js + `ws`（MIT，零传递依赖）。

---

## 环境准备（Windows）

- **Node.js 20+**（含 `npm`）
- **Codex CLI**（`codex` 已加入 `PATH`）和/或 **Antigravity CLI**（`agy` 已加入 `PATH`）
- 二选一网络通道：
  - **PC Bridge 隧道（推荐已装 `theta-pc-bridge`）**：额外需要 `adb`（Android SDK Platform-Tools），且电脑端 PC Bridge 已连上手机（默认 `127.0.0.1:18583`）；
  - **Tailscale 直连**：手机与电脑加入同一 Tailscale 网络。

从 [Releases](https://github.com/ByteJuno/theta-plugin-pc-agents/releases) 下载 `theta-plugin-pc-agents-windows-0.1.0.zip` 并解压到电脑（保留 `windows/` 目录）。

---

## 安装与配对（三种模式任选其一）

### 方案 A：借道 PC Bridge 加密隧道（推荐，Windows 零防火墙开端口）

桥接只绑定 `127.0.0.1:4590`，并内置 `PcBridgeReverseWatcher` 自动监测 `adb -s 127.0.0.1:18583`；只要 PC Bridge 连上或断线重连，就会自动执行 `adb reverse tcp:4590 tcp:4590`，手机端全程通过 PC Bridge 的 **TLS 1.3 加密隧道 + 多网段容灾** 访问。

```powershell
powershell -ExecutionPolicy Bypass -File .\windows\install-windows.ps1 -ViaPcBridge -StartNow
```

- 默认 ADB 序列号为 `127.0.0.1:18583`；若自定义了端口，追加 `-PcBridgeSerial 127.0.0.1:<端口>`。
- 脚本会自动跳过防火墙配置、注册开机登录任务 `ThetaPcAgentsBridge`（如需跳过可加 `-SkipAutostart`），并在终端显示二维码（地址为 `http://127.0.0.1:4590`）。

### 方案 B：Tailscale 直连（不依赖 ADB）

```powershell
powershell -ExecutionPolicy Bypass -File .\windows\install-windows.ps1 -StartNow
```

- 脚本会自动探测本机 Tailscale IPv4、添加仅放行 `100.64.0.0/10` 的 Windows 防火墙规则并注册开机任务，在终端显示指向 `http://<Tailscale_IP>:4590` 的二维码。
- 如需局域网访问，可追加 `-AllowLan`；如需轮换 Token，可追加 `-RotateToken`。

### 方案 C：Codex 原生 WS 直连（零脚本，仅控 Codex）

```powershell
codex app-server --listen ws://0.0.0.0:4500 --ws-auth capability-token --ws-token-file %USERPROFILE%\.codex\ws.token
```

然后在手机 Theta 中选择 **手动添加 → Codex WS 直连**，填入 `ws://<Tailscale_IP>:4500` 和 Token 文件内容。

### 手机端配对

1. 在 Theta 插件市场安装 **PC Agents (Codex & Antigravity)** 并启用。
2. 打开 **设置 → PC Agents → 扫码连接**，扫 Windows 安装脚本显示的二维码，核对主机和端口后确认。借道 PC Bridge 时先配好桥接，PC Agents 会使用回环地址和独立的授权。无相机或终端无法完整显示时，安装脚本加 `-ShowPairingLink`，在 Theta 选择「粘贴配对码」输入完整的 `theta-pc://pair?...` 链接。直连 Codex WebSocket 可用「手动添加」。
3. 点击主机条目 → **测试诊断**，确认 `PC Bridge 隧道 ✓`（如使用方案 A）、`Codex ✓`、`Antigravity ✓`。

> 安全提示：配对串内含可复用 Bearer Token，请勿截图公开。所有 Token 仅存入 Theta 的 `AndroidKeyStore` 加密区，不会写入明文偏好或日志。

---

## 日常使用（4 种会话方式）

1. **手机原生新建 / 续聊**：左滑打开 Theta 侧栏 → **PC Agents** → **+ 新建电脑会话**，选择主机、引擎（Codex / Antigravity）、浏览 Windows 项目目录（可见 Git 分支与改动数）并发送指令。流式思考、工具调用、命令输出、Diff 与审批卡均原生渲染。
2. **接管 Codex 桌面端会话**：空闲历史会话可直接续聊，写回同一份 `%USERPROFILE%\.codex\`；桌面端正在运行中的会话会自动标记为 **只读追踪**（轮询 rollout 文件避免撞锁），桌面端跑完释放锁后自动解锁。只读追踪时，同一次工具调用的参数和结果默认共用一行，点开可看详情。缺少编号、编号冲突或请求已移出最近 200 条记录时，结果单独显示。仅凭返回内容无法判断成败时保留未知状态。
3. **接管 Antigravity 桌面端 (App 2.0) 活窗口**：在 Windows Antigravity 桌面端开启 `Settings → Environments → Enable Remote Control`，然后从 Theta 侧栏进入 **Antigravity 桌面实时视图**（内置浏览器持久化 Cookie）。若在电脑端使用 `agy --hub` / `agy CLI`，则直接与插件 ACP 列表互通。
4. **让手机 Theta AI 调度电脑**：在任意聊天、悬浮球或定时任务中直接说「看看电脑 Codex 刚才改了什么，再让 Antigravity 跑一下测试并汇报」，Theta 会自动调用 `pc_agent_*` 工具链完成编排。

更多 Windows 桥接参数、自定义 ACP 引擎与排查指南见 [windows/README.md](windows/README.md)。

---

## 本地测试与构建

```bash
# 1. Windows/Node 桥接单元测试 + 本机 codex/agy 实时冒烟测试
cd windows && npm install --omit=dev && npm test

# 2. Android 插件单元测试与 Release APK 构建
cd .. && ANDROID_HOME=/home/ubuntu/android-sdk ./gradlew --no-daemon :app:testDebugUnitTest :app:assembleRelease
```

## 许可证

MIT + NO CLAUDE License (MITNC-1.0)
