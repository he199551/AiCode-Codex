package com.aicode.feature.agent.data.codex

import android.content.Context
import com.aicode.feature.agent.domain.codex.CodexPreferences
import com.aicode.feature.agent.domain.model.*
import com.aicode.feature.agent.domain.prompt.SystemPromptProvider
import com.aicode.feature.agent.domain.provider.ModelMetadataSource
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.feature.agent.domain.repository.AIProviderRepository
import com.aicode.feature.agent.domain.workflow.*
import com.aicode.feature.execution.domain.*
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class CodexAgentWorkflowTest {
    @Test
    fun missingEmptyRolloutRestartsFromAppHistoryAndPersistsUsageAndSelectedEffort() =
        verifySelectedEffort("xhigh", listOf("low", "medium", "high"), "high")

    @Test
    fun newModelEffortsArePreservedWithoutSilentDowngrade() {
        listOf("max", "ultra", "persistent").forEach { effort ->
            verifySelectedEffort(effort, listOf("low", "medium", "high", "xhigh", "max", "ultra", "persistent"), effort)
        }
    }

    private fun verifySelectedEffort(requested: String, supported: List<String>, expected: String) = runBlocking {
        val provider = AIProviderConfig("builtin:codex:test", "Test", ProviderType.OPENAI, "key", baseUrl = "https://example.test/v1", defaultModel = "gpt-5.3-codex", useResponseApi = true)
        val runtime = mockk<CodexRuntime>()
        val providers = mockk<AIProviderRepository>()
        val preferences = mockk<CodexPreferences>()
        val metadata = mockk<ModelMetadataSource>()
        val prompt = mockk<SystemPromptProvider>()
        val bridge = mockk<CodexToolBridge>()
        val inputs = mockk<CodexInputs>()
        val backends = mockk<ExecutionBackendRegistry>()
        val backend = mockk<ExecutionBackend>(relaxed = true)
        val persistence = mockk<TurnPersistence>(relaxed = true)
        val process = CodexTestProcess()
        val methods = CopyOnWriteArrayList<String>()
        val turnParameters = CompletableDeferred<JsonObject>()
        every { backend.id } returns ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
        every { backend.instanceId } returns "local"
        every { backend.environmentCacheKey() } returns "local-env"
        every { backends.currentBackend() } returns backend
        every { runtime.environmentKey() } returns "local-environment"
        coEvery { runtime.start(any(), any(), any()) } returns CodexRpcClient(process, CodexClientIdentity("1.2.3"))
        coEvery { providers.getProviderById(provider.id) } returns provider
        coEvery { preferences.options(provider.id) } returns emptyMap()
        coEvery { prompt.build(any()) } returns "App prompt"
        coEvery { metadata.resolve(provider.id, provider.type, provider.defaultModel) } returns ModelMetadata(
            provider.defaultModel, contextTokens = 1000, supportsReasoning = true,
            reasoningLevels = supported
        )
        every { bridge.schemas(any()) } returns JsonArray(emptyList())
        coEvery { inputs.build(any(), any(), true) } returns buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", "restored history") }) }
        val signature = CodexToolNames.wireName("[]")
        val state = CodexThreadState("empty-rollout", provider.id, "/project", signature)
        process.serve { request ->
            val method = request["method"]?.jsonPrimitive?.content.orEmpty()
            methods.add(method)
            when (method) {
                "initialize" -> process.result(request, buildJsonObject {})
                "thread/resume" -> process.send(buildJsonObject {
                    put("id", request.getValue("id"))
                    putJsonObject("error") { put("code", -32600); put("message", "no rollout found for thread id empty-rollout") }
                })
                "thread/start" -> process.result(request, buildJsonObject { putJsonObject("thread") { put("id", "new-thread") } })
                "turn/start" -> {
                    turnParameters.complete(request.getValue("params").jsonObject)
                    process.result(request, buildJsonObject { putJsonObject("turn") { put("id", "turn") } })
                    process.send(buildJsonObject {
                        put("method", "thread/tokenUsage/updated")
                        putJsonObject("params") { put("threadId", "new-thread"); putJsonObject("tokenUsage") {
                            put("total", CodexUsage(10, 3, 2).toJson()); put("last", CodexUsage(10, 3, 2).toJson())
                        } }
                    })
                    process.send(buildJsonObject {
                        put("method", "item/completed")
                        putJsonObject("params") { put("threadId", "new-thread"); putJsonObject("item") { put("id", "message"); put("type", "agentMessage"); put("text", "OK") } }
                    })
                    process.send(buildJsonObject {
                        put("method", "turn/completed")
                        putJsonObject("params") { put("threadId", "new-thread"); putJsonObject("turn") { put("id", "turn"); put("status", "completed") } }
                    })
                }
            }
        }
        CodexSessionPool(runtime).use { pool ->
            val workflow = CodexAgentWorkflow(mockk<Context>(relaxed = true), pool, providers, preferences, metadata, prompt, bridge, inputs, backends)
            val context = AgentContext(null, null, "/project", null, reasoningEffort = requested, fastMode = true, turn = WorkflowTurnContext(
                "run", SessionRef.Room("session"), provider.id, provider.defaultModel, state.encode(), AgentMode.BUILD, persistence
            ))
            val events = withContext(BackendExecutionContext.bind(backend)) { withTimeout(10_000) { workflow.executeEvents("request", context, emptyList()).toList() } }
            assertTrue(events.last() is AgentEvent.Completed)
            assertTrue(methods.indexOf("thread/resume") < methods.indexOf("thread/start"))
            assertEquals(expected, turnParameters.await()["effort"]?.jsonPrimitive?.content)
            assertEquals("fast", turnParameters.await()["serviceTier"]?.jsonPrimitive?.content)
            coVerify { inputs.build("request", context, true) }
            coVerify { persistence.recordLlmCall(match { it.inputTokens == 10 && it.outputTokens == 3 && it.reasoningEffort == expected }) }
            coVerify { persistence.persistWorkflowState(match { CodexThreadState.decode(it)?.usage == CodexUsage(10, 3, 2) }) }
        }
    }
}
