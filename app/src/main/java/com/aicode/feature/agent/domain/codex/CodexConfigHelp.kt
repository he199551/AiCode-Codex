package com.aicode.feature.agent.domain.codex

import androidx.annotation.StringRes
import com.aicode.R

object CodexConfigHelp {
    private val resources = mapOf(
        "agents.enabled" to R.string.codex_help_managed_tools,
        "model_provider" to R.string.codex_help_model_provider,
        "model_providers.aicode.name" to R.string.codex_help_provider_name,
        "model_providers.aicode.base_url" to R.string.codex_help_base_url,
        "model_providers.aicode.env_key" to R.string.codex_help_env_key,
        "model_providers.aicode.wire_api" to R.string.codex_help_wire_api,
        "model_providers.aicode.requires_openai_auth" to R.string.codex_help_openai_auth,
        "model_providers.aicode.http_headers.originator" to R.string.codex_help_client_identity,
        "model_providers.aicode.http_headers.User-Agent" to R.string.codex_help_client_identity,
        "model" to R.string.codex_help_model,
        "model_reasoning_effort" to R.string.codex_help_reasoning_effort,
        "model_reasoning_summary" to R.string.codex_help_reasoning_summary,
        "model_verbosity" to R.string.codex_help_verbosity,
        "model_context_window" to R.string.codex_help_context_window,
        "model_auto_compact_token_limit" to R.string.codex_help_compact_limit,
        "approval_policy" to R.string.codex_help_approval_policy,
        "sandbox_mode" to R.string.codex_help_sandbox_mode,
        "sandbox_workspace_write.network_access" to R.string.codex_help_network_access,
        "sandbox_workspace_write.writable_roots" to R.string.codex_help_writable_roots,
        "web_search" to R.string.codex_help_web_search,
        "model_catalog_json" to R.string.codex_help_model_catalog,
        "check_for_update_on_startup" to R.string.codex_help_runtime_updates,
        "features.code_mode" to R.string.codex_help_code_mode,
        "features.code_mode_host.enabled" to R.string.codex_help_code_mode_host,
        "features.code_mode_host.disable_in_process_fallback" to R.string.codex_help_host_fail_closed
    ) + listOf("shell_tool", "apply_patch_freeform", "unified_exec", "js_repl", "multi_agent", "multi_agent_v2", "plugins", "remote_models")
        .associate { "features.$it" to R.string.codex_help_managed_tools }

    @StringRes
    fun resource(key: String): Int = resources.getValue(key)
}
