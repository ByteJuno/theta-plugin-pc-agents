package io.github.bytejuno.theta.plugin.pcagents

import io.github.bytejuno.thetacore.sdk.*

internal fun RemoteMessageItem.nativeMessage(): RemoteChatItem {
    val type = when (kind) {
        RemoteItemKind.USER -> RemoteChatKind.USER
        RemoteItemKind.ASSISTANT -> RemoteChatKind.ASSISTANT
        RemoteItemKind.REASONING -> RemoteChatKind.REASONING
        RemoteItemKind.STATUS -> RemoteChatKind.NOTICE
        else -> RemoteChatKind.TOOL
    }
    val result = when {
        (exitCode != null && exitCode != 0) || status.lowercase() in setOf("failed", "error", "cancelled", "rejected") -> RemoteToolState.FAILED
        exitCode == 0 || status.lowercase() in setOf("completed", "success", "succeeded", "done") -> RemoteToolState.SUCCEEDED
        status.lowercase() in setOf("running", "in_progress", "inprogress", "pending") -> RemoteToolState.RUNNING
        else -> RemoteToolState.UNKNOWN
    }
    return RemoteChatItem(id, type, text, title, listOfNotNull(detail.takeIf(String::isNotBlank),
        status.takeIf(String::isNotBlank), exitCode?.let { "Exit $it" }).joinToString("\n"), result)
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
