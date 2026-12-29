package com.aicode.feature.agent.data.codex

import com.aicode.feature.agent.domain.codex.CodexConfigHelp
import com.aicode.feature.agent.domain.codex.CodexOptions
import com.aicode.feature.agent.domain.codex.CodexProvider
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ProviderType
import org.junit.Assert.*
import org.junit.Test

class CodexConfigurationTest {
    private val identity = CodexClientIdentity("1.2.3")
    private val provider = AIProviderConfig(
        id = CodexProvider.PREFIX + "test", name = "Example", type = ProviderType.OPENAI,
        apiKey = "secret-not-for-files", baseUrl = "https://example.test/v1/", defaultModel = "gpt-5.3-codex"
    )

    @Test
    fun managedConfigurationDisablesNativeExecutionAndNeverWritesCredentials() {
        val rendered = CodexToml.render(provider, emptyMap(), "/root/.aicode/codex/models.json", identity)
        assertFalse(rendered.contains(provider.apiKey))
        assertTrue(rendered.contains("features.shell_tool = false\n"))
        assertTrue(rendered.contains("features.unified_exec = false\n"))
        assertTrue(rendered.contains("features.apply_patch_freeform = false\n"))
        assertTrue(rendered.contains("features.code_mode = true\n"))
        assertTrue(rendered.contains("features.code_mode_host.enabled = true\n"))
        assertTrue(rendered.contains("features.code_mode_host.disable_in_process_fallback = true\n"))
        assertTrue(rendered.contains("web_search = \"disabled\"\n"))
        assertTrue(rendered.contains("model_providers.aicode.base_url = \"https://example.test/v1\""))
        assertTrue(rendered.contains("model_providers.aicode.http_headers.originator = \"codex_cli_rs\"\n"))
        assertTrue(rendered.contains("model_providers.aicode.http_headers.User-Agent = \"codex_cli_rs/1.2.3\"\n"))
        assertTrue(CodexToml.overrides(rendered).contains("model_providers.aicode.http_headers.User-Agent = \"codex_cli_rs/1.2.3\""))
        assertEquals("codex_cli_rs/1.2.3", identity.userAgent)
    }

    @Test
    fun valuesCannotInjectTomlAndNumericAndArrayInputsAreCanonicalized() {
        val rendered = CodexToml.render(
            provider.copy(name = "Example\"\nfeatures.shell_tool = true"),
            mapOf("model_context_window" to "+001024", "sandbox_workspace_write.writable_roots" to "[\n \"/tmp/space here\"\n]"),
            "/root/.aicode/codex/models.json", identity
        )
        assertFalse(rendered.lines().contains("features.shell_tool = true"))
        assertTrue(rendered.contains("model_context_window = 1024\n"))
        assertTrue(rendered.contains("sandbox_workspace_write.writable_roots = [\"/tmp/space here\"]\n"))
    }

    @Test
    fun invalidAndUnmanagedOptionsAreRejected() {
        listOf(
            "features.shell_tool" to "true",
            "model_providers.aicode.http_headers.originator" to "aicode",
            "model_providers.aicode.http_headers.User-Agent" to "aicode/1",
            "model_reasoning_effort" to "unsupported-effort",
            "model_context_window" to "0",
            "model_auto_compact_token_limit" to "9223372036854775808",
            "sandbox_workspace_write.writable_roots" to "[\"relative/path\"]",
            "sandbox_workspace_write.writable_roots" to "[true]",
            "model_providers.aicode.env_key" to "BAD=VALUE",
            "model_providers.aicode.env_key" to "CODEX_HOME",
            "model_providers.aicode.env_key" to "LD_PRELOAD",
            "model_providers.aicode.env_key" to "PATH"
        ).forEach { (key, value) ->
            assertThrows("$key=$value", IllegalArgumentException::class.java) { CodexOptions.validate(mapOf(key to value)) }
        }
        CodexOptions.validate(mapOf("model_providers.aicode.env_key" to "CUSTOM_API_KEY", "model_reasoning_effort" to "xhigh"))
    }

    @Test
    fun helpCoversEverySettingAndCommentsNeverBecomeCliOverrides() {
        val options = CodexOptions.fields.associate { field ->
            field.key to when {
                field.positiveInteger -> "1024"
                field.environmentName -> "CUSTOM_API_KEY"
                field.stringArray -> "[\"/tmp\"]"
                else -> field.values.first()
            }
        }
        val rendered = CodexToml.render(provider, options, "/catalog.json", identity) { key ->
            assertTrue(CodexConfigHelp.resource(key) != 0)
            "Help for $key\nfeatures.shell_tool = true"
        }
        assertTrue(rendered.contains("# Help for model_provider\n# features.shell_tool = true\n"))
        val overrides = CodexToml.overrides(rendered)
        assertTrue(overrides.chunked(2).all { it.first() == "-c" && !it.last().startsWith("#") })
        assertFalse(overrides.contains("features.shell_tool = true"))
        assertTrue(overrides.contains("features.shell_tool = false"))
        assertEquals(rendered.lines().count { it.isNotBlank() && !it.startsWith("#") } * 2, overrides.size)
        assertEquals(listOf("-c", "model = \"model\""), CodexToml.overrides("\n   # comment\nmodel = \"model\"\n"))
    }

    @Test
    fun removedApprovalPoliciesMigrateConservativelyAndNewOptionsValidate() {
        listOf("untrusted", "on-failure").forEach { previous ->
            val migrated = CodexOptions.migrate(mapOf("approval_policy" to previous, "sandbox_mode" to "read-only"))
            assertEquals("on-request", migrated["approval_policy"])
            assertEquals("read-only", migrated["sandbox_mode"])
            CodexOptions.validate(migrated)
        }
        listOf("max", "ultra", "persistent").forEach { level ->
            CodexOptions.validate(mapOf("model_reasoning_effort" to level, "web_search" to "indexed"))
        }
    }

    @Test
    fun namesStayStableUniqueAndWithinProtocolLimits() {
        val names = listOf("Bash", "mcp__a-b__tool", "mcp__a_b__tool", "工具/" + "long".repeat(100)).map(CodexToolNames::wireName)
        assertEquals(names.size, names.toSet().size)
        assertTrue(names.all { it.matches(Regex("[A-Za-z0-9_]{1,64}")) })
        assertEquals(names.first(), CodexToolNames.wireName("Bash"))
    }

    @Test
    fun providerRoutingPreservesPluginsButClearsCodexWhenReturningToApi() {
        assertEquals(CodexProvider.WORKFLOW_ID, CodexProvider.workflowId(provider.id, "plugin:workflow"))
        assertEquals("plugin:workflow", CodexProvider.workflowId("api", "plugin:workflow"))
        assertNull(CodexProvider.workflowId("api", CodexProvider.WORKFLOW_ID))
        assertFalse(CodexProvider.isCodex("plugin:codex"))
    }

    @Test
    fun threadStateIsScopedAndMalformedStateFallsBackToHistory() {
        val state = CodexThreadState("thread", provider.id, "/project", "tools", CodexUsage(20, 6, 4))
        assertEquals(state, CodexThreadState.decode(state.encode()))
        assertTrue(state.matches(provider.id, "/project", "tools"))
        assertFalse(state.matches(provider.id, "/other-project", "tools"))
        assertFalse(state.matches(provider.id, "/project", "new-tools"))
        assertFalse(state.matches("other", "/project", "tools"))
        assertNull(CodexThreadState.decode("invalid json"))
        assertNull(CodexThreadState.decode("{}"))
        assertNull(CodexThreadState.decode(null))
    }
}
