package com.aicode.feature.agent.data.codex

import com.aicode.feature.agent.domain.codex.CodexConnection
import com.aicode.feature.agent.domain.codex.CodexModelCatalog
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CodexModelService @Inject constructor(
    private val runtime: CodexRuntime,
    private val catalog: CodexModelCatalog
) : CodexConnection {
    override val available: Boolean get() = runtime.available

    override suspend fun models(provider: AIProviderConfig, options: Map<String, String>): List<ModelMetadata> {
        val connection = runtime.start(provider, null, options)
        try {
            connection.initialize()
            val result = mutableListOf<ModelMetadata>()
            var cursor: String? = null
            do {
                val response = connection.request("model/list", buildJsonObject {
                    put("limit", 100)
                    cursor?.let { put("cursor", it) }
                }).jsonObject
                response.getValue("data").jsonArray.forEach { element ->
                    val model = element.jsonObject
                    val modelId = model.getValue("model").jsonPrimitive.content
                    val levels = model.getValue("supportedReasoningEfforts").jsonArray.map {
                        it.jsonObject.getValue("reasoningEffort").jsonPrimitive.content
                    }
                    result.add(catalog.metadata(provider.id, modelId).copy(
                        reasoningLevels = levels,
                        supportsReasoning = levels.isNotEmpty(),
                        reasoningDefaultLevel = model.getValue("defaultReasoningEffort").jsonPrimitive.content,
                        supportsVision = model["inputModalities"]?.jsonArray?.any { it.jsonPrimitive.content == "image" } == true
                    ))
                }
                cursor = response["nextCursor"]?.jsonPrimitive?.contentOrNull
            } while (cursor != null)
            return result
        } finally {
            connection.close()
        }
    }
}
