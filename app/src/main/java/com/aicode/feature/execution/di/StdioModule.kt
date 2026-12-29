package com.aicode.feature.execution.di

import com.aicode.feature.execution.domain.ContainerStdioLauncher
import com.aicode.feature.execution.domain.LocalStdioLauncher
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class StdioModule {
    @Binds
    abstract fun bindLocalStdioLauncher(launcher: ContainerStdioLauncher): LocalStdioLauncher
}
