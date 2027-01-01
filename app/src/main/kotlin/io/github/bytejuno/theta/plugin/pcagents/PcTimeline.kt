package io.github.bytejuno.theta.plugin.pcagents

import io.github.bytejuno.thetacore.sdk.RemoteToolState

/** A header refers to the first row of its group. Details always refer to the original item. */
internal data class PcTimelineRow(
    val key: String,
    val index: Int,
    val summary: String? = null,
    val failed: Boolean = false,
    val running: Boolean = false,
)

// The standalone page cannot depend on the host's internal chat UI. Keep one compact row for
// consecutive live or settled process steps, and expose their original rows when expanded.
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
            var running = 0
            var unknown = 0
            var thoughts = 0
            while (i < items.size && items[i].kind.isTimelineStep()) {
                val item = items[i]
                if (item.kind == RemoteItemKind.REASONING) {
                    thoughts++
                    if (item.toolState() == RemoteToolState.RUNNING) running++
                } else {
                    when (item.toolState()) {
                        RemoteToolState.FAILED -> failures++
                        RemoteToolState.SUCCEEDED -> Unit
                        RemoteToolState.RUNNING -> running++
                        RemoteToolState.UNKNOWN -> unknown++
                    }
                    tools++
                }
                i++
            }
            val count = i - first
            if (count == 0) {
                add(PcTimelineRow(keys[i], i))
                i++
            } else if (count == 1 && tools == 0) {
                val key = if (answered[first] && items[first].kind == RemoteItemKind.REASONING) {
                    "r" + keys[first]
                } else keys[first]
                add(PcTimelineRow(key, first))
            } else {
                // A group gets a new key at the first answer so an open live group closes.
                // Unknown statuses remain visible in its summary after the answer.
                val settled = answered[first] && running == 0
                val key = "g" + keys[first] + if (settled) ":answered" else ":live"
                val title = when {
                    running > 0 -> buildList {
                        add("$running 项操作进行中")
                        if (tools > 0) add("$tools 次调用")
                        if (failures > 0) add("$failures 次失败")
                        if (unknown > 0) add("$unknown 项状态未知")
                        if (thoughts > 0) add("$thoughts 段思考")
                    }.joinToString(" · ")
                    failures > 0 && unknown > 0 -> buildList {
                        add("$tools 次调用")
                        add("$failures 次失败")
                        add("$unknown 项状态未知")
                        if (thoughts > 0) add("$thoughts 段思考")
                    }.joinToString(" · ")
                    failures > 0 -> "$tools 次调用 · $failures 次失败" +
                        if (thoughts > 0) " · $thoughts 段思考" else ""
                    unknown > 0 -> "$tools 次调用 · $unknown 项状态未知" +
                        if (thoughts > 0) " · $thoughts 段思考" else ""
                    answered[first] && tools > 0 -> "已完成 $tools 项工具调用" +
                        if (thoughts > 0) " · $thoughts 段思考" else ""
                    tools == 0 -> "$thoughts 段思考"
                    thoughts == 0 -> "$tools 次工具调用"
                    else -> "$tools 次工具调用 · $thoughts 段思考"
                }
                add(PcTimelineRow(key, first, title, failures > 0, running > 0))
                if (key !in expanded) continue
                for (index in first until i) add(PcTimelineRow(keys[index], index))
            }
        }
    }
}

private fun RemoteItemKind.isTimelineStep(): Boolean = when (this) {
    RemoteItemKind.REASONING, RemoteItemKind.COMMAND, RemoteItemKind.TOOL,
    RemoteItemKind.FILE_CHANGE, RemoteItemKind.PLAN -> true
    RemoteItemKind.USER, RemoteItemKind.ASSISTANT, RemoteItemKind.STATUS -> false
}
