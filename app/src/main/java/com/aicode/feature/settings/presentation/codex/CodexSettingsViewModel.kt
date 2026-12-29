package com.aicode.feature.settings.presentation.codex

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.R
import com.aicode.feature.agent.domain.codex.CodexConnection
import com.aicode.feature.agent.domain.codex.CodexOptions
import com.aicode.feature.agent.domain.codex.CodexProvider
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.feature.settings.data.repository.CodexProviderRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.net.URI
import java.util.UUID
import javax.inject.Inject

data class CodexProviderDraft(
    val id: String = CodexProvider.PREFIX + UUID.randomUUID(),
    val name: String = "",
    val baseUrl: String = "",
    val apiKey: String = "",
    val models: String = "",
    val enabled: Boolean = true,
    val options: Map<String, String> = emptyMap()
) {
    fun provider(): AIProviderConfig {
        val modelList = models.split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return AIProviderConfig(
            id = id, name = name.trim(), type = ProviderType.OPENAI,
            apiKey = apiKey.filterNot { it.isWhitespace() }, baseUrl = baseUrl.trim().trimEnd('/'),
            defaultModel = modelList.firstOrNull().orEmpty(), models = modelList,
            isEnabled = enabled, useResponseApi = true
        )
    }
}

@HiltViewModel
class CodexSettingsViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val repository: CodexProviderRepository,
    private val connection: CodexConnection
) : ViewModel() {
    val providers = repository.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val mutableDraft = MutableStateFlow<CodexProviderDraft?>(null)
    val draft = mutableDraft.asStateFlow()
    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()
    private val mutableError = MutableStateFlow<String?>(null)
    val error = mutableError.asStateFlow()
    val available: Boolean get() = connection.available

    fun edit(provider: AIProviderConfig? = null) = action {
        mutableDraft.value = if (provider == null) CodexProviderDraft() else CodexProviderDraft(
            id = provider.id, name = provider.name, baseUrl = provider.baseUrl, apiKey = provider.apiKey,
            models = provider.models.joinToString("\n"), enabled = provider.isEnabled, options = repository.options(provider.id)
        )
    }

    fun update(transform: (CodexProviderDraft) -> CodexProviderDraft) {
        if (!mutableBusy.value) mutableDraft.update { it?.let(transform) }
        mutableError.value = null
    }

    fun dismissEditor() {
        if (!mutableBusy.value) mutableDraft.value = null
        mutableError.value = null
    }

    fun save() = action {
        val current = requireNotNull(mutableDraft.value)
        val provider = current.provider()
        validate(provider, true)
        validateOptions(current.options)
        repository.save(provider, current.options)
        mutableDraft.value = null
    }

    fun fetchModels() = action {
        val current = requireNotNull(mutableDraft.value)
        val provider = current.provider()
        validate(provider, false)
        validateOptions(current.options)
        val models = connection.models(provider, current.options)
        check(models.isNotEmpty()) { context.getString(R.string.codex_no_models) }
        repository.saveMetadata(provider.id, models)
        mutableDraft.value = current.copy(models = models.joinToString("\n") { it.id })
    }

    fun delete(id: String) = action { repository.delete(id) }
    fun setEnabled(id: String, enabled: Boolean) = action { repository.setEnabled(id, enabled) }

    private fun validateOptions(options: Map<String, String>) {
        require(runCatching { CodexOptions.validate(options) }.isSuccess) { context.getString(R.string.codex_invalid_options) }
    }

    private fun validate(provider: AIProviderConfig, requireModels: Boolean) {
        val uri = runCatching { URI(provider.baseUrl) }.getOrNull()
        require(provider.name.isNotBlank() && provider.hasUsableApiKey && uri?.host != null &&
            uri.scheme in listOf("https", "http") && uri.userInfo == null && uri.query == null && uri.fragment == null &&
            (!requireModels || provider.models.isNotEmpty())) { context.getString(R.string.codex_invalid_provider) }
    }

    private fun action(block: suspend () -> Unit) {
        if (mutableBusy.value) return
        mutableBusy.value = true
        mutableError.value = null
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutableError.value = failure.message ?: context.getString(R.string.codex_turn_failed)
            } finally {
                mutableBusy.value = false
            }
        }
    }
}
