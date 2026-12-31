package io.github.bytejuno.theta.plugin.pcagents

import io.github.bytejuno.thetacore.sdk.RemoteChatKind
import io.github.bytejuno.thetacore.sdk.RemoteToolState
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class NativeConversationTest {
    private val key = RemoteSessionKey("pc", AgentEngineKind.CODEX, "codex", "same")
    private val current = RemoteSessionDetailState(key, generation = 3)

    @Test fun exactOwnerRequiredAfterSwitchAndAba() {
        assertTrue(canWritePcSession(current, key, 3))
        assertFalse(canWritePcSession(null, key, 3))
        assertFalse(canWritePcSession(current, key, 1))
        assertFalse(canWritePcSession(current.copy(loading = true), key, 3))
        assertFalse(canWritePcSession(current.copy(desktopReadOnly = true), key, 3))
        assertFalse(canWritePcSession(current.copy(desktopReadOnly = true), key, null))
        for (other in listOf(key.copy(hostId = "other"), key.copy(profileId = "other"),
            key.copy(engine = AgentEngineKind.ACP), key.copy(sessionId = "other"))) {
            assertFalse(canWritePcSession(current, other, 3))
            assertEquals(other, RemoteSessionKey.decode(other.encode()))
        }
    }

    @Test fun turnNoticeDoesNotAcquireDesktopLockOrAcceptOtherThreads() {
        val state = current.copy(desktopReadOnly = true)
        fun turn(id: String?) = JsonRpcNotification("turn/started", buildJsonObject {
            if (id != null) put("threadId", id)
        })
        assertEquals(state, CodexProtocol.applyNotification(state, turn("other")))
        assertEquals(state, CodexProtocol.applyNotification(state, turn(null)))
        val running = CodexProtocol.applyNotification(state, turn(key.sessionId))
        assertTrue(running.isRunning)
        assertTrue(running.desktopReadOnly)
        assertFalse(canWritePcSession(running, key, 3))
    }

    @Test fun toolsAndMessagesKeepDistinctRoles() {
        fun row(kind: RemoteItemKind, code: Int? = null) =
            RemoteMessageItem("item", kind, "text", detail = "details", exitCode = code).nativeMessage()
        assertEquals(RemoteChatKind.USER, row(RemoteItemKind.USER).kind)
        assertEquals(RemoteChatKind.ASSISTANT, row(RemoteItemKind.ASSISTANT).kind)
        assertEquals(RemoteChatKind.REASONING, row(RemoteItemKind.REASONING).kind)
        assertEquals(RemoteChatKind.TOOL, row(RemoteItemKind.FILE_CHANGE).kind)
        assertEquals(RemoteToolState.FAILED, row(RemoteItemKind.COMMAND, 1).toolState)
        assertEquals(RemoteToolState.SUCCEEDED, row(RemoteItemKind.COMMAND, 0).toolState)
    }

    @Test fun answersAndOpaqueAcpOptionsAreNotInferredFromLabels() = runTest {
        val request = PendingApproval("id", "1", ApprovalKind.ACP_PERMISSION, "same", title = "Review",
            options = listOf(ApprovalOption("server:31", "Allow", "allow_once"), ApprovalOption("block", "Deny", "reject_once")))
        val sameId = PendingApproval("id", "1", ApprovalKind.ACP_PERMISSION, "same", title = "Review",
            options = request.options)
        assertNotEquals(request.nativeApproval { _, _ -> }.id, sameId.nativeApproval { _, _ -> }.id)
        var decision = ""
        val approval = request.nativeApproval { choice, _ -> decision = choice }
        approval.respond("server:31", emptyMap())
        assertEquals("server:31", decision)
        assertTrue(approval.choices.last().reject)
        assertTrue(runCatching { approval.respond("Allow", emptyMap()) }.isFailure)
        val question = request.copy(kind = ApprovalKind.CODEX_USER_INPUT, options = emptyList(),
            questions = listOf(UserInputQuestion("q", "Title", "Which?", listOf("one", "two"))))
        var answer = ""
        question.nativeApproval { choice, answers ->
            assertEquals("", choice)
            answer = answers.getValue("q")
        }.respond("", mapOf("q" to listOf("two")))
        assertEquals("two", answer)
    }
}
