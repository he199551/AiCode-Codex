package com.aicode.feature.settings.data.repository

import com.aicode.feature.agent.domain.codex.CodexPreferences
import com.aicode.feature.agent.domain.codex.CodexProvider
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.agent.domain.repository.AIProviderRepository
import com.aicode.feature.settings.data.local.CustomModelMetadataStore
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import javax.inject.Inject

class CodexProviderRepository @Inject constructor(
    private val providers: AIProviderRepository,
    private val preferences: CodexPreferences,
    private val metadataStore: CustomModelMetadataStore
) {
    fun observe() = providers.getAllProviders().map { entries -> entries.filter { CodexProvider.isCodex(it.id) } }
    suspend fun options(id: String) = preferences.options(id)
    suspend fun save(provider: AIProviderConfig, options: Map<String, String>) {
        val previous = preferences.options(provider.id)
        preferences.saveOptions(provider.id, options)
        try {
            providers.saveProvider(provider)
        } catch (failure: Exception) {
            withContext(NonCancellable) {
                runCatching { preferences.saveOptions(provider.id, previous) }.exceptionOrNull()?.let(failure::addSuppressed)
            }
            throw failure
        }
    }
    suspend fun delete(id: String) {
        providers.deleteProvider(id)
        preferences.remove(id)
    }
    suspend fun setEnabled(id: String, enabled: Boolean) = providers.setProviderEnabled(id, enabled)
    suspend fun saveMetadata(providerId: String, entries: List<ModelMetadata>) {
        entries.forEach { metadataStore.put(providerId, it.id, it) }
    }
}
