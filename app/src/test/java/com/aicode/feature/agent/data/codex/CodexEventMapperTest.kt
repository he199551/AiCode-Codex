package com.aicode.feature.agent.data.codex

import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.domain.tool.ToolCall
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CodexEventMapperTest {
    @Test
    fun cumulativeUsageCountsToolRoundsButNotPreviousTurnsOrRepeatedNotifications() = runTest {
        val events = mutableListOf<AgentEvent>()
        val mapper = CodexEventMapper(CodexUsage(20, 6, 4)) { events.add(it) }
        mapper.accept("thread/tokenUsage/updated", usage(20, 6, 4))
        assertEquals(0, mapper.inputTokens)
        mapper.accept("thread/tokenUsage/updated", usage(30, 9, 6))
        mapper.accept("thread/tokenUsage/updated", usage(30, 9, 6))
        mapper.accept("thread/tokenUsage/updated", usage(40, 12, 8))
        assertEquals(20, mapper.inputTokens)
        assertEquals(6, mapper.outputTokens)
        assertEquals(4, mapper.cachedTokens)
        assertEquals(10, events.filterIsInstance<AgentEvent.ContextUsage>().last().inputTokens)
    }

    @Test
    fun lateUsageNotificationsDoNotRollBackTheCurrentBaseline() = runTest {
        val mapper = CodexEventMapper(CodexUsage(20, 6, 4)) {}
        mapper.accept("thread/tokenUsage/updated", usage(40, 12, 8))
        mapper.accept("thread/tokenUsage/updated", usage(30, 9, 6))
        assertEquals(CodexUsage(40, 12, 8), mapper.usage)
        assertEquals(20, mapper.inputTokens)
        assertEquals(6, mapper.outputTokens)
        assertEquals(4, mapper.cachedTokens)
    }

    @Test
    fun streamedMessagesAreCommittedBeforeToolsAndFinalUsageDoesNotAddEmptyMessages() = runTest {
        val events = mutableListOf<AgentEvent>()
        val mapper = CodexEventMapper { events.add(it) }
        mapper.accept("item/agentMessage/delta", delta("first", "Hello"))
        mapper.accept("item/agentMessage/delta", delta("first", " world"))
        mapper.accept("item/completed", completed("first", "Hello world"))
        assertTrue(events.none { it is AgentEvent.AssistantText })
        mapper.flush()
        mapper.accept("thread/tokenUsage/updated", usage(10, 3, 2))
        mapper.flush(withUsage = true)
        assertEquals(listOf("Hello", "Hello world"), events.filterIsInstance<AgentEvent.AssistantDelta>().map { it.accumulated })
        assertEquals(listOf("Hello world"), events.filterIsInstance<AgentEvent.AssistantText>().map { it.content })
    }

    @Test
    fun finalSnapshotWorksWithoutDeltasAndPartialTextSurvivesFailure() = runTest {
        val events = mutableListOf<AgentEvent>()
        val mapper = CodexEventMapper { events.add(it) }
        mapper.accept("item/completed", completed("first", "Snapshot"))
        mapper.accept("item/agentMessage/delta", delta("second", "Partial"))
        mapper.accept("error", buildJsonObject { putJsonObject("error") { put("message", "Disconnected") } })
        mapper.flush(withUsage = true)
        assertEquals(listOf("Snapshot", "Partial"), events.filterIsInstance<AgentEvent.AssistantText>().map { it.content })
        assertEquals("Disconnected", mapper.failure)
    }

    @Test
    fun toolOnlyRepliesKeepTheAssistantCallNeededToReplayToolResults() = runTest {
        val events = mutableListOf<AgentEvent>()
        val mapper = CodexEventMapper { events.add(it) }
        val call = ToolCall("call", "readFile", emptyMap())
        mapper.flush(toolCalls = listOf(call))
        val assistant = events.filterIsInstance<AgentEvent.AssistantText>().single()
        assertEquals(listOf(call), assistant.toolCalls)
        assertTrue(assistant.content.isEmpty())
        assertEquals("codex_call_call", assistant.messageId)
    }

    @Test
    fun reasoningAndTextKeepOneMessageIdThroughoutStreamingAndSettlement() = runTest {
        val events = mutableListOf<AgentEvent>()
        val mapper = CodexEventMapper { events.add(it) }
        mapper.accept("item/reasoning/summaryTextDelta", delta("reasoning", "Checking"))
        mapper.accept("item/reasoning/textDelta", delta("reasoning-next", " details"))
        mapper.accept("item/agentMessage/delta", delta("answer", "Result"))
        val reasoning = events.filterIsInstance<AgentEvent.ReasoningDelta>()
        val answer = events.filterIsInstance<AgentEvent.AssistantDelta>().single()
        assertEquals(listOf("reasoning", "reasoning"), reasoning.map { it.messageId })
        assertEquals(reasoning.first().messageId, answer.messageId)
        assertEquals("Checking details", reasoning.last().accumulated)
        assertTrue(events.none { it is AgentEvent.AssistantText })

        mapper.accept("item/completed", completed("answer", "Result"))
        mapper.flush(withUsage = true)
        val settled = events.filterIsInstance<AgentEvent.AssistantText>().single()
        assertEquals(answer.messageId, settled.messageId)
        assertEquals("Checking details", settled.reasoning)
        assertEquals("Result", settled.content)
    }

    @Test
    fun reasoningAfterCompletedCommentaryBelongsToTheNextMessage() = runTest {
        val events = mutableListOf<AgentEvent>()
        val mapper = CodexEventMapper { events.add(it) }
        mapper.accept("item/reasoning/summaryTextDelta", delta("commentary-reasoning", "Planning"))
        mapper.accept("item/agentMessage/delta", delta("commentary", "Working"))
        mapper.accept("item/completed", completed("commentary", "Working"))
        mapper.accept("item/reasoning/summaryTextDelta", delta("answer-reasoning", "Verifying"))
        val commentary = events.filterIsInstance<AgentEvent.AssistantText>().single()
        assertEquals("commentary-reasoning", commentary.messageId)
        assertEquals("Planning", commentary.reasoning)
        assertTrue(events.indexOf(commentary) < events.indexOfLast { it is AgentEvent.ReasoningDelta })

        mapper.accept("item/agentMessage/delta", delta("answer", "Done"))
        mapper.accept("item/completed", completed("answer", "Done"))
        mapper.flush(withUsage = true)
        val answer = events.filterIsInstance<AgentEvent.AssistantText>().last()
        assertEquals("answer-reasoning", answer.messageId)
        assertEquals("Verifying", answer.reasoning)
        assertEquals(listOf(commentary.messageId, answer.messageId), events.filterIsInstance<AgentEvent.AssistantDelta>().map { it.messageId })
    }

    @Test
    fun toolOnlyReplySettlesItsStreamingReasoningBeforeTheNextReply() = runTest {
        val events = mutableListOf<AgentEvent>()
        val mapper = CodexEventMapper { events.add(it) }
        val call = ToolCall("call", "readFile", emptyMap())
        mapper.accept("item/reasoning/summaryTextDelta", delta("tool-reasoning", "Inspecting"))
        mapper.flush(toolCalls = listOf(call))
        val toolReply = events.filterIsInstance<AgentEvent.AssistantText>().single()
        assertEquals(events.filterIsInstance<AgentEvent.ReasoningDelta>().single().messageId, toolReply.messageId)
        assertEquals("Inspecting", toolReply.reasoning)
        assertEquals(listOf(call), toolReply.toolCalls)

        mapper.accept("item/agentMessage/delta", delta("answer", "Done"))
        mapper.accept("item/completed", completed("answer", "Done"))
        mapper.flush(withUsage = true)
        val answer = events.filterIsInstance<AgentEvent.AssistantText>().last()
        assertEquals("answer", answer.messageId)
        assertTrue(answer.reasoning.isEmpty())
        assertTrue(answer.toolCalls.isEmpty())
    }

    private fun delta(id: String, text: String) = buildJsonObject { put("itemId", id); put("delta", text) }
    private fun completed(id: String, text: String) = buildJsonObject {
        putJsonObject("item") { put("id", id); put("type", "agentMessage"); put("text", text) }
    }
    private fun usage(input: Int, output: Int, cached: Int) = buildJsonObject {
        putJsonObject("tokenUsage") {
            put("total", CodexUsage(input, output, cached).toJson())
            put("last", CodexUsage(10, 3, 2).toJson())
            put("modelContextWindow", 1000)
        }
    }
}
