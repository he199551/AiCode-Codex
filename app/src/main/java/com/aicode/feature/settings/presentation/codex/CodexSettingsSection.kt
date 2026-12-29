package com.aicode.feature.settings.presentation.codex

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.*
import com.aicode.feature.agent.domain.codex.CodexConfigHelp
import com.aicode.feature.agent.domain.codex.CodexOptions
import compose.icons.FeatherIcons
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Server
import compose.icons.feathericons.Sliders

@Composable
internal fun CodexSettingsSection(viewModel: CodexSettingsViewModel = hiltViewModel()) {
    val providers by viewModel.providers.collectAsStateWithLifecycle()
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    BackHandler(enabled = draft != null) { viewModel.dismissEditor() }
    Column(Modifier.fillMaxSize().imePadding()) {
        Text(
            stringResource(if (viewModel.available) R.string.codex_runtime_ready else R.string.codex_arm64_only),
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm),
            style = MaterialTheme.typography.bodyMedium
        )
        error?.let { Text(it, modifier = Modifier.padding(horizontal = Spacing.lg), color = MaterialTheme.colorScheme.error) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val current = draft
        if (current == null) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                SettingsGroupHeader(stringResource(R.string.codex_providers))
                SettingsGroup {
                    SettingsRow(icon = FeatherIcons.Plus, title = stringResource(R.string.codex_add_provider), enabled = viewModel.available && !busy, onClick = { viewModel.edit() })
                }
                providers.forEach { provider ->
                    SettingsGroup {
                        SwipeToDeleteRow(onDelete = { viewModel.delete(provider.id) }, deleteEnabled = !busy) {
                            SettingsRow(
                                icon = FeatherIcons.Server, title = provider.name, subtitle = provider.baseUrl,
                                onClick = { viewModel.edit(provider) }, enabled = !busy,
                                trailing = { AppSwitch(checked = provider.isEnabled, onCheckedChange = { viewModel.setEnabled(provider.id, it) }, enabled = !busy) }
                            )
                        }
                    }
                }
            }
        } else {
            key(current.id) { CodexProviderEditor(current, viewModel, busy) }
        }
    }
}

@Composable
private fun CodexProviderEditor(current: CodexProviderDraft, viewModel: CodexSettingsViewModel, busy: Boolean) {
    val pager = rememberPagerState { 2 }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = viewModel::dismissEditor, enabled = !busy) { Text(stringResource(R.string.common_back)) }
            TextButton(onClick = viewModel::save, enabled = !busy && viewModel.available) { Text(stringResource(R.string.common_save)) }
        }
        Box(Modifier.fillMaxSize()) {
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg).padding(bottom = Spacing.xxl * 3),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    if (page == 0) {
                        CodexConnectionFields(current, viewModel, busy)
                        SettingsGroupHeader(stringResource(R.string.codex_options))
                        Text(stringResource(R.string.codex_options_hint), style = MaterialTheme.typography.bodySmall)
                        CodexOptionFields(current, viewModel, busy)
                    } else {
                        SettingsGroupHeader(stringResource(R.string.codex_models))
                        SettingsGroup {
                            Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                                AppTextField(current.models, { value -> viewModel.update { it.copy(models = value) } }, label = stringResource(R.string.codex_models), singleLine = false, minLines = 3, enabled = !busy)
                                Text(stringResource(R.string.codex_models_hint), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = viewModel::fetchModels, enabled = !busy && viewModel.available) { Text(stringResource(R.string.codex_fetch_models)) }
                            }
                        }
                    }
                }
            }
            FloatingTabBar(
                pagerState = pager,
                items = listOf(FloatingTabItem(FeatherIcons.Sliders, stringResource(R.string.provider_config)), FloatingTabItem(FeatherIcons.Cpu, stringResource(R.string.common_model))),
                maskColor = settingsPageBackground(), modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}

@Composable
private fun CodexConnectionFields(current: CodexProviderDraft, viewModel: CodexSettingsViewModel, busy: Boolean) {
    SettingsGroupHeader(stringResource(R.string.codex_connection))
    SettingsGroup {
        Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            AppTextField(current.name, { value -> viewModel.update { it.copy(name = value) } }, label = stringResource(R.string.codex_name), supportingText = { Text(stringResource(R.string.codex_help_provider_name)) }, enabled = !busy)
            AppTextField(current.baseUrl, { value -> viewModel.update { it.copy(baseUrl = value) } }, label = "model_providers.aicode.base_url", placeholder = "https://api.openai.com/v1", supportingText = { Text(stringResource(R.string.codex_help_base_url)) }, enabled = !busy)
            AppTextField(current.apiKey, { value -> viewModel.update { it.copy(apiKey = value) } }, label = stringResource(R.string.codex_api_key), visualTransformation = PasswordVisualTransformation(), supportingText = { Text(stringResource(R.string.codex_help_api_key)) }, enabled = !busy)
            SettingsRow(title = stringResource(R.string.codex_enabled), subtitle = stringResource(R.string.codex_help_enabled), trailing = {
                AppSwitch(current.enabled, { value -> viewModel.update { it.copy(enabled = value) } }, enabled = !busy)
            })
        }
    }
}

@Composable
private fun CodexOptionFields(current: CodexProviderDraft, viewModel: CodexSettingsViewModel, busy: Boolean) {
    CodexOptions.fields.forEach { field ->
        SettingsGroup {
            Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                var expanded by remember(field.key) { mutableStateOf(false) }
                val value = current.options[field.key].orEmpty()
                if (field.values.isEmpty()) {
                    AppTextField(value, { updated -> viewModel.update { it.copy(options = it.options + (field.key to updated)) } }, label = field.key, enabled = !busy)
                } else {
                    Box {
                        SettingsRow(title = field.key, subtitle = value.ifBlank { stringResource(R.string.codex_default_value) }, enabled = !busy, onClick = { expanded = true })
                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            (listOf("") + field.values).forEach { option ->
                                DropdownMenuItem(text = { Text(option.ifBlank { stringResource(R.string.codex_default_value) }) }, onClick = {
                                    viewModel.update { it.copy(options = it.options + (field.key to option)) }
                                    expanded = false
                                })
                            }
                        }
                    }
                }
                Text(
                    stringResource(CodexConfigHelp.resource(field.key)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
