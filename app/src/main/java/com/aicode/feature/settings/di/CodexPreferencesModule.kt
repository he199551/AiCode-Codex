package com.aicode.feature.settings.di

import com.aicode.feature.agent.domain.codex.CodexPreferences
import com.aicode.feature.settings.data.repository.CodexPreferencesRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class CodexPreferencesModule {
    @Binds
    abstract fun bindCodexPreferences(repository: CodexPreferencesRepository): CodexPreferences
}
