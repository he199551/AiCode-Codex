# Bundled Codex

Codex and its bundled codex-code-mode-host use the existing chat window, sessions, tool cards and attachment picker. No separate CLI or Node.js installation is needed. It is a runtime, not a model subscription: you still need a provider that supports the Responses API.

## Requirements

- An ARM64 device and an APK containing ARM assets. Codex models are not offered on x86_64 devices.
- A local container workspace. The container and bundled runtime are prepared and verified automatically on first use.
- Remote SSH workspaces are not supported yet.

## Add Providers

1. Open **Settings → AI Configuration → Codex Providers**, then **Add Codex Provider**.
2. Enter a name, API key and API root URL, such as `https://api.openai.com/v1`. Do not append `/responses`; relay services must support the Responses API too.
3. Open the bottom **Model** tab and enter one model ID per line. Alternatively, load the bundled Codex catalog and remove models your service does not support. The first entry is the provider's default model.
4. Adjust the `config.toml` options if needed, then tap **Save** at the top. Leaving the editor without saving discards the draft, unlike the ordinary AI vendor editor.

You can add, enable, disable or swipe to delete multiple providers. Providers use separate configurations and threads. Keys use the App's encrypted credential storage and are not written into configuration files.

::: tip Catalog vs connectivity
Loading the catalog reads model capabilities reported by the bundled runtime. It does not verify your service's model access or send a paid chat request. Select a model and send a message to verify the connection.
:::

## Use the Existing Chat

- Select a Codex provider and model in the existing chat model picker.
- Select reasoning effort with the lightning button. Known models offer their supported levels; the session selection is saved and sent with the turn.
- Use the existing **+** button for images, files or mixed attachments. Images go to vision-capable models; other files retain their names and workspace paths for tools to read.
- **Stop** interrupts the current turn. The next message resumes the thread. Switching providers or editing/rewinding history rebuilds the thread from the App's retained history.
- Commands, file edits, approvals and PLAN / BUILD / AUTO use the App's tool-permission pipeline. Native Codex shell and patch tools are disabled.

## Configuration Options

Each option includes a localized explanation of its values and permission impact. Leave a field blank for defaults. Saved changes apply next turn; session model and effort selections take precedence. Generated config.toml also includes Chinese comments for each value, never the API key. Edit in Settings rather than replacing the file manually.

| Option | Purpose |
| --- | --- |
| `model_reasoning_effort` | Default reasoning effort; use the values offered by the editor |
| `model_reasoning_summary`, `model_verbosity` | Summary style and output detail |
| `model_context_window`, `model_auto_compact_token_limit` | Positive integers for the context window and automatic compaction threshold |
| `approval_policy`, `sandbox_mode` | Codex preferences; these cannot replace or relax App tool permissions |
| `sandbox_workspace_write.network_access` | Network preference for the Codex workspace sandbox |
| `sandbox_workspace_write.writable_roots` | Absolute paths as a JSON string array, such as `["/tmp"]` |
| `web_search` | `disabled`, `cached`, `indexed` or `live`; disabled by default, requires provider support |
| `model_providers.aicode.env_key` | API-key environment variable; system/runtime variables cannot be overwritten |
| `model_providers.aicode.requires_openai_auth` | Keep `false` for API keys; ChatGPT sign-in is not provided by the App |

Provider names, URLs and model lists generate the corresponding TOML values. The provider ID and `wire_api = "responses"` are managed by the App.

## Limits & Troubleshooting

- Codex 0.180.0 and its matching Code Mode host are automatically deployed together. Both binaries are ARM64/musl only and verified before an upgrade switches directories; do not mix host versions. Catalogs and settings are version-specific; gateway compatibility varies.
- Outbound requests use `originator: codex_cli_rs` and `User-Agent: codex_cli_rs/0.180.0`, following the bundled runtime rather than the App name or version. For persistent 403 errors, give the provider the request ID to check client access and model permissions.
- Code Mode orchestrates App tools through JavaScript while preserving permissions, PLAN restrictions and checkpoints. Node.js is not required. Host failures stop Code Mode rather than falling back to in-process execution.
- Native approval strings are on-request or never; legacy untrusted/on-failure values migrate to on-request. Models that support max, ultra or persistent can use these effort levels.
- For model/authentication errors, check Responses API support, the URL's API prefix, and the key's model access.
- Codex handles its own automatic context management. App manual compaction, auxiliary model calls and ordinary HTTP model tests do not apply to Codex.
- If environment setup fails, finish container installation in Settings. If a local-only warning appears, switch the workspace execution backend before retrying.
