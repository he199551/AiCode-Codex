package com.aicode.feature.agent.data.codex

import kotlinx.serialization.json.*
import java.io.ByteArrayInputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal class CodexTestProcess : Process() {
    private val closed = AtomicBoolean()
    private val exited = CountDownLatch(1)
    private val requests = PipedInputStream(64 * 1024)
    private val stdin = PipedOutputStream(requests)
    private val stdout = PipedInputStream(64 * 1024)
    private val responses = PipedOutputStream(stdout)
    private val writer = responses.bufferedWriter()
    val reader = requests.bufferedReader()

    fun serve(handler: (JsonObject) -> Unit) {
        thread(isDaemon = true, name = "codex-test-server") {
            runCatching {
                while (!closed.get()) {
                    val line = reader.readLine() ?: break
                    handler(Json.parseToJsonElement(line).jsonObject)
                }
            }
        }
    }

    fun send(value: JsonObject) = synchronized(writer) {
        writer.write(value.toString())
        writer.newLine()
        writer.flush()
    }

    fun result(request: JsonObject, result: JsonElement) = send(buildJsonObject { put("id", request.getValue("id")); put("result", result) })
    override fun getInputStream() = stdout
    override fun getOutputStream() = stdin
    override fun getErrorStream() = ByteArrayInputStream(ByteArray(0))
    override fun waitFor(): Int { exited.await(); return 0 }
    override fun exitValue(): Int = if (closed.get()) 0 else throw IllegalThreadStateException()
    override fun destroy() {
        if (closed.compareAndSet(false, true)) {
            listOf(stdin, responses, requests, stdout).forEach { runCatching { it.close() } }
            exited.countDown()
        }
    }
}
