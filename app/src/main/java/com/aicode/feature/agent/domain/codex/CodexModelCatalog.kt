package com.aicode.feature.agent.domain.codex

import android.content.Context
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CodexModelCatalog @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val models by lazy {
        Json.parseToJsonElement(context.assets.open("codex/models.json").bufferedReader().use { it.readText() })
            .jsonObject.getValue("models").jsonArray.map { it.jsonObject }.associateBy { it.getValue("slug").jsonPrimitive.content }
    }

    fun metadata(providerId: String, modelId: String): ModelMetadata {
        val model = models[modelId]
        val levels = model?.get("supported_reasoning_levels")?.jsonArray?.map {
            it.jsonObject.getValue("effort").jsonPrimitive.content
        }.orEmpty()
        return ModelMetadata(
            id = modelId,
            providerId = providerId,
            displayName = model?.get("display_name")?.jsonPrimitive?.content ?: modelId,
            contextTokens = model?.get("context_window")?.jsonPrimitive?.intOrNull ?: 0,
            supportsTools = true,
            supportsVision = model?.get("input_modalities")?.jsonArray?.any { it.jsonPrimitive.content == "image" } == true,
            supportsReasoning = levels.isNotEmpty(),
            reasoningLevels = levels,
            reasoningDefaultLevel = model?.get("default_reasoning_level")?.jsonPrimitive?.contentOrNull
        )
    }
}
