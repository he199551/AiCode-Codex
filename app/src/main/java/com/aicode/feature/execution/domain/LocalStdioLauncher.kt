package com.aicode.feature.execution.domain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

interface LocalStdioLauncher {
    fun environmentKey(): String
    suspend fun start(program: String, arguments: List<String>, workspace: String?, environment: Map<String, String>): Process
}

@Singleton
class ContainerStdioLauncher @Inject constructor(
    private val engine: LinuxContainerEngine
) : LocalStdioLauncher {
    override fun environmentKey(): String = engine.stdioEnvironmentKey()

    override suspend fun start(
        program: String,
        arguments: List<String>,
        workspace: String?,
        environment: Map<String, String>
    ): Process {
        engine.ensureInstalled()
        return withContext(Dispatchers.IO) {
            engine.startStdioProcess(program, arguments, workspace, environment, workingDir = if (workspace == null) "/root" else "/root/workspace")
        }
    }
}
