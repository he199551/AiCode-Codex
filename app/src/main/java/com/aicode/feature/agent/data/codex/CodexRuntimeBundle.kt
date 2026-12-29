package com.aicode.feature.agent.data.codex

import kotlinx.serialization.json.*
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

internal object CodexRuntimeBundle {
    val executableNames = setOf("codex", "codex-code-mode-host")

    fun install(metadata: JsonObject, root: File, cache: File, openArchive: () -> InputStream): File {
        require(metadata.getValue("formatVersion").jsonPrimitive.int == 2)
        require(metadata.getValue("target").jsonPrimitive.content == "aarch64-unknown-linux-musl")
        val version = metadata.getValue("version").jsonPrimitive.content
        val archiveChecksum = metadata.getValue("archiveSha256").jsonPrimitive.content
        require(version.matches(Regex("[0-9]+[.][0-9]+[.][0-9]+")) && archiveChecksum.matches(Regex("[0-9a-f]{64}")))
        val entries = metadata.getValue("executables").jsonArray.map { it.jsonObject }
        val checksums = entries.associate { it.getValue("name").jsonPrimitive.content to it.getValue("sha256").jsonPrimitive.content }
        require(entries.size == executableNames.size && checksums.keys == executableNames)
        require(checksums.values.all { it.matches(Regex("[0-9a-f]{64}")) })
        check(root.mkdirs() || root.isDirectory)
        val directory = File(root, "$version-" + archiveChecksum.take(16))
        if (checksums.all { (name, checksum) -> File(directory, name).let { it.isFile && it.inputStream().use(::sha256) == checksum } }) {
            executableNames.forEach { check(File(directory, it).setExecutable(true, true)) }
            return directory
        }
        val archive = File.createTempFile("codex-", ".bin", cache)
        val staging = File.createTempFile("codex-", ".staging", root)
        val backup = File.createTempFile("codex-", ".backup", root)
        check(staging.delete() && staging.mkdir() && backup.delete())
        try {
            openArchive().use { source -> archive.outputStream().use { source.copyTo(it) } }
            check(archive.inputStream().use(::sha256) == archiveChecksum) { "Codex archive checksum mismatch" }
            val found = mutableSetOf<String>()
            TarArchiveInputStream(GZIPInputStream(archive.inputStream())).use { input ->
                var entry = input.nextTarEntry
                while (entry != null) {
                    check(entry.isFile && entry.name in executableNames && found.add(entry.name)) { "Unexpected Codex archive entry" }
                    val binary = File(staging, entry.name)
                    binary.outputStream().use { input.copyTo(it) }
                    check(binary.inputStream().use(::sha256) == checksums.getValue(entry.name)) { "Codex executable checksum mismatch" }
                    check(binary.setExecutable(true, true))
                    entry = input.nextTarEntry
                }
            }
            check(found == executableNames) { "Incomplete Codex runtime bundle" }
            if (directory.exists()) check(directory.renameTo(backup))
            if (!staging.renameTo(directory)) {
                if (backup.exists()) check(backup.renameTo(directory))
                error("Cannot install Codex runtime bundle")
            }
            return directory
        } finally {
            archive.delete()
            staging.deleteRecursively()
            if (directory.isDirectory) backup.deleteRecursively()
        }
    }

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var count = input.read(buffer)
        while (count >= 0) {
            digest.update(buffer, 0, count)
            count = input.read(buffer)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
