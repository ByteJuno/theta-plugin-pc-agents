package io.github.bytejuno.theta.plugin.pcagents.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.theta.plugin.pcagents.AgentEngineKind
import io.github.bytejuno.theta.plugin.pcagents.ApprovalKind
import io.github.bytejuno.theta.plugin.pcagents.DEFAULT_DESKTOP_AGY_URL
import io.github.bytejuno.theta.plugin.pcagents.DEFAULT_DESKTOP_CODEX_URL
import io.github.bytejuno.theta.plugin.pcagents.HostConnectionMode
import io.github.bytejuno.theta.plugin.pcagents.PcAgentsController
import io.github.bytejuno.theta.plugin.pcagents.PendingApproval
import io.github.bytejuno.theta.plugin.pcagents.RemoteDirListing
import io.github.bytejuno.theta.plugin.pcagents.RemoteItemKind
import io.github.bytejuno.theta.plugin.pcagents.RemoteMessageItem
import io.github.bytejuno.theta.plugin.pcagents.RemoteSessionKey
import io.github.bytejuno.thetacore.sdk.PluginContext
import io.github.bytejuno.thetacore.sdk.ui.ThetaCard
import io.github.bytejuno.thetacore.sdk.ui.ThetaCircularProgress
import io.github.bytejuno.thetacore.sdk.ui.ThetaDivider
import io.github.bytejuno.thetacore.sdk.ui.ThetaEmptyStateCard
import io.github.bytejuno.thetacore.sdk.ui.ThetaFilterChip
import io.github.bytejuno.thetacore.sdk.ui.ThetaLinkRow
import io.github.bytejuno.thetacore.sdk.ui.ThetaPrimaryButton
import io.github.bytejuno.thetacore.sdk.ui.ThetaSecondaryButton
import io.github.bytejuno.thetacore.sdk.ui.ThetaSectionTitle
import io.github.bytejuno.thetacore.sdk.ui.ThetaSegmentedTabs
import io.github.bytejuno.thetacore.sdk.ui.ThetaSettingsPage
import io.github.bytejuno.thetacore.sdk.ui.ThetaStatusBadge
import io.github.bytejuno.thetacore.sdk.ui.ThetaText
import io.github.bytejuno.thetacore.sdk.ui.ThetaTextField
import io.github.bytejuno.thetacore.sdk.ui.ThetaTextRole
import io.github.bytejuno.thetacore.sdk.ui.ThetaTonalButton
import io.github.bytejuno.thetacore.sdk.ui.ThetaUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun PcAgentSessionScreen(
    ctx: PluginContext,
    controller: PcAgentsController,
    initialKey: RemoteSessionKey,
    onBack: () -> Unit,
    skipInitialOpen: Boolean = false,
) {
    val state by controller.activeSession.collectAsState()
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var activeKey by remember(initialKey) { mutableStateOf(initialKey) }
    var draft by remember(activeKey) { mutableStateOf("") }
    var showModels by remember { mutableStateOf(false) }
    var showDiff by remember { mutableStateOf(false) }
    var actionFeedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(activeKey, skipInitialOpen) {
        if (!skipInitialOpen) {
            controller.openSession(activeKey)
        }
    }

    val current = state?.takeIf { it.key == activeKey }
    LaunchedEffect(current?.items?.size, current?.pendingApprovals?.size) {
        val count = (current?.items?.size ?: 0) + (current?.pendingApprovals?.size ?: 0)
        if (count > 0) {
            listState.animateScrollToItem(count - 1)
        }
    }

    val tokens = ThetaUi.tokens
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.canvas)
            .imePadding(),
    ) {
        // Header bar
        ThetaCard(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThetaTonalButton(onClick = onBack) {
                        ThetaText("返回", role = ThetaTextRole.LABEL_MEDIUM)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        ThetaText(
                            text = current?.title?.ifBlank { "PC 会话" } ?: "连接中…",
                            role = ThetaTextRole.TITLE_SMALL,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val engineLabel = if (activeKey.engine == AgentEngineKind.CODEX) "Codex" else activeKey.profileId.uppercase()
                        ThetaText(
                            text = listOfNotNull(
                                current?.hostName?.takeIf { it.isNotBlank() },
                                engineLabel,
                                current?.cwd?.substringAfterLast('\\')?.substringAfterLast('/')?.takeIf { it.isNotBlank() },
                            ).joinToString(" · "),
                            role = ThetaTextRole.LABEL_SMALL,
                            color = tokens.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ThetaStatusBadge(
                        label = when {
                            current?.pendingApprovals?.isNotEmpty() == true -> "待审批"
                            current?.desktopReadOnly == true -> "只读追踪"
                            current?.isRunning == true -> "运行中"
                            current?.loading == true -> "加载中"
                            else -> "空闲"
                        },
                        positive = current?.isRunning == true || (current?.desktopReadOnly == false && current.lastError == null),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (current != null && current.availableModels.isNotEmpty()) {
                        ThetaFilterChip(
                            selected = showModels,
                            onClick = { showModels = !showModels },
                            label = current.activeModelId.ifBlank { "选择模型" },
                            maxLabelWidth = 160.dp,
                        )
                    }
                    if (current != null && current.diffText.isNotBlank()) {
                        ThetaFilterChip(
                            selected = showDiff,
                            onClick = { showDiff = !showDiff },
                            label = "查看 Diff",
                        )
                    }
                    ThetaFilterChip(
                        selected = false,
                        onClick = { scope.launch { controller.openSession(activeKey) } },
                        label = "刷新",
                    )
                    if (current?.desktopReadOnly == true) {
                        ThetaFilterChip(
                            selected = false,
                            onClick = {
                                val host = controller.getHostConfig(activeKey.hostId)
                                val url = if (activeKey.engine == AgentEngineKind.CODEX) {
                                    host?.desktopCodexUrl ?: DEFAULT_DESKTOP_CODEX_URL
                                } else {
                                    host?.desktopAgyUrl ?: DEFAULT_DESKTOP_AGY_URL
                                }
                                openDesktopView(ctx, scope, url, "打开官方桌面实时视图")
                            },
                            label = "桌面视图",
                        )
                    }
                }

                if (showModels && current != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        current.availableModels.take(12).forEach { m ->
                            ThetaFilterChip(
                                selected = m.id == current.activeModelId,
                                onClick = {
                                    showModels = false
                                    scope.launch {
                                        controller.selectModel(activeKey, m.id)
                                            .onSuccess { actionFeedback = "已切换模型：${m.name}" }
                                            .onFailure { actionFeedback = it.message }
                                    }
                                },
                                label = m.name,
                            )
                        }
                    }
                }

                if (showDiff && current != null && current.diffText.isNotBlank()) {
                    ThetaCard(Modifier.fillMaxWidth()) {
                        ThetaText(
                            text = current.diffText.take(4000),
                            modifier = Modifier.padding(10.dp),
                            role = ThetaTextRole.BODY_SMALL,
                        )
                    }
                }

                val banner = current?.lastError ?: current?.statusNotice ?: actionFeedback
                if (!banner.isNullOrBlank()) {
                    ThetaText(
                        text = banner,
                        role = ThetaTextRole.BODY_SMALL,
                        color = if (current?.lastError != null) tokens.error else tokens.primary,
                    )
                }
            }
        }

        // Messages & approvals stream
        if (current?.loading == true && current.items.isEmpty()) {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                ThetaCircularProgress()
                Spacer(Modifier.height(8.dp))
                ThetaText("正在同步会话历史…", role = ThetaTextRole.BODY_SMALL, color = tokens.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (current == null || (current.items.isEmpty() && current.pendingApprovals.isEmpty())) {
                    item {
                        ThetaEmptyStateCard(
                            title = "暂无消息",
                            message = "在下方输入指令，直接驱动 Windows 上的 ${if (activeKey.engine == AgentEngineKind.CODEX) "Codex" else "Antigravity"} 执行任务。",
                        )
                    }
                } else {
                    items(current.items, key = { it.id }) { item ->
                        RemoteMessageCard(item)
                    }
                    items(current.pendingApprovals, key = { "appr-${it.requestIdKey}" }) { approval ->
                        PendingApprovalCard(
                            approval = approval,
                            onRespond = { optId, answers ->
                                scope.launch {
                                    controller.respondApproval(activeKey, approval.requestIdKey, optId, answers)
                                        .onFailure { actionFeedback = "审批发送失败：${it.message}" }
                                }
                            },
                        )
                    }
                }
                item { Spacer(Modifier.height(8.dp)) }
            }
        }

        // Composer bar
        ThetaCard(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (current?.desktopReadOnly == true) {
                    ThetaText(
                        text = current.desktopLockReason.ifBlank { "桌面端正在运行此会话，当前为只读追踪；跑完后自动解锁续聊。" },
                        role = ThetaTextRole.BODY_SMALL,
                        color = tokens.onSurfaceVariant,
                    )
                }
                ThetaTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = current?.desktopReadOnly != true,
                    placeholder = {
                        ThetaText(
                            if (current?.isRunning == true && activeKey.engine == AgentEngineKind.CODEX) {
                                "运行中发消息将插话纠偏 (turn/steer)…"
                            } else "输入指令发送到 Windows…",
                        )
                    },
                    minLines = 1,
                    maxLines = 4,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (current?.isRunning == true) {
                        ThetaTonalButton(
                            onClick = {
                                scope.launch {
                                    controller.interruptSession(activeKey)
                                        .onFailure { actionFeedback = "中断失败：${it.message}" }
                                }
                            },
                        ) {
                            ThetaText("停止", color = tokens.error)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    ThetaPrimaryButton(
                        onClick = {
                            val text = draft
                            draft = ""
                            scope.launch {
                                controller.sendMessage(activeKey, text, preferSteer = true)
                                    .onFailure { err ->
                                        draft = text
                                        actionFeedback = err.message ?: "发送失败"
                                    }
                            }
                        },
                        enabled = draft.isNotBlank() && current?.sending != true && current?.desktopReadOnly != true,
                    ) {
                        if (current?.sending == true) ThetaCircularProgress(size = 16.dp)
                        else ThetaText(
                            if (current?.isRunning == true && activeKey.engine == AgentEngineKind.CODEX) "插话" else "发送",
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteMessageCard(item: RemoteMessageItem) {
    val tokens = ThetaUi.tokens
    var expanded by remember(item.id) { mutableStateOf(item.kind == RemoteItemKind.USER || item.kind == RemoteItemKind.ASSISTANT) }
    ThetaCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val header = when (item.kind) {
                RemoteItemKind.USER -> "你"
                RemoteItemKind.ASSISTANT -> "助手"
                RemoteItemKind.REASONING -> item.title.ifBlank { "思考过程" }
                RemoteItemKind.COMMAND -> "命令 · ${item.title}"
                RemoteItemKind.TOOL -> "工具 · ${item.title}"
                RemoteItemKind.FILE_CHANGE -> item.title.ifBlank { "文件变更" }
                RemoteItemKind.PLAN -> item.title.ifBlank { "执行计划" }
                RemoteItemKind.STATUS -> "状态"
            }
            val headerColor = when (item.kind) {
                RemoteItemKind.USER -> tokens.primary
                RemoteItemKind.ASSISTANT -> tokens.onSurface
                else -> tokens.onSurfaceVariant
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThetaText(
                    text = header,
                    role = ThetaTextRole.LABEL_MEDIUM,
                    color = headerColor,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.kind != RemoteItemKind.USER && item.kind != RemoteItemKind.ASSISTANT) {
                    ThetaTonalButton(onClick = { expanded = !expanded }) {
                        ThetaText(if (expanded) "收起" else "展开", role = ThetaTextRole.LABEL_SMALL)
                    }
                }
            }
            if (item.status.isNotBlank() || item.exitCode != null) {
                val meta = buildString {
                    if (item.status.isNotBlank()) append(item.status)
                    item.exitCode?.let { append(" · exit=$it") }
                }
                ThetaText(meta, role = ThetaTextRole.LABEL_SMALL, color = tokens.onSurfaceVariant)
            }
            if (expanded) {
                if (item.detail.isNotBlank() && item.kind == RemoteItemKind.TOOL) {
                    ThetaText(item.detail, role = ThetaTextRole.LABEL_SMALL, color = tokens.onSurfaceVariant)
                }
                if (item.text.isNotBlank()) {
                    ThetaText(item.text, role = ThetaTextRole.BODY_SMALL)
                }
            }
        }
    }
}

@Composable
private fun PendingApprovalCard(
    approval: PendingApproval,
    onRespond: (optionId: String, answers: Map<String, String>) -> Unit,
) {
    val tokens = ThetaUi.tokens
    val answers = remember(approval.requestIdKey) { mutableStateMapOf<String, String>() }
    ThetaCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThetaStatusBadge(label = "需要确认", positive = false)
                ThetaText(approval.title, role = ThetaTextRole.TITLE_SMALL, fontWeight = FontWeight.SemiBold)
            }
            if (approval.detail.isNotBlank()) {
                ThetaText(approval.detail, role = ThetaTextRole.BODY_SMALL)
            }
            if (approval.kind == ApprovalKind.CODEX_USER_INPUT) {
                approval.questions.forEach { q ->
                    ThetaText(q.question.ifBlank { q.header }, role = ThetaTextRole.LABEL_MEDIUM)
                    if (q.options.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            q.options.take(4).forEach { opt ->
                                ThetaFilterChip(
                                    selected = answers[q.id] == opt,
                                    onClick = { answers[q.id] = opt },
                                    label = opt,
                                )
                            }
                        }
                    } else {
                        ThetaTextField(
                            value = answers[q.id].orEmpty(),
                            onValueChange = { answers[q.id] = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { ThetaText("输入回答") },
                            singleLine = true,
                        )
                    }
                }
                ThetaPrimaryButton(
                    onClick = { onRespond("", answers.toMap()) },
                ) {
                    ThetaText("提交回答")
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    approval.options.forEach { opt ->
                        if (opt.id == "accept" || opt.kind.startsWith("allow")) {
                            ThetaPrimaryButton(onClick = { onRespond(opt.id, emptyMap()) }) {
                                ThetaText(opt.label, role = ThetaTextRole.LABEL_MEDIUM)
                            }
                        } else {
                            ThetaSecondaryButton(onClick = { onRespond(opt.id, emptyMap()) }) {
                                ThetaText(opt.label, role = ThetaTextRole.LABEL_MEDIUM)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NewPcSessionScreen(
    ctx: PluginContext,
    controller: PcAgentsController,
    onBack: () -> Unit,
) {
    val settings by controller.settings.collectAsState()
    val hosts = settings.hosts.filter { it.enabled }
    val scope = rememberCoroutineScope()

    var selectedHostId by remember { mutableStateOf(hosts.firstOrNull()?.id.orEmpty()) }
    var engineIdx by remember { mutableStateOf(0) } // 0 = Codex, 1 = ACP
    var profileId by remember { mutableStateOf("agy") }
    var cwd by remember { mutableStateOf(hosts.firstOrNull()?.defaultCwd.orEmpty()) }
    var prompt by remember { mutableStateOf("") }
    var dirListing by remember { mutableStateOf<RemoteDirListing?>(null) }
    var createdKey by remember { mutableStateOf<RemoteSessionKey?>(null) }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val opened = createdKey
    if (opened != null) {
        PcAgentSessionScreen(
            ctx = ctx,
            controller = controller,
            initialKey = opened,
            onBack = onBack,
            skipInitialOpen = true,
        )
        return
    }

    val host = hosts.firstOrNull { it.id == selectedHostId }
    ThetaSettingsPage(
        title = "新建电脑会话",
        onBack = onBack,
    ) {
        if (hosts.isEmpty()) {
            ThetaEmptyStateCard(
                title = "没有可用主机",
                message = "请先到 设置 → PC Agents 添加或启用 Windows 主机。",
            )
            return@ThetaSettingsPage
        }

        ThetaSectionTitle("目标主机")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            hosts.forEach { h ->
                ThetaFilterChip(
                    selected = h.id == selectedHostId,
                    onClick = {
                        selectedHostId = h.id
                        if (cwd.isBlank()) cwd = h.defaultCwd
                    },
                    label = h.name,
                )
            }
        }

        ThetaSectionTitle("Agent 引擎")
        ThetaSegmentedTabs(
            labels = listOf("Codex", "Antigravity / ACP"),
            selectedIndex = engineIdx,
            onSelect = { engineIdx = it },
        )
        if (engineIdx == 1) {
            val profiles = host?.acpProfileIds ?: listOf("agy")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                profiles.forEach { p ->
                    ThetaFilterChip(
                        selected = profileId == p,
                        onClick = { profileId = p },
                        label = if (p == "agy") "Antigravity (agy)" else p,
                    )
                }
            }
        }

        ThetaSectionTitle("Windows 工作目录")
        ThetaCard(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThetaTextField(
                    value = cwd,
                    onValueChange = { cwd = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { ThetaText("D:\\Projects\\my-app") },
                    singleLine = true,
                )
                if (host?.connectionMode == HostConnectionMode.BRIDGE) {
                    ThetaSecondaryButton(
                        onClick = {
                            scope.launch {
                                controller.listRemoteDirs(host.id, cwd)
                                    .onSuccess {
                                        dirListing = it
                                        if (it.path.isNotBlank()) cwd = it.path
                                    }
                                    .onFailure { errorMsg = it.message }
                            }
                        },
                    ) { ThetaText("浏览 Windows 目录") }
                }
                dirListing?.git?.let { git ->
                    if (git.isRepo) {
                        ThetaText(
                            "Git: ${git.branch} · ${git.changedCount} 项改动",
                            role = ThetaTextRole.LABEL_SMALL,
                            color = ThetaUi.tokens.primary,
                        )
                    }
                }
                dirListing?.let { listing ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (listing.parent.isNotBlank()) {
                            ThetaLinkRow(
                                title = ".. (上级目录)",
                                onClick = {
                                    scope.launch {
                                        controller.listRemoteDirs(selectedHostId, listing.parent)
                                            .onSuccess {
                                                dirListing = it
                                                cwd = it.path
                                            }
                                    }
                                },
                            )
                        }
                        listing.entries.filter { it.isDir }.take(15).forEach { entry ->
                            ThetaDivider()
                            ThetaLinkRow(
                                title = entry.name,
                                onClick = {
                                    cwd = entry.path
                                    scope.launch {
                                        controller.listRemoteDirs(selectedHostId, entry.path)
                                            .onSuccess { dirListing = it }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        ThetaSectionTitle("初始指令")
        ThetaTextField(
            value = prompt,
            onValueChange = { prompt = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { ThetaText("例如：检查这个仓库的测试并汇总失败原因") },
            minLines = 3,
            maxLines = 6,
        )

        errorMsg?.let {
            ThetaText(it, color = ThetaUi.tokens.error, role = ThetaTextRole.BODY_SMALL)
        }

        ThetaPrimaryButton(
            onClick = {
                busy = true
                errorMsg = null
                scope.launch {
                    val res = controller.createSession(
                        hostId = selectedHostId,
                        engine = if (engineIdx == 0) AgentEngineKind.CODEX else AgentEngineKind.ACP,
                        profileId = profileId,
                        cwd = cwd,
                        initialPrompt = prompt,
                    )
                    busy = false
                    res.fold(
                        onSuccess = { createdKey = it },
                        onFailure = { errorMsg = it.message ?: "创建会话失败" },
                    )
                }
            },
            enabled = !busy && selectedHostId.isNotBlank() && cwd.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busy) ThetaCircularProgress(size = 16.dp)
            else ThetaText("启动会话", fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
fun DesktopRemoteLaunchScreen(
    ctx: PluginContext,
    controller: PcAgentsController,
    isAntigravity: Boolean,
    onBack: () -> Unit,
) {
    val settings by controller.settings.collectAsState()
    val host = settings.hosts.firstOrNull { it.enabled } ?: settings.hosts.firstOrNull()
    val url = if (isAntigravity) {
        host?.desktopAgyUrl ?: DEFAULT_DESKTOP_AGY_URL
    } else {
        host?.desktopCodexUrl ?: DEFAULT_DESKTOP_CODEX_URL
    }
    val title = if (isAntigravity) "Antigravity 桌面实时视图" else "Codex 桌面实时视图"
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }

    ThetaSettingsPage(
        title = title,
        onBack = onBack,
    ) {
        ThetaCard(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ThetaText(
                    text = if (isAntigravity) {
                        "在 Windows 的 Antigravity 桌面端打开 Settings -> Environments -> Enable Remote Control，即可在此直接接管所有活跃窗口、Plan、Diff 和审批弹窗。"
                    } else {
                        "Codex 桌面端正在运行某条会话时，原生写锁会阻止外部进程抢占。可通过官方 Remote Control 直接查看实时输出与处理审批。"
                    },
                    role = ThetaTextRole.BODY_SMALL,
                )
                ThetaText("目标地址：$url", role = ThetaTextRole.LABEL_SMALL, color = ThetaUi.tokens.onSurfaceVariant)
                ThetaPrimaryButton(
                    onClick = {
                        status = "正在通过 Theta 内置浏览器打开…"
                        openDesktopView(ctx, scope, url, title)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ThetaText("在 Theta 内置浏览器打开（Cookie 持久化）")
                }
                ThetaSecondaryButton(
                    onClick = {
                        runCatching {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            ctx.appContext.startActivity(intent)
                        }.onFailure { status = "无法打开系统浏览器：${it.message}" }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ThetaText("在系统浏览器打开")
                }
                status?.let {
                    ThetaText(it, role = ThetaTextRole.BODY_SMALL, color = ThetaUi.tokens.primary)
                }
            }
        }
    }
}

private fun openDesktopView(
    ctx: PluginContext,
    scope: kotlinx.coroutines.CoroutineScope,
    url: String,
    reason: String,
) {
    scope.launch {
        try {
            ctx.browser.open(url)
            ctx.browser.requestManualTakeover(reason)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.appContext.startActivity(intent)
            }
        }
    }
}
