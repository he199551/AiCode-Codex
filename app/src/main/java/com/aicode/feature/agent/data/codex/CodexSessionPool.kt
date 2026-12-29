package com.aicode.feature.agent.data.codex

import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.workflow.SessionRef
import com.aicode.feature.execution.domain.BackendExecutionBinding
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CodexSessionPool internal constructor(
    private val runtime: CodexRuntime,
    private val scope: CoroutineScope,
    private val idleTimeoutMillis: Long,
    private val maxIdleSessions: Int
) : Closeable {
    @Inject
    constructor(runtime: CodexRuntime) : this(runtime, CoroutineScope(SupervisorJob() + Dispatchers.IO), 300_000, 2)

    private class Identity(
        val provider: AIProviderConfig,
        val workspace: String,
        val options: Map<String, String>,
        val environment: String,
        val binding: BackendExecutionBinding
    ) {
        fun matches(other: Identity): Boolean = provider == other.provider && workspace == other.workspace &&
            options == other.options && environment == other.environment && binding.backend === other.binding.backend &&
            binding.instanceId == other.binding.instanceId && binding.environmentCacheKey == other.binding.environmentCacheKey
    }

    private class Entry {
        val mutex = Mutex()
        var users = 0
        var client: CodexRpcClient? = null
        var identity: Identity? = null
        var expiration: Job? = null
    }

    class Lease internal constructor(
        val client: CodexRpcClient,
        val reused: Boolean,
        private val onRelease: (Boolean) -> Unit
    ) {
        private val released = AtomicBoolean()

        fun release(reusable: Boolean) {
            if (released.compareAndSet(false, true)) onRelease(reusable)
        }
    }

    private val lock = Any()
    private val entries = linkedMapOf<SessionRef, Entry>()
    private var closed = false

    suspend fun acquire(
        session: SessionRef,
        provider: AIProviderConfig,
        workspace: String,
        options: Map<String, String>,
        binding: BackendExecutionBinding
    ): Lease {
        val entry = synchronized(lock) {
            check(!closed) { "Codex session pool is closed" }
            entries.getOrPut(session) { Entry() }.also {
                it.users++
                it.expiration?.cancel()
                it.expiration = null
            }
        }
        var acquired = false
        try {
            entry.mutex.lock()
            acquired = true
            check(synchronized(lock) { !closed }) { "Codex session pool is closed" }
            val identity = Identity(provider, workspace, options.toMap(), runtime.environmentKey(), binding)
            val reused = entry.client?.isAlive == true && entry.identity?.matches(identity) == true
            if (!reused) {
                entry.client?.close()
                entry.client = null
                entry.identity = null
                // 在切回调用方前登记进程，取消发生在调度边界时也能正确关闭。
                withContext(Dispatchers.IO) {
                    entry.client = runtime.start(provider, workspace, identity.options)
                }
                requireNotNull(entry.client).initialize()
                entry.identity = identity.takeIf { runtime.environmentKey() == it.environment }
            }
            val client = requireNotNull(entry.client)
            client.discardPendingMessages()
            check(synchronized(lock) { !closed }) { "Codex session pool is closed" }
            return Lease(client, reused) { reusable ->
                if (!reusable || !client.isAlive) {
                    client.close()
                    entry.client = null
                    entry.identity = null
                }
                entry.mutex.unlock()
                releaseReference(session, entry)
            }
        } catch (failure: Throwable) {
            if (acquired) {
                entry.client?.close()
                entry.client = null
                entry.identity = null
                entry.mutex.unlock()
            }
            releaseReference(session, entry)
            throw failure
        }
    }

    private fun releaseReference(session: SessionRef, entry: Entry) {
        val evicted = synchronized(lock) {
            entry.users--
            if (entries[session] !== entry || entry.users != 0) return@synchronized emptyList()
            if (closed || entry.client == null) {
                entries.remove(session)
                return@synchronized emptyList()
            }
            entries.remove(session)
            entries[session] = entry
            entry.expiration = scope.launch {
                delay(idleTimeoutMillis)
                val expired = synchronized(lock) {
                    // 已越过 delay 的旧任务仍可能在取消后取得锁。
                    if (entries[session] !== entry || entry.users != 0 || entry.expiration !== coroutineContext[Job]) null
                    else entries.remove(session)?.client
                }
                expired?.close()
            }
            val excess = entries.filterValues { it.users == 0 }.entries.toList().dropLast(maxIdleSessions)
            excess.mapNotNull { (id, idle) ->
                entries.remove(id)
                idle.expiration?.cancel()
                idle.client
            }
        }
        evicted.forEach { it.close() }
    }

    override fun close() {
        val clients = synchronized(lock) {
            closed = true
            entries.values.mapNotNull { it.client }.also { entries.clear() }
        }
        scope.cancel()
        clients.forEach { it.close() }
    }
}
