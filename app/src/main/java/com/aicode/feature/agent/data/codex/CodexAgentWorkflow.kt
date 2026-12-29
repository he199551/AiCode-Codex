package com.aicode.feature.agent.data.codex

import android.content.Context
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.provider.ModelMetadataSource
import com.aicode.feature.agent.domain.provider.ReasoningResolver
import com.aicode.feature.agent.domain.provider.reasoningProtocolOf
import com.aicode.feature.agent.domain.provider.toReasoningCapability
import com.aicode.feature.agent.domain.model.ReasoningWire
import com.aicode.feature.agent.domain.codex.CodexPreferences
import com.aicode.feature.agent.domain.codex.CodexProvider
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.prompt.SystemPromptProvider
import com.aicode.feature.agent.domain.repository.AIProviderRepository
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.workflow.*
import com.aicode.feature.execution.domain.BackendExecutionContext
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CodexAgentWorkflow @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val sessions: CodexSessionPool,
    private val providers: AIProviderRepository,
    private val preferences: CodexPreferences,
    private val metadataSource: ModelMetadataSource,
    private val promptProvider: SystemPromptProvider,
    private val toolBridge: CodexToolBridge,
    private val inputs: CodexInputs,
    private val backends: ExecutionBackendRegistry
) : AgentWorkflow {
    override fun executeEvents(userRequest: String, context: AgentContext, tools: List<AgentTool>): Flow<AgentEvent> = channelFlow {
        var lease: CodexSessionPool.Lease? = null
        var reusable = false
        var cancelled = false
        var threadId: String? = null
        var activeTurnId: String? = null
        var currentContext = context
        var state: CodexThreadState? = null
        var events: CodexEventMapper? = null
        try {
            val binding = requireNotNull(BackendExecutionContext.binding())
            check(binding.backendId == ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID) { appContext.getString(R.string.codex_local_only) }
            val turn = requireNotNull(context.turn)
            val provider = requireNotNull(turn.providerId?.let { providers.getProviderById(it) })
            check(CodexProvider.isCodex(provider.id) && provider.isEnabled && provider.hasUsableApiKey) { appContext.getString(R.string.codex_invalid_provider) }
            val selectedModel = turn.model?.takeIf { it.isNotBlank() } ?: provider.effectiveModel
            val options = preferences.options(provider.id)
            binding.checkActive(backends)
            val acquireStarted = System.nanoTime()
            val acquired = sessions.acquire(turn.sessionRef, provider, context.projectRoot, options, binding)
            lease = acquired
            val connection = acquired.client
            val connectedAt = System.nanoTime()
            val toolSchemas = toolBridge.schemas(tools)
            val toolSignature = CodexToolNames.wireName(toolSchemas.toString())
            val stored = CodexThreadState.decode(turn.workflowState)?.takeIf { it.matches(provider.id, context.projectRoot, toolSignature) }
            var resumed = stored != null
            threadId = stored?.threadId
            suspend fun openThread(): JsonObject = connection.request(if (threadId == null) "thread/start" else "thread/resume", buildJsonObject {
                threadId?.let { put("threadId", it) }
                put("cwd", "/root/workspace")
                put("model", selectedModel)
                put("modelProvider", "aicode")
                put("approvalPolicy", options["approval_policy"] ?: "on-request")
                put("sandbox", if (context.permissionMode == AgentMode.PLAN) "read-only" else options["sandbox_mode"] ?: "workspace-write")
                put("baseInstructions", promptProvider.build(context))
                put("developerInstructions", "Use only the supplied AiCode tools for commands, files, approvals, and user interaction. Native shell and patch tools are disabled in this host. Keep all work inside the selected workspace. AiCode enforces the current session mode for every tool call. In Code Mode, App tools return strings; image results append data:image/ URLs on separate lines. Forward those URLs with image(url), and use text() only for the remaining text. Never print base64 image data.")
                if (threadId == null) put("dynamicTools", toolSchemas)
            }).jsonObject
            val response = try {
                openThread()
            } catch (failure: CodexRpcException) {
                if (!resumed || failure.code != -32600 || !failure.message.orEmpty().contains("no rollout found")) throw failure
                resumed = false
                threadId = null
                openThread()
            }
            threadId = response.getValue("thread").jsonObject.getValue("id").jsonPrimitive.content
            FileLogger.d("Codex", "app-server reused=${acquired.reused} acquireMs=${(connectedAt - acquireStarted) / 1_000_000} threadMs=${(System.nanoTime() - connectedAt) / 1_000_000}")
            val baseline = if (resumed) connection.usageFor(requireNotNull(threadId)) ?: stored?.usage ?: CodexUsage() else CodexUsage()
            val threadState = CodexThreadState(requireNotNull(threadId), provider.id, context.projectRoot, toolSignature, baseline)
            state = threadState
            val mapper = CodexEventMapper(threadState.usage) { if (this@channelFlow.isActive) send(it) }
            events = mapper
            val metadata = metadataSource.resolve(provider.id, provider.type, selectedModel)
            val plan = ReasoningResolver.plan(reasoningProtocolOf(provider), selectedModel, context.reasoningEffort ?: options["model_reasoning_effort"], metadata.toReasoningCapability())
            val requestedEffort = context.reasoningEffort ?: options["model_reasoning_effort"]
            val effort = requestedEffort?.takeIf { it in metadata.reasoningLevels.orEmpty() } ?: when (val wire = plan.wire) {
                is ReasoningWire.Effort -> wire.value
                ReasoningWire.DisableEffortNone -> "none"
                else -> null
            }
            binding.checkActive(backends)
            val startedAt = System.currentTimeMillis()
            val started = connection.request("turn/start", buildJsonObject {
                put("threadId", threadId)
                put("model", selectedModel)
                effort?.let { put("effort", it) }
                put("serviceTier", if (context.fastMode) JsonPrimitive("fast") else JsonNull)
                put("input", inputs.build(userRequest, context, !resumed))
            }).jsonObject
            activeTurnId = started.getValue("turn").jsonObject.getValue("id").jsonPrimitive.content
            turn.persistence.persistWorkflowState(threadState.encode())
            var finished = false
            while (!finished) {
                val message = withTimeout(300_000) { connection.receive() }
                val method = message["method"]?.jsonPrimitive?.content ?: continue
                val parameters = message["params"]?.jsonObject ?: buildJsonObject {}
                val eventThread = parameters["threadId"]?.jsonPrimitive?.content
                val eventTurn = parameters["turnId"]?.jsonPrimitive?.content
                    ?: (parameters["turn"] as? JsonObject)?.get("id")?.jsonPrimitive?.content
                if ((eventThread != null && eventThread != threadId) || (eventTurn != null && eventTurn != activeTurnId)) {
                    message["id"]?.let { connection.reject(it) }
                    continue
                }
                if (message["id"] != null) {
                    when (method) {
                        "item/tool/call" -> {
                            mapper.flush(toolCalls = listOf(toolBridge.call(parameters, tools)))
                            binding.checkActive(backends)
                            val (updated, result) = toolBridge.execute(parameters, currentContext, tools) { send(it) }
                            currentContext = updated
                            connection.respond(message.getValue("id"), result)
                        }
                        "item/commandExecution/requestApproval", "item/fileChange/requestApproval" -> connection.respond(
                            message.getValue("id"), buildJsonObject { put("decision", "decline") }
                        )
                        else -> connection.reject(message.getValue("id"))
                    }
                    continue
                }
                mapper.accept(method, parameters)
                if (method == "turn/completed") {
                    val completed = parameters.getValue("turn").jsonObject
                    val status = completed.getValue("status").jsonPrimitive.content
                    mapper.flush(withUsage = true)
                    activeTurnId = null
                    reusable = true
                    finished = true
                    if (status == "completed") {
                        turn.persistence.recordLlmCall(LlmCallStats(
                            providerId = provider.id, model = selectedModel, kind = "chat",
                            inputTokens = mapper.inputTokens, outputTokens = mapper.outputTokens,
                            cachedInputTokens = mapper.cachedTokens,
                            durationMillis = (System.currentTimeMillis() - startedAt).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                            status = "success", createdAt = startedAt, reasoningEffort = effort
                        ))
                        send(AgentEvent.Completed)
                    } else {
                        val error = (completed["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.content
                        send(AgentEvent.Failed(error ?: mapper.failure ?: appContext.getString(R.string.codex_turn_failed)))
                    }
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            events?.flush(withUsage = true)
            send(AgentEvent.Failed(appContext.getString(R.string.codex_timeout)))
        } catch (error: CancellationException) {
            cancelled = true
            throw error
        } catch (error: Exception) {
            events?.flush(withUsage = true)
            send(AgentEvent.Failed(error.message ?: appContext.getString(R.string.codex_turn_failed)))
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                try {
                    val connection = lease?.client
                    if (connection != null && activeTurnId != null) {
                        val interrupted = runCatching {
                            withTimeout(2_000) {
                                connection.request("turn/interrupt", buildJsonObject { put("threadId", threadId); put("turnId", activeTurnId) }, 1_500)
                                while (true) {
                                    val message = connection.receive()
                                    val parameters = message["params"]?.jsonObject ?: continue
                                    val eventThread = parameters["threadId"]?.jsonPrimitive?.content
                                    val eventTurn = parameters["turnId"]?.jsonPrimitive?.content
                                        ?: (parameters["turn"] as? JsonObject)?.get("id")?.jsonPrimitive?.content
                                    if ((eventThread != null && eventThread != threadId) || (eventTurn != null && eventTurn != activeTurnId)) {
                                        message["id"]?.let { connection.reject(it) }
                                        continue
                                    }
                                    if (message["id"] != null) {
                                        connection.reject(message.getValue("id"))
                                        continue
                                    }
                                    when (message["method"]?.jsonPrimitive?.content) {
                                        "thread/tokenUsage/updated" -> events?.accept("thread/tokenUsage/updated", parameters)
                                        "turn/completed" -> if (parameters["turn"]?.jsonObject?.get("id")?.jsonPrimitive?.content == activeTurnId) break
                                    }
                                }
                            }
                        }.isSuccess
                        reusable = cancelled && interrupted
                    }
                    state?.let { previous ->
                        val usage = connection?.usageFor(previous.threadId) ?: events?.usage ?: previous.usage
                        runCatching { context.turn?.persistence?.persistWorkflowState(previous.copy(usage = usage).encode()) }
                    }
                } finally {
                    lease?.release(reusable)
                }
            }
        }
    }

    override suspend fun compactSession(sessionId: String, onEvent: suspend (AgentEvent) -> Unit): Boolean = false
    override suspend fun generateTitle(sessionId: String, request: String): String? = null
    override suspend fun generateCommitMessage(diff: String): String? = null
}
