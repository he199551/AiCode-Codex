package com.aicode.feature.agent.data.codex

import com.aicode.feature.agent.domain.codex.CodexOptions
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import kotlinx.serialization.json.JsonPrimitive

object CodexToml {
    fun render(provider: AIProviderConfig, options: Map<String, String>, catalogPath: String, identity: CodexClientIdentity, describe: (String) -> String = { "" }): String {
        CodexOptions.validate(options)
        val settings = linkedMapOf(
            "model_provider" to quote("aicode"),
            "model_providers.aicode.name" to quote(provider.name),
            "model_providers.aicode.base_url" to quote(provider.baseUrl.trimEnd('/')),
            "model_providers.aicode.env_key" to quote("AICODE_CODEX_API_KEY"),
            "model_providers.aicode.wire_api" to quote("responses"),
            "model_providers.aicode.requires_openai_auth" to "false",
            "model_providers.aicode.http_headers.originator" to quote(identity.originator),
            "model_providers.aicode.http_headers.User-Agent" to quote(identity.userAgent),
            "model_catalog_json" to quote(catalogPath),
            "check_for_update_on_startup" to "false",
            "features.code_mode" to "true",
            "features.code_mode_host.enabled" to "true",
            "features.code_mode_host.disable_in_process_fallback" to "true",
            "features.shell_tool" to "false",
            "features.apply_patch_freeform" to "false",
            "features.unified_exec" to "false",
            "features.js_repl" to "false",
            "features.multi_agent" to "false",
            "features.multi_agent_v2" to "false",
            "agents.enabled" to "false",
            "features.plugins" to "false",
            "features.remote_models" to "false",
            "web_search" to quote("disabled")
        )
        if (provider.effectiveModel.isNotBlank()) settings["model"] = quote(provider.effectiveModel)
        options.filterValues { it.isNotBlank() }.forEach { (key, value) ->
            val field = CodexOptions.fields.first { it.key == key }
            settings[key] = when {
                field.positiveInteger -> value.toLong().toString()
                field.stringArray -> kotlinx.serialization.json.Json.parseToJsonElement(value).toString()
                field.values == listOf("true", "false") -> value
                else -> quote(value)
            }
        }
        return settings.entries.joinToString("\n", postfix = "\n") { (key, value) ->
            val help = describe(key).lineSequence().filter { it.isNotBlank() }.joinToString("\n") { "# $it" }
            (if (help.isBlank()) "" else "$help\n") + "$key = $value"
        }
    }

    fun overrides(configuration: String): List<String> = configuration.lineSequence()
        .map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("#") }
        .flatMap { sequenceOf("-c", it) }.toList()

    private fun quote(value: String): String = JsonPrimitive(value).toString()
}
