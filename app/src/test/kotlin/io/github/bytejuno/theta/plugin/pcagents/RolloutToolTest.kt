package io.github.bytejuno.theta.plugin.pcagents

import io.github.bytejuno.thetacore.sdk.RemoteChatKind
import io.github.bytejuno.thetacore.sdk.RemoteToolState
import org.junit.Assert.*
import org.junit.Test

class RolloutToolTest {
    private fun item(payload: String) = """{"type":"response_item","payload":{$payload}}"""
    private fun call(id: String, name: String = "screen_capture") =
        item(""""type":"function_call","name":"$name","call_id":"$id","arguments":"display 1"""")
    private fun output(id: String, value: String) =
        item(""""type":"function_call_output","call_id":"$id","output":$value""")

    @Test fun requestAndResponseShareOneExpandableToolRow() {
        val rows = CodexProtocol.parseRolloutLines(listOf(call("a"), output("a", "\"result\"")), 8)
        val row = rows.single().nativeMessage()
        assertEquals(RemoteChatKind.TOOL, row.kind)
        assertEquals("rollout-8", row.id)
        assertEquals("screen_capture", row.title)
        assertEquals("display 1", row.text)
        assertEquals("result", row.detail)
        assertEquals(RemoteToolState.UNKNOWN, row.toolState)
    }

    @Test fun structuredResultsDoNotStopFollowingMessages() {
        val reply = item(""""type":"message","role":"assistant","content":[{"text":"reply"}]""")
        val rows = CodexProtocol.parseRolloutLines(listOf(call("a"),
            output("a", """[{"type":"input_text","text":"status"}]"""), reply))
        assertEquals(2, rows.size)
        assertTrue(rows.first().detail.contains("status"))
        assertEquals("reply", rows.last().text)
    }

    @Test fun parallelRepliesAcrossPagesKeepOriginalOrderAndStableIds() {
        val previous = CodexProtocol.parseRolloutLines(listOf(call("left"), "!", call("right", "search")), 16)
        assertTrue(previous.all { it.nativeMessage().toolState == RemoteToolState.RUNNING })
        val next = CodexProtocol.parseRolloutLines(listOf(
            output("right", """{"output":"denied","metadata":{"exit_code":7}}"""),
            item(""""type":"function_call_output","call_id":"left","output":"","is_error":false"""),
        ), 19, previous)
        assertEquals(previous.map { it.id }, next.map { it.id })
        assertEquals(listOf("rollout-16", "rollout-18"), next.map { it.id })
        assertEquals(listOf("screen_capture", "search"), next.map { it.title })
        assertEquals(RemoteToolState.SUCCEEDED, next.first().nativeMessage().toolState)
        assertEquals(RemoteToolState.FAILED, next.last().nativeMessage().toolState)
        assertTrue(next.last().nativeMessage().detail.contains("denied"))
        assertEquals(7, next.last().exitCode)
        assertTrue(previous.all { it.detail.isEmpty() })
    }

    @Test fun customCallsShareNoKeysWithFunctionCallsOrLiveItems() {
        val live = RemoteMessageItem("a", RemoteItemKind.TOOL, "live", status = "running")
        val next = CodexProtocol.parseRolloutLines(listOf(
            call("a"),
            item(""""type":"custom_tool_call","call_id":"a","input":"patch","name":"apply_patch""""),
            item(""""type":"custom_tool_call_output","call_id":"a","output":"failed","is_error":true,"exit_code":0"""),
            output("a", "\"capture\""),
        ), 0, listOf(live))
        assertEquals(3, next.size)
        assertEquals(live, next.first())
        assertEquals("capture", next[1].detail)
        assertEquals("patch", next.last().text)
        assertEquals(RemoteToolState.FAILED, next.last().nativeMessage().toolState)
    }

    @Test fun missingRepeatedOrUnrelatedKeysNeverGuessByPosition() {
        val rows = CodexProtocol.parseRolloutLines(listOf(
            call(""), output("", "\"unlinked\""), call("same"), call("same", "search"),
            output("same", "\"ambiguous\""), output("other", "\"elsewhere\""),
        ))
        assertEquals(6, rows.size)
        assertTrue(rows.none { it.nativeMessage().toolState == RemoteToolState.RUNNING })
        assertTrue(rows.all { it.detail.isBlank() })
        assertEquals(listOf("unlinked", "ambiguous", "elsewhere"),
            rows.filter { it.kind == RemoteItemKind.COMMAND }.map { it.text })
    }

    @Test fun secondResultDoesNotReplaceOrReopenFinishedRow() {
        val items = CodexProtocol.parseRolloutLines(listOf(call("a"), output("a", "\"first\""),
            output("a", "\"second\""), call("b"), output("b", "null")))
        assertEquals("first", items.first().detail)
        assertEquals("second", items[1].text)
        assertEquals(RemoteToolState.UNKNOWN, items.last().nativeMessage().toolState)
    }

    @Test fun evictedRowsAndOtherSessionsCannotConsumeNewResults() {
        val history = CodexProtocol.parseRolloutLines(listOf(call("a")))
        val reply = output("a", "\"independent\"")
        val message = item(""""type":"message","role":"user","content":[{"text":"ok"}]""")
        val window = CodexProtocol.parseRolloutLines(List(200) { message }, 1, history)
        val result = CodexProtocol.parseRolloutLines(listOf(reply), 201, window)
        val samePoll = CodexProtocol.parseRolloutLines(listOf(call("a")) + List(200) { message } + reply)
        assertEquals(result, samePoll)
        assertEquals(200, result.size)
        assertEquals("rollout-201", result.last().id)
        assertEquals(RemoteItemKind.COMMAND, result.last().kind)
        assertEquals(RemoteItemKind.COMMAND, CodexProtocol.parseRolloutLines(listOf(reply)).single().kind)
        assertEquals("running", history.single().status)
    }

    @Test fun malformedFieldsDoNotLoseNextPageOrBypassDetailLimits() {
        val text = "x".repeat(4000)
        val rows = CodexProtocol.parseRolloutLines(listOf(
            "not JSON", """{"type":[],"payload":{}}""", item(""""type":{}"""),
            item(""""type":"function_call","call_id":"a","arguments":{"arg":"$text"}"""),
            output("a", "\"$text\""),
        ))
        assertEquals("rollout-3", rows.single().id)
        assertEquals(2000, rows.single().text.length)
        assertEquals(3000, rows.single().detail.length)
    }
}
