package io.github.bytejuno.theta.plugin.pcagents

import androidx.compose.runtime.Composable
import io.github.bytejuno.theta.plugin.pcagents.ui.DesktopRemoteLaunchScreen
import io.github.bytejuno.theta.plugin.pcagents.ui.NewPcSessionScreen
import io.github.bytejuno.theta.plugin.pcagents.ui.PcAgentSessionScreen
import io.github.bytejuno.thetacore.sdk.ExternalSessionGroup
import io.github.bytejuno.thetacore.sdk.ExternalSessionItem
import io.github.bytejuno.thetacore.sdk.PluginContext

class PcAgentsSessionGroup(
    private val ctx: PluginContext,
    private val controller: PcAgentsController,
) : ExternalSessionGroup {
    override val id: String = "pc_agents_sessions"
    override val groupTitle: String = "PC Agents"

    override suspend fun loadSessions(): List<ExternalSessionItem> {
        val settings = controller.settings.value
        val items = mutableListOf<ExternalSessionItem>()

        items += ExternalSessionItem(
            id = ENTRY_NEW_SESSION,
            title = "+ 新建电脑会话",
            subtitle = "Codex / Antigravity · 选择 Windows 项目目录",
            badge = "新建",
        )
        items += ExternalSessionItem(
            id = ENTRY_DESKTOP_AGY,
            title = "Antigravity 桌面实时视图",
            subtitle = "通过官方 Remote Control 同步桌面端活会话",
            badge = "官方远程",
        )
        items += ExternalSessionItem(
            id = ENTRY_DESKTOP_CODEX,
            title = "Codex 桌面实时视图",
            subtitle = "处理 Codex 桌面端运行中审批与实时输出",
            badge = "官方远程",
        )

        if (settings.hosts.none { it.enabled }) {
            return items
        }

        val remote = runCatching { controller.refreshAllHosts() }.getOrElse { controller.sessions.value }
        for (s in remote.take(30)) {
            val engineLabel = when (s.key.engine) {
                AgentEngineKind.CODEX -> "Codex"
                AgentEngineKind.ACP -> if (s.key.profileId == "agy") "AGY" else s.key.profileId.uppercase()
            }
            val sub = buildString {
                append(s.hostName)
                if (s.cwd.isNotBlank()) {
                    append(" · ")
                    append(s.cwd.substringAfterLast('\\').substringAfterLast('/').ifBlank { s.cwd })
                }
            }
            items += ExternalSessionItem(
                id = s.key.encode(),
                title = s.title,
                subtitle = sub,
                badge = if (s.pendingApprovalCount > 0) "待审批" else "$engineLabel · ${s.statusText}",
                attention = s.pendingApprovalCount > 0,
                active = s.active,
            )
        }
        return items
    }

    @Composable
    override fun SessionDetail(sessionId: String, onBack: () -> Unit) {
        when (sessionId) {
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
                    NewPcSessionScreen(ctx = ctx, controller = controller, onBack = onBack)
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
        const val ENTRY_NEW_SESSION = "__new__"
        const val ENTRY_DESKTOP_AGY = "__desktop_agy__"
        const val ENTRY_DESKTOP_CODEX = "__desktop_codex__"
    }
}
