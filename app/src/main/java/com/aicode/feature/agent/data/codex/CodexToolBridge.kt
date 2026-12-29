package com.aicode.feature.agent.data.codex

import com.aicode.feature.agent.domain.hook.ToolDelegation
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.domain.workflow.*
import com.google.gson.Gson
import kotlinx.serialization.json.*
import javax.inject.Inject

class CodexToolBridge @Inject constructor(private val pipeline: ToolCallPipeline) {
    fun schemas(tools: List<AgentTool>): JsonArray = JsonArray(tools.map { tool ->
        buildJsonObject {
            put("type", "function")
            put("deferLoading", false)
            put("name", CodexToolNames.wireName(tool.name))
            put("description", tool.description)
            put("inputSchema", Json.parseToJsonElement(Gson().toJson(tool.toJsonSchema())))
        }
    })

    fun call(parameters: JsonObject, tools: List<AgentTool>): ToolCall {
        val wireName = parameters.getValue("tool").jsonPrimitive.content
        return ToolCall(
            parameters.getValue("callId").jsonPrimitive.content,
            tools.firstOrNull { CodexToolNames.wireName(it.name) == wireName }?.name ?: wireName,
            parameters["arguments"]?.jsonObject ?: emptyMap()
        )
    }

    suspend fun execute(
        parameters: JsonObject,
        context: AgentContext,
        tools: List<AgentTool>,
        sendEvent: suspend (AgentEvent) -> Unit
    ): Pair<AgentContext, JsonObject> {
        val call = call(parameters, tools)
        val callId = call.id
        val hook = RunHookContext(context.sessionId, context.turn?.runId ?: callId, if (context.agentDefinition == null) "main" else "subagent", context.agentDefinition?.name)
        val delegations = mutableMapOf<String, ToolDelegation>()
        val authorization = pipeline.authorize(call, context, hook, delegations, tools.map { it.name }.toSet(), sendEvent)
        var nextContext = context
        var success = authorization.approved
        val content = buildList {
            if (!authorization.approved) {
                add(buildJsonObject { put("type", "inputText"); put("text", authorization.denyReason) })
            } else {
                val (updatedContext, results) = pipeline.executeBatch(listOf(authorization.toolCall), context, delegations, hook, sendEvent)
                nextContext = updatedContext
                for (result in results) {
                    if (result.isError) success = false
                    add(buildJsonObject { put("type", "inputText"); put("text", result.result) })
                    result.images.forEach { image ->
                        if (image.base64Data.isNotBlank()) add(buildJsonObject {
                            put("type", "inputImage")
                            put("imageUrl", "data:" + image.mimeType + ";base64," + image.base64Data)
                        })
                    }
                }
            }
        }
        return nextContext to buildJsonObject {
            put("contentItems", JsonArray(content))
            put("success", success)
        }
    }
}
