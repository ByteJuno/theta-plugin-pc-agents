package io.github.bytejuno.theta.plugin.pcagents.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.theta.plugin.pcagents.AgentEngineKind
import io.github.bytejuno.theta.plugin.pcagents.PcAgentsController
import io.github.bytejuno.theta.plugin.pcagents.RemoteSessionKey
import io.github.bytejuno.theta.plugin.pcagents.RemoteSessionSummary
import io.github.bytejuno.thetacore.sdk.PluginContext
import io.github.bytejuno.thetacore.sdk.ui.ThetaCard
import io.github.bytejuno.thetacore.sdk.ui.ThetaCircularProgress
import io.github.bytejuno.thetacore.sdk.ui.ThetaDivider
import io.github.bytejuno.thetacore.sdk.ui.ThetaEmptyStateCard
import io.github.bytejuno.thetacore.sdk.ui.ThetaFilterChip
import io.github.bytejuno.thetacore.sdk.ui.ThetaText
import io.github.bytejuno.thetacore.sdk.ui.ThetaTextRole
import io.github.bytejuno.thetacore.sdk.ui.ThetaUi
import java.util.Calendar
import kotlinx.coroutines.launch

private sealed interface BrowserRoute {
    data object List : BrowserRoute
    data class Session(val key: RemoteSessionKey) : BrowserRoute
    data object NewSession : BrowserRoute
    data object Desktop : BrowserRoute
}

private enum class SessionFilterTab(val label: String) {
    ALL("全部"),
    ACTIVE("运行中"),
    CODEX("Codex"),
    ANTIGRAVITY("Antigravity"),
}

private data class SessionTimeSection(
    val title: String,
    val items: List<RemoteSessionSummary>,
)

@Composable
fun PcSessionsBrowserScreen(
    ctx: PluginContext,
    controller: PcAgentsController,
    onBack: () -> Unit,
) {
    val native = io.github.bytejuno.theta.plugin.pcagents.LocalPcHost.current
    var route by remember { mutableStateOf<BrowserRoute>(BrowserRoute.List) }
    val sessions by controller.sessions.collectAsState()
    val settings by controller.settings.collectAsState()
    val loading by controller.loadingSessions.collectAsState()
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var filterTab by remember { mutableStateOf(SessionFilterTab.ALL) }

    val page = Modifier.pluginMotion(route)
    if (route != BrowserRoute.List) {
        Box(page) {
            when (val current = route) {
                is BrowserRoute.Session -> {
                    PcAgentSessionScreen(
                        ctx = ctx,
                        controller = controller,
                        initialKey = current.key,
                        onBack = { route = BrowserRoute.List },
                        onOpenBrowser = { route = BrowserRoute.List },
                    )
                }
                BrowserRoute.NewSession -> {
                    NewPcSessionScreen(
                        ctx = ctx,
                        controller = controller,
                        onBack = { route = BrowserRoute.List },
                    )
                }
                BrowserRoute.Desktop -> {
                    DesktopRemoteLaunchScreen(
                        ctx = ctx,
                        controller = controller,
                        isAntigravity = true,
                        onBack = { route = BrowserRoute.List },
                    )
                }
                BrowserRoute.List -> Unit
            }
        }
        return
    }

    val multiHost = settings.hosts.count { it.enabled } > 1
    val q = query.trim()
    val filtered = remember(sessions, q, filterTab) {
        sessions.filter { s ->
            val tabOk = when (filterTab) {
                SessionFilterTab.ALL -> true
                SessionFilterTab.ACTIVE -> s.active || s.pendingApprovalCount > 0
                SessionFilterTab.CODEX -> s.key.engine == AgentEngineKind.CODEX
                SessionFilterTab.ANTIGRAVITY -> s.key.engine == AgentEngineKind.ACP
            }
            val queryOk = q.isEmpty() ||
                s.title.contains(q, ignoreCase = true) ||
                s.cwd.contains(q, ignoreCase = true) ||
                s.hostName.contains(q, ignoreCase = true)
            tabOk && queryOk
        }
    }
    val sections = remember(filtered) { groupSessionsByTime(filtered) }
    val tokens = ThetaUi.tokens

    Column(
        modifier = page.fillMaxSize().background(tokens.canvas),
    ) {
        // Minimalist top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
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
            Column(modifier = Modifier.weight(1f)) {
                ThetaText(
                    text = "全部会话",
                    color = tokens.onSurface,
                    role = ThetaTextRole.TITLE_MEDIUM,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                ThetaText(
                    text = if (settings.hideSubagentThreads) "仅主会话 · ${filtered.size} 条" else "${filtered.size} 条",
                    role = ThetaTextRole.LABEL_SMALL,
                    color = tokens.onSurfaceVariant,
                )
            }
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .semantics { contentDescription = "刷新会话" }
                    .clickable(role = Role.Button, enabled = !loading) { scope.launch { controller.refreshAllHosts() } },
                contentAlignment = Alignment.Center,
            ) {
                if (loading) ThetaCircularProgress(size = 16.dp, strokeWidth = 1.8.dp)
                else RefreshIcon(tint = tokens.onSurface, size = 18.dp)
            }
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(tokens.primary)
                    .clickable(role = Role.Button) { route = BrowserRoute.NewSession }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PlusIcon(tint = tokens.onPrimary, size = 14.dp)
                ThetaText("新建", role = ThetaTextRole.LABEL_MEDIUM, color = tokens.onPrimary, fontWeight = FontWeight.SemiBold)
            }
        }

        // Search bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            val shape = RoundedCornerShape(20.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(tokens.surfaceContainer)
                    .heightIn(min = 48.dp)
                    .padding(start = 14.dp, end = if (query.isEmpty()) 14.dp else 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SearchIcon(tint = tokens.onSurfaceVariant, size = 16.dp)
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        BasicText(
                            text = "搜索标题、项目目录或主机…",
                            style = TextStyle(color = tokens.onSurfaceVariant, fontSize = 14.sp),
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        cursorBrush = SolidColor(tokens.primary),
                        textStyle = TextStyle(color = tokens.onSurface, fontSize = 14.sp),
                    )
                }
                if (query.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .semantics { contentDescription = "清空搜索" }
                            .clickable(role = Role.Button) { query = "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        CloseIcon(tint = tokens.onSurfaceVariant, size = 13.dp)
                    }
                }
            }
        }

        // Filter chips + desktop remote shortcut
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SessionFilterTab.entries.forEach { tab ->
                ThetaFilterChip(
                    selected = filterTab == tab,
                    onClick = { filterTab = tab },
                    label = tab.label,
                )
            }
            ThetaFilterChip(
                selected = false,
                onClick = { route = BrowserRoute.Desktop },
                label = "桌面视图",
            )
        }

        val results = Modifier.weight(1f).fillMaxWidth().pluginMotion(filterTab)
        if (sections.isEmpty()) {
            Box(
                modifier = results.padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                ThetaEmptyStateCard(
                    title = if (q.isNotBlank() || filterTab != SessionFilterTab.ALL) "没有匹配的会话" else "暂无远程会话",
                    message = if (settings.hosts.none { it.enabled }) {
                        "请先在 设置 → PC Agents 添加并启用 Windows 主机。"
                    } else {
                        "可以点击右上角「新建」发起任务，或刷新同步最新会话。"
                    },
                    actionLabel = if (settings.hosts.any { it.enabled }) "刷新" else null,
                    onAction = if (settings.hosts.any { it.enabled }) {
                        { scope.launch { controller.refreshAllHosts() } }
                    } else null,
                )
            }
        } else {
            LazyColumn(
                modifier = results,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                sections.forEach { section ->
                    item(key = "header-${section.title}") {
                        ThetaText(
                            text = section.title,
                            role = ThetaTextRole.LABEL_MEDIUM,
                            color = tokens.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 6.dp, top = 4.dp),
                        )
                    }
                    item(key = "card-${section.title}") {
                        ThetaCard(Modifier.fillMaxWidth()) {
                            section.items.forEachIndexed { idx, s ->
                                if (idx > 0) ThetaDivider()
                                BrowserSessionRow(
                                    summary = s,
                                    showHost = multiHost,
                                    onClick = { if (native != null) native.select(s.key.encode()) else route = BrowserRoute.Session(s.key) },
                                )
                            }
                        }
                    }
                }
                item(key = "__browser_bottom__") { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
}

@Composable
private fun BrowserSessionRow(
    summary: RemoteSessionSummary,
    showHost: Boolean,
    onClick: () -> Unit,
) {
    val tokens = ThetaUi.tokens
    val engineLabel = when (summary.key.engine) {
        AgentEngineKind.CODEX -> "Codex"
        AgentEngineKind.ACP -> if (summary.key.profileId == "agy") "AGY" else summary.key.profileId.uppercase()
    }
    val folder = summary.cwd.substringAfterLast('\\').substringAfterLast('/').ifBlank { summary.cwd }
    val relTime = formatRelativeTime(summary.updatedAtMs)
    val meta = buildList {
        if (showHost && summary.hostName.isNotBlank()) add(summary.hostName)
        if (folder.isNotBlank()) add(folder)
        if (relTime.isNotBlank()) add(relTime)
    }.joinToString(" · ")

    val badgeBg = when {
        summary.pendingApprovalCount > 0 -> tokens.errorContainer
        summary.active -> tokens.primaryContainer
        else -> tokens.surfaceContainerHigh
    }
    val badgeFg = when {
        summary.pendingApprovalCount > 0 -> tokens.onErrorContainer
        summary.active -> tokens.onPrimaryContainer
        else -> tokens.onSurfaceVariant
    }
    val badgeText = when {
        summary.pendingApprovalCount > 0 -> "待审批"
        summary.active -> "$engineLabel · 运行中"
        else -> engineLabel
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            ThetaText(
                text = summary.title,
                color = tokens.onSurface,
                role = ThetaTextRole.BODY_MEDIUM,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(badgeBg)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    ThetaText(
                        text = badgeText,
                        role = ThetaTextRole.LABEL_SMALL,
                        color = badgeFg,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (meta.isNotBlank()) {
                    ThetaText(
                        text = meta,
                        role = ThetaTextRole.LABEL_SMALL,
                        color = tokens.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        ChevronRightIcon(tint = tokens.onSurfaceVariant, size = 13.dp)
    }
}

private fun groupSessionsByTime(
    sessions: List<RemoteSessionSummary>,
    nowMs: Long = System.currentTimeMillis(),
): List<SessionTimeSection> {
    if (sessions.isEmpty()) return emptyList()
    val urgent = mutableListOf<RemoteSessionSummary>()
    val today = mutableListOf<RemoteSessionSummary>()
    val week = mutableListOf<RemoteSessionSummary>()
    val earlier = mutableListOf<RemoteSessionSummary>()

    val startOfToday = Calendar.getInstance().apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val weekAgo = nowMs - 7L * 24L * 3600L * 1000L

    for (s in sessions) {
        when {
            s.pendingApprovalCount > 0 || s.active -> urgent += s
            s.updatedAtMs >= startOfToday -> today += s
            s.updatedAtMs >= weekAgo -> week += s
            else -> earlier += s
        }
    }
    return buildList {
        if (urgent.isNotEmpty()) add(SessionTimeSection("待处理与运行中", urgent))
        if (today.isNotEmpty()) add(SessionTimeSection("今天", today))
        if (week.isNotEmpty()) add(SessionTimeSection("近 7 天", week))
        if (earlier.isNotEmpty()) add(SessionTimeSection("更早", earlier))
    }
}
