package com.aicode.feature.agent.domain.codex

import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ModelMetadata

interface CodexConnection {
    val available: Boolean
    suspend fun models(provider: AIProviderConfig, options: Map<String, String> = emptyMap()): List<ModelMetadata>
}
