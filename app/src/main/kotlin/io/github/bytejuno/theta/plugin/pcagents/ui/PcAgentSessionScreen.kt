package io.github.bytejuno.theta.plugin.pcagents.ui

import io.github.bytejuno.thetacore.sdk.RemoteActionIcon
import io.github.bytejuno.theta.plugin.pcagents.LocalPcHost
import io.github.bytejuno.theta.plugin.pcagents.nativeMessage
import io.github.bytejuno.theta.plugin.pcagents.nativeApproval
import io.github.bytejuno.theta.plugin.pcagents.pcTimeline
import io.github.bytejuno.theta.plugin.pcagents.toolState
import io.github.bytejuno.thetacore.sdk.RemoteToolState
import io.github.bytejuno.theta.plugin.pcagents.PcAgentsSessionGroup
import io.github.bytejuno.thetacore.sdk.RemoteConversation
import io.github.bytejuno.thetacore.sdk.RemoteConversationActions
import io.github.bytejuno.thetacore.sdk.RemoteChatAction
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import io.github.bytejuno.theta.plugin.pcagents.RemoteSessionDetailState
import io.github.bytejuno.theta.plugin.pcagents.RemoteSessionKey
import io.github.bytejuno.thetacore.sdk.PluginContext
import io.github.bytejuno.thetacore.sdk.ui.ThetaBottomSheet
import io.github.bytejuno.thetacore.sdk.ui.ThetaCard
import io.github.bytejuno.thetacore.sdk.ui.ThetaCircularProgress
import io.github.bytejuno.thetacore.sdk.ui.ThetaDivider
import io.github.bytejuno.thetacore.sdk.ui.ThetaEmptyStateCard
import io.github.bytejuno.thetacore.sdk.ui.ThetaFilterChip
import io.github.bytejuno.thetacore.sdk.ui.ThetaLinkRow
import io.github.bytejuno.thetacore.sdk.ui.ThetaPrimaryButton
import io.github.bytejuno.thetacore.sdk.ui.ThetaRadioRow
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class SessionOverlay {
    BROWSER,
    DESKTOP,
    NEW_SESSION,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PcAgentSessionScreen(
    ctx: PluginContext,
    controller: PcAgentsController,
    initialKey: RemoteSessionKey,
    onBack: () -> Unit,
    skipInitialOpen: Boolean = false,
    onOpenBrowser: (() -> Unit)? = null,
) {
    var overlay by remember { mutableStateOf<SessionOverlay?>(null) }
    val state by controller.activeSession.collectAsState()
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val activeKey = initialKey
    val native = LocalPcHost.current
    var draft by remember(activeKey) { controller.draftFor(activeKey) }
    var showModelSheet by remember { mutableStateOf(false) }
    var showDiffSheet by remember { mutableStateOf(false) }
    var showMoreSheet by remember { mutableStateOf(false) }
    var dismissedError by remember(activeKey) { mutableStateOf<String?>(null) }
    var actionFeedback by remember { mutableStateOf<String?>(null) }

    val page = Modifier.pluginMotion(overlay)
    if (overlay != null) {
        Box(page) {
            when (overlay) {
                SessionOverlay.BROWSER -> {
                    PcSessionsBrowserScreen(
                        ctx = ctx,
                        controller = controller,
                        onBack = { overlay = null },
                    )
                }
                SessionOverlay.DESKTOP -> {
                    DesktopRemoteLaunchScreen(
                        ctx = ctx,
                        controller = controller,
                        isAntigravity = activeKey.engine != AgentEngineKind.CODEX,
                        onBack = { overlay = null },
                    )
                }
                SessionOverlay.NEW_SESSION -> {
                    NewPcSessionScreen(
                        ctx = ctx,
                        controller = controller,
                        onBack = { overlay = null },
                    )
                }
                null -> Unit
            }
        }
        return
    }

    LaunchedEffect(actionFeedback) {
        if (actionFeedback != null) {
            delay(2_400L)
            actionFeedback = null
        }
    }

    LaunchedEffect(activeKey, skipInitialOpen) {
        if (!skipInitialOpen && !controller.consumeCreated(activeKey)) {
            controller.openSession(activeKey)
        }
    }

    val current = state?.takeIf { it.key == activeKey }
    val itemCount = (current?.items?.size ?: 0) + (current?.pendingApprovals?.size ?: 0)
    val isNearBottom by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            layout.totalItemsCount <= 1 || lastVisible >= layout.totalItemsCount - 2
        }
    }
    var initialScrolled by remember(activeKey, current?.generation) { mutableStateOf(false) }

    LaunchedEffect(activeKey, current?.generation, itemCount, current?.isRunning) {
        if (native == null && itemCount > 0) {
            if (!initialScrolled) {
                listState.scrollToItem(listState.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1)
                initialScrolled = true
            } else if (isNearBottom) {
                listState.animateScrollToItem(listState.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1)
            }
        }
    }

    val tokens = ThetaUi.tokens
    val engineName = if (activeKey.engine == AgentEngineKind.CODEX) "Codex" else "Antigravity"
    val folderName = current?.cwd?.substringAfterLast('\\')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }

    if (native != null) {
        val key = activeKey
        val messages = remember(current?.items) { current?.items.orEmpty().map { it.nativeMessage() } }
        val approvals = remember(current?.pendingApprovals, current?.generation) {
            current?.pendingApprovals.orEmpty().map { request ->
                request.nativeApproval { choice, answers ->
                    controller.respondApproval(key, request.requestIdKey, choice, answers,
                        expected = request, generation = current?.generation).getOrThrow()
                }
            }
        }
        val canPrompt = current != null && (!current.isRunning || key.engine == AgentEngineKind.CODEX)
        native.Conversation(
            RemoteConversation(
                sessionId = key.encode(), title = current?.title.orEmpty().ifBlank { engineName },
                subtitle = listOfNotNull(current?.hostName, engineName.takeUnless { it.equals(current?.activeModelId, true) }).joinToString(" · "),
                messages = messages, approvals = approvals, draft = draft,
                loading = current == null || current.loading, running = current?.isRunning == true,
                busy = current?.sending == true, readOnly = current?.desktopReadOnly == true,
                notice = actionFeedback ?: current?.statusNotice.orEmpty(), error = current?.lastError.orEmpty(),
                model = current?.activeModelId.orEmpty(),
                details = listOfNotNull(current?.cwd, current?.activeEffort, current?.activeModeId),
            ),
            RemoteConversationActions(
                edit = { draft = it },
                send = if (!canPrompt) null else { text ->
                    controller.sendMessage(key, text, generation = current.generation, restoreDraft = true).getOrThrow()
                    if (draft == text) draft = ""
                },
                stop = { controller.interruptSession(key, generation = current?.generation).getOrThrow() },
                refresh = { scope.launch { controller.openSession(key) } },
                configure = if (current?.availableModels.isNullOrEmpty()) null else ({ showModelSheet = true }),
                create = { native.select(PcAgentsSessionGroup.ENTRY_NEW_SESSION) },
                shortcuts = buildList {
                    if (!current?.diffText.isNullOrBlank()) add(RemoteChatAction("查看本回合 Diff", writes = false, icon = RemoteActionIcon.CHANGES) { showDiffSheet = true })
                    add(RemoteChatAction("全部会话", writes = false, icon = RemoteActionIcon.SESSIONS) { native.select(PcAgentsSessionGroup.ENTRY_BROWSE_ALL) })
                    add(RemoteChatAction("桌面实时视图", writes = true, icon = RemoteActionIcon.DESKTOP) { overlay = SessionOverlay.DESKTOP })
                },
            ),
        )
    } else Column(
        modifier = page
            .fillMaxSize()
            .background(tokens.canvas)
            .imePadding(),
    ) {
        SessionTopBar(
            title = current?.title?.ifBlank { "$engineName 会话" } ?: "连接中…",
            engineLabel = if (activeKey.engine == AgentEngineKind.CODEX) "Codex" else activeKey.profileId.uppercase(),
            modelLabel = current?.activeModelId?.takeIf { it.isNotBlank() }?.let { shortenModelName(it) },
            folderName = folderName,
            hasModels = current?.availableModels?.isNotEmpty() == true,
            current = current,
            onBack = onBack,
            onModelClick = { if (current?.availableModels?.isNotEmpty() == true) showModelSheet = true },
            onMoreClick = { showMoreSheet = true },
        )

        // Thin hairline under top bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(tokens.outlineVariant.copy(alpha = 0.28f)),
        )

        // Contextual banners
        val activeError = current?.lastError?.takeIf { it.isNotBlank() && it != dismissedError }
        if (activeError != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(tokens.errorContainer)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThetaText(
                    text = activeError,
                    modifier = Modifier.weight(1f),
                    role = ThetaTextRole.BODY_SMALL,
                    color = tokens.onErrorContainer,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable { dismissedError = activeError },
                    contentAlignment = Alignment.Center,
                ) {
                    CloseIcon(tint = tokens.onErrorContainer, size = 14.dp)
                }
            }
        }

        if (current?.desktopReadOnly == true) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(tokens.surfaceContainer)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThetaText(
                    text = "桌面端占用写锁，只读实时追踪中",
                    modifier = Modifier.weight(1f),
                    role = ThetaTextRole.BODY_SMALL,
                    color = tokens.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                ThetaText(
                    text = "桌面视图",
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { overlay = SessionOverlay.DESKTOP }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    role = ThetaTextRole.LABEL_MEDIUM,
                    color = tokens.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // Reading stream area
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (current?.loading == true && current.items.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    ThetaCircularProgress(size = 24.dp)
                    Spacer(Modifier.height(10.dp))
                    ThetaText("正在同步会话历史…", role = ThetaTextRole.BODY_SMALL, color = tokens.onSurfaceVariant)
                }
            } else if (current == null || (current.items.isEmpty() && current.pendingApprovals.isEmpty() && !current.isRunning)) {
                SessionEmptyWelcome(
                    engineName = engineName,
                    folderName = folderName ?: current?.cwd.orEmpty(),
                    readOnly = current?.desktopReadOnly == true,
                    onQuickPrompt = { prompt -> draft = prompt },
                )
            } else {
                val items = current.items
                var expanded by remember(activeKey, current.generation) { mutableStateOf(emptySet<String>()) }
                val rows = remember(items, expanded) { pcTimeline(items, expanded) }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    itemsIndexed(rows, key = { _, row -> row.key }) { idx, row ->
                        val item = items[row.index]
                        val prevKind = rows.getOrNull(idx - 1)?.let { items[it.index].kind }
                        val topGap = timelineTopGap(prevKind, item.kind)
                        if (topGap > 0.dp) Spacer(Modifier.height(topGap))
                        if (row.summary != null) {
                            val open = row.key in expanded
                            ProcessSummary(row.summary, row.failed, row.running, open) {
                                expanded = if (open) expanded - row.key else expanded + row.key
                            }
                        } else when (item.kind) {
                            RemoteItemKind.USER -> UserMessageBubble(item)
                            RemoteItemKind.ASSISTANT -> AssistantMessageBlock(
                                item = item,
                                onCopyCode = { code ->
                                    copyToClipboard(ctx, code, "Code")
                                    actionFeedback = "已复制代码"
                                },
                            )
                            RemoteItemKind.STATUS -> StatusNoticeLine(item.text)
                            else -> key(activeKey, current.generation) {
                                ProcessStepPill(
                                    item = item,
                                    onCopy = { text ->
                                        copyToClipboard(ctx, text, item.title.ifBlank { "Output" })
                                        actionFeedback = "已复制输出"
                                    },
                                )
                            }
                        }
                    }

                    if (current.pendingApprovals.isNotEmpty()) {
                        itemsIndexed(current.pendingApprovals, key = { _, it -> "appr-${it.instance}" }) { _, approval ->
                            Spacer(Modifier.height(14.dp))
                            PendingApprovalCard(
                                approval = approval,
                                onRespond = { optId, answers ->
                                    scope.launch {
                                        controller.respondApproval(activeKey, approval.requestIdKey, optId, answers,
                                            expected = approval, generation = current.generation)
                                            .onFailure { actionFeedback = "审批发送失败：${it.message}" }
                                    }
                                },
                            )
                        }
                    }

                    if (current.isRunning) {
                        item(key = "__running_indicator__") {
                            Row(
                                modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ThetaCircularProgress(size = 14.dp, strokeWidth = 1.8.dp)
                                ThetaText(
                                    text = "$engineName 正在思考与执行…",
                                    role = ThetaTextRole.BODY_SMALL,
                                    color = tokens.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    item(key = "__bottom_pad__") { Spacer(Modifier.height(12.dp)) }
                }
            }

            // Toast feedback pill
            val toast = actionFeedback ?: current?.statusNotice?.takeIf { current.desktopReadOnly.not() && it.isNotBlank() }
            androidx.compose.animation.AnimatedVisibility(
                visible = !toast.isNullOrBlank(),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                enter = fadeIn(tween(160)),
                exit = fadeOut(tween(120)),
            ) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(tokens.surfaceContainerHigh)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    ThetaText(toast.orEmpty(), role = ThetaTextRole.LABEL_SMALL, color = tokens.onSurface)
                }
            }

            // Scroll-to-bottom FAB
            androidx.compose.animation.AnimatedVisibility(
                visible = itemCount > 2 && !isNearBottom,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 10.dp),
                enter = fadeIn(tween(160)),
                exit = fadeOut(tween(120)),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(tokens.composerContainer)
                        .semantics { contentDescription = "滚动到底部" }
                        .clickable(role = Role.Button) {
                            scope.launch {
                                val target = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                                listState.animateScrollToItem(target)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    ArrowDownIcon(tint = tokens.onSurface, size = 16.dp)
                }
            }
        }

        // Floating pill composer dock
        FloatingComposerDock(
            draft = draft,
            onDraftChange = { draft = it },
            isCodex = activeKey.engine == AgentEngineKind.CODEX,
            isRunning = current?.isRunning == true,
            sending = current?.sending == true,
            readOnly = current?.desktopReadOnly == true,
            onSend = {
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
            onStop = {
                scope.launch {
                    controller.interruptSession(activeKey)
                        .onFailure { actionFeedback = "中断失败：${it.message}" }
                }
            },
        )
    }

    // Model & Effort Sheet
    if (showModelSheet && current != null && !current.desktopReadOnly && !current.loading) {
        ThetaBottomSheet(onDismissRequest = { showModelSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThetaText(
                    text = "选择模型",
                    color = tokens.onSurface,
                    role = ThetaTextRole.TITLE_MEDIUM,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
                val selectedModel = current.availableModels.firstOrNull { it.id == current.activeModelId }
                if (activeKey.engine == AgentEngineKind.CODEX && selectedModel != null && selectedModel.supportedEfforts.isNotEmpty()) {
                    ThetaText(
                        text = "推理强度",
                        role = ThetaTextRole.LABEL_MEDIUM,
                        color = tokens.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        selectedModel.supportedEfforts.forEach { eff ->
                            ThetaFilterChip(
                                selected = eff == current.activeEffort,
                                onClick = {
                                    scope.launch {
                                        controller.selectModel(activeKey, selectedModel.id, eff, current.generation)
                                            .onSuccess { actionFeedback = "推理强度：$eff" }
                                            .onFailure { actionFeedback = it.message }
                                    }
                                },
                                label = eff,
                            )
                        }
                    }
                    ThetaDivider()
                }
                current.availableModels.forEach { m ->
                    ThetaRadioRow(
                        label = m.name,
                        subtitle = m.description.takeIf { it.isNotBlank() },
                        selected = m.id == current.activeModelId,
                        onClick = {
                            showModelSheet = false
                            val nextEffort = m.supportedEfforts.firstOrNull { it == current.activeEffort }
                                ?: m.supportedEfforts.firstOrNull()
                            scope.launch {
                                controller.selectModel(activeKey, m.id, nextEffort, current.generation)
                                    .onSuccess { actionFeedback = "已切换模型：${m.name}" }
                                    .onFailure { actionFeedback = it.message }
                            }
                        },
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    // Diff Sheet
    if (showDiffSheet && current != null) {
        ThetaBottomSheet(onDismissRequest = { showDiffSheet = false }, skipPartiallyExpanded = true) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    ThetaText("本回合改动 Diff", role = ThetaTextRole.TITLE_MEDIUM, color = tokens.onSurface, fontWeight = FontWeight.SemiBold)
                    ThetaTonalButton(onClick = {
                        copyToClipboard(ctx, current.diffText, "Diff")
                        actionFeedback = "已复制 Diff"
                    }) {
                        ThetaText("复制", role = ThetaTextRole.LABEL_MEDIUM)
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(tokens.surfaceContainer)
                        .verticalScroll(rememberScrollState()),
                ) {
                    UnifiedDiffView(diffText = current.diffText)
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    // More Actions Sheet
    if (showMoreSheet) {
        ThetaBottomSheet(onDismissRequest = { showMoreSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                ThetaText(
                    text = "会话操作",
                    color = tokens.onSurface,
                    role = ThetaTextRole.TITLE_MEDIUM,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
                if (current?.availableModels?.isNotEmpty() == true) {
                    ThetaLinkRow(
                        title = "切换模型与推理强度",
                        summary = current.activeModelId.ifBlank { "默认模型" },
                        onClick = {
                            showMoreSheet = false
                            showModelSheet = true
                        },
                    )
                    ThetaDivider()
                }
                if (current?.diffText?.isNotBlank() == true) {
                    ThetaLinkRow(
                        title = "查看本回合 Diff",
                        summary = "以红绿高亮查看代码变更",
                        onClick = {
                            showMoreSheet = false
                            showDiffSheet = true
                        },
                    )
                    ThetaDivider()
                }
                ThetaLinkRow(
                    title = "全部会话",
                    summary = "搜索与筛选 Codex / Antigravity 历史会话",
                    onClick = {
                        showMoreSheet = false
                        if (onOpenBrowser != null) onOpenBrowser()
                        else overlay = SessionOverlay.BROWSER
                    },
                )
                ThetaDivider()
                ThetaLinkRow(
                    title = "刷新同步",
                    summary = "重新拉取最新消息与状态",
                    onClick = {
                        showMoreSheet = false
                        scope.launch {
                            controller.openSession(activeKey)
                            actionFeedback = "已同步"
                        }
                    },
                )
                ThetaDivider()
                ThetaLinkRow(
                    title = "桌面实时视图",
                    summary = "通过官方 Remote Control 接管桌面端窗口",
                    onClick = {
                        showMoreSheet = false
                        overlay = SessionOverlay.DESKTOP
                    },
                )
                ThetaDivider()
                ThetaLinkRow(
                    title = "新建电脑会话",
                    summary = "选择 Windows 项目目录启动新任务",
                    onClick = {
                        showMoreSheet = false
                        overlay = SessionOverlay.NEW_SESSION
                    },
                )
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

private fun timelineTopGap(prev: RemoteItemKind?, current: RemoteItemKind): Dp = when {
    prev == null -> 0.dp
    current == RemoteItemKind.USER && prev != RemoteItemKind.USER -> 20.dp
    prev == RemoteItemKind.USER && current == RemoteItemKind.ASSISTANT -> 12.dp
    prev.isProcess() && current.isProcess() -> 6.dp
    else -> 10.dp
}

private fun RemoteItemKind.isProcess(): Boolean =
    this != RemoteItemKind.USER && this != RemoteItemKind.ASSISTANT

private fun shortenModelName(id: String): String =
    id.removePrefix("models/").take(26)

@Composable
private fun SessionTopBar(
    title: String,
    engineLabel: String,
    modelLabel: String?,
    folderName: String?,
    hasModels: Boolean,
    current: RemoteSessionDetailState?,
    onBack: () -> Unit,
    onModelClick: () -> Unit,
    onMoreClick: () -> Unit,
) {
    val tokens = ThetaUi.tokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.canvas)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .semantics { contentDescription = "返回" }
                .clickable(role = Role.Button, onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            BackChevronIcon(tint = tokens.onSurface, size = 20.dp)
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(10.dp))
                .clickable(enabled = hasModels, onClick = onModelClick)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            ThetaText(
                text = title,
                role = ThetaTextRole.TITLE_SMALL,
                color = tokens.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val meta = buildList {
                    add(engineLabel)
                    if (!modelLabel.isNullOrBlank()) add(modelLabel)
                    if (!folderName.isNullOrBlank()) add(folderName)
                }.joinToString(" · ")
                ThetaText(
                    text = meta,
                    role = ThetaTextRole.LABEL_SMALL,
                    color = tokens.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (hasModels) {
                    ChevronDownIcon(tint = tokens.onSurfaceVariant, size = 11.dp)
                }
            }
        }

        // Compact status badge only for non-idle states
        when {
            current?.pendingApprovals?.isNotEmpty() == true -> {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(tokens.errorContainer)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    ThetaText("待审批", role = ThetaTextRole.LABEL_SMALL, color = tokens.onErrorContainer, fontWeight = FontWeight.Medium)
                }
            }
            current?.desktopReadOnly == true -> {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(tokens.surfaceContainerHigh)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    ThetaText("只读", role = ThetaTextRole.LABEL_SMALL, color = tokens.onSurfaceVariant)
                }
            }
            current?.isRunning == true -> {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(tokens.primaryContainer.copy(alpha = 0.72f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(tokens.primary))
                    ThetaText("运行中", role = ThetaTextRole.LABEL_SMALL, color = tokens.onPrimaryContainer, fontWeight = FontWeight.Medium)
                }
            }
        }

        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .semantics { contentDescription = "更多操作" }
                .clickable(role = Role.Button, onClick = onMoreClick),
            contentAlignment = Alignment.Center,
        ) {
            MoreDotsIcon(tint = tokens.onSurface, size = 20.dp)
        }
    }
}

@Composable
private fun UserMessageBubble(item: RemoteMessageItem) {
    val tokens = ThetaUi.tokens
    val containerColor = if (tokens.isHyper) tokens.surfaceContainerHigh else tokens.userBubbleContainer
    val textColor = if (tokens.isHyper) tokens.onSurface else tokens.onUserBubble
    val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 310.dp)
                .clip(shape)
                .background(containerColor)
                .padding(horizontal = 15.dp, vertical = 10.dp),
        ) {
            SelectionContainer {
                BasicText(
                    text = item.text,
                    style = TextStyle(
                        color = textColor,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                )
            }
        }
    }
}

@Composable
private fun AssistantMessageBlock(
    item: RemoteMessageItem,
    onCopyCode: (String) -> Unit,
) {
    if (item.text.isBlank()) return
    RemoteMarkdownText(
        text = item.text,
        modifier = Modifier.fillMaxWidth(),
        onCopyCode = onCopyCode,
    )
}

@Composable
private fun StatusNoticeLine(text: String) {
    val tokens = ThetaUi.tokens
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        ThetaText(
            text = text,
            role = ThetaTextRole.LABEL_SMALL,
            color = tokens.onSurfaceVariant,
        )
    }
}

@Composable
private fun ProcessSummary(label: String, failed: Boolean, running: Boolean, expanded: Boolean, toggle: () -> Unit) {
    val tokens = ThetaUi.tokens
    val color = if (failed) tokens.error else tokens.onSurfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = if (expanded) "收起步骤" else "展开步骤", onClick = toggle)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (running) ThetaCircularProgress(size = 13.dp, strokeWidth = 1.6.dp)
        else ToolIcon(tint = color, size = 14.dp)
        ThetaText(label, modifier = Modifier.weight(1f, fill = false), role = ThetaTextRole.LABEL_MEDIUM,
            color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        ChevronRightIcon(tint = color, size = 13.dp, rotationDegrees = if (expanded) 90f else 0f)
    }
}

@Composable
private fun ProcessStepPill(
    item: RemoteMessageItem,
    onCopy: (String) -> Unit,
) {
    val tokens = ThetaUi.tokens
    var expanded by remember(item.id) { mutableStateOf(false) }
    val state = item.toolState()
    val failed = state == RemoteToolState.FAILED
    val running = state == RemoteToolState.RUNNING
    val containerColor = if (expanded) tokens.surfaceContainer else Color.Transparent
    val contentColor = if (failed) tokens.error else tokens.onSurfaceVariant
    val shape = RoundedCornerShape(14.dp)
    val duration = if (expanded) (if (tokens.isHyper) 220 else 200) else 160
    val arrowRot by animateFloatAsState(
        if (expanded) 90f else 0f,
        animationSpec = tween(duration),
        label = "pill_chevron",
    )

    val hasExpandable = item.text.isNotBlank() || item.detail.isNotBlank()
    val label = when (item.kind) {
        RemoteItemKind.REASONING -> item.title.ifBlank { "思考过程" }
        RemoteItemKind.COMMAND -> item.title.ifBlank { "命令执行" }
        RemoteItemKind.TOOL -> item.title.ifBlank { "工具调用" }
        RemoteItemKind.FILE_CHANGE -> item.title.ifBlank { "文件变更" }
        RemoteItemKind.PLAN -> item.title.ifBlank { "执行计划" }
        else -> item.title
    }
    val statusChip = when {
        item.exitCode != null && item.exitCode != 0 -> "exit ${item.exitCode}"
        failed -> "失败"
        running -> "进行中"
        item.kind == RemoteItemKind.COMMAND && item.exitCode == 0 -> "完成"
        item.kind != RemoteItemKind.REASONING && item.toolState() == RemoteToolState.UNKNOWN -> "状态未知"
        else -> ""
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(containerColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(enabled = hasExpandable, role = Role.Button) { expanded = !expanded }
                .padding(horizontal = if (expanded) 12.dp else 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                running -> ThetaCircularProgress(size = 13.dp, strokeWidth = 1.6.dp)
                item.kind == RemoteItemKind.REASONING -> SparkleIcon(tint = contentColor, size = 14.dp)
                item.kind == RemoteItemKind.COMMAND -> TerminalIcon(tint = contentColor, size = 14.dp)
                item.kind == RemoteItemKind.FILE_CHANGE -> DiffIcon(tint = contentColor, size = 14.dp)
                else -> ToolIcon(tint = contentColor, size = 14.dp)
            }
            ThetaText(
                text = label,
                modifier = Modifier.weight(1f),
                role = ThetaTextRole.LABEL_MEDIUM,
                color = if (failed) contentColor else tokens.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (statusChip.isNotBlank()) {
                ThetaText(
                    text = statusChip,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    role = ThetaTextRole.LABEL_SMALL,
                    color = if (failed) tokens.error else tokens.onSurfaceVariant,
                )
            }
            if (hasExpandable) {
                ChevronRightIcon(tint = contentColor, size = 13.dp, rotationDegrees = arrowRot)
            }
        }

        AnimatedVisibility(
            visible = expanded && hasExpandable,
            enter = expandVertically(tween(duration)) + fadeIn(tween(160)),
            exit = shrinkVertically(tween(duration)) + fadeOut(tween(120)),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(tokens.outlineVariant.copy(alpha = 0.25f)),
                )
                when (item.kind) {
                    RemoteItemKind.FILE_CHANGE -> {
                        if (item.text.isNotBlank()) {
                            Box(modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                                UnifiedDiffView(diffText = item.text)
                            }
                        }
                    }
                    RemoteItemKind.REASONING, RemoteItemKind.PLAN -> {
                        RemoteMarkdownText(
                            text = item.text,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                            textColor = tokens.onSurfaceVariant,
                        )
                    }
                    else -> {
                        // For paired desktop calls the output lives in detail. Keep it scrollable
                        // and copyable on hosts using this fallback instead of native chat.
                        val paired = item.rolloutCallKey != null && item.detail.isNotBlank()
                        val description = if (paired) item.text else item.detail
                        val output = if (paired) item.detail else item.text
                        if (description.isNotBlank()) {
                            ThetaText(
                                text = description,
                                modifier = Modifier.padding(horizontal = 12.dp),
                                role = ThetaTextRole.LABEL_SMALL,
                                color = tokens.onSurfaceVariant,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (output.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp)
                                    .heightIn(max = 240.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(tokens.surfaceContainerHigh.copy(alpha = 0.65f))
                                    .verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState())
                                    .padding(10.dp),
                            ) {
                                SelectionContainer {
                                    BasicText(
                                        text = output,
                                        style = TextStyle(
                                            color = tokens.onSurface,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            lineHeight = 17.5.sp,
                                        ),
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(enabled = expanded) { onCopy(output) }
                                        .heightIn(min = 48.dp)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    CopyIcon(tint = tokens.onSurfaceVariant, size = 12.dp)
                                    ThetaText("复制输出", role = ThetaTextRole.LABEL_SMALL, color = tokens.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PendingApprovalCard(
    approval: PendingApproval,
    onRespond: (optionId: String, answers: Map<String, String>) -> Unit,
) {
    val tokens = ThetaUi.tokens
    val answers = remember(approval.instance) { mutableStateMapOf<String, String>() }
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tokens.cardContainer)
            .border(1.dp, tokens.primary.copy(alpha = 0.5f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FlowRow(
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ThetaStatusBadge(label = "需要确认", positive = false)
            ThetaText(
                approval.title,
                role = ThetaTextRole.TITLE_SMALL,
                fontWeight = FontWeight.SemiBold,
                color = tokens.onSurface,
            )
        }
        if (approval.detail.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(tokens.surfaceContainer)
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
            ) {
                SelectionContainer {
                    BasicText(
                        text = approval.detail,
                        style = TextStyle(
                            color = tokens.onSurface,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                        ),
                    )
                }
            }
        }
        if (approval.kind == ApprovalKind.CODEX_USER_INPUT) {
            approval.questions.forEach { q ->
                ThetaText(q.question.ifBlank { q.header }, role = ThetaTextRole.LABEL_MEDIUM, color = tokens.onSurface)
                if (q.options.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        q.options.take(6).forEach { opt ->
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
            ThetaPrimaryButton(onClick = { onRespond("", answers.toMap()) }) {
                ThetaText("提交回答")
            }
        } else {
            PluginActions {
                approval.options.forEach { opt ->
                    if (opt.id == "accept" || opt.kind.startsWith("allow")) {
                        ThetaPrimaryButton(
                            onClick = { onRespond(opt.id, emptyMap()) },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) {
                            ThetaText(opt.label, role = ThetaTextRole.LABEL_MEDIUM)
                        }
                    } else {
                        ThetaSecondaryButton(
                            onClick = { onRespond(opt.id, emptyMap()) },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) {
                            ThetaText(opt.label, role = ThetaTextRole.LABEL_MEDIUM)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionEmptyWelcome(
    engineName: String,
    folderName: String,
    readOnly: Boolean,
    onQuickPrompt: (String) -> Unit,
) {
    val tokens = ThetaUi.tokens
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(tokens.surfaceContainer)
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            ThetaText(engineName, role = ThetaTextRole.LABEL_MEDIUM, color = tokens.primary, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(12.dp))
        ThetaText(
            text = if (readOnly) "只读实时追踪中" else "准备就绪",
            color = tokens.onSurface,
            role = ThetaTextRole.TITLE_LARGE,
            fontWeight = FontWeight.SemiBold,
        )
        if (folderName.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            ThetaText(
                text = folderName,
                role = ThetaTextRole.BODY_SMALL,
                color = tokens.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!readOnly) {
            Spacer(Modifier.height(18.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("总结当前项目结构", "检查 git 状态与改动", "运行测试并汇报结果").forEach { prompt ->
                    ThetaFilterChip(
                        selected = false,
                        onClick = { onQuickPrompt(prompt) },
                        label = prompt,
                    )
                }
            }
        }
    }
}

@Composable
private fun FloatingComposerDock(
    draft: String,
    onDraftChange: (String) -> Unit,
    isCodex: Boolean,
    isRunning: Boolean,
    sending: Boolean,
    readOnly: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val tokens = ThetaUi.tokens
    val canSend = draft.isNotBlank() && !sending && !readOnly
    val isSteer = isRunning && isCodex && draft.isNotBlank()
    val placeholderText = when {
        readOnly -> "桌面端占用写锁，跑完后自动解锁"
        isRunning && isCodex -> "运行中插话纠偏…"
        else -> "输入指令…"
    }
    val shape = RoundedCornerShape(24.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(tokens.composerContainer)
                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (draft.isEmpty()) {
                    BasicText(
                        text = placeholderText,
                        style = TextStyle(
                            color = tokens.onSurfaceVariant,
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !readOnly,
                    minLines = 1,
                    maxLines = 5,
                    cursorBrush = SolidColor(tokens.primary),
                    textStyle = TextStyle(
                        color = if (readOnly) tokens.disabledContent else tokens.onSurface,
                        fontSize = 15.sp,
                        lineHeight = 21.sp,
                    ),
                )
            }

            if (isRunning) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(tokens.errorContainer)
                        .semantics { contentDescription = "停止生成" }
                        .clickable(role = Role.Button, onClick = onStop),
                    contentAlignment = Alignment.Center,
                ) {
                    StopSquareIcon(tint = tokens.error, size = 14.dp)
                }
            }

            if (sending) {
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    ThetaCircularProgress(size = 18.dp, strokeWidth = 2.dp)
                }
            } else if (isSteer) {
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .background(if (canSend) tokens.primary else tokens.surfaceContainerHigh)
                        .clickable(enabled = canSend, onClick = onSend)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    ThetaText(
                        text = "插话",
                        role = ThetaTextRole.LABEL_MEDIUM,
                        color = if (canSend) tokens.onPrimary else tokens.disabledContent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(if (canSend) tokens.primary else tokens.surfaceContainerHigh)
                        .semantics { contentDescription = "发送" }
                        .clickable(role = Role.Button, enabled = canSend, onClick = onSend),
                    contentAlignment = Alignment.Center,
                ) {
                    SendArrowIcon(
                        tint = if (canSend) tokens.onPrimary else tokens.disabledContent,
                        size = 18.dp,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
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

    val native = LocalPcHost.current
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

        if (hosts.size > 1) {
            ThetaSectionTitle("目标主机")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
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
        }

        ThetaSectionTitle("Agent 引擎")
        ThetaSegmentedTabs(
            labels = listOf("Codex", "Antigravity / ACP"),
            selectedIndex = engineIdx,
            onSelect = { engineIdx = it },
        )
        if (engineIdx == 1) {
            val profiles = host?.acpProfileIds ?: listOf("agy")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        onSuccess = {
                            if (native == null) createdKey = it else {
                                controller.markCreated(it)
                                native.select(it.encode())
                            }
                        },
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
    var tabIdx by remember(isAntigravity) { mutableStateOf(if (isAntigravity) 0 else 1) }
    val showingAgy = tabIdx == 0
    val url = if (showingAgy) {
        host?.desktopAgyUrl ?: DEFAULT_DESKTOP_AGY_URL
    } else {
        host?.desktopCodexUrl ?: DEFAULT_DESKTOP_CODEX_URL
    }
    val title = if (showingAgy) "Antigravity 桌面实时视图" else "Codex 桌面实时视图"
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }

    ThetaSettingsPage(
        title = "桌面端实时视图",
        onBack = onBack,
    ) {
        ThetaSegmentedTabs(
            labels = listOf("Antigravity 桌面端", "Codex 桌面端"),
            selectedIndex = tabIdx,
            onSelect = {
                tabIdx = it
                status = null
            },
        )
        ThetaCard(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ThetaText(
                    text = if (showingAgy) {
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
