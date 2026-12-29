package com.aicode.feature.agent.data.codex

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CodexRpcClientTest {
    @Test
    fun initializationUsesCodexIdentityAndRuntimeVersionWithoutAppBranding() = runBlocking {
        val process = CodexTestProcess()
        val initialization = CompletableDeferred<JsonObject>()
        val ready = CompletableDeferred<JsonObject>()
        process.serve { request ->
            when (request["method"]?.jsonPrimitive?.content) {
                "initialize" -> {
                    initialization.complete(request.getValue("params").jsonObject)
                    process.result(request, buildJsonObject {})
                }
                "initialized" -> ready.complete(request)
            }
        }
        CodexRpcClient(process, CodexClientIdentity("1.2.3")).use { client ->
            client.initialize()
            val parameters = initialization.await()
            assertEquals(buildJsonObject { put("name", "codex_cli_rs"); put("version", "1.2.3") }, parameters["clientInfo"])
            assertEquals(true, parameters["capabilities"]?.jsonObject?.get("experimentalApi")?.jsonPrimitive?.boolean)
            assertFalse(parameters.toString().contains("aicode", ignoreCase = true))
            assertEquals("initialized", withTimeout(5_000) { ready.await() }["method"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun responsesAreCorrelatedWhenNotificationsAndRepliesArriveOutOfOrder() = runBlocking {
        val process = CodexTestProcess()
        val received = mutableListOf<JsonObject>()
        process.serve { request ->
            received.add(request)
            if (received.size == 2) {
                process.send(buildJsonObject { put("method", "test/event"); putJsonObject("params") { put("text", "stream") } })
                received.reversed().forEach { process.result(it, it.getValue("method")) }
            }
        }
        CodexRpcClient(process, CodexClientIdentity("1.2.3")).use { client ->
            val first = async { client.request("first", buildJsonObject {}) }
            val second = async { client.request("second", buildJsonObject {}) }
            assertEquals("first", first.await().jsonPrimitive.content)
            assertEquals("second", second.await().jsonPrimitive.content)
            assertEquals("test/event", client.receive()["method"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun rpcErrorsKeepTheCodeAndRedactProviderSecrets() = runBlocking {
        val process = CodexTestProcess()
        process.serve { request -> process.send(buildJsonObject {
            put("id", request.getValue("id"))
            putJsonObject("error") { put("code", -32600); put("message", "Failure with test-secret") }
        }) }
        CodexRpcClient(process, CodexClientIdentity("1.2.3"), listOf("test-secret")).use { client ->
            val failure = runCatching { client.request("test", buildJsonObject {}) }.exceptionOrNull()
            assertTrue(failure is CodexRpcException)
            assertEquals(-32600, (failure as CodexRpcException).code)
            assertFalse(failure.message.orEmpty().contains("test-secret"))
        }
    }

    @Test
    fun closeUnblocksPendingRequestsAndRejectsLaterRequests() = runBlocking {
        val process = CodexTestProcess()
        val received = CountDownLatch(1)
        process.serve { received.countDown() }
        val client = CodexRpcClient(process, CodexClientIdentity("1.2.3"))
        val waiting = async { runCatching { client.request("wait", buildJsonObject {}) } }
        withContext(Dispatchers.IO) { assertTrue(received.await(5, TimeUnit.SECONDS)) }
        client.close()
        assertTrue(withTimeout(5_000) { waiting.await() }.isFailure)
        assertTrue(runCatching { withTimeout(1_000) { client.request("closed", buildJsonObject {}) } }.exceptionOrNull() !is TimeoutCancellationException)
    }

    @Test
    fun discardedNotificationsKeepTheLatestUsageAndRejectPendingServerRequests() = runBlocking {
        val process = CodexTestProcess()
        val rejected = CompletableDeferred<JsonObject>()
        process.serve { request ->
            if (request["method"] != null) process.result(request, JsonPrimitive("ok"))
            else rejected.complete(request)
        }
        CodexRpcClient(process, CodexClientIdentity("1.2.3")).use { client ->
            for (usage in listOf(CodexUsage(20, 6, 4), CodexUsage(10, 3, 2))) {
                process.send(buildJsonObject {
                    put("method", "thread/tokenUsage/updated")
                    putJsonObject("params") { put("threadId", "thread"); putJsonObject("tokenUsage") { put("total", usage.toJson()) } }
                })
            }
            process.send(buildJsonObject { put("id", "old-call"); put("method", "item/tool/call"); putJsonObject("params") {} })
            client.request("barrier", buildJsonObject {})
            client.discardPendingMessages()
            assertEquals(CodexUsage(20, 6, 4), client.usageFor("thread"))
            assertEquals("old-call", withTimeout(5_000) { rejected.await() }["id"]?.jsonPrimitive?.content)
            assertNotNull(rejected.await()["error"])
            assertTrue(client.isAlive)
            client.close()
            assertFalse(client.isAlive)
        }
    }

    @Test
    fun timedOutRequestDoesNotPoisonTheNextRequest() = runBlocking {
        val process = CodexTestProcess()
        process.serve { request ->
            if (request["method"]?.jsonPrimitive?.content == "ready") process.result(request, JsonPrimitive("ok"))
        }
        CodexRpcClient(process, CodexClientIdentity("1.2.3")).use { client ->
            assertTrue(runCatching { client.request("wait", buildJsonObject {}, 100) }.exceptionOrNull() is TimeoutCancellationException)
            assertEquals("ok", client.request("ready", buildJsonObject {}).jsonPrimitive.content)
        }
    }
}
