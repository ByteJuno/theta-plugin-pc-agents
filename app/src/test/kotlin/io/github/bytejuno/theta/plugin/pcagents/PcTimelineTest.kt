package io.github.bytejuno.theta.plugin.pcagents

import io.github.bytejuno.theta.plugin.pcagents.RemoteItemKind.*
import io.github.bytejuno.thetacore.sdk.RemoteToolState
import org.junit.Assert.*
import org.junit.Test

class PcTimelineTest {
    private val shot = RemoteMessageItem("same", TOOL, "first", title = "截取屏幕", status = "completed")
    private val command = RemoteMessageItem("same", COMMAND, "second", exitCode = 1)
    private val reply = RemoteMessageItem("a", ASSISTANT, "回答")
    private val user = RemoteMessageItem("u", USER, "提问")
    private val thought = RemoteMessageItem("r", REASONING, "思考")
    private fun rows(vararg items: RemoteMessageItem) = pcTimeline(items.toList(), emptySet())

    @Test fun liveAndAnsweredGroupsStayOneLineUntilExpanded() {
        var liveKey: String? = null
        for (text in listOf("", "  \n\t")) {
            val before = rows(user, shot, command, reply.copy(text = text))
            assertEquals(listOf(0, 1, 3), before.map { it.index })
            assertEquals("2 次调用 · 1 次失败", before[1].summary)
            assertTrue(before[1].failed)
            liveKey = before[1].key
        }
        val ready = rows(user, shot, command, reply.copy(text = "好"))
        assertEquals(listOf(0, 1, 3), ready.map { it.index })
        assertEquals("2 次调用 · 1 次失败", ready[1].summary)
        assertTrue(ready[1].failed)
        assertNotEquals(liveKey, ready[1].key)
    }

    @Test fun aSingleToolCallUsesOneSummaryAndExpandsToItsOriginalRow() {
        val live = rows(user, shot.copy(status = "running"))
        assertEquals(listOf(0, 1), live.map { it.index })
        assertEquals("1 项操作进行中 · 1 次调用", live.last().summary)
        assertTrue(live.last().running)
        assertEquals("1 项操作进行中 · 1 次调用", pcTimeline(
            listOf(user, shot.copy(status = "running")), setOf(live.last().key),
        ).first { it.summary != null }.summary)
        val expanded = pcTimeline(listOf(user, shot.copy(status = "running")), setOf(live.last().key))
        assertEquals(listOf(0, 1, 1), expanded.map { it.index })
        assertNull(expanded.last().summary)
        assertEquals("same", expanded.last().key.substringAfter(':'))

        val answer = rows(user, shot, reply).first { it.summary != null }
        assertEquals("已完成 1 项工具调用", answer.summary)
        assertNotEquals(live.last().key, answer.key)
    }

    @Test fun laterTurnCannotCloseUnansweredStepsOrNewWorkAfterReply() {
        val result = rows(user, shot, user, command, reply, shot, thought)
        assertEquals(listOf(1, 3, 5), result.filter { it.summary != null }.map { it.index })
        assertEquals(listOf(0, 1, 2, 3, 4, 5), result.map { it.index })
        assertTrue(command.toolState() == RemoteToolState.FAILED)
        assertTrue(result[3].failed)
    }

    @Test fun duplicateIdsKeepExactSourceIndexesAcrossDeltas() {
        val items = listOf(user, shot, command, reply, user, shot, command, reply)
        val closed = pcTimeline(items, emptySet())
        val open = setOf(closed[4].key)
        val visible = pcTimeline(items, open)
        assertEquals(listOf(0, 1, 3, 4, 5, 5, 6, 7), visible.map { it.index })
        assertEquals(visible.size, visible.distinctBy { it.key }.size)
        assertEquals("second", items[visible[6].index].text)
        assertEquals(visible, pcTimeline(items.dropLast(1) + reply.copy(text = "回答仍在继续"), open))
        assertEquals(closed, pcTimeline(items, emptySet()))
    }

    @Test fun activeUnknownAndFailedStepsShareASummaryWithoutLosingStatus() {
        val result = rows(shot, shot.copy(status = "inProgress"), command,
            shot.copy(status = "", detail = "output only"), shot.copy(kind = STATUS),
            thought.copy(status = "pending"), reply)
        assertEquals(listOf(0, 4, 5, 6), result.map { it.index })
        assertEquals(listOf(0), result.filter { it.summary != null }.map { it.index })
        assertTrue(result.first().running)
        assertTrue(result.first().failed)
        assertTrue(result.first().summary.orEmpty().contains("进行中"))
        assertTrue(result.first().summary.orEmpty().contains("状态未知"))
        val expanded = pcTimeline(
            listOf(shot, shot.copy(status = "inProgress"), command, shot.copy(status = "", detail = "output only"),
                shot.copy(kind = STATUS), thought.copy(status = "pending"), reply),
            setOf(result.first().key),
        )
        assertEquals(listOf(0, 0, 1, 2, 3, 4, 5, 6), expanded.map { it.index })
    }

    @Test fun oneHeaderForFilesPlansToolsCommandsAndThoughts() {
        val items = listOf(thought, shot.copy(kind = FILE_CHANGE), shot.copy(kind = PLAN),
            shot, command.copy(exitCode = 0), reply)
        val closed = pcTimeline(items, emptySet())
        assertEquals(2, closed.size)
        assertEquals("已完成 4 项工具调用 · 1 段思考", closed.first().summary)
        val open = pcTimeline(items, setOf(closed.first().key))
        assertEquals(items.indices.toList(), open.drop(1).map { it.index })
        assertTrue(open.none { it.failed })
    }

    @Test fun thoughtDetailClosesOnceWhenReplyArrives() {
        val before = rows(thought).single()
        val closed = rows(thought, reply).first()
        assertNull(closed.summary)
        assertNotEquals(before.key, closed.key)
        assertEquals(closed, rows(thought, reply.copy(text = "更多")).first())
        assertEquals("2 段思考", rows(thought, thought, reply).first().summary)
    }

    @Test fun explicitFailureWinsAndUnreportedOutputIsNotSuccess() {
        assertEquals(RemoteToolState.FAILED, command.copy(status = "done").toolState())
        for (status in listOf("failed", "ERROR", "cancelled", "canceled", "rejected")) {
            assertEquals(RemoteToolState.FAILED, shot.copy(exitCode = 0, status = status).toolState())
        }
        assertEquals(RemoteToolState.SUCCEEDED, shot.copy(exitCode = 0, status = "pending").toolState())
        assertEquals(RemoteToolState.RUNNING, shot.copy(status = "IN_PROGRESS").toolState())
        assertEquals(RemoteToolState.UNKNOWN, shot.copy(status = "").toolState())
    }

    @Test fun longHistoryWithRepeatedIdsKeepsDistinctKeys() {
        val items = List(10_000) { shot } + reply
        val closed = pcTimeline(items, emptySet())
        assertEquals(2, closed.size)
        val open = pcTimeline(items, setOf(closed.first().key))
        assertEquals(items.size + 1, open.distinctBy { it.key }.size)
        assertEquals(items.lastIndex, open.last().index)
    }
}
