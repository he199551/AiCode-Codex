package com.aicode.feature.agent.data.codex

import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.workflow.*
import io.mockk.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CodexToolBridgeTest {
    private val pipeline = mockk<ToolCallPipeline>()
    private val bridge = CodexToolBridge(pipeline)
    private val context = AgentContext(null, null, "/project", null)
    private val tool = mockk<AgentTool> { every { name } returns "readFile" }

    @Test
    fun schemasDeclareTheNewFunctionDiscriminatorAndKeepToolsAvailable() {
        every { tool.description } returns "Read a file"
        every { tool.toJsonSchema() } returns mapOf("type" to "object")
        val schema = bridge.schemas(listOf(tool)).single().jsonObject
        assertEquals("function", schema.getValue("type").jsonPrimitive.content)
        assertFalse(schema.getValue("deferLoading").jsonPrimitive.boolean)
        assertEquals(CodexToolNames.wireName("readFile"), schema.getValue("name").jsonPrimitive.content)
    }

    @Test
    fun unknownToolUsesThePerTurnAllowlistAndIsNotExecutedWhenDenied() = runTest {
        coEvery { pipeline.authorize(any(), any(), any(), any(), any(), any()) } answers {
            AgentAction.PermissionEvaluated(firstArg(), false, "{}", "not available", "TOOL_NOT_AVAILABLE")
        }
        val (_, result) = bridge.execute(parameters("disabledTool"), context, listOf(tool)) {}
        assertFalse(result.getValue("success").jsonPrimitive.boolean)
        coVerify { pipeline.authorize(match { it.name == CodexToolNames.wireName("disabledTool") }, context, any(), any(), setOf("readFile"), any()) }
        coVerify(exactly = 0) { pipeline.executeBatch(any(), any(), any(), any(), any()) }
    }

    @Test
    fun allowedWireNamesMapBackToAppToolsAndErrorsAreNotReportedAsSuccess() = runTest {
        coEvery { pipeline.authorize(any(), any(), any(), any(), any(), any()) } answers {
            AgentAction.PermissionEvaluated(firstArg(), true, "{}", "", "")
        }
        coEvery { pipeline.executeBatch(any(), any(), any(), any(), any()) } returns
            (context to listOf(ToolBatchResult("call", "readFile", "missing file", true)))
        val (_, result) = bridge.execute(parameters("readFile"), context, listOf(tool)) {}
        assertFalse(result.getValue("success").jsonPrimitive.boolean)
        coVerify { pipeline.executeBatch(match { it.single().name == "readFile" && it.single().arguments["path"]?.jsonPrimitive?.content == "hello.txt" }, context, any(), any(), any()) }
    }

    private fun parameters(name: String) = buildJsonObject {
        put("callId", "call")
        put("tool", CodexToolNames.wireName(name))
        putJsonObject("arguments") { put("path", "hello.txt") }
    }
}
