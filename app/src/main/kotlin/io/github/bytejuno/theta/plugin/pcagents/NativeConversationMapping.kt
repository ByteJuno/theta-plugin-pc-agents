package io.github.bytejuno.theta.plugin.pcagents

import io.github.bytejuno.thetacore.sdk.*

internal fun RemoteMessageItem.toolState(): RemoteToolState {
    if (exitCode != null && exitCode != 0) return RemoteToolState.FAILED
    val reported = when (status.lowercase()) {
        "failed", "error", "cancelled", "canceled", "rejected" -> return RemoteToolState.FAILED
        "completed", "success", "succeeded", "done" -> RemoteToolState.SUCCEEDED
        "running", "in_progress", "inprogress", "pending" -> RemoteToolState.RUNNING
        else -> RemoteToolState.UNKNOWN
    }
    return if (exitCode == 0) RemoteToolState.SUCCEEDED else reported
}

internal fun RemoteMessageItem.nativeMessage(): RemoteChatItem {
    val type = when (kind) {
        RemoteItemKind.USER -> RemoteChatKind.USER
        RemoteItemKind.ASSISTANT -> RemoteChatKind.ASSISTANT
        RemoteItemKind.REASONING -> RemoteChatKind.REASONING
        RemoteItemKind.STATUS -> RemoteChatKind.NOTICE
        else -> RemoteChatKind.TOOL
    }
    return RemoteChatItem(id, type, text, title, listOfNotNull(detail.takeIf(String::isNotBlank),
        status.takeIf(String::isNotBlank), exitCode?.let { "Exit $it" }).joinToString("\n"), toolState())
}

internal fun PendingApproval.nativeApproval(
    dispatch: suspend (String, Map<String, String>) -> Unit,
): RemoteApproval {
    val choices = if (kind == ApprovalKind.CODEX_USER_INPUT) listOf(RemoteChoice("", "提交回答", primary = true))
    else options.map {
        RemoteChoice(it.id, it.label, primary = it.kind in setOf("accept", "allow_once", "grant_turn"),
            reject = it.kind in setOf("cancel", "deny", "decline", "reject_once", "reject_always"))
    }
    return RemoteApproval("$requestIdKey:$instance", title, detail, choices, questions.map {
        RemoteQuestion(it.id, listOf(it.header, it.question).filter(String::isNotBlank).joinToString("\n"), it.options)
    }) { choice, answers ->
        require(choices.any { it.id == choice })
        dispatch(choice, questions.associate { it.id to answers.getValue(it.id).single() })
    }
}
