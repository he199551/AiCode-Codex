package com.aicode.feature.agent.data.codex

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class CodexClientIdentity(val version: String) {
    val originator = "codex_cli_rs"
    val userAgent = "$originator/$version"
    val clientInfo = buildJsonObject {
        put("name", originator)
        put("version", version)
    }
}
