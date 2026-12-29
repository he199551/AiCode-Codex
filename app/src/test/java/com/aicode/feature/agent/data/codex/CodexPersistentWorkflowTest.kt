package com.aicode.feature.agent.data.codex

import android.content.Context
import com.aicode.feature.agent.domain.codex.CodexPreferences
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentMode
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
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class CodexPersistentWorkflowTest {
    @Test
    fun consecutiveTurnsReuseInitializationButRefreshThreadPermissionsAndUsage() = runBlocking {
        Fixture().use { fixture ->
            assertTrue(fixture.run().last() is AgentEvent.Completed)
            val staleState = requireNotNull(CodexThreadState.decode(fixture.savedState)).copy(usage = CodexUsage()).encode()
            assertTrue(fixture.run(AgentMode.PLAN, staleState).last() is AgentEvent.Completed)
            assertEquals(1, fixture.processes.size)
            assertEquals(1, fixture.methods.count { it == "initialize" })
            assertEquals(1, fixture.methods.count { it == "thread/start" })
            assertEquals(1, fixture.methods.count { it == "thread/resume" })
            assertEquals("read-only", fixture.resumes.single()["sandbox"]?.jsonPrimitive?.content)
            assertEquals("App prompt PLAN", fixture.resumes.single()["baseInstructions"]?.jsonPrimitive?.content)
            assertEquals(listOf(10, 10), fixture.calls.map { it.inputTokens })
            assertEquals(CodexUsage(20, 6, 4), CodexThreadState.decode(fixture.savedState)?.usage)
            coVerify(exactly = 1) { fixture.inputs.build(any(), any(), true) }
            coVerify(exactly = 1) { fixture.inputs.build(any(), any(), false) }
            assertTrue(fixture.processes.single().isAlive)
        }
    }

    @Test
    fun staleCallbacksAndCompletionCannotExecuteToolsOrFinishTheNextTurn() = runBlocking {
        Fixture(staleEvents = true).use { fixture ->
            fixture.run()
            val events = fixture.run()
            assertTrue(events.last() is AgentEvent.Completed)
            assertEquals("OK 2", events.filterIsInstance<AgentEvent.AssistantText>().single().content)
            coVerify(exactly = 0) { fixture.bridge.execute(any(), any(), any(), any()) }
            assertEquals(listOf(10, 10), fixture.calls.map { it.inputTokens })
        }
    }

    @Test
    fun confirmedInterruptPreservesTheProcessForTheNextUserTurn() = runBlocking {
        Fixture(holdFirst = true).use { fixture ->
            val job = launch(BackendExecutionContext.bind(fixture.backend)) {
                fixture.workflow.executeEvents("request", fixture.context(), emptyList()).collect {
                    if (it is AgentEvent.ReasoningDelta) fixture.started.complete(Unit)
                }
            }
            withTimeout(5_000) { fixture.started.await() }
            job.cancelAndJoin()
            assertTrue(fixture.run().last() is AgentEvent.Completed)
            assertEquals(1, fixture.processes.size)
            assertEquals(1, fixture.methods.count { it == "turn/interrupt" })
            assertEquals(2, fixture.methods.count { it == "turn/start" })
            assertEquals(10, fixture.calls.single().inputTokens)
        }
    }

    @Test
    fun interruptAcknowledgementWithoutCompletionDiscardsTheConnection() = runBlocking {
        Fixture(holdFirst = true, confirmInterrupt = false).use { fixture ->
            val job = launch(BackendExecutionContext.bind(fixture.backend)) {
                fixture.workflow.executeEvents("request", fixture.context(), emptyList()).collect {
                    if (it is AgentEvent.ReasoningDelta) fixture.started.complete(Unit)
                }
            }
            withTimeout(5_000) { fixture.started.await() }
            job.cancelAndJoin()
            assertFalse(fixture.processes.first().isAlive)
            assertTrue(fixture.run().last() is AgentEvent.Completed)
            assertEquals(2, fixture.processes.size)
            assertEquals(2, fixture.methods.count { it == "turn/start" })
        }
    }

    private class Fixture(
        private val holdFirst: Boolean = false,
        private val confirmInterrupt: Boolean = true,
        private val staleEvents: Boolean = false
    ) : Closeable {
        private val provider = AIProviderConfig("builtin:codex:test", "Test", ProviderType.OPENAI, "key", baseUrl = "https://example.test/v1", defaultModel = "model")
        private val runtime = mockk<CodexRuntime>()
        private val providers = mockk<AIProviderRepository>()
        private val preferences = mockk<CodexPreferences>()
        private val metadata = mockk<ModelMetadataSource>()
        private val prompt = mockk<SystemPromptProvider>()
        private val backends = mockk<ExecutionBackendRegistry>()
        private val persistence = mockk<TurnPersistence>(relaxed = true)
        private val turns = AtomicInteger()
        val backend = mockk<ExecutionBackend>(relaxed = true)
        val bridge = mockk<CodexToolBridge>()
        val inputs = mockk<CodexInputs>()
        val processes = CopyOnWriteArrayList<CodexTestProcess>()
        val methods = CopyOnWriteArrayList<String>()
        val resumes = CopyOnWriteArrayList<JsonObject>()
        val calls = CopyOnWriteArrayList<LlmCallStats>()
        val started = CompletableDeferred<Unit>()
        @Volatile var savedState: String? = null
        private val pool = CodexSessionPool(runtime)
        val workflow = CodexAgentWorkflow(mockk<Context>(relaxed = true), pool, providers, preferences, metadata, prompt, bridge, inputs, backends)

        init {
            every { backend.id } returns ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
            every { backend.instanceId } returns "local"
            every { backend.environmentCacheKey() } returns "local-environment"
            every { backends.currentBackend() } returns backend
            every { runtime.environmentKey() } returns "launch-environment"
            coEvery { providers.getProviderById(provider.id) } returns provider
            coEvery { preferences.options(provider.id) } returns emptyMap()
            coEvery { metadata.resolve(any(), any(), any()) } returns ModelMetadata("model", contextTokens = 1_000, supportsReasoning = true, reasoningLevels = listOf("high"))
            coEvery { prompt.build(any()) } answers { "App prompt " + firstArg<AgentContext>().permissionMode.name }
            every { bridge.schemas(any()) } returns JsonArray(emptyList())
            coEvery { inputs.build(any(), any(), any()) } returns JsonArray(emptyList())
            coEvery { persistence.persistWorkflowState(any()) } answers { savedState = firstArg(); Unit }
            coEvery { persistence.recordLlmCall(any()) } answers { calls.add(firstArg()); Unit }
            coEvery { runtime.start(any(), any(), any()) } answers {
                val process = CodexTestProcess()
                processes.add(process)
                process.serve { request -> handle(process, request) }
                CodexRpcClient(process, CodexClientIdentity("1.2.3"))
            }
        }

        fun context(mode: AgentMode = AgentMode.BUILD, state: String? = savedState) = AgentContext(
            null, null, "/project", null, reasoningEffort = "high", turn = WorkflowTurnContext(
                "run", SessionRef.Room("session"), provider.id, provider.defaultModel, state, mode, persistence
            )
        )

        suspend fun run(mode: AgentMode = AgentMode.BUILD, state: String? = savedState): List<AgentEvent> =
            withContext(BackendExecutionContext.bind(backend)) {
                withTimeout(5_000) { workflow.executeEvents("request", context(mode, state), emptyList()).toList() }
            }

        private fun handle(process: CodexTestProcess, request: JsonObject) {
            val method = request["method"]?.jsonPrimitive?.content ?: return
            methods.add(method)
            when (method) {
                "initialize" -> process.result(request, buildJsonObject {})
                "thread/start", "thread/resume" -> {
                    if (method == "thread/resume") resumes.add(request.getValue("params").jsonObject)
                    process.result(request, buildJsonObject { putJsonObject("thread") { put("id", "thread") } })
                }
                "turn/start" -> {
                    val number = turns.incrementAndGet()
                    process.result(request, buildJsonObject { putJsonObject("turn") { put("id", "turn-$number") } })
                    if (staleEvents && number > 1) {
                        completed(process, "turn-${number - 1}", "completed")
                        process.send(buildJsonObject {
                            put("id", "stale-call")
                            put("method", "item/tool/call")
                            putJsonObject("params") { put("threadId", "thread"); put("turnId", "turn-${number - 1}") }
                        })
                    }
                    usage(process, number)
                    if (holdFirst && number == 1) {
                        process.send(buildJsonObject {
                            put("method", "item/reasoning/summaryTextDelta")
                            putJsonObject("params") { put("threadId", "thread"); put("turnId", "turn-$number"); put("itemId", "reasoning"); put("delta", "Working") }
                        })
                    } else {
                        process.send(buildJsonObject {
                            put("method", "item/completed")
                            putJsonObject("params") {
                                put("threadId", "thread"); put("turnId", "turn-$number")
                                putJsonObject("item") { put("id", "message-$number"); put("type", "agentMessage"); put("text", "OK $number") }
                            }
                        })
                        completed(process, "turn-$number", "completed")
                    }
                }
                "turn/interrupt" -> {
                    process.result(request, buildJsonObject {})
                    if (confirmInterrupt) {
                        usage(process, turns.get())
                        completed(process, request.getValue("params").jsonObject.getValue("turnId").jsonPrimitive.content, "interrupted")
                    }
                }
            }
        }

        private fun usage(process: CodexTestProcess, number: Int) = process.send(buildJsonObject {
            put("method", "thread/tokenUsage/updated")
            putJsonObject("params") {
                put("threadId", "thread")
                putJsonObject("tokenUsage") { put("total", CodexUsage(number * 10, number * 3, number * 2).toJson()); put("last", CodexUsage(10, 3, 2).toJson()) }
            }
        })

        private fun completed(process: CodexTestProcess, id: String, status: String) = process.send(buildJsonObject {
            put("method", "turn/completed")
            putJsonObject("params") { put("threadId", "thread"); putJsonObject("turn") { put("id", id); put("status", status) } }
        })

        override fun close() {
            pool.close()
            processes.forEach { it.destroy() }
        }
    }
}
