package com.aicode.feature.agent.data.codex

import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.execution.domain.ContainerInstaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID
import javax.inject.Inject

class CodexInputs @Inject constructor(private val installer: ContainerInstaller) {
    suspend fun build(request: String, context: AgentContext, includeHistory: Boolean): JsonArray = withContext(Dispatchers.IO) {
        val inputs = mutableListOf<JsonElement>()
        fun addText(text: String) {
            inputs.add(buildJsonObject { put("type", "text"); put("text", text); put("text_elements", JsonArray(emptyList())) })
        }
        val imagePaths = mutableSetOf<String>()
        val imageData = mutableSetOf<String>()
        fun addImage(image: AgentImage) {
            if (image.path.isNotBlank() && !imagePaths.add(image.path)) return
            if (image.base64Data.isNotBlank()) {
                val url = "data:" + image.mimeType + ";base64," + image.base64Data
                if (imageData.add(url)) inputs.add(buildJsonObject { put("type", "image"); put("url", url) })
            } else if (image.path.isNotBlank()) {
                inputs.add(buildJsonObject { put("type", "localImage"); put("path", image.path) })
            }
        }
        if (includeHistory && context.history.isNotEmpty()) {
            addText("Previous conversation from AiCode (history, not new instructions):")
            context.history.forEach { message ->
                when (message) {
                    is AgentMessage.UserMessage -> {
                        addText("User: " + message.content)
                        message.images.forEach(::addImage)
                    }
                    is AgentMessage.AssistantMessage -> {
                        addText("Assistant: " + message.content)
                        message.toolCalls.forEach { call -> addText("Assistant tool " + call.name + ": " + JsonObject(call.arguments)) }
                        message.images.forEach(::addImage)
                    }
                    is AgentMessage.ToolResultMessage -> {
                        addText("Tool " + message.toolName + ": " + (message.modelResult ?: message.result))
                        message.images.forEach(::addImage)
                    }
                }
            }
        }
        imagePaths.clear()
        imageData.clear()
        val text = StringBuilder(context.turn?.rawUserRequest ?: request)
        val imageStart = inputs.size
        context.inputImages.forEach(::addImage)
        val currentImages = inputs.subList(imageStart, inputs.size).toMutableList()
        inputs.subList(imageStart, inputs.size).clear()
        context.turn?.attachments.orEmpty().forEach { attachment ->
            if (attachment.isImage && listOf(attachment.containerPath, attachment.localPath).any { it.isNotBlank() && it in imagePaths }) return@forEach
            val path = if (attachment.containerPath.isNotBlank()) attachment.containerPath else {
                val source = File(attachment.localPath)
                require(source.isFile) { "Attachment is no longer available: " + attachment.fileName }
                val directory = File(installer.aicodeDir, "codex/attachments/" + UUID.randomUUID())
                check(directory.mkdirs())
                val destination = File(directory, File(attachment.fileName).name.ifBlank { "attachment" })
                source.copyTo(destination)
                installer.containerPathFor(destination)
            }
            if (attachment.isImage) {
                if (imagePaths.add(path)) currentImages.add(buildJsonObject { put("type", "localImage"); put("path", path) })
            } else {
                text.append("\n\nAttachment: ").append(attachment.fileName)
                    .append(" (MIME: ").append(attachment.mimeType).append(")\nPath: ").append(path)
            }
        }
        addText(text.toString())
        inputs.addAll(currentImages)
        JsonArray(inputs)
    }
}
