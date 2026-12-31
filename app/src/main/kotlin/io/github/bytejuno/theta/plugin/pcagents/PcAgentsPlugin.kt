package io.github.bytejuno.theta.plugin.pcagents

import androidx.compose.runtime.Composable
import io.github.bytejuno.theta.plugin.pcagents.ui.PcAgentsSettingsScreen
import io.github.bytejuno.thetacore.sdk.PluginContext
import io.github.bytejuno.thetacore.sdk.SettingsPage
import io.github.bytejuno.thetacore.sdk.ThetaPlugin

/**
 * Theta API Level 2 plugin connecting Android Theta over Tailscale to Windows
 * Codex (`codex app-server` v2) and Antigravity (`agy acp` / configurable ACP profiles),
 * with lock-safe Codex Desktop rollout tailing and one-tap BrowserBridge access to
 * official Desktop Remote Control dashboards.
 */
class PcAgentsPlugin : ThetaPlugin {
    private var controller: PcAgentsController? = null

    override suspend fun onEnable(ctx: PluginContext) {
        val ctrl = PcAgentsController(ctx)
        controller = ctrl
        ctx.onCleanup { ctrl.shutdownForDisable() }
        ctx.register(PcAgentsSettingsPage(ctx, ctrl))
        val sessions: io.github.bytejuno.thetacore.sdk.ExternalSessionGroup = try {
            NativePcSessions(ctx, ctrl)
        } catch (_: NoClassDefFoundError) {
            PcAgentsSessionGroup(ctx, ctrl)
        }
        ctx.register(sessions)
        buildPcAgentsTools(ctrl).forEach { ctx.register(it) }
        ctrl.initializeAsync()
    }

    override suspend fun onDisable() {
        controller?.shutdownForDisable()
        controller = null
    }
}

private class PcAgentsSettingsPage(
    private val ctx: PluginContext,
    private val controller: PcAgentsController,
) : SettingsPage {
    override val id: String = "pc_agents_settings"
    override val title: String = "PC Agents (Codex & Antigravity)"
    override val summary: String = "通过 Tailscale 直连 Windows 上的 Codex 与 Antigravity，管理配对主机与远程桌面视图"
    override val showInHostSettings: Boolean = true

    @Composable
    override fun Content() {
        PcAgentsSettingsScreen(ctx = ctx, controller = controller)
    }
}
