package com.aicode.feature.agent.data.codex

import kotlinx.serialization.json.*

data class CodexUsage(val input: Int = 0, val output: Int = 0, val cached: Int = 0) {
    fun toJson(): JsonObject = buildJsonObject {
        put("inputTokens", input)
        put("outputTokens", output)
        put("cachedInputTokens", cached)
    }

    companion object {
        fun fromJson(value: JsonElement?): CodexUsage {
            val usage = value as? JsonObject ?: return CodexUsage()
            return CodexUsage(
                usage["inputTokens"]?.jsonPrimitive?.intOrNull ?: 0,
                usage["outputTokens"]?.jsonPrimitive?.intOrNull ?: 0,
                usage["cachedInputTokens"]?.jsonPrimitive?.intOrNull ?: 0
            )
        }
    }
}

data class CodexThreadState(
    val threadId: String,
    val providerId: String,
    val workspace: String,
    val toolSignature: String,
    val usage: CodexUsage = CodexUsage()
) {
    fun matches(provider: String, root: String, signature: String): Boolean =
        providerId == provider && workspace == root && toolSignature == signature

    fun encode(): String = buildJsonObject {
        put("threadId", threadId)
        put("providerId", providerId)
        put("workspace", workspace)
        put("toolSignature", toolSignature)
        put("usage", usage.toJson())
    }.toString()

    companion object {
        fun decode(value: String?): CodexThreadState? = runCatching {
            val state = Json.parseToJsonElement(value ?: return null).jsonObject
            CodexThreadState(
                state.getValue("threadId").jsonPrimitive.content.also { require(it.isNotBlank()) },
                state.getValue("providerId").jsonPrimitive.content,
                state.getValue("workspace").jsonPrimitive.content,
                state.getValue("toolSignature").jsonPrimitive.content,
                CodexUsage.fromJson(state["usage"])
            )
        }.getOrNull()
    }
}
