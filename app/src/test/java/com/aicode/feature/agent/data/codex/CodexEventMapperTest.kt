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
