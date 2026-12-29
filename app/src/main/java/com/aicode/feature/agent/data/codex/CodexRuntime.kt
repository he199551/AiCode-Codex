package com.aicode.feature.agent.data.codex

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import com.aicode.R
import com.aicode.feature.agent.domain.codex.CodexConfigHelp
import com.aicode.feature.agent.domain.codex.CodexPreferences
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.execution.domain.ContainerInstaller
import com.aicode.feature.execution.domain.LocalStdioLauncher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CodexRuntime @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val installer: ContainerInstaller,
    private val launcher: LocalStdioLauncher,
    private val preferences: CodexPreferences
) {
    private val installLock = Mutex()
    private var installedDirectory: File? = null
    private val metadata by lazy {
        Json.parseToJsonElement(context.assets.open("codex/runtime.json").bufferedReader().use { it.readText() }).jsonObject
    }
    private val identity by lazy { CodexClientIdentity(metadata.getValue("version").jsonPrimitive.content) }

    val available: Boolean
        get() = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" &&
            runCatching { context.assets.open("codex/codex-arm64.bin").close() }.isSuccess

    fun environmentKey(): String = launcher.environmentKey()

    suspend fun start(provider: AIProviderConfig, workspace: String?, optionsOverride: Map<String, String>? = null): CodexRpcClient = withContext(Dispatchers.IO) {
        check(available) { context.getString(R.string.codex_arm64_only) }
        val directory = install()
        val home = File(installer.aicodeDir, "codex/providers/" + provider.id.removePrefix("builtin:codex:"))
        require(home.canonicalFile.parentFile == File(installer.aicodeDir, "codex/providers").canonicalFile)
        check(home.mkdirs() || home.isDirectory)
        val options = optionsOverride ?: preferences.options(provider.id)
        val catalog = installer.containerPathFor(File(directory, "models.json"))
        val chinese = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) })
        val configuration = CodexToml.render(provider, options, catalog, identity) { key -> chinese.getString(CodexConfigHelp.resource(key)) }
        val temporary = File.createTempFile("config-", ".toml", home)
        try {
            temporary.writeText(configuration)
            check(temporary.renameTo(File(home, "config.toml")))
        } finally {
            temporary.delete()
        }
        CodexRpcClient(launcher.start(
            installer.containerPathFor(File(directory, "codex")),
            listOf("app-server") + CodexToml.overrides(configuration),
            workspace,
            mapOf("CODEX_HOME" to installer.containerPathFor(home), (options["model_providers.aicode.env_key"]?.takeIf { it.isNotBlank() } ?: "AICODE_CODEX_API_KEY") to provider.firstUsableApiKey)
        ), identity, secrets = listOf(provider.firstUsableApiKey))
    }

    private suspend fun install(): File = installLock.withLock {
        installedDirectory?.takeIf { directory ->
            CodexRuntimeBundle.executableNames.all { File(directory, it).canExecute() } && File(directory, "models.json").isFile
        }?.let { return@withLock it }
        val directory = CodexRuntimeBundle.install(metadata, File(installer.aicodeDir, "codex/runtimes"), context.cacheDir) {
            context.assets.open("codex/codex-arm64.bin")
        }
        val catalog = File.createTempFile("models-", ".json", directory)
        try {
            context.assets.open("codex/models.json").use { source -> catalog.outputStream().use { source.copyTo(it) } }
            check(catalog.renameTo(File(directory, "models.json")))
        } finally {
            catalog.delete()
        }
        installedDirectory = directory
        directory
    }
}
