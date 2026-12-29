package com.aicode.feature.agent.di

import com.aicode.feature.agent.data.codex.CodexAgentWorkflow
import com.aicode.feature.agent.data.codex.CodexModelService
import com.aicode.feature.agent.domain.codex.CodexConnection
import com.aicode.feature.agent.domain.codex.CodexProvider
import com.aicode.feature.agent.domain.workflow.BuiltinWorkflowRegistration
import com.aicode.feature.agent.domain.workflow.WorkflowCapabilities
import com.aicode.feature.agent.domain.workflow.WorkflowDescriptor
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

@Module
@InstallIn(SingletonComponent::class)
object CodexModule {
    @Provides
    fun codexConnection(service: CodexModelService): CodexConnection = service

    @Provides
    @IntoSet
    fun codexWorkflow(workflow: CodexAgentWorkflow): BuiltinWorkflowRegistration = BuiltinWorkflowRegistration(
        WorkflowDescriptor(CodexProvider.WORKFLOW_ID, "Codex", capabilities = WorkflowCapabilities(attachments = true)),
        workflow
    )
}
