package io.github.bytejuno.theta.plugin.pcagents

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * OkHttp client for the lightweight Windows/cross-platform bridge REST endpoints:
 * - `GET /api/info`
 * - `GET /api/dirs?path=...`
 * - `GET /api/codex/rollout/<threadId>?afterLine=...`
 */
class BridgeHttpClient(
    private val httpClient: OkHttpClient = defaultClient(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetchInfo(baseUrl: String, token: String): BridgeHostInfo = withContext(Dispatchers.IO) {
        val httpBase = PcAgentsConfig.toHttpBaseUrl(baseUrl)
        if (httpBase.isEmpty()) throw IOException("Bridge URL is invalid")
        val body = getJson("$httpBase/api/info", token)
        parseInfo(body)
    }

    suspend fun listDirs(baseUrl: String, token: String, path: String = ""): RemoteDirListing =
        withContext(Dispatchers.IO) {
            val httpBase = PcAgentsConfig.toHttpBaseUrl(baseUrl)
            if (httpBase.isEmpty()) throw IOException("Bridge URL is invalid")
            val q = if (path.isBlank()) "" else "?path=" + URLEncoder.encode(path, Charsets.UTF_8)
            val body = getJson("$httpBase/api/dirs$q", token)
            parseDirListing(body)
        }

    suspend fun readCodexRollout(
        baseUrl: String,
        token: String,
        threadId: String,
        afterLine: Int = 0,
    ): RolloutChunk = withContext(Dispatchers.IO) {
        val httpBase = PcAgentsConfig.toHttpBaseUrl(baseUrl)
        if (httpBase.isEmpty()) throw IOException("Bridge URL is invalid")
        val encodedId = URLEncoder.encode(threadId, Charsets.UTF_8)
        val body = getJson("$httpBase/api/codex/rollout/$encodedId?afterLine=$afterLine", token)
        parseRolloutChunk(body)
    }

    private fun getJson(url: String, token: String): JsonObject {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .apply {
                if (token.isNotBlank()) header("Authorization", "Bearer $token")
            }
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}: ${raw.take(240)}")
            }
            return json.parseToJsonElement(raw).jsonObject
        }
    }

    fun parseInfo(root: JsonObject): BridgeHostInfo {
        val codexObj = root["codex"] as? JsonObject
        val codex = BridgeCodexInfo(
            available = codexObj?.get("available")?.jsonPrimitive?.booleanOrNull ?: false,
            version = codexObj?.get("version")?.jsonPrimitive?.contentOrNull.orEmpty(),
            mode = codexObj?.get("mode")?.jsonPrimitive?.contentOrNull.orEmpty(),
            codexHome = codexObj?.get("codexHome")?.jsonPrimitive?.contentOrNull.orEmpty(),
            running = codexObj?.get("running")?.jsonPrimitive?.booleanOrNull ?: false,
        )
        val acpProfiles = (root["acpProfiles"] as? JsonArray).orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            BridgeAcpProfileInfo(
                id = id,
                name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { id },
                available = obj["available"]?.jsonPrimitive?.booleanOrNull ?: false,
                version = obj["version"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                running = obj["running"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }
        val roots = (root["defaultRoots"] as? JsonArray).orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf(String::isNotBlank) }
        val pcBridgeObj = root["pcBridge"] as? JsonObject
        val pcBridge = BridgePcBridgeInfo(
            enabled = pcBridgeObj?.get("enabled")?.jsonPrimitive?.booleanOrNull ?: false,
            serial = pcBridgeObj?.get("serial")?.jsonPrimitive?.contentOrNull.orEmpty(),
            reverseActive = pcBridgeObj?.get("reverseActive")?.jsonPrimitive?.booleanOrNull ?: false,
            lastError = pcBridgeObj?.get("lastError")?.jsonPrimitive?.contentOrNull.orEmpty(),
        )
        return BridgeHostInfo(
            bridgeVersion = root["bridgeVersion"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            hostname = root["hostname"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            platform = root["platform"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            tailscaleIp = root["tailscaleIp"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            codex = codex,
            acpProfiles = acpProfiles,
            defaultRoots = roots,
            pcBridge = pcBridge,
        )
    }

    fun parseDirListing(root: JsonObject): RemoteDirListing {
        val entries = (root["entries"] as? JsonArray).orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            RemoteDirEntry(
                name = name,
                path = path,
                isDir = obj["isDir"]?.jsonPrimitive?.booleanOrNull ?: false,
                size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L,
            )
        }
        val gitObj = root["git"] as? JsonObject
        val git = gitObj?.let {
            RemoteGitSummary(
                isRepo = it["isRepo"]?.jsonPrimitive?.booleanOrNull ?: false,
                branch = it["branch"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                changedCount = it["changedCount"]?.jsonPrimitive?.intOrNull ?: 0,
                statusLines = (it["statusLines"] as? JsonArray).orEmpty()
                    .mapNotNull { line -> line.jsonPrimitive.contentOrNull },
            )
        }
        return RemoteDirListing(
            path = root["path"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            parent = root["parent"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            entries = entries,
            git = git,
        )
    }

    fun parseRolloutChunk(root: JsonObject): RolloutChunk = RolloutChunk(
        found = root["found"]?.jsonPrimitive?.booleanOrNull ?: false,
        totalLines = root["totalLines"]?.jsonPrimitive?.intOrNull ?: 0,
        afterLine = root["afterLine"]?.jsonPrimitive?.intOrNull ?: 0,
        lines = (root["lines"] as? JsonArray).orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull },
        mtimeMs = root["mtimeMs"]?.jsonPrimitive?.longOrNull ?: 0L,
    )

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
