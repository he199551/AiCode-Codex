package com.aicode.feature.agent.data.codex

import kotlinx.serialization.json.*
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

class CodexRuntimeBundleTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private val binaries = linkedMapOf("codex" to "cli".toByteArray(), "codex-code-mode-host" to "host".toByteArray())

    @Test
    fun installsMatchedPairAndReusesOnlyVerifiedExecutables() {
        val archive = archive(binaries)
        val root = temporary.newFolder()
        val metadata = metadata(archive)
        val installed = CodexRuntimeBundle.install(metadata, root, temporary.root) { archive.inputStream() }
        assertArrayEquals(binaries.getValue("codex"), installed.resolve("codex").readBytes())
        assertArrayEquals(binaries.getValue("codex-code-mode-host"), installed.resolve("codex-code-mode-host").readBytes())
        assertTrue(CodexRuntimeBundle.executableNames.all { installed.resolve(it).canExecute() })
        assertEquals(installed, CodexRuntimeBundle.install(metadata, root, temporary.root) { error("Already installed") })
    }

    @Test
    fun missingOrCorruptHostTriggersFullPairRepair() {
        val archive = archive(binaries)
        val metadata = metadata(archive)
        val root = temporary.newFolder()
        val installed = CodexRuntimeBundle.install(metadata, root, temporary.root) { archive.inputStream() }
        installed.resolve("codex-code-mode-host").delete()
        CodexRuntimeBundle.install(metadata, root, temporary.root) { archive.inputStream() }
        assertArrayEquals(binaries.getValue("codex-code-mode-host"), installed.resolve("codex-code-mode-host").readBytes())
        installed.resolve("codex-code-mode-host").writeText("corrupted")
        CodexRuntimeBundle.install(metadata, root, temporary.root) { archive.inputStream() }
        assertArrayEquals(binaries.getValue("codex-code-mode-host"), installed.resolve("codex-code-mode-host").readBytes())
        assertEquals(listOf(installed), root.listFiles()?.toList())
    }

    @Test
    fun archiveOrBinaryChecksumFailureDoesNotReplaceExistingPair() {
        val archive = archive(binaries)
        val metadata = metadata(archive)
        val root = temporary.newFolder()
        val installed = CodexRuntimeBundle.install(metadata, root, temporary.root) { archive.inputStream() }
        installed.resolve("codex-code-mode-host").writeText("old-host")
        assertThrows(IllegalStateException::class.java) {
            CodexRuntimeBundle.install(metadata, root, temporary.root) { "tampered".byteInputStream() }
        }
        assertEquals("old-host", installed.resolve("codex-code-mode-host").readText())
        val wrongBinaries = archive(binaries + ("codex-code-mode-host" to "wrong-host".toByteArray()))
        assertThrows(IllegalStateException::class.java) {
            CodexRuntimeBundle.install(metadata(wrongBinaries), root, temporary.root) { wrongBinaries.inputStream() }
        }
        assertArrayEquals(binaries.getValue("codex"), installed.resolve("codex").readBytes())
        assertEquals(listOf(installed), root.listFiles()?.toList())
    }

    @Test
    fun incompleteOrUnexpectedEntriesAreNeverInstalled() {
        val root = temporary.newFolder()
        val invalid = listOf(
            binaries.filterKeys { it == "codex" },
            binaries + ("../escape" to byteArrayOf(1)),
            binaries + ("extra" to byteArrayOf(2))
        )
        invalid.forEach { contents ->
            val archive = archive(contents)
            assertThrows(IllegalStateException::class.java) {
                CodexRuntimeBundle.install(metadata(archive), root, temporary.root) { archive.inputStream() }
            }
            assertTrue(root.listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun upgradesUseIndependentDirectoriesAndKeepPreviousPairIntact() {
        val archive = archive(binaries)
        val root = temporary.newFolder()
        val previous = CodexRuntimeBundle.install(metadata(archive, "0.179.0"), root, temporary.root) { archive.inputStream() }
        val current = CodexRuntimeBundle.install(metadata(archive), root, temporary.root) { archive.inputStream() }
        assertNotEquals(previous, current)
        assertTrue(CodexRuntimeBundle.executableNames.all { previous.resolve(it).isFile && current.resolve(it).isFile })
    }

    private fun metadata(archive: ByteArray, version: String = "0.180.0") = buildJsonObject {
        put("formatVersion", 2)
        put("version", version)
        put("target", "aarch64-unknown-linux-musl")
        put("archiveSha256", checksum(archive))
        putJsonArray("executables") {
            binaries.forEach { (name, bytes) -> add(buildJsonObject { put("name", name); put("sha256", checksum(bytes)) }) }
        }
    }

    private fun archive(contents: Map<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(GZIPOutputStream(bytes)).use { output ->
            contents.forEach { (name, content) ->
                output.putArchiveEntry(TarArchiveEntry(name).apply { size = content.size.toLong() })
                output.write(content)
                output.closeArchiveEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun checksum(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}
