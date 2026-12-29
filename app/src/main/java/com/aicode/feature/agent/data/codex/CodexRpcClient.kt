package com.aicode.feature.agent.data.codex

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.io.Closeable
import java.io.EOFException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class CodexRpcException(val code: Int?, message: String) : IllegalStateException(message)

class CodexRpcClient(private val process: Process, private val identity: CodexClientIdentity, private val secrets: List<String> = emptyList()) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writer = process.outputStream.bufferedWriter()
    private val writeLock = Mutex()
    private val sequence = AtomicLong()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()
    private val messages = Channel<JsonObject>(Channel.UNLIMITED)
    private val terminalFailure = AtomicReference<Throwable?>()
    private val stderrTail = StringBuilder()

    init {
        scope.launch {
            runCatching {
                process.errorStream.bufferedReader().use { reader ->
                    while (isActive) {
                        val line = reader.readLine() ?: break
                        synchronized(stderrTail) {
                            stderrTail.append(redact(line.takeLast(2_000))).append('\n')
                            if (stderrTail.length > 4_000) stderrTail.delete(0, stderrTail.length - 4_000)
                        }
                    }
                }
            }
        }
        scope.launch {
            var failure: Throwable = EOFException("Codex app-server disconnected")
            try {
                process.inputStream.bufferedReader().use { reader ->
                    while (isActive) {
                        val line = reader.readLine() ?: break
                        if (line.isBlank()) continue
                        val message = Json.parseToJsonElement(line).jsonObject
                        val id = message["id"]?.jsonPrimitive?.content
                        if (id != null && message["method"] == null) {
                            val deferred = pending.remove(id) ?: continue
                            val error = message["error"]
                            if (error != null && error != JsonNull) {
                                deferred.completeExceptionally(CodexRpcException(error.jsonObject["code"]?.jsonPrimitive?.intOrNull, redact(error.jsonObject["message"]?.jsonPrimitive?.content ?: "Codex RPC error")))
                            } else deferred.complete(message["result"] ?: JsonNull)
                        } else messages.send(message)
                    }
                }
            } catch (error: Throwable) {
                failure = error
            } finally {
                if (failure is EOFException) {
                    val details = synchronized(stderrTail) { stderrTail.toString().trim() }
                    if (details.isNotEmpty()) failure = EOFException("Codex app-server disconnected: $details")
                }
                terminalFailure.compareAndSet(null, failure)
                pending.values.forEach { it.completeExceptionally(failure) }
                pending.clear()
                messages.close(failure)
            }
        }
    }

    suspend fun initialize() {
        request("initialize", buildJsonObject {
            put("clientInfo", identity.clientInfo)
            putJsonObject("capabilities") { put("experimentalApi", true) }
        })
        notify("initialized", buildJsonObject {})
    }

    suspend fun request(method: String, parameters: JsonObject, timeoutMillis: Long = 60_000): JsonElement {
        val id = sequence.incrementAndGet().toString()
        val result = CompletableDeferred<JsonElement>()
        pending[id] = result
        try {
            terminalFailure.get()?.let { throw it }
            write(buildJsonObject { put("id", id); put("method", method); put("params", parameters) })
            return withTimeout(timeoutMillis) { result.await() }
        } finally {
            pending.remove(id)
        }
    }

    suspend fun notify(method: String, parameters: JsonObject) = write(buildJsonObject {
        put("method", method)
        put("params", parameters)
    })

    suspend fun respond(id: JsonElement, result: JsonElement) = write(buildJsonObject {
        put("id", id)
        put("result", result)
    })

    suspend fun reject(id: JsonElement) = write(buildJsonObject {
        put("id", id)
        putJsonObject("error") { put("code", -32601); put("message", "Unsupported client request") }
    })

    suspend fun receive(): JsonObject = messages.receive()

    private suspend fun write(message: JsonObject) = withContext(Dispatchers.IO) {
        writeLock.withLock {
            writer.write(message.toString())
            writer.newLine()
            writer.flush()
        }
    }

    private fun redact(message: String): String = secrets.filter { it.isNotBlank() }.fold(message) { text, secret -> text.replace(secret, "[REDACTED]") }

    override fun close() {
        terminalFailure.compareAndSet(null, EOFException("Codex app-server closed"))
        process.destroy()
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
        runCatching { process.outputStream.close() }
        scope.cancel()
        val failure = EOFException("Codex app-server closed")
        pending.values.forEach { it.completeExceptionally(failure) }
        pending.clear()
        messages.close(failure)
    }
}
