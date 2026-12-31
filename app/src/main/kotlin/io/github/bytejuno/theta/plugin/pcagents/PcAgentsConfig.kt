package io.github.bytejuno.theta.plugin.pcagents

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import java.util.UUID

const val DEFAULT_DESKTOP_AGY_URL = "https://antigravity.google"
const val DEFAULT_DESKTOP_CODEX_URL = "https://chatgpt.com/codex"

@Serializable
data class PcHostConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Windows PC",
    val connectionMode: HostConnectionMode = HostConnectionMode.BRIDGE,
    val baseUrl: String = "",
    val defaultCwd: String = "",
    val desktopAgyUrl: String = DEFAULT_DESKTOP_AGY_URL,
    val desktopCodexUrl: String = DEFAULT_DESKTOP_CODEX_URL,
    val enabled: Boolean = true,
    val acpProfileIds: List<String> = listOf("agy"),
)

@Serializable
data class PcAgentsSettings(
    val hosts: List<PcHostConfig> = emptyList(),
    val keepAliveEnabled: Boolean = true,
    val selectedHostId: String? = null,
    val sidebarSessionLimit: Int = 3,
    val hideSubagentThreads: Boolean = true,
    val sidebarProjectFilter: String = "",
)

data class ParsedPairingPayload(
    val name: String,
    val url: String,
    val token: String,
    val defaultCwd: String = "",
    val connectionMode: HostConnectionMode = HostConnectionMode.BRIDGE,
)

object PcAgentsConfig {
    const val PREF_SETTINGS = "pc_agents_settings_v1"
    private const val SECRET_TOKEN_PREFIX = "host_token_"

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun tokenSecretKey(hostId: String): String = "$SECRET_TOKEN_PREFIX$hostId"

    fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return ""
        val scheme = uri.scheme?.lowercase() ?: return ""
        if (scheme !in setOf("http", "https", "ws", "wss")) return ""
        if (!uri.rawUserInfo.isNullOrEmpty()) return "" // reject embedded credentials in URI
        val host = uri.host ?: return ""
        if (host.isBlank()) return ""
        val portPart = if (uri.port > 0) ":${uri.port}" else ""
        val pathPart = uri.rawPath.orEmpty().trimEnd('/')
        return "$scheme://$host$portPart$pathPart"
    }

    fun normalizeHttpUrl(raw: String, fallback: String = ""): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return fallback
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return fallback
        val scheme = uri.scheme?.lowercase() ?: return fallback
        if (scheme !in setOf("http", "https")) return fallback
        if (!uri.rawUserInfo.isNullOrEmpty()) return fallback
        if (uri.host.isNullOrBlank()) return fallback
        return trimmed
    }

    fun toWebSocketUrl(baseUrl: String, path: String, query: String = ""): String {
        val norm = normalizeBaseUrl(baseUrl)
        if (norm.isEmpty()) return ""
        val wsBase = when {
            norm.startsWith("https://") -> "wss://" + norm.removePrefix("https://")
            norm.startsWith("http://") -> "ws://" + norm.removePrefix("http://")
            else -> norm
        }
        val cleanPath = if (path.isEmpty()) "" else "/" + path.trimStart('/')
        val cleanQuery = if (query.isBlank()) "" else "?${query.trimStart('?')}"
        return "$wsBase$cleanPath$cleanQuery"
    }

    fun toHttpBaseUrl(baseUrl: String): String {
        val norm = normalizeBaseUrl(baseUrl)
        if (norm.isEmpty()) return ""
        return when {
            norm.startsWith("wss://") -> "https://" + norm.removePrefix("wss://")
            norm.startsWith("ws://") -> "http://" + norm.removePrefix("ws://")
            else -> norm
        }
    }

    fun parsePairingUri(rawInput: String): ParsedPairingPayload? =
        runCatching { decodePairing(rawInput) }.getOrNull()

    private fun decodePairing(rawInput: String): ParsedPairingPayload? {
        val trimmed = rawInput.trim()
        if (trimmed.length !in 1..8192) return null
        val jsonText = when {
            trimmed.startsWith("theta-pc://") -> {
                val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
                if (uri.rawAuthority != "pair" || uri.rawFragment != null || uri.rawPath.orEmpty().isNotEmpty()) return null
                val version = uri.rawQuery.orEmpty().split('&').filter { it.startsWith("v=") }
                if (version.isNotEmpty() && version != listOf("v=1")) return null
                val dataParam = uri.rawQuery
                    ?.split('&')
                    ?.mapNotNull { kv ->
                        val idx = kv.indexOf('=')
                        if (idx <= 0) null
                        else kv.substring(0, idx) to URLDecoder.decode(kv.substring(idx + 1), Charsets.UTF_8)
                    }
                    ?.singleOrNull { it.first == "data" }
                    ?.second
                    ?: return null
                runCatching {
                    val padded = dataParam.replace('-', '+').replace('_', '/').let { s ->
                        val rem = s.length % 4
                        if (rem == 0) s else s + "=".repeat(4 - rem)
                    }
                    String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
                }.getOrNull() ?: return null
            }
            trimmed.startsWith("{") -> trimmed
            else -> return null
        }

        val obj = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull() ?: return null
        val rawUrl = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val address = URI(rawUrl)
        if (address.rawQuery != null || address.rawFragment != null || address.port == 0 || address.port > 65535) return null
        val url = normalizeBaseUrl(rawUrl)
        val token = obj["token"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (url.isEmpty() || token.isEmpty() || token.any { it.isISOControl() }) return null
        val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "Windows PC" }
        val defaultCwd = obj["defaultCwd"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val mode = when (obj["mode"]?.jsonPrimitive?.contentOrNull?.lowercase()) {
            "codex_direct_ws", "direct" -> HostConnectionMode.CODEX_DIRECT_WS
            else -> HostConnectionMode.BRIDGE
        }
        return ParsedPairingPayload(
            name = name,
            url = url,
            token = token,
            defaultCwd = defaultCwd,
            connectionMode = mode,
        )
    }

    fun decodeSettings(raw: String?): PcAgentsSettings {
        if (raw.isNullOrBlank()) return PcAgentsSettings()
        return runCatching { json.decodeFromString<PcAgentsSettings>(raw) }.getOrDefault(PcAgentsSettings())
    }

    fun encodeSettings(settings: PcAgentsSettings): String = json.encodeToString(PcAgentsSettings.serializer(), settings)
}
