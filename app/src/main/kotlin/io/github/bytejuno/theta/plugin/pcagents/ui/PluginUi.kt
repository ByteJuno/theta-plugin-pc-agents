package io.github.bytejuno.theta.plugin.pcagents.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.sdk.ui.ThetaUi

// Keep a single back handler and scroll owner. An outgoing form must not handle taps.
@Composable
internal fun <T> PluginPage(route: T, content: @Composable (T) -> Unit) {
    val motion = Modifier.pluginMotion(route)
    key(route) {
        Box(motion) { content(route) }
    }
}

@Composable
internal fun Modifier.pluginMotion(route: Any?): Modifier {
    val hyper = ThetaUi.tokens.isHyper
    val progress = remember { Animatable(1f) }
    val previous = remember { androidx.compose.runtime.mutableStateOf(route) }
    LaunchedEffect(route) {
        if (previous.value != route) {
            previous.value = route
            progress.snapTo(0f)
            progress.animateTo(1f, tween(if (hyper) 180 else 160))
        }
    }
    return graphicsLayer {
        alpha = 0.65f + 0.35f * progress.value
        translationY = 6.dp.toPx() * (1f - progress.value)
    }
}

@Composable
internal fun PluginActions(content: @Composable FlowRowScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            maxItemsInEachRow = if (maxWidth >= 288.dp * LocalDensity.current.fontScale) 2 else 1,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}
