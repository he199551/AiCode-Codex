package com.aicode.feature.agent.data.codex

import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.feature.agent.domain.workflow.SessionRef
import com.aicode.feature.execution.domain.BackendExecutionBinding
import com.aicode.feature.execution.domain.ExecutionBackend
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CodexSessionPoolTest {
    private val provider = AIProviderConfig("builtin:codex:test", "Test", ProviderType.OPENAI, "key", baseUrl = "https://example.test/v1", defaultModel = "model")
    private val backend = mockk<ExecutionBackend>(relaxed = true)
    private val runtime = mockk<CodexRuntime>()
    private val clients = mutableListOf<CodexRpcClient>()
    private val binding: BackendExecutionBinding get() = BackendExecutionBinding(backend)

    init {
        every { backend.instanceId } returns "local"
        every { backend.environmentCacheKey() } returns "revision-1"
        every { runtime.environmentKey() } returns "environment-1"
        coEvery { runtime.start(any(), any(), any()) } answers {
            mockk<CodexRpcClient>(relaxed = true).also {
                every { it.isAlive } returns true
                clients.add(it)
            }
        }
    }

    @Test
    fun consecutiveTurnsReuseOneInitializedClient() = runTest {
        CodexSessionPool(runtime, backgroundScope, 1_000, 2).use { pool ->
            val session = SessionRef.Room("session")
            val first = pool.acquire(session, provider, "/project", emptyMap(), binding)
            assertFalse(first.reused)
            first.release(true)
            val second = pool.acquire(session, provider, "/project", emptyMap(), binding)
            assertTrue(second.reused)
            assertSame(first.client, second.client)
            coVerify(exactly = 1) { runtime.start(any(), any(), any()) }
            coVerify(exactly = 1) { first.client.initialize() }
            coVerify(exactly = 2) { first.client.discardPendingMessages() }
            second.release(true)
        }
    }

    @Test
    fun sessionsAreIsolatedAndCancelledWaitersDoNotCloseTheOwner() = runTest {
        CodexSessionPool(runtime, backgroundScope, 1_000, 2).use { pool ->
            val session = SessionRef.Room("same-id")
            val first = pool.acquire(session, provider, "/project", emptyMap(), binding)
            val waiting = async { pool.acquire(session, provider, "/project", emptyMap(), binding) }
            runCurrent()
            assertFalse(waiting.isCompleted)
            val other = pool.acquire(SessionRef.External("plugin", "same-id"), provider, "/project", emptyMap(), binding)
            assertNotSame(first.client, other.client)
            waiting.cancelAndJoin()
            verify(exactly = 0) { first.client.close() }
            first.release(true)
            val next = pool.acquire(session, provider, "/project", emptyMap(), binding)
            assertSame(first.client, next.client)
            next.release(true)
            other.release(true)
        }
    }

    @Test
    fun waitingTurnsAcquireTheLeaseOnlyAfterThePreviousTurnReleasesIt() = runTest {
        CodexSessionPool(runtime, backgroundScope, 1_000, 2).use { pool ->
            val session = SessionRef.Room("session")
            val first = pool.acquire(session, provider, "/project", emptyMap(), binding)
            val waiting = async { pool.acquire(session, provider, "/project", emptyMap(), binding) }
            runCurrent()
            assertFalse(waiting.isCompleted)
            first.release(true)
            val second = waiting.await()
            assertSame(first.client, second.client)
            second.release(true)
        }
    }

    @Test
    fun providerOptionsWorkspaceAndBackendRevisionChangesReplaceTheProcess() = runTest {
        CodexSessionPool(runtime, backgroundScope, 1_000, 2).use { pool ->
            val session = SessionRef.Room("session")
            pool.acquire(session, provider, "/project", emptyMap(), binding).release(true)
            val rotated = provider.copy(apiKey = "rotated-key")
            pool.acquire(session, rotated, "/project", emptyMap(), binding).release(true)
            val options = mapOf("model_verbosity" to "low")
            pool.acquire(session, rotated, "/project", options, binding).release(true)
            pool.acquire(session, rotated, "/other-project", options, binding).release(true)
            every { backend.environmentCacheKey() } returns "revision-2"
            pool.acquire(session, rotated, "/other-project", options, binding).release(true)
            assertEquals(5, clients.size)
            clients.dropLast(1).forEach { client -> verify(exactly = 1) { client.close() } }
        }
    }

    @Test
    fun launchEnvironmentChangesInvalidateTheClientEvenWhenTheBackendIsUnchanged() = runTest {
        CodexSessionPool(runtime, backgroundScope, 1_000, 2).use { pool ->
            val session = SessionRef.Room("session")
            pool.acquire(session, provider, "/project", emptyMap(), binding).release(true)
            every { runtime.environmentKey() } returns "environment-2"
            pool.acquire(session, provider, "/project", emptyMap(), binding).release(true)
            assertEquals(2, clients.size)
            verify(exactly = 1) { clients.first().close() }
        }
    }

    @Test
    fun deadAndUnconfirmedClientsAreNotReused() = runTest {
        CodexSessionPool(runtime, backgroundScope, 1_000, 2).use { pool ->
            val session = SessionRef.Room("session")
            val first = pool.acquire(session, provider, "/project", emptyMap(), binding)
            first.release(true)
            every { first.client.isAlive } returns false
            val second = pool.acquire(session, provider, "/project", emptyMap(), binding)
            assertFalse(second.reused)
            second.release(false)
            val third = pool.acquire(session, provider, "/project", emptyMap(), binding)
            assertFalse(third.reused)
            assertEquals(3, clients.size)
            third.release(true)
        }
    }

    @Test
    fun idleLimitEvictsTheLeastRecentlyUsedClientAndTimeoutNeverClosesActiveLeases() = runTest {
        // 等待真实 IO 时 runTest 会自动快进，回收时钟单独推进才能验证到期边界。
        val idleClock = TestCoroutineScheduler()
        val idleScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(idleClock))
        CodexSessionPool(runtime, idleScope, 1_000, 2).use { pool ->
            val first = pool.acquire(SessionRef.Room("first"), provider, "/project", emptyMap(), binding)
            first.release(true)
            val second = pool.acquire(SessionRef.Room("second"), provider, "/project", emptyMap(), binding)
            second.release(true)
            pool.acquire(SessionRef.Room("first"), provider, "/project", emptyMap(), binding).release(true)
            val third = pool.acquire(SessionRef.Room("third"), provider, "/project", emptyMap(), binding)
            third.release(true)
            verify(exactly = 1) { second.client.close() }
            verify(exactly = 0) { first.client.close() }
            val active = pool.acquire(SessionRef.Room("active"), provider, "/project", emptyMap(), binding)
            idleClock.runCurrent()
            idleClock.advanceTimeBy(999)
            idleClock.runCurrent()
            verify(exactly = 0) { first.client.close() }
            verify(exactly = 0) { third.client.close() }
            idleClock.advanceTimeBy(1)
            idleClock.runCurrent()
            verify(exactly = 1) { first.client.close() }
            verify(exactly = 1) { third.client.close() }
            verify(exactly = 0) { active.client.close() }
            active.release(false)
        }
    }

    @Test
    fun cancelledExpirationCannotEvictAReusedSessionBeforeItsNewDeadline() = runBlocking {
        val idleClock = TestCoroutineScheduler()
        val idleScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(idleClock))
        CodexSessionPool(runtime, idleScope, 1_000, 2).use { pool ->
            val session = SessionRef.Room("session")
            val first = pool.acquire(session, provider, "/project", emptyMap(), binding)
            first.release(true)
            idleClock.runCurrent()
            idleClock.advanceTimeBy(1_000)
            val lock = requireNotNull(CodexSessionPool::class.java.getDeclaredField("lock").apply { isAccessible = true }.get(pool))
            val expiration = Thread { idleClock.runCurrent() }.apply { isDaemon = true }
            synchronized(lock) {
                expiration.start()
                val deadline = System.nanoTime() + 5_000_000_000L
                while (expiration.state != Thread.State.BLOCKED && expiration.isAlive && System.nanoTime() < deadline) {
                    Thread.yield()
                }
                assertEquals(Thread.State.BLOCKED, expiration.state)
                val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                    pool.acquire(session, provider, "/project", emptyMap(), binding)
                }
                assertTrue(waiting.isCompleted)
                val second = waiting.getCompleted()
                assertSame(first.client, second.client)
                second.release(true)
            }
            expiration.join(5_000)
            assertFalse(expiration.isAlive)
            verify(exactly = 0) { first.client.close() }
            idleClock.advanceTimeBy(999)
            idleClock.runCurrent()
            verify(exactly = 0) { first.client.close() }
            idleClock.advanceTimeBy(1)
            idleClock.runCurrent()
            verify(exactly = 1) { first.client.close() }
        }
    }

    @Test
    fun failedInitializationReleasesTheSessionForTheNextAttempt() = runTest {
        val broken = mockk<CodexRpcClient>(relaxed = true)
        coEvery { broken.initialize() } throws IllegalStateException("initialization failed")
        val healthy = mockk<CodexRpcClient>(relaxed = true)
        every { healthy.isAlive } returns true
        coEvery { runtime.start(any(), any(), any()) } returnsMany listOf(broken, healthy)
        CodexSessionPool(runtime, backgroundScope, 1_000, 2).use { pool ->
            val session = SessionRef.Room("session")
            assertTrue(runCatching { pool.acquire(session, provider, "/project", emptyMap(), binding) }.isFailure)
            verify(exactly = 1) { broken.close() }
            val next = pool.acquire(session, provider, "/project", emptyMap(), binding)
            assertFalse(next.reused)
            next.release(true)
        }
    }

    @Test
    fun cancellationDuringInitializationClosesTheClientAndUnlocksTheSession() = runTest {
        val entered = CompletableDeferred<Unit>()
        val initializing = mockk<CodexRpcClient>(relaxed = true)
        coEvery { initializing.initialize() } coAnswers { entered.complete(Unit); awaitCancellation() }
        val healthy = mockk<CodexRpcClient>(relaxed = true)
        every { healthy.isAlive } returns true
        coEvery { runtime.start(any(), any(), any()) } returnsMany listOf(initializing, healthy)
        CodexSessionPool(runtime, backgroundScope, 1_000, 2).use { pool ->
            val session = SessionRef.Room("session")
            val waiting = async { pool.acquire(session, provider, "/project", emptyMap(), binding) }
            entered.await()
            waiting.cancelAndJoin()
            verify(exactly = 1) { initializing.close() }
            pool.acquire(session, provider, "/project", emptyMap(), binding).release(true)
        }
    }
}
