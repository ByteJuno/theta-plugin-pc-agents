package io.github.bytejuno.theta.plugin.pcagents

import io.github.bytejuno.thetacore.sdk.RemoteToolState

/** A header refers to the first row of its group. Details always refer to the original item. */
internal data class PcTimelineRow(val key: String, val index: Int, val summary: String? = null, val failed: Boolean = false)

// The standalone page cannot depend on the host's internal chat UI. Match its turn boundaries
// and use the same tool state mapping as the native conversation adapter.
internal fun pcTimeline(items: List<RemoteMessageItem>, expanded: Set<String>): List<PcTimelineRow> {
    val occurrences = mutableMapOf<String, Int>()
    val keys = items.map { item ->
        val occurrence = occurrences.getOrDefault(item.id, 0)
        occurrences[item.id] = occurrence + 1
        "m$occurrence:${item.id}"
    }
    var reply = false
    val answered = BooleanArray(items.size)
    for (i in items.indices.reversed()) {
        val item = items[i]
        if (item.kind == RemoteItemKind.USER) reply = false
        if (item.kind == RemoteItemKind.ASSISTANT && item.text.isNotBlank()) reply = true
        answered[i] = reply
    }
    return buildList {
        var i = 0
        while (i < items.size) {
            val first = i
            var tools = 0
            var failures = 0
            while (i < items.size && answered[i]) {
                val item = items[i]
                when (item.kind) {
                    RemoteItemKind.USER, RemoteItemKind.ASSISTANT, RemoteItemKind.STATUS -> break
                    RemoteItemKind.REASONING -> if (item.toolState() == RemoteToolState.RUNNING) break
                    else -> {
                        when (item.toolState()) {
                            RemoteToolState.FAILED -> failures++
                            RemoteToolState.SUCCEEDED -> Unit
                            RemoteToolState.RUNNING, RemoteToolState.UNKNOWN -> break
                        }
                        tools++
                    }
                }
                i++
            }
            if (i == first) {
                i++
            } else if (tools > 0 || i - first > 1) {
                val key = "g" + keys[first]
                val thoughts = i - first - tools
                val title = when {
                    failures > 0 -> "$tools 次调用 · $failures 次未成功"
                    tools == 0 -> "$thoughts 段思考"
                    thoughts == 0 -> "$tools 次工具调用"
                    else -> "$tools 次工具调用 · $thoughts 段思考"
                }
                add(PcTimelineRow(key, first, title, failures > 0))
                if (key !in expanded) continue
            }
            for (index in first until i) {
                // Reset an open detail once when the answer arrives, not on every text delta.
                val key = if (answered[index] && items[index].kind == RemoteItemKind.REASONING) "r" + keys[index] else keys[index]
                add(PcTimelineRow(key, index))
            }
        }
    }
}
