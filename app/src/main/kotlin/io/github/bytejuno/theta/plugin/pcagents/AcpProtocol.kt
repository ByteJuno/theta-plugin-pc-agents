package io.github.bytejuno.theta.plugin.pcagents

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.Instant

data class AcpCapabilities(
    val agentName: String = "",
    val agentVersion: String = "",
    val loadSession: Boolean = false,
    val supportsList: Boolean = false,
    val supportsResume: Boolean = false,
)

/**
 * Official Agent Client Protocol (ACP) JSON-RPC 2.0 client helpers, verified against `agy acp 1.6.4`.
 */
object AcpProtocol {
    suspend fun initialize(client: JsonRpcWebSocketClient): AcpCapabilities {
        val res = try {
            client.request(
                method = "initialize",
                params = buildJsonObject {
                    put("protocolVersion", 1)
                    putJsonObject("clientCapabilities") {}
                    putJsonObject("clientInfo") {
                        put("name", "theta-pc-agents")
                        put("version", "0.2.1")
                    }
                },
                timeoutMs = 15_000L,
            )
        } catch (e: JsonRpcException) {
            if (CodexProtocol.isAlreadyInitializedError(e.message)) {
                return AcpCapabilities(
                    loadSession = true,
                    supportsList = true,
                    supportsResume = true,
                )
            }
            throw e
        }
        val agentInfo = res["agentInfo"] as? JsonObject
        val caps = res["agentCapabilities"] as? JsonObject
        val sessCaps = (caps?.get("sessionCapabilities") ?: caps?.get("session_capabilities")) as? JsonObject
        return AcpCapabilities(
            agentName = agentInfo?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
            agentVersion = agentInfo?.get("version")?.jsonPrimitive?.contentOrNull.orEmpty(),
            loadSession = (caps?.get("loadSession") ?: caps?.get("load_session"))?.jsonPrimitive?.booleanOrNull ?: false,
            supportsList = sessCaps?.containsKey("list") == true,
            supportsResume = sessCaps?.containsKey("resume") == true,
        )
    }

    suspend fun listSessions(
        client: JsonRpcWebSocketClient,
        hostId: String,
        hostName: String,
        profileId: String,
        pendingCounts: Map<String, Int> = emptyMap(),
    ): List<RemoteSessionSummary> {
        val res = client.request("session/list", buildJsonObject {})
        return parseSessionList(res, hostId, hostName, profileId, pendingCounts)
    }

    suspend fun newSession(
        client: JsonRpcWebSocketClient,
        cwd: String,
    ): JsonObject = client.request(
        method = "session/new",
        params = buildJsonObject {
            put("cwd", cwd)
            putJsonArray("mcpServers") {}
        },
        timeoutMs = 20_000L,
    )

    suspend fun loadSession(
        client: JsonRpcWebSocketClient,
        sessionId: String,
        cwd: String,
    ): JsonObject = client.request(
        method = "session/load",
        params = buildJsonObject {
            put("sessionId", sessionId)
            put("cwd", cwd)
            putJsonArray("mcpServers") {}
        },
        timeoutMs = 30_000L,
    )

    suspend fun resumeSession(
        client: JsonRpcWebSocketClient,
        sessionId: String,
        cwd: String,
    ): JsonObject = client.request(
        method = "session/resume",
        params = buildJsonObject {
            put("sessionId", sessionId)
            put("cwd", cwd)
        },
        timeoutMs = 20_000L,
    )

    internal fun enqueuePrompt(
        client: JsonRpcWebSocketClient,
        sessionId: String,
        text: String,
    ): suspend () -> JsonObject = client.enqueue(
        method = "session/prompt",
        params = buildJsonObject {
            put("sessionId", sessionId)
            putJsonArray("prompt") {
                addJsonObject {
                    put("type", "text")
                    put("text", text)
                }
            }
        },
        timeoutMs = 10 * 60_000L,
    )

    fun cancel(client: JsonRpcWebSocketClient, sessionId: String): Boolean =
        client.notify(
            method = "session/cancel",
            params = buildJsonObject { put("sessionId", sessionId) },
        )

    suspend fun setModel(
        client: JsonRpcWebSocketClient,
        sessionId: String,
        modelId: String,
    ): JsonObject = client.request(
        method = "session/set_model",
        params = buildJsonObject {
            put("sessionId", sessionId)
            put("modelId", modelId)
        },
    )

    suspend fun setMode(
        client: JsonRpcWebSocketClient,
        sessionId: String,
        modeId: String,
    ): JsonObject = client.request(
        method = "session/set_mode",
        params = buildJsonObject {
            put("sessionId", sessionId)
            put("modeId", modeId)
        },
    )

    fun parseSessionList(
        res: JsonObject,
        hostId: String,
        hostName: String,
        profileId: String,
        pendingCounts: Map<String, Int> = emptyMap(),
    ): List<RemoteSessionSummary> {
        return (res["sessions"] as? JsonArray).orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val sid = obj["sessionId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "ACP 会话" }
            val updatedAtRaw = obj["updatedAt"]?.jsonPrimitive?.contentOrNull
            val updatedMs = updatedAtRaw?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
            val pending = pendingCounts[sid] ?: 0
            RemoteSessionSummary(
                key = RemoteSessionKey(hostId, AgentEngineKind.ACP, profileId, sid),
                hostName = hostName,
                title = title,
                cwd = obj["cwd"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                updatedAtMs = updatedMs,
                statusText = if (pending > 0) "待审批" else "就绪",
                active = false,
                loaded = true,
                pendingApprovalCount = pending,
                source = profileId,
            )
        }
    }

    fun parseModelsFromSessionResult(res: JsonObject): Pair<String, List<RemoteModelOption>> {
        val modelsObj = res["models"] as? JsonObject ?: return "" to emptyList()
        val current = modelsObj["currentModelId"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val options = (modelsObj["availableModels"] as? JsonArray).orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj["modelId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: id
            RemoteModelOption(
                id = id,
                name = name,
                description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }
        return current to options
    }

    fun parseModesFromSessionResult(res: JsonObject): Pair<String, List<RemoteModeOption>> {
        val modesObj = res["modes"] as? JsonObject ?: return "" to emptyList()
        val current = modesObj["currentModeId"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val options = (modesObj["availableModes"] as? JsonArray).orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: id
            RemoteModeOption(id, name)
        }
        return current to options
    }

    fun applySessionUpdate(state: RemoteSessionDetailState, note: JsonRpcNotification): RemoteSessionDetailState {
        if (note.method != "session/update") return state
        val sid = note.params["sessionId"]?.jsonPrimitive?.contentOrNull
        if (sid != state.key.sessionId) return state
        val update = note.params["update"] as? JsonObject ?: return state
        val kind = update["sessionUpdate"]?.jsonPrimitive?.contentOrNull ?: return state

        return when (kind) {
            "user_message_chunk" -> {
                val text = extractContentText(update["content"])
                if (text.isEmpty()) state else state.copy(items = appendToTailOrNew(state.items, RemoteItemKind.USER, text))
            }
            "agent_message_chunk" -> {
                val text = extractContentText(update["content"])
                val msgId = update["messageId"]?.jsonPrimitive?.contentOrNull
                if (text.isEmpty()) state else state.copy(
                    items = appendToIdOrTail(state.items, msgId, RemoteItemKind.ASSISTANT, text),
                )
            }
            "agent_thought_chunk" -> {
                val text = extractContentText(update["content"])
                if (text.isEmpty()) state else state.copy(
                    items = appendToTailOrNew(state.items, RemoteItemKind.REASONING, text, title = "思考过程"),
                )
            }
            "tool_call", "tool_call_update" -> {
                val callId = update["toolCallId"]?.jsonPrimitive?.contentOrNull ?: return state
                val title = update["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val status = update["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val contentText = extractToolContent(update["content"])
                val rawInput = update["rawInput"]?.toString().orEmpty()
                val rawOutput = update["rawOutput"]?.toString().orEmpty()
                val idx = state.items.indexOfFirst { it.id == callId }
                val updated = if (idx < 0) {
                    RemoteMessageItem(
                        id = callId,
                        kind = RemoteItemKind.TOOL,
                        text = contentText.ifBlank { rawOutput }.take(4000),
                        title = title.ifBlank { "工具调用" },
                        detail = rawInput.take(1000),
                        status = status,
                    )
                } else {
                    val prev = state.items[idx]
                    prev.copy(
                        title = title.ifBlank { prev.title },
                        status = status.ifBlank { prev.status },
                        text = (contentText.ifBlank { rawOutput }).ifBlank { prev.text }.take(4000),
                        detail = rawInput.ifBlank { prev.detail }.take(1000),
                    )
                }
                val newList = if (idx < 0) state.items + updated else state.items.toMutableList().also { it[idx] = updated }
                state.copy(items = newList)
            }
            "plan" -> {
                val entries = (update["entries"] as? JsonArray).orEmpty().mapNotNull { e ->
                    val eo = e as? JsonObject ?: return@mapNotNull null
                    val content = eo["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val status = eo["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (content.isBlank()) null else "[$status] $content"
                }.joinToString("\n")
                val item = RemoteMessageItem("acp-plan", RemoteItemKind.PLAN, entries, title = "执行计划")
                val idx = state.items.indexOfFirst { it.id == "acp-plan" }
                val newList = if (idx < 0) state.items + item else state.items.toMutableList().also { it[idx] = item }
                state.copy(items = newList)
            }
            "current_mode_update" -> {
                val modeId = update["currentModeId"]?.jsonPrimitive?.contentOrNull ?: return state
                state.copy(activeModeId = modeId)
            }
            else -> state
        }
    }

    fun parsePermissionRequest(req: JsonRpcServerRequest): PendingApproval? {
        if (req.method != "session/request_permission") return null
        val p = req.params
        val sid = p["sessionId"]?.jsonPrimitive?.contentOrNull ?: return null
        val toolCall = p["toolCall"] as? JsonObject
        val title = p["title"]?.jsonPrimitive?.contentOrNull
            ?: toolCall?.get("title")?.jsonPrimitive?.contentOrNull
            ?: "权限审批"
        val description = p["description"]?.jsonPrimitive?.contentOrNull
            ?: toolCall?.get("rawInput")?.toString()
            ?: ""
        val options = (p["options"] as? JsonArray).orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val optId = obj["optionId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: optId
            val kind = obj["kind"]?.jsonPrimitive?.contentOrNull.orEmpty()
            ApprovalOption(optId, name, kind)
        }
        return PendingApproval(
            requestIdKey = JsonRpcWebSocketClient.idKey(req.id),
            rawRequestIdJson = req.id.toString(),
            kind = ApprovalKind.ACP_PERMISSION,
            threadId = sid,
            title = title,
            detail = description.take(2000),
            options = options,
        )
    }

    fun buildPermissionResponse(optionId: String?): JsonElement = buildJsonObject {
        putJsonObject("outcome") {
            if (optionId.isNullOrBlank() || optionId == "cancelled") {
                put("outcome", "cancelled")
            } else {
                put("outcome", "selected")
                put("optionId", optionId)
            }
        }
    }

    private fun extractContentText(content: JsonElement?): String {
        val obj = content as? JsonObject ?: return ""
        return obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
    }

    private fun extractToolContent(content: JsonElement?): String {
        val arr = content as? JsonArray ?: return ""
        return arr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val inner = obj["content"] as? JsonObject
            inner?.get("text")?.jsonPrimitive?.contentOrNull
                ?: obj["text"]?.jsonPrimitive?.contentOrNull
        }.joinToString("\n")
    }

    private fun appendToIdOrTail(
        items: List<RemoteMessageItem>,
        msgId: String?,
        kind: RemoteItemKind,
        delta: String,
        title: String = "",
    ): List<RemoteMessageItem> {
        if (!msgId.isNullOrBlank()) {
            val idx = items.indexOfFirst { it.id == msgId }
            if (idx >= 0) {
                return items.toMutableList().also { it[idx] = it[idx].copy(text = it[idx].text + delta) }
            }
            return items + RemoteMessageItem(msgId, kind, delta, title = title)
        }
        return appendToTailOrNew(items, kind, delta, title)
    }

    private fun appendToTailOrNew(
        items: List<RemoteMessageItem>,
        kind: RemoteItemKind,
        delta: String,
        title: String = "",
    ): List<RemoteMessageItem> {
        val last = items.lastOrNull()
        if (last != null && last.kind == kind && last.id.startsWith("acp-stream-")) {
            return items.dropLast(1) + last.copy(text = last.text + delta)
        }
        return items + RemoteMessageItem("acp-stream-${items.size}", kind, delta, title = title)
    }
}
