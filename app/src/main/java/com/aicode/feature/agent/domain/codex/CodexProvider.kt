package com.aicode.feature.agent.domain.codex

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

object CodexProvider {
    const val PREFIX = "builtin:codex:"
    const val WORKFLOW_ID = "builtin:codex"
    fun isCodex(id: String?): Boolean = id?.startsWith(PREFIX) == true
    fun workflowId(providerId: String?, previous: String?): String? = when {
        isCodex(providerId) -> WORKFLOW_ID
        previous == WORKFLOW_ID -> null
        else -> previous
    }
}

interface CodexPreferences {
    suspend fun options(providerId: String): Map<String, String>
    suspend fun saveOptions(providerId: String, options: Map<String, String>)
    suspend fun remove(providerId: String)
}

data class CodexOption(
    val key: String,
    val values: List<String> = emptyList(),
    val positiveInteger: Boolean = false,
    val environmentName: Boolean = false,
    val stringArray: Boolean = false
)

object CodexOptions {
    val fields = listOf(
        CodexOption("model_reasoning_effort", listOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra", "persistent")),
        CodexOption("model_reasoning_summary", listOf("auto", "concise", "detailed", "none")),
        CodexOption("model_verbosity", listOf("low", "medium", "high")),
        CodexOption("model_context_window", positiveInteger = true),
        CodexOption("model_auto_compact_token_limit", positiveInteger = true),
        CodexOption("approval_policy", listOf("on-request", "never")),
        CodexOption("sandbox_mode", listOf("read-only", "workspace-write", "danger-full-access")),
        CodexOption("sandbox_workspace_write.network_access", listOf("true", "false")),
        CodexOption("web_search", listOf("disabled", "cached", "indexed", "live")),
        CodexOption("sandbox_workspace_write.writable_roots", stringArray = true),
        CodexOption("model_providers.aicode.env_key", environmentName = true),
        CodexOption("model_providers.aicode.requires_openai_auth", listOf("true", "false"))
    )

    fun migrate(options: Map<String, String>): Map<String, String> =
        if (options["approval_policy"] in setOf("untrusted", "on-failure")) options + ("approval_policy" to "on-request") else options

    fun validate(options: Map<String, String>) {
        for ((key, value) in options) {
            val field = requireNotNull(fields.firstOrNull { it.key == key }) { "Unsupported Codex option: $key" }
            require(value.isBlank() || when {
                field.positiveInteger -> (value.toLongOrNull() ?: 0) > 0
                field.environmentName -> value.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")) &&
                    value !in setOf("HOME", "PATH", "CODEX_HOME", "SHELL", "TMPDIR", "ENV", "BASH_ENV") &&
                    !value.startsWith("LD_") && !value.startsWith("DYLD_")
                field.stringArray -> runCatching {
                    val array = Json.parseToJsonElement(value) as? JsonArray
                    array != null && array.all { it is JsonPrimitive && it.isString && it.content.startsWith("/") && it.content.none(Char::isISOControl) }
                }.getOrDefault(false)
                else -> value in field.values
            }) { "Invalid Codex option: $key" }
        }
    }
}
