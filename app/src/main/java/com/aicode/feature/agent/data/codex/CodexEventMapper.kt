package com.aicode.feature.agent.data.codex

import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.domain.tool.ToolCall
import kotlinx.serialization.json.*

class CodexEventMapper(private val baseline: CodexUsage = CodexUsage(), private val publish: suspend (AgentEvent) -> Unit) {
    private val texts = linkedMapOf<String, StringBuilder>()
    private val completed = linkedSetOf<String>()
    private val reasoning = StringBuilder()
    var usage: CodexUsage = baseline
        private set
    val inputTokens: Int get() = (usage.input - baseline.input).coerceAtLeast(0)
    val outputTokens: Int get() = (usage.output - baseline.output).coerceAtLeast(0)
    val cachedTokens: Int get() = (usage.cached - baseline.cached).coerceAtLeast(0)
    var failure: String? = null
        private set

    suspend fun accept(method: String, parameters: JsonObject) {
        when (method) {
            "item/agentMessage/delta" -> {
                val id = parameters.getValue("itemId").jsonPrimitive.content
                if (completed.isNotEmpty() && id !in completed) flush()
                val text = texts.getOrPut(id) { StringBuilder() }
                text.append(parameters.getValue("delta").jsonPrimitive.content)
                publish(AgentEvent.AssistantDelta(text.toString(), id))
            }
            "item/reasoning/summaryTextDelta", "item/reasoning/textDelta" -> {
                reasoning.append(parameters.getValue("delta").jsonPrimitive.content)
                publish(AgentEvent.ReasoningDelta(reasoning.toString(), parameters.getValue("itemId").jsonPrimitive.content))
            }
            "item/completed" -> {
                val item = parameters["item"]?.jsonObject ?: return
                if (item["type"]?.jsonPrimitive?.content == "agentMessage") {
                    val id = item.getValue("id").jsonPrimitive.content
                    texts[id] = StringBuilder(item["text"]?.jsonPrimitive?.content ?: texts[id]?.toString().orEmpty())
                    completed.add(id)
                }
            }
            "thread/tokenUsage/updated" -> {
                val update = parameters["tokenUsage"]?.jsonObject ?: return
                val last = update["last"]?.jsonObject ?: return
                usage = CodexUsage.fromJson(update["total"])
                val budget = update["modelContextWindow"]?.jsonPrimitive?.intOrNull ?: 0
                if (budget > 0) publish(AgentEvent.ContextUsage(last["inputTokens"]?.jsonPrimitive?.intOrNull ?: 0, budget, false))
            }
            "error" -> failure = parameters["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
        }
    }

    suspend fun flush(withUsage: Boolean = false, toolCalls: List<ToolCall> = emptyList()) {
        val ready = if (withUsage) texts.keys.toList() else completed.toList()
        if (ready.isEmpty() && toolCalls.isNotEmpty()) {
            publish(AgentEvent.AssistantText(content = "", toolCalls = toolCalls, reasoning = reasoning.toString(), messageId = "codex_call_" + toolCalls.first().id))
            reasoning.clear()
        }
        for ((index, id) in ready.withIndex()) {
            val countUsage = withUsage && index == ready.lastIndex
            publish(AgentEvent.AssistantText(
                content = texts.remove(id)?.toString().orEmpty(),
                toolCalls = if (index == ready.lastIndex) toolCalls else emptyList(),
                messageId = id,
                reasoning = reasoning.toString(),
                inputTokens = if (countUsage) inputTokens else 0,
                outputTokens = if (countUsage) outputTokens else 0,
                cachedInputTokens = if (countUsage) cachedTokens else 0
            ))
            completed.remove(id)
            reasoning.clear()
        }
    }
}
