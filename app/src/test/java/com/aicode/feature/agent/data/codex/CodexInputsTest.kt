package com.aicode.feature.agent.data.codex

import com.aicode.feature.agent.domain.model.*
import com.aicode.feature.agent.domain.workflow.*
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.execution.domain.ContainerInstaller
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CodexInputsTest {
    @get:Rule val folder = TemporaryFolder()
    private val installer = mockk<ContainerInstaller>()
    private val inputs = CodexInputs(installer)

    @Test
    fun mixedImageAndFileInputsUseContainerPathsWithoutDuplicatingImages() = runTest {
        val image = AgentImage("image/png", "image-data", "/root/workspace/photo.png")
        val context = context(listOf(image), listOf(
            TurnAttachment("photo.png", image.path, "/android/photo.png", "image/png", 9, true),
            TurnAttachment("notes.txt", "/root/workspace/notes.txt", "/android/notes.txt", "text/plain", 5, false)
        ))
        val result = inputs.build("request with appended metadata", context, false)
        assertEquals(listOf("text", "image"), result.map { it.jsonObject.getValue("type").jsonPrimitive.content })
        val text = result.first().jsonObject.getValue("text").jsonPrimitive.content
        assertTrue(text.startsWith("User request"))
        assertTrue(text.contains("notes.txt (MIME: text/plain)\nPath: /root/workspace/notes.txt"))
        assertFalse(text.contains("/android/"))
    }

    @Test
    fun cachedAttachmentsAreMaterializedAndFileNamesCannotEscapeTheirDirectory() = runTest {
        val root = folder.newFolder("aicode")
        val source = folder.newFile("cached.txt").apply { writeText("attachment content") }
        every { installer.aicodeDir } returns root
        every { installer.containerPathFor(any()) } answers { "/root/.aicode/" + firstArg<File>().relativeTo(root).path }
        val result = inputs.build("", context(emptyList(), listOf(
            TurnAttachment("../../notes.txt", "", source.path, "text/plain", source.length(), false)
        )), false)
        val copy = root.walkTopDown().single { it.isFile }
        assertEquals("notes.txt", copy.name)
        assertEquals("attachment content", copy.readText())
        assertTrue(result.toString().contains("/root/.aicode/codex/attachments/"))
        assertFalse(result.toString().contains(source.path))
    }

    @Test
    fun historyImagesSurviveThreadResetAndResumeDoesNotReplayHistory() = runTest {
        val history = listOf(AgentMessage.UserMessage(content = "old request", images = listOf(AgentImage("image/png", "history-image"))))
        val context = context(emptyList(), emptyList()).copy(history = history)
        val restarted = inputs.build("", context, true)
        assertEquals(1, restarted.count { it.jsonObject["type"]?.jsonPrimitive?.content == "image" })
        assertTrue(restarted.toString().contains("old request"))
        val resumed = inputs.build("", context, false)
        assertFalse(resumed.toString().contains("history-image"))
        assertFalse(resumed.toString().contains("old request"))
    }

    @Test
    fun base64OnlyImageDoesNotHideDifferentAttachmentWithEmptyContainerPath() = runTest {
        val root = folder.newFolder("images")
        val source = folder.newFile("second.png").apply { writeText("different-image") }
        every { installer.aicodeDir } returns root
        every { installer.containerPathFor(any()) } answers { "/root/.aicode/" + firstArg<File>().relativeTo(root).path }
        val result = inputs.build("", context(listOf(AgentImage("image/png", "first-image")), listOf(
            TurnAttachment("second.png", "", source.path, "image/png", source.length(), true)
        )), false)
        assertEquals(listOf("text", "image", "localImage"), result.map { it.jsonObject.getValue("type").jsonPrimitive.content })
    }

    @Test
    fun restartedThreadIncludesToolNamesArgumentsAndResults() = runTest {
        val history = listOf(
            AgentMessage.AssistantMessage(content = "", toolCalls = listOf(ToolCall("call", "readFile", mapOf("path" to JsonPrimitive("notes.txt"))))),
            AgentMessage.ToolResultMessage(id = "call", toolName = "readFile", result = "file content")
        )
        val result = inputs.build("", context(emptyList(), emptyList()).copy(history = history), true)
        val text = result.mapNotNull { (it.jsonObject["text"] as? JsonPrimitive)?.content }.joinToString("\n")
        assertTrue(text.contains("Assistant tool readFile: {\"path\":\"notes.txt\"}"))
        assertTrue(text.contains("Tool readFile: file content"))
    }

    private fun context(images: List<AgentImage>, attachments: List<TurnAttachment>) = AgentContext(
        null, null, "/project", null, inputImages = images,
        turn = WorkflowTurnContext("run", SessionRef.Room("session"), "provider", "model", null, AgentMode.BUILD, TurnPersistence.Noop,
            rawUserRequest = "User request", attachments = attachments)
    )
}
