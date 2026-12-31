package io.github.bytejuno.theta.plugin.pcagents

import androidx.compose.runtime.Composable
import io.github.bytejuno.theta.plugin.pcagents.ui.DesktopRemoteLaunchScreen
import io.github.bytejuno.theta.plugin.pcagents.ui.NewPcSessionScreen
import io.github.bytejuno.theta.plugin.pcagents.ui.PcAgentSessionScreen
import io.github.bytejuno.theta.plugin.pcagents.ui.PcSessionsBrowserScreen
import io.github.bytejuno.theta.plugin.pcagents.ui.formatRelativeTime
import io.github.bytejuno.thetacore.sdk.ExternalSessionGroup
import io.github.bytejuno.thetacore.sdk.ExternalSessionItem
import io.github.bytejuno.thetacore.sdk.PluginContext

open class PcAgentsSessionGroup(
    private val ctx: PluginContext,
    private val controller: PcAgentsController,
) : ExternalSessionGroup {
    override val id: String = "pc_agents_sessions"
    override val groupTitle: String = "PC Agents"

    override suspend fun loadSessions(): List<ExternalSessionItem> {
        val settings = controller.settings.value
        val hasEnabledHosts = settings.hosts.any { it.enabled }
        val remote = if (hasEnabledHosts) {
            runCatching { controller.refreshAllHosts() }.getOrElse { controller.sessions.value }
        } else {
            emptyList()
        }
        val multiHost = settings.hosts.count { it.enabled } > 1
        val shown = selectSidebarSessions(remote, settings)
        val items = mutableListOf<ExternalSessionItem>()

        for (s in shown) {
            val engineLabel = when (s.key.engine) {
                AgentEngineKind.CODEX -> "Codex"
                AgentEngineKind.ACP -> if (s.key.profileId == "agy") "AGY" else s.key.profileId.uppercase()
            }
            val folder = s.cwd.substringAfterLast('\\').substringAfterLast('/').ifBlank { s.cwd }
            val relTime = formatRelativeTime(s.updatedAtMs)
            val sub = buildList {
                if (multiHost && s.hostName.isNotBlank()) add(s.hostName)
                if (folder.isNotBlank()) add(folder)
                if (relTime.isNotBlank()) add(relTime)
            }.joinToString(" · ")
            items += ExternalSessionItem(
                id = s.key.encode(),
                title = s.title,
                subtitle = sub,
                badge = when {
                    s.pendingApprovalCount > 0 -> "待审批"
                    s.active -> "$engineLabel · 运行中"
                    else -> engineLabel
                },
                attention = s.pendingApprovalCount > 0,
                active = s.active,
            )
        }

        items += ExternalSessionItem(
            id = ENTRY_BROWSE_ALL,
            title = "全部会话",
            subtitle = "搜索、筛选历史会话与桌面视图",
            badge = if (remote.isNotEmpty()) "${remote.size} 条" else "浏览",
        )
        items += ExternalSessionItem(
            id = ENTRY_NEW_SESSION,
            title = "+ 新建电脑会话",
            subtitle = "Codex / Antigravity",
            badge = "新建",
        )
        return items
    }

    @Composable
    override fun SessionDetail(sessionId: String, onBack: () -> Unit) {
        when (sessionId) {
            ENTRY_BROWSE_ALL -> PcSessionsBrowserScreen(ctx = ctx, controller = controller, onBack = onBack)
            ENTRY_NEW_SESSION -> NewPcSessionScreen(ctx = ctx, controller = controller, onBack = onBack)
            ENTRY_DESKTOP_AGY -> DesktopRemoteLaunchScreen(
                ctx = ctx,
                controller = controller,
                isAntigravity = true,
                onBack = onBack,
            )
            ENTRY_DESKTOP_CODEX -> DesktopRemoteLaunchScreen(
                ctx = ctx,
                controller = controller,
                isAntigravity = false,
                onBack = onBack,
            )
            else -> {
                val decoded = RemoteSessionKey.decode(sessionId)
                if (decoded == null) {
                    PcSessionsBrowserScreen(ctx = ctx, controller = controller, onBack = onBack)
                } else {
                    PcAgentSessionScreen(
                        ctx = ctx,
                        controller = controller,
                        initialKey = decoded,
                        onBack = onBack,
                    )
                }
            }
        }
    }

    companion object {
        const val ENTRY_BROWSE_ALL = "__browse__"
        const val ENTRY_NEW_SESSION = "__new__"
        const val ENTRY_DESKTOP_AGY = "__desktop_agy__"
        const val ENTRY_DESKTOP_CODEX = "__desktop_codex__"

        fun selectSidebarSessions(
            all: List<RemoteSessionSummary>,
            settings: PcAgentsSettings,
        ): List<RemoteSessionSummary> {
            val projectFilter = settings.sidebarProjectFilter.trim()
            val urgent = all.filter { it.pendingApprovalCount > 0 || it.active }
                .sortedWith(
                    compareByDescending<RemoteSessionSummary> { it.pendingApprovalCount > 0 }
                        .thenByDescending { it.active }
                        .thenByDescending { it.updatedAtMs },
                )
            val urgentKeys = urgent.mapTo(mutableSetOf()) { it.key }
            val idle = all.filterNot { it.key in urgentKeys }
                .filter { projectFilter.isEmpty() || it.cwd.contains(projectFilter, ignoreCase = true) }
                .sortedByDescending { it.updatedAtMs }
                .take(settings.sidebarSessionLimit.coerceIn(0, 20))
            return urgent + idle
        }
    }
}
