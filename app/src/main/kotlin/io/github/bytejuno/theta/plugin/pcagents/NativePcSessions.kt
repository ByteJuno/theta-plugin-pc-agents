package io.github.bytejuno.theta.plugin.pcagents

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import io.github.bytejuno.thetacore.sdk.*

internal val LocalPcHost = compositionLocalOf<RemoteSessionHost?> { null }

internal class NativePcSessions(ctx: PluginContext, controller: PcAgentsController) :
    PcAgentsSessionGroup(ctx, controller), RemoteSessionProvider {
    @Composable
    override fun Present(sessionId: String, host: RemoteSessionHost) {
        CompositionLocalProvider(LocalPcHost provides host) {
            if (RemoteSessionKey.decode(sessionId) == null) {
                Box(Modifier.systemBarsPadding()) { SessionDetail(sessionId, host::close) }
            } else SessionDetail(sessionId, host::close)
        }
    }
}
