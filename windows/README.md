# Windows 桥接端使用说明 (`theta-win-bridge.mjs`)

使用 `ws` 提供通信，使用 `qrcode-generator` 在本地生成配对码。在 Windows 本机托管 `codex app-server --stdio` 与 `agy acp --stdio`（或自定义 ACP 引擎），为手机端 Theta 提供稳定、断线不中断任务的 JSON-RPC 2.0 通道。

## 1. 一键安装与启动

解压后进入包含 `windows\` 的目录，在 PowerShell 执行：

- **借道 PC Bridge 隧道（推荐，零防火墙开端口）**：
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\windows\install-windows.ps1 -ViaPcBridge -StartNow
  ```
  如果 PC Bridge 的本地 ADB 端口不是默认 `18583`，追加 `-PcBridgeSerial 127.0.0.1:<端口>`。

- **Tailscale 直连（不依赖 ADB）**：
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\windows\install-windows.ps1 -StartNow
  ```

在 Theta 的 PC Agents 页面点「扫码连接」，扫描安装脚本的输出，核对地址后确认。终端过窄或字体显示不完整时，加 `-ShowPairingLink` 运行脚本，改用「粘贴配对码」。两种输出均包含长期令牌，请勿转发、录屏或保留在共享日志里。二维码在本地生成。

脚本优先选用已启用的 PC Bridge 隧道或 Tailscale 地址。只有显式使用 `-AllowLan` 且没有 Tailscale 地址时，才会尝试选择默认网关对应的局域网地址。请仅在可信私网开启此选项，未找到可用地址时不会显示无效二维码。

- **常用可选参数**：
  - `-Port 4590`：修改监听端口
  - `-DefaultCwd "D:\Projects"`：设置默认项目根目录
  - `-AllowLan`：在 Tailscale 之外额外允许局域网私网访问（`-ViaPcBridge` 模式下无效，始终仅绑定 `127.0.0.1`）
  - `-RotateToken`：重新生成随机 Bearer Token
  - `-SkipFirewall` / `-SkipAutostart`：跳过防火墙规则或开机自启计划任务

## 2. 配置文件说明 (`%USERPROFILE%\.theta-pc-agents\config.json`)

```json
{
  "host": "127.0.0.1",
  "port": 4590,
  "token": "<64-hex-token>",
  "allowLan": false,
  "viaPcBridge": true,
  "pcBridgeAdbSerial": "127.0.0.1:18583",
  "codexBin": "",
  "defaultRoots": ["D:\\Projects"],
  "acpProfiles": [
    {
      "id": "agy",
      "name": "Antigravity",
      "command": "agy",
      "args": ["acp", "--stdio"]
    }
  ]
}
```

### 扩展自定义 ACP Agent

在 `acpProfiles` 数组中追加其他支持 ACP stdio 的命令即可（例如 Claude Code / OpenCode / Gemini CLI 适配器），并在 Theta 主机设置页的「ACP Profile ID」里加上对应 `id`（逗号分隔）：

```json
{
  "id": "custom",
  "name": "My ACP Agent",
  "command": "my-agent",
  "args": ["acp", "--stdio"]
}
```

## 3. 命令行直接启动

```powershell
node .\windows\theta-win-bridge.mjs --config "$env:USERPROFILE\.theta-pc-agents\config.json"
# 或临时覆盖参数：
node .\windows\theta-win-bridge.mjs --via-pcbridge --pcbridge-serial 127.0.0.1:18583 --port 4590 --token <TOKEN>
```

## 4. 常见问题排查

0. **只装了桌面端 App，脚本提示 `Codex CLI : NOT FOUND` 或 `Antigravity CLI : NOT FOUND`**：
   桌面端 GUI 不一定会把 CLI 加进 `PATH`，请在 PowerShell 装一下对应 CLI（装完重新跑一次 `install-windows.ps1` 自动更新路径）：
   ```powershell
   # 安装 Codex CLI（与桌面端共用 %USERPROFILE%\.codex\ 会话库）
   npm install -g @openai/codex

   # 安装 Antigravity CLI (agy，默认装到 %LOCALAPPDATA%\agy\bin\agy.exe)
   irm https://antigravity.google/cli/install.ps1 | iex
   ```
   然后分别运行一次 `codex login` 与 `agy login` 完成登录（若已复用桌面端登录态则跳过）。

1. **`-ViaPcBridge` 提示 `adb binary not found`**：安装 Android SDK Platform-Tools 并确保 `adb.exe` 在 `PATH` 或 `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`。
2. **手机连 `http://127.0.0.1:4590` 超时**：
   - 在电脑执行 `adb -s 127.0.0.1:18583 get-state`，确认返回 `device`（PC Bridge 已连上）；
   - 执行 `adb -s 127.0.0.1:18583 reverse --list`，确认包含 `tcp:4590 tcp:4590`；
   - 在 Theta 设置页点击 **测试诊断** 查看 `PC Bridge 隧道` 状态与报错信息。
3. **提示 `Codex 未安装` 或 `Antigravity 未安装`**：确认 `codex --version` 和 `agy --version` 在新的 PowerShell 中可用，或在 `config.json` 中填写完整绝对路径。
4. **Tailscale 直连不通**：确认电脑与手机都已登录同一 Tailscale 账号且允许互访；如果系统防火墙拦截，请用管理员权限重新运行 `install-windows.ps1`。
5. **查看或卸载开机自启**：计划任务名为 `ThetaPcAgentsBridge`，可在「任务计划程序」中管理，或执行 `Unregister-ScheduledTask -TaskName ThetaPcAgentsBridge -Confirm:$false` 删除。
