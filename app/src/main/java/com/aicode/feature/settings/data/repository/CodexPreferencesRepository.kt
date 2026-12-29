package com.aicode.feature.settings.data.repository

import android.content.Context
import com.aicode.feature.agent.domain.codex.CodexOptions
import com.aicode.feature.agent.domain.codex.CodexPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CodexPreferencesRepository @Inject constructor(
    @param:ApplicationContext context: Context
) : CodexPreferences {
    private val preferences = context.getSharedPreferences("codex_options", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun options(providerId: String): Map<String, String> = withContext(Dispatchers.IO) {
        CodexOptions.migrate(json.decodeFromString<Map<String, String>>(preferences.getString(providerId, "{}") ?: "{}"))
    }

    override suspend fun saveOptions(providerId: String, options: Map<String, String>) = withContext(Dispatchers.IO) {
        CodexOptions.validate(options)
        check(preferences.edit().putString(providerId, json.encodeToString(options.filterValues { it.isNotBlank() })).commit())
    }

    override suspend fun remove(providerId: String) = withContext(Dispatchers.IO) {
        check(preferences.edit().remove(providerId).commit())
    }
}
