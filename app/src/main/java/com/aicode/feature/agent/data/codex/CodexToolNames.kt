package com.aicode.feature.agent.data.codex

import java.security.MessageDigest

object CodexToolNames {
    fun wireName(name: String): String {
        val readable = name.replace(Regex("[^A-Za-z0-9_]"), "_").take(40)
        val suffix = MessageDigest.getInstance("SHA-256").digest(name.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }
        return "aicode_" + readable + "_" + suffix
    }
}
