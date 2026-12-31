package io.github.bytejuno.theta.plugin.pcagents.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.bytejuno.theta.plugin.pcagents.DEFAULT_DESKTOP_AGY_URL
import io.github.bytejuno.theta.plugin.pcagents.DEFAULT_DESKTOP_CODEX_URL
import io.github.bytejuno.theta.plugin.pcagents.HostConnectionMode
import io.github.bytejuno.theta.plugin.pcagents.PcAgentsController
import io.github.bytejuno.theta.plugin.pcagents.PcHostConfig
import io.github.bytejuno.thetacore.sdk.PluginContext
import io.github.bytejuno.thetacore.sdk.ui.ThetaCard
import io.github.bytejuno.thetacore.sdk.ui.ThetaCircularProgress
import io.github.bytejuno.thetacore.sdk.ui.ThetaConfirmDialog
import io.github.bytejuno.thetacore.sdk.ui.ThetaDivider
import io.github.bytejuno.thetacore.sdk.ui.ThetaEmptyStateCard
import io.github.bytejuno.thetacore.sdk.ui.ThetaHintText
import io.github.bytejuno.thetacore.sdk.ui.ThetaLinkRow
import io.github.bytejuno.thetacore.sdk.ui.ThetaPrimaryButton
import io.github.bytejuno.thetacore.sdk.ui.ThetaSecondaryButton
import io.github.bytejuno.thetacore.sdk.ui.ThetaSectionTitle
import io.github.bytejuno.thetacore.sdk.ui.ThetaSegmentedTabs
import io.github.bytejuno.thetacore.sdk.ui.ThetaSettingsPage
import io.github.bytejuno.thetacore.sdk.ui.ThetaStatusBadge
import io.github.bytejuno.thetacore.sdk.ui.ThetaSwitchRow
import io.github.bytejuno.thetacore.sdk.ui.ThetaText
import io.github.bytejuno.thetacore.sdk.ui.ThetaTextField
import io.github.bytejuno.thetacore.sdk.ui.ThetaTextRole
import io.github.bytejuno.thetacore.sdk.ui.ThetaTonalButton
import io.github.bytejuno.thetacore.sdk.ui.ThetaUi
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class SettingsRoute {
    HOME,
    EDIT_HOST,
    WINDOWS_GUIDE,
}

@Composable
fun PcAgentsSettingsScreen(
    ctx: PluginContext,
    controller: PcAgentsController,
) {
    val settings by controller.settings.collectAsState()
    val statuses by controller.hostStatuses.collectAsState()
    val scope = rememberCoroutineScope()

    var route by rememberSaveable { mutableStateOf(SettingsRoute.HOME) }
    var editingHostId by rememberSaveable { mutableStateOf<String?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<PcHostConfig?>(null) }

    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(3_000L)
            feedback = null
        }
    }

    fun copyText(label: String, text: String) {
        val cm = ctx.appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("PC Agents", text))
        feedback = "已复制 $label"
    }

    PluginPage(route) { current ->
        when (current) {
            SettingsRoute.HOME -> {
                val pairing = remember {
                    // Older hosts still provide the manual connection form.
                    try { io.github.bytejuno.thetacore.sdk.ui.LocalThetaPairing }
                    catch (_: NoClassDefFoundError) { null }
                }?.current
                var pairingInput by remember { mutableStateOf("") }
                var importing by remember { mutableStateOf(false) }

                ThetaSettingsPage(
                    title = "PC Agents",
                    subtitle = "Tailscale 直连 Windows Codex & Antigravity",
                ) {
                    if (feedback != null) {
                        ThetaCard(Modifier.fillMaxWidth()) {
                            ThetaText(
                                text = feedback.orEmpty(),
                                modifier = Modifier.padding(14.dp),
                                color = ThetaUi.tokens.primary,
                            )
                        }
                    }

                    ThetaSectionTitle("快速配对")
                    ThetaCard(Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            fun connect(raw: String) {
                                importing = true
                                scope.launch {
                                    val res = controller.importPairingUri(raw)
                                    importing = false
                                    pairingInput = ""
                                    feedback = res.fold(
                                        onSuccess = { host ->
                                            val state = controller.hostStatuses.value.firstOrNull { it.hostId == host.id }
                                            when {
                                                state?.bridgeOnline == true -> "已连接 " + host.name
                                                state?.lastError != null -> "已保存 " + host.name + "，暂时无法连接，请检查电脑端服务和网络"
                                                else -> "已保存 " + host.name + "，请查看主机连接状态"
                                            }
                                        },
                                        onFailure = { "无法导入配对码，请检查 Windows 端配置" },
                                    )
                                }
                            }
                            ThetaText("在 Windows 运行安装脚本，扫描终端中的配对码。", role = ThetaTextRole.BODY_SMALL,
                                color = ThetaUi.tokens.onSurfaceVariant)
                            if (pairing != null) {
                                pairing.Actions(!importing, { raw ->
                                    io.github.bytejuno.theta.plugin.pcagents.PcAgentsConfig.parsePairingUri(raw)?.url
                                }, ::connect)
                            } else {
                                ThetaTextField(value = pairingInput, onValueChange = { pairingInput = it },
                                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                                    visualTransformation = PasswordVisualTransformation())
                                ThetaPrimaryButton(onClick = { connect(pairingInput) },
                                    enabled = !importing && pairingInput.isNotBlank()) { ThetaText("导入配对码") }
                            }
                            PluginActions {
                                ThetaSecondaryButton(
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    onClick = {
                                        editingHostId = null
                                        route = SettingsRoute.EDIT_HOST
                                    },
                                ) {
                                    ThetaText("手动添加")
                                }
                            }
                        }
                    }

                    ThetaSectionTitle("已配置主机")
                    if (settings.hosts.isEmpty()) {
                        ThetaEmptyStateCard(
                            title = "还没有 Windows 主机",
                            message = "扫码、粘贴配对码或手动添加主机。",
                            actionLabel = "查看 Windows 配置向导",
                            onAction = { route = SettingsRoute.WINDOWS_GUIDE },
                        )
                    } else {
                        ThetaCard(Modifier.fillMaxWidth()) {
                            settings.hosts.forEachIndexed { idx, host ->
                                val st = statuses.firstOrNull { it.hostId == host.id }
                                if (idx > 0) ThetaDivider()
                                ThetaLinkRow(
                                    leadingContent = { TerminalIcon(tint = ThetaUi.tokens.primary, size = 22.dp) },
                                    title = host.name,
                                    summary = buildString {
                                        append(host.baseUrl)
                                        if (st != null) {
                                            if (st.sessionCount > 0) append(" · ${st.sessionCount} 会话")
                                        }
                                        st?.lastError?.let { append("\n$it") }
                                    },
                                    trailingContent = {
                                        ThetaStatusBadge(
                                            label = if (!host.enabled) "已停用"
                                            else if (st?.attentionCount ?: 0 > 0) "${st!!.attentionCount} 待审批"
                                            else if (st?.bridgeOnline == true || st?.codexWsState?.name == "CONNECTED") "在线"
                                            else "离线",
                                            positive = host.enabled && (st?.bridgeOnline == true || st?.codexWsState?.name == "CONNECTED"),
                                        )
                                    },
                                    onClick = {
                                        editingHostId = host.id
                                        route = SettingsRoute.EDIT_HOST
                                    },
                                )
                            }
                        }
                    }

                    ThetaSectionTitle("侧边栏显示与过滤")
                    val limitOptions = listOf(0, 3, 5, 10)
                    val limitLabels = listOf("仅活跃", "3 条", "5 条", "10 条")
                    val selectedLimitIdx = limitOptions.indexOf(settings.sidebarSessionLimit).takeIf { it >= 0 } ?: 1
                    var projectFilterDraft by remember(settings.sidebarProjectFilter) {
                        mutableStateOf(settings.sidebarProjectFilter)
                    }
                    ThetaCard(Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ThetaText(
                                text = "侧边栏显示最近空闲会话数",
                                role = ThetaTextRole.BODY_MEDIUM,
                                fontWeight = FontWeight.Medium,
                            )
                            ThetaSegmentedTabs(
                                labels = limitLabels,
                                selectedIndex = selectedLimitIdx,
                                onSelect = { idx ->
                                    scope.launch {
                                        controller.setSidebarSessionLimit(limitOptions[idx])
                                        feedback = "侧边栏最近会话上限：${limitLabels[idx]}"
                                    }
                                },
                                compact = true,
                            )
                        }
                        ThetaDivider()
                        ThetaSwitchRow(
                            title = "隐藏 Codex 子 Agent 线程",
                            subtitle = "自动过滤 Codex subAgent 与 exec 内部后台线程，避免会话列表刷屏",
                            checked = settings.hideSubagentThreads,
                            onCheckedChange = { checked ->
                                scope.launch {
                                    controller.setHideSubagentThreads(checked)
                                    feedback = if (checked) "已隐藏子 Agent 线程" else "已显示全部线程"
                                }
                            },
                        )
                        ThetaDivider()
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThetaTextField(
                                value = projectFilterDraft,
                                onValueChange = { projectFilterDraft = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { ThetaText("侧边栏目录过滤（可选）") },
                                placeholder = { ThetaText("留空显示全部，或填项目文件夹名") },
                                singleLine = true,
                            )
                            if (projectFilterDraft.trim() != settings.sidebarProjectFilter) {
                                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                    ThetaTonalButton(
                                        onClick = {
                                            scope.launch {
                                                controller.setSidebarProjectFilter(projectFilterDraft)
                                                feedback = if (projectFilterDraft.isBlank()) "已清除目录过滤" else "已应用目录过滤"
                                            }
                                        },
                                    ) {
                                        ThetaText("保存过滤条件", role = ThetaTextRole.LABEL_MEDIUM)
                                    }
                                }
                            }
                        }
                    }
                    ThetaHintText("运行中与待审批的会话始终在侧边栏置顶；其余历史会话可随时在「全部会话」中搜索。")

                    ThetaSectionTitle("运行与向导")
                    ThetaCard(Modifier.fillMaxWidth()) {
                        ThetaSwitchRow(
                            title = "后台保活租约",
                            subtitle = "远端有任务运行或待审批时，通过宿主前台服务保持 Tailscale 连接并提示状态",
                            checked = settings.keepAliveEnabled,
                            onCheckedChange = { checked ->
                                scope.launch { controller.setKeepAliveEnabled(checked) }
                            },
                        )
                        ThetaDivider()
                        ThetaLinkRow(
                            leadingContent = { ToolIcon(tint = ThetaUi.tokens.primary, size = 22.dp) },
                            title = "Windows 安装与桌面端设置向导",
                            summary = "查看 Tailscale 防火墙、Codex / Antigravity 桌面端 Remote Control 开启步骤",
                            onClick = { route = SettingsRoute.WINDOWS_GUIDE },
                        )
                        ThetaDivider()
                        ThetaLinkRow(
                            leadingContent = { RefreshIcon(tint = ThetaUi.tokens.primary, size = 22.dp) },
                            title = "立即刷新全部主机会话",
                            summary = "同步 Codex 历史/活跃会话与 Antigravity ACP 会话列表",
                            onClick = {
                                scope.launch {
                                    val list = controller.refreshAllHosts()
                                    feedback = "已刷新，共 ${list.size} 条会话"
                                }
                            },
                        )
                    }
                    ThetaHintText("插件不会将 Bearer Token 写入明文偏好或日志，所有凭据仅存入宿主 AndroidKeyStore 加密区。")
                }
            }

            SettingsRoute.EDIT_HOST -> {
                val existing = editingHostId?.let { controller.getHostConfig(it) }
                val hasSavedToken = existing != null && controller.hasToken(existing.id)
                var name by remember(existing?.id) { mutableStateOf(existing?.name ?: "Windows PC") }
                var modeIdx by remember(existing?.id) {
                    mutableStateOf(if (existing?.connectionMode == HostConnectionMode.CODEX_DIRECT_WS) 1 else 0)
                }
                var baseUrl by remember(existing?.id) { mutableStateOf(existing?.baseUrl.orEmpty()) }
                // Deliberately NOT saveable: secrets must not enter saved instance state.
                var token by remember(existing?.id) { mutableStateOf("") }
                var showToken by remember { mutableStateOf(false) }
                var defaultCwd by remember(existing?.id) { mutableStateOf(existing?.defaultCwd.orEmpty()) }
                var acpProfilesText by remember(existing?.id) {
                    mutableStateOf((existing?.acpProfileIds ?: listOf("agy")).joinToString(","))
                }
                var desktopAgyUrl by remember(existing?.id) {
                    mutableStateOf(existing?.desktopAgyUrl ?: DEFAULT_DESKTOP_AGY_URL)
                }
                var desktopCodexUrl by remember(existing?.id) {
                    mutableStateOf(existing?.desktopCodexUrl ?: DEFAULT_DESKTOP_CODEX_URL)
                }
                var enabled by remember(existing?.id) { mutableStateOf(existing?.enabled ?: true) }
                var busy by remember { mutableStateOf(false) }
                var diagText by remember { mutableStateOf<String?>(null) }

                ThetaSettingsPage(
                    title = if (existing == null) "添加主机" else "编辑主机",
                    onBack = { route = SettingsRoute.HOME },
                ) {
                    ThetaCard(Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ThetaTextField(
                                value = name,
                                onValueChange = { name = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { ThetaText("主机名称") },
                                singleLine = true,
                            )
                            ThetaSegmentedTabs(
                                labels = listOf("轻量桥接 (推荐)", "Codex WS 直连"),
                                selectedIndex = modeIdx,
                                onSelect = { modeIdx = it },
                            )
                            ThetaTextField(
                                value = baseUrl,
                                onValueChange = { baseUrl = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { ThetaText("Tailscale 地址") },
                                placeholder = { ThetaText(if (modeIdx == 0) "http://100.x.y.z:4590" else "ws://100.x.y.z:4500") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                singleLine = true,
                            )
                            ThetaTextField(
                                value = token,
                                onValueChange = { token = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { ThetaText(if (hasSavedToken) "Bearer Token（留空沿用已保存值）" else "Bearer Token") },
                                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    ThetaTonalButton(onClick = { showToken = !showToken }) {
                                        ThetaText(if (showToken) "隐藏" else "显示", role = ThetaTextRole.LABEL_SMALL)
                                    }
                                },
                                singleLine = true,
                            )
                            ThetaTextField(
                                value = defaultCwd,
                                onValueChange = { defaultCwd = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { ThetaText("默认 Windows 项目目录") },
                                placeholder = { ThetaText("D:\\Projects") },
                                singleLine = true,
                            )
                            if (modeIdx == 0) {
                                ThetaTextField(
                                    value = acpProfilesText,
                                    onValueChange = { acpProfilesText = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { ThetaText("ACP Profile ID（逗号分隔）") },
                                    placeholder = { ThetaText("agy") },
                                    singleLine = true,
                                )
                            }
                            ThetaSwitchRow(
                                title = "启用此主机",
                                checked = enabled,
                                onCheckedChange = { enabled = it },
                            )
                        }
                    }

                    ThetaSectionTitle("官方桌面端实时视图地址")
                    ThetaCard(Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ThetaTextField(
                                value = desktopAgyUrl,
                                onValueChange = { desktopAgyUrl = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { ThetaText("Antigravity Remote Control URL") },
                                singleLine = true,
                            )
                            ThetaTextField(
                                value = desktopCodexUrl,
                                onValueChange = { desktopCodexUrl = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { ThetaText("Codex Remote Control URL") },
                                singleLine = true,
                            )
                        }
                    }

                    PluginActions {
                        ThetaPrimaryButton(
                            onClick = {
                                busy = true
                                diagText = null
                                scope.launch {
                                    val cfg = PcHostConfig(
                                        id = existing?.id ?: UUID.randomUUID().toString(),
                                        name = name,
                                        connectionMode = if (modeIdx == 1) HostConnectionMode.CODEX_DIRECT_WS else HostConnectionMode.BRIDGE,
                                        baseUrl = baseUrl,
                                        defaultCwd = defaultCwd,
                                        desktopAgyUrl = desktopAgyUrl,
                                        desktopCodexUrl = desktopCodexUrl,
                                        enabled = enabled,
                                        acpProfileIds = acpProfilesText.split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("agy") },
                                    )
                                    val saved = controller.saveHost(cfg, token.ifBlank { null })
                                    busy = false
                                    saved.fold(
                                        onSuccess = {
                                            token = ""
                                            editingHostId = it.id
                                            diagText = "已保存。点击下方“测试连接与诊断”检查 Codex / Antigravity。"
                                        },
                                        onFailure = { diagText = it.message ?: "保存失败" },
                                    )
                                }
                            },
                            enabled = !busy && baseUrl.isNotBlank(),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) { ThetaText("保存") }

                        if (existing != null) {
                            ThetaSecondaryButton(
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        val res = controller.testHost(existing.id)
                                        busy = false
                                        diagText = res.fold(onSuccess = { it }, onFailure = { "连接失败：${it.message}" })
                                    }
                                },
                                enabled = !busy,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) { ThetaText("测试诊断") }
                        }
                    }

                    if (busy) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThetaCircularProgress(size = 18.dp)
                            ThetaText("正在连接主机…", role = ThetaTextRole.BODY_SMALL)
                        }
                    }

                    if (diagText != null) {
                        ThetaCard(Modifier.fillMaxWidth()) {
                            ThetaText(
                                text = diagText.orEmpty(),
                                modifier = Modifier.padding(14.dp),
                                role = ThetaTextRole.BODY_SMALL,
                            )
                        }
                    }

                    if (existing != null) {
                        Spacer(Modifier.height(4.dp))
                        ThetaTonalButton(
                            onClick = { deleteTarget = existing },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            ThetaText("删除此主机", color = ThetaUi.tokens.error)
                        }
                    }
                }
            }

            SettingsRoute.WINDOWS_GUIDE -> {
                val pcBridgeCmd = "powershell -ExecutionPolicy Bypass -File .\\windows\\install-windows.ps1 -ViaPcBridge -StartNow"
                val psCmd = "powershell -ExecutionPolicy Bypass -File .\\windows\\install-windows.ps1 -StartNow"
                val directCodexCmd = "codex app-server --listen ws://0.0.0.0:4500 --ws-auth capability-token --ws-token-file %USERPROFILE%\\.codex\\ws.token"
                ThetaSettingsPage(
                    title = "Windows 配置向导",
                    onBack = { route = SettingsRoute.HOME },
                ) {
                    ThetaSectionTitle("方案 1A：借道 PC Bridge 加密隧道（零开端口，推荐已用 PC Bridge 的用户）")
                    ThetaCard(Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThetaText(
                                text = "桥接仅监听 127.0.0.1，自动通过 adb -s 127.0.0.1:18583 reverse 映射进 PC Bridge 的 TLS 1.3 隧道，无需防火墙放行，断线重连自动补挂。手机端地址固定为 http://127.0.0.1:4590。",
                                role = ThetaTextRole.BODY_SMALL,
                            )
                            ThetaCard(Modifier.fillMaxWidth()) {
                                ThetaText(pcBridgeCmd, modifier = Modifier.padding(10.dp), role = ThetaTextRole.BODY_SMALL)
                            }
                            ThetaSecondaryButton(onClick = { copyText("PC Bridge 模式安装命令", pcBridgeCmd) }) {
                                ThetaText("复制 PC Bridge 模式命令")
                            }
                        }
                    }

                    ThetaSectionTitle("方案 1B：Tailscale 直连（不依赖 ADB）")
                    ThetaCard(Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThetaText(
                                text = "1. 将插件仓库或 Release 中的 windows/ 目录复制到 Windows 电脑。\n" +
                                    "2. 确认已安装 Node.js 20+、Codex CLI、Antigravity CLI (agy) 与 Tailscale。\n" +
                                    "3. 运行一键脚本（自动生成 Token、配置仅允许 100.64.0.0/10 的防火墙与开机任务）：",
                                role = ThetaTextRole.BODY_SMALL,
                            )
                            ThetaCard(Modifier.fillMaxWidth()) {
                                ThetaText(psCmd, modifier = Modifier.padding(10.dp), role = ThetaTextRole.BODY_SMALL)
                            }
                            ThetaSecondaryButton(onClick = { copyText("Tailscale 直连安装命令", psCmd) }) {
                                ThetaText("复制 Tailscale 模式命令")
                            }
                        }
                    }

                    ThetaSectionTitle("方案 2：Codex 原生 WS 直连（零脚本，仅控 Codex）")
                    ThetaCard(Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThetaText(directCodexCmd, role = ThetaTextRole.BODY_SMALL)
                            ThetaSecondaryButton(onClick = { copyText("Codex WS 启动命令", directCodexCmd) }) {
                                ThetaText("复制启动命令")
                            }
                        }
                    }

                    ThetaSectionTitle("桌面端活会话同步提示")
                    ThetaCard(Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ThetaText(
                                text = "• Codex 桌面端：与桥接共用 %USERPROFILE%\\.codex\\ 会话库。空闲历史会话可直接原生续聊；桌面端正在跑的会话会自动转为只读 rollout 实时追踪，避免写锁冲突。",
                                role = ThetaTextRole.BODY_SMALL,
                            )
                            ThetaText(
                                text = "• Antigravity 桌面端 (App 2.0)：在 Settings -> Environments -> Enable Remote Control 开启后，可从 Theta 侧栏「Antigravity 桌面实时视图」直接接管活跃窗口与审批。",
                                role = ThetaTextRole.BODY_SMALL,
                            )
                            ThetaText(
                                text = "• 如果在电脑端改用 agy --hub / agy CLI，则与本插件 ACP 会话 100% 互通。",
                                role = ThetaTextRole.BODY_SMALL,
                                color = ThetaUi.tokens.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    deleteTarget?.let { target ->
        ThetaConfirmDialog(
            title = "删除主机「${target.name}」？",
            message = "这会断开连接并移除保存在加密区的 Token，不会影响 Windows 上的会话文件。",
            confirmLabel = "删除",
            dismissLabel = "取消",
            destructive = true,
            onConfirm = {
                deleteTarget = null
                scope.launch {
                    controller.deleteHost(target.id)
                    route = SettingsRoute.HOME
                    feedback = "已删除 ${target.name}"
                }
            },
            onDismiss = { deleteTarget = null },
        )
    }
}
