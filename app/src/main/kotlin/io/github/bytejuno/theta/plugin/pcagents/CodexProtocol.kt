package io.github.bytejuno.theta.plugin.pcagents

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Official OpenAI Codex `app-server` v2 JSON-RPC 2.0 protocol helpers, verified against `codex-cli 0.180.0`.
 */
object CodexProtocol {
    private val json = Json { ignoreUnknownKeys = true }

    fun isAlreadyInitializedError(message: String?): Boolean {
        val lower = message?.lowercase() ?: return false
        return lower.contains("already initialized")
    }

    suspend fun initialize(client: JsonRpcWebSocketClient): JsonObject {
        return try {
            val result = client.request(
                method = "initialize",
                params = buildJsonObject {
                    putJsonObject("clientInfo") {
                        put("name", "theta-pc-agents")
                        put("title", "Theta PC Agents")
                        put("version", "0.3.0")
                    }
                    putJsonObject("capabilities") {
                        put("experimentalApi", true)
                    }
                },
                timeoutMs = 15_000L,
            )
            client.notify("initialized")
            result
        } catch (e: JsonRpcException) {
            if (isAlreadyInitializedError(e.message)) {
                buildJsonObject { put("alreadyInitialized", true) }
            } else {
                throw e
            }
        }
    }

    suspend fun listThreads(
        client: JsonRpcWebSocketClient,
        limit: Int = 40,
        includeSubagents: Boolean = false,
        cwdFilter: String? = null,
    ): List<JsonObject> {
        val fullParams = buildJsonObject {
            put("limit", limit)
            put("archived", false)
            put("sortKey", "updated_at")
            put("sortDirection", "desc")
            if (!includeSubagents) {
                putJsonArray("sourceKinds") {
                    add(JsonPrimitive("cli"))
                    add(JsonPrimitive("vscode"))
                    add(JsonPrimitive("appServer"))
                }
            }
            if (!cwdFilter.isNullOrBlank()) {
                put("cwd", cwdFilter)
            }
        }
        val res = try {
            client.request(method = "thread/list", params = fullParams)
        } catch (e: JsonRpcException) {
            if (e.code == -32602 ||
                e.message.contains("invalid", ignoreCase = true) ||
                e.message.contains("unknown field", ignoreCase = true)
            ) {
                client.request(
                    method = "thread/list",
                    params = buildJsonObject { put("limit", limit) },
                )
            } else {
                throw e
            }
        }
        return (res["data"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    }

    suspend fun listLoadedThreadIds(client: JsonRpcWebSocketClient): Set<String> {
        val res = client.request("thread/loaded/list", buildJsonObject {})
        return (res["data"] as? JsonArray).orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull }
            .toSet()
    }

    suspend fun listModels(client: JsonRpcWebSocketClient): List<RemoteModelOption> {
        val res = client.request("model/list", buildJsonObject {})
        return parseModels(res)
    }

    suspend fun readThread(
        client: JsonRpcWebSocketClient,
        threadId: String,
        includeTurns: Boolean = true,
    ): JsonObject = client.request(
        method = "thread/read",
        params = buildJsonObject {
            put("threadId", threadId)
            put("includeTurns", includeTurns)
        },
    )

    suspend fun startThread(
        client: JsonRpcWebSocketClient,
        cwd: String,
        model: String? = null,
        approvalPolicy: String = "on-request",
    ): JsonObject = client.request(
        method = "thread/start",
        params = buildJsonObject {
            if (cwd.isNotBlank()) put("cwd", cwd)
            if (!model.isNullOrBlank()) put("model", model)
            put("approvalPolicy", approvalPolicy)
        },
    )

    suspend fun resumeThread(
        client: JsonRpcWebSocketClient,
        threadId: String,
    ): JsonObject = client.request(
        method = "thread/resume",
        params = buildJsonObject {
            put("threadId", threadId)
        },
    )

    suspend fun forkThread(
        client: JsonRpcWebSocketClient,
        threadId: String,
    ): JsonObject = client.request(
        method = "thread/fork",
        params = buildJsonObject {
            put("threadId", threadId)
        },
    )

    suspend fun startTurn(
        client: JsonRpcWebSocketClient,
        threadId: String,
        text: String,
        model: String? = null,
        effort: String? = null,
    ): JsonObject = client.request(
        method = "turn/start",
        params = buildJsonObject {
            put("threadId", threadId)
            putJsonArray("input") {
                addJsonObject {
                    put("type", "text")
                    put("text", text)
                }
            }
            if (!model.isNullOrBlank()) put("model", model)
            if (!effort.isNullOrBlank()) put("effort", effort)
        },
        timeoutMs = 30_000L,
    )

    suspend fun steerTurn(
        client: JsonRpcWebSocketClient,
        threadId: String,
        expectedTurnId: String,
        text: String,
    ): JsonObject = client.request(
        method = "turn/steer",
        params = buildJsonObject {
            put("threadId", threadId)
            put("expectedTurnId", expectedTurnId)
            putJsonArray("input") {
                addJsonObject {
                    put("type", "text")
                    put("text", text)
                }
            }
        },
    )

    suspend fun interruptTurn(
        client: JsonRpcWebSocketClient,
        threadId: String,
        turnId: String,
    ): JsonObject = client.request(
        method = "turn/interrupt",
        params = buildJsonObject {
            put("threadId", threadId)
            put("turnId", turnId)
        },
    )

    fun parseModels(res: JsonObject): List<RemoteModelOption> {
        return (res["data"] as? JsonArray).orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull
                ?: obj["model"]?.jsonPrimitive?.contentOrNull
                ?: return@mapNotNull null
            val name = obj["displayName"]?.jsonPrimitive?.contentOrNull
                ?: obj["name"]?.jsonPrimitive?.contentOrNull
                ?: id
            val efforts = (obj["supportedReasoningEfforts"] as? JsonArray).orEmpty().mapNotNull { e ->
                when (e) {
                    is JsonObject -> e["reasoningEffort"]?.jsonPrimitive?.contentOrNull
                    else -> e.jsonPrimitive.contentOrNull
                }
            }
            RemoteModelOption(
                id = id,
                name = name,
                description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                supportedEfforts = efforts,
            )
        }
    }

    fun parseSessionSource(elem: JsonElement?): String = when (elem) {
        is JsonPrimitive -> elem.contentOrNull.orEmpty()
        is JsonObject -> when {
            "subAgent" in elem -> {
                val sub = elem["subAgent"]
                when (sub) {
                    is JsonPrimitive -> "subAgent:${sub.contentOrNull.orEmpty()}".trimEnd(':')
                    else -> "subAgent"
                }
            }
            "custom" in elem -> {
                val c = (elem["custom"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (c.isNotBlank()) "custom:$c" else "custom"
            }
            else -> ""
        }
        else -> ""
    }

    fun isInternalThreadSource(source: String): Boolean =
        source.startsWith("subAgent", ignoreCase = true) || source.equals("exec", ignoreCase = true)

    fun parseThreadSummary(
        thread: JsonObject,
        hostId: String,
        hostName: String,
        loadedIds: Set<String>,
        pendingCounts: Map<String, Int> = emptyMap(),
    ): RemoteSessionSummary? {
        val id = thread["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val preview = thread["preview"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val name = thread["name"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val title = name.ifBlank { preview.lineSequence().firstOrNull().orEmpty().take(72) }.ifBlank { "Codex 会话" }
        val statusObj = thread["status"] as? JsonObject
        val statusType = statusObj?.get("type")?.jsonPrimitive?.contentOrNull
            ?: thread["status"]?.jsonPrimitive?.contentOrNull
            ?: "idle"
        val updatedSec = thread["updatedAt"]?.jsonPrimitive?.longOrNull
            ?: thread["recencyAt"]?.jsonPrimitive?.longOrNull
            ?: 0L
        val updatedMs = if (updatedSec in 1L..9_999_999_999L) updatedSec * 1000L else updatedSec
        val isActive = statusType == "active" || statusType == "running" || statusType == "inProgress"
        val activeFlags = (statusObj?.get("activeFlags") as? JsonArray).orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull }
        val localPending = pendingCounts[id] ?: 0
        val flagAttention = if (activeFlags.any { it == "waitingOnApproval" || it == "waitingOnUserInput" }) 1 else 0

        return RemoteSessionSummary(
            key = RemoteSessionKey(hostId, AgentEngineKind.CODEX, "codex", id),
            hostName = hostName,
            title = title,
            cwd = thread["cwd"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            updatedAtMs = updatedMs,
            statusText = when {
                localPending > 0 || flagAttention > 0 -> "待审批"
                isActive -> "运行中"
                statusType == "systemError" -> "异常"
                id in loadedIds -> "已加载"
                else -> "空闲"
            },
            active = isActive,
            loaded = id in loadedIds,
            pendingApprovalCount = maxOf(localPending, flagAttention),
            source = parseSessionSource(thread["source"]),
        )
    }

    fun extractThreadItems(thread: JsonObject): List<RemoteMessageItem> {
        val turns = (thread["turns"] as? JsonArray).orEmpty()
        val items = mutableListOf<RemoteMessageItem>()
        for (turnElem in turns) {
            val turn = turnElem as? JsonObject ?: continue
            val turnItems = (turn["items"] as? JsonArray).orEmpty()
            for (itemElem in turnItems) {
                val itemObj = itemElem as? JsonObject ?: continue
                parseThreadItem(itemObj)?.let(items::add)
            }
        }
        return items
    }

    fun extractActiveTurnId(thread: JsonObject): String? {
        val turns = (thread["turns"] as? JsonArray).orEmpty()
        for (i in turns.indices.reversed()) {
            val turn = turns[i] as? JsonObject ?: continue
            val status = turn["status"]?.jsonPrimitive?.contentOrNull
            if (status == "inProgress" || status == "active" || status == "running") {
                return turn["id"]?.jsonPrimitive?.contentOrNull
            }
        }
        return null
    }

    fun parseThreadItem(obj: JsonObject): RemoteMessageItem? {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return null
        return when (type) {
            "userMessage" -> {
                val content = (obj["content"] as? JsonArray).orEmpty().mapNotNull { part ->
                    val po = part as? JsonObject ?: return@mapNotNull null
                    po["text"]?.jsonPrimitive?.contentOrNull
                }.joinToString("\n").trim()
                if (content.isEmpty()) null else RemoteMessageItem(id, RemoteItemKind.USER, content)
            }
            "agentMessage" -> {
                val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                RemoteMessageItem(id, RemoteItemKind.ASSISTANT, text)
            }
            "reasoning" -> {
                val summary = (obj["summary"] as? JsonArray).orEmpty()
                    .mapNotNull { it.jsonPrimitive.contentOrNull }.joinToString("\n")
                val content = (obj["content"] as? JsonArray).orEmpty()
                    .mapNotNull { it.jsonPrimitive.contentOrNull }.joinToString("\n")
                val text = listOf(summary, content).filter { it.isNotBlank() }.joinToString("\n\n")
                RemoteMessageItem(id, RemoteItemKind.REASONING, text, title = "思考过程")
            }
            "commandExecution" -> {
                val cmd = obj["command"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val out = obj["aggregatedOutput"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val status = obj["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val exitCode = obj["exitCode"]?.jsonPrimitive?.intOrNull
                RemoteMessageItem(
                    id = id,
                    kind = RemoteItemKind.COMMAND,
                    text = out,
                    title = cmd.ifBlank { "命令执行" },
                    detail = obj["cwd"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    status = status,
                    exitCode = exitCode,
                )
            }
            "fileChange" -> {
                val changes = (obj["changes"] as? JsonArray).orEmpty().mapNotNull { elem ->
                    val co = elem as? JsonObject ?: return@mapNotNull null
                    val path = co["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val diff = co["diff"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (diff.isNotBlank()) "### $path\n$diff" else path
                }.joinToString("\n\n")
                RemoteMessageItem(
                    id = id,
                    kind = RemoteItemKind.FILE_CHANGE,
                    text = changes,
                    title = "文件变更",
                    status = obj["status"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            }
            "plan" -> RemoteMessageItem(id, RemoteItemKind.PLAN, obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(), title = "执行计划")
            "mcpToolCall", "dynamicToolCall" -> {
                val server = obj["server"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val tool = obj["tool"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val title = listOf(server, tool).filter { it.isNotBlank() }.joinToString("/").ifBlank { "工具调用" }
                val out = obj["result"]?.toString()
                    ?: obj["error"]?.toString()
                    ?: obj["contentItems"]?.toString()
                    ?: ""
                RemoteMessageItem(
                    id = id,
                    kind = RemoteItemKind.TOOL,
                    text = out.take(4000),
                    title = title,
                    detail = obj["arguments"]?.toString().orEmpty().take(1000),
                    status = obj["status"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            }
            else -> null
        }
    }

    fun applyNotification(state: RemoteSessionDetailState, note: JsonRpcNotification): RemoteSessionDetailState {
        val params = note.params
        val noteThreadId = params["threadId"]?.jsonPrimitive?.contentOrNull
        if (noteThreadId != state.key.sessionId) return state

        return when (note.method) {
            "turn/started" -> {
                val turnId = (params["turn"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
                state.copy(isRunning = true, activeTurnId = turnId ?: state.activeTurnId)
            }
            "turn/completed" -> {
                val turn = params["turn"] as? JsonObject
                val errMsg = (turn?.get("error") as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
                state.copy(isRunning = false, activeTurnId = null, lastError = errMsg ?: state.lastError)
            }
            "thread/status/changed" -> {
                val statusObj = params["status"] as? JsonObject
                val t = statusObj?.get("type")?.jsonPrimitive?.contentOrNull
                val running = t == "active" || t == "running" || t == "inProgress"
                state.copy(isRunning = running)
            }
            "turn/diff/updated" -> {
                val diff = params["diff"]?.jsonPrimitive?.contentOrNull.orEmpty()
                state.copy(diffText = diff)
            }
            "item/started", "item/completed" -> {
                val itemObj = params["item"] as? JsonObject ?: return state
                val parsed = parseThreadItem(itemObj) ?: return state
                state.copy(items = upsertItem(state.items, parsed))
            }
            "item/agentMessage/delta" -> {
                val itemId = params["itemId"]?.jsonPrimitive?.contentOrNull ?: return state
                val delta = params["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                state.copy(items = appendItemDelta(state.items, itemId, RemoteItemKind.ASSISTANT, delta))
            }
            "item/reasoning/textDelta", "item/reasoning/summaryTextDelta" -> {
                val itemId = params["itemId"]?.jsonPrimitive?.contentOrNull ?: return state
                val delta = params["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                state.copy(items = appendItemDelta(state.items, itemId, RemoteItemKind.REASONING, delta, title = "思考过程"))
            }
            "item/commandExecution/outputDelta" -> {
                val itemId = params["itemId"]?.jsonPrimitive?.contentOrNull ?: return state
                val delta = params["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                state.copy(items = appendItemDelta(state.items, itemId, RemoteItemKind.COMMAND, delta, title = "命令执行"))
            }
            "item/plan/delta" -> {
                val itemId = params["itemId"]?.jsonPrimitive?.contentOrNull ?: return state
                val delta = params["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                state.copy(items = appendItemDelta(state.items, itemId, RemoteItemKind.PLAN, delta, title = "执行计划"))
            }
            "serverRequest/resolved" -> {
                val resolvedId = params["requestId"]?.let(JsonRpcWebSocketClient::idKey) ?: return state
                state.copy(pendingApprovals = state.pendingApprovals.filterNot { it.requestIdKey == resolvedId })
            }
            else -> state
        }
    }

    fun parseApprovalRequest(req: JsonRpcServerRequest): PendingApproval? {
        val p = req.params
        val threadId = p["threadId"]?.jsonPrimitive?.contentOrNull ?: return null
        val turnId = p["turnId"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val itemId = p["itemId"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val idKey = JsonRpcWebSocketClient.idKey(req.id)
        val rawId = req.id.toString()

        return when (req.method) {
            "item/commandExecution/requestApproval" -> PendingApproval(
                requestIdKey = idKey,
                rawRequestIdJson = rawId,
                kind = ApprovalKind.CODEX_COMMAND,
                threadId = threadId,
                turnId = turnId,
                itemId = itemId,
                title = "命令执行审批",
                detail = listOfNotNull(
                    p["command"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                    p["reason"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                ).joinToString("\n"),
                options = listOf(
                    ApprovalOption("accept", "允许本次", "accept"),
                    ApprovalOption("acceptForSession", "本会话允许", "acceptForSession"),
                    ApprovalOption("decline", "拒绝", "decline"),
                    ApprovalOption("cancel", "拒绝并中断", "cancel"),
                ),
            )
            "item/fileChange/requestApproval" -> PendingApproval(
                requestIdKey = idKey,
                rawRequestIdJson = rawId,
                kind = ApprovalKind.CODEX_FILE_CHANGE,
                threadId = threadId,
                turnId = turnId,
                itemId = itemId,
                title = "文件修改审批",
                detail = listOfNotNull(
                    p["grantRoot"]?.jsonPrimitive?.contentOrNull?.let { "目录: $it" },
                    p["reason"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                ).joinToString("\n"),
                options = listOf(
                    ApprovalOption("accept", "允许修改", "accept"),
                    ApprovalOption("acceptForSession", "本会话允许", "acceptForSession"),
                    ApprovalOption("decline", "拒绝", "decline"),
                    ApprovalOption("cancel", "拒绝并中断", "cancel"),
                ),
            )
            "item/permissions/requestApproval" -> PendingApproval(
                requestIdKey = idKey,
                rawRequestIdJson = rawId,
                kind = ApprovalKind.CODEX_PERMISSIONS,
                threadId = threadId,
                turnId = turnId,
                itemId = itemId,
                title = "权限请求",
                detail = p["reason"]?.jsonPrimitive?.contentOrNull
                    ?: p["permissions"]?.toString().orEmpty(),
                options = listOf(
                    ApprovalOption("grant_turn", "允许本次回合", "grant_turn"),
                    ApprovalOption("grant_session", "本会话允许", "grant_session"),
                    ApprovalOption("deny", "拒绝", "deny"),
                ),
                permissionsJson = p["permissions"]?.toString(),
            )
            "item/tool/requestUserInput" -> {
                val questions = (p["questions"] as? JsonArray).orEmpty().mapNotNull { elem ->
                    val qo = elem as? JsonObject ?: return@mapNotNull null
                    val qid = qo["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val opts = (qo["options"] as? JsonArray).orEmpty().mapNotNull { o ->
                        (o as? JsonObject)?.get("label")?.jsonPrimitive?.contentOrNull
                            ?: o.jsonPrimitive.contentOrNull
                    }
                    UserInputQuestion(
                        id = qid,
                        header = qo["header"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        question = qo["question"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        options = opts,
                    )
                }
                PendingApproval(
                    requestIdKey = idKey,
                    rawRequestIdJson = rawId,
                    kind = ApprovalKind.CODEX_USER_INPUT,
                    threadId = threadId,
                    turnId = turnId,
                    itemId = itemId,
                    title = "Codex 需要你的输入",
                    detail = questions.joinToString("\n") { it.question },
                    questions = questions,
                )
            }
            else -> null
        }
    }

    fun buildApprovalResponse(
        approval: PendingApproval,
        optionId: String,
        answers: Map<String, String> = emptyMap(),
    ): JsonElement = when (approval.kind) {
        ApprovalKind.CODEX_COMMAND, ApprovalKind.CODEX_FILE_CHANGE -> buildJsonObject {
            put("decision", optionId)
        }
        ApprovalKind.CODEX_PERMISSIONS -> buildJsonObject {
            if (optionId == "deny") {
                put("permissions", buildJsonObject {})
            } else {
                val perms = approval.permissionsJson
                    ?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() }
                    ?: buildJsonObject {}
                put("permissions", perms)
                put("scope", if (optionId == "grant_session") "session" else "turn")
            }
        }
        ApprovalKind.CODEX_USER_INPUT -> buildJsonObject {
            putJsonObject("answers") {
                for (q in approval.questions) {
                    val chosen = answers[q.id]?.takeIf { it.isNotBlank() } ?: optionId
                    putJsonObject(q.id) {
                        put("answers", buildJsonArray {
                            if (chosen.isNotBlank()) add(kotlinx.serialization.json.JsonPrimitive(chosen))
                        })
                    }
                }
            }
        }
        ApprovalKind.ACP_PERMISSION -> error("Use AcpProtocol.buildPermissionResponse")
    }

    fun isActiveWriterConflict(message: String?): Boolean {
        if (message.isNullOrBlank()) return false
        val lower = message.lowercase()
        return lower.contains("active writer") ||
            lower.contains("already locked") ||
            lower.contains("in use by another") ||
            lower.contains("writer lock") ||
            lower.contains("resource busy") ||
            lower.contains("409 conflict")
    }

    /**
     * Parses read-only Codex rollout JSONL lines so desktop-locked active threads remain observable.
     */
    fun parseRolloutLines(
        lines: List<String>,
        startIndex: Int = 0,
        previous: List<RemoteMessageItem> = emptyList(),
    ): List<RemoteMessageItem> {
        val limit = 200
        val rows = ArrayDeque(previous.takeLast(limit))
        lines.forEachIndexed { offset, line ->
            val obj = runCatching { json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return@forEachIndexed
            val payload = obj["payload"] as? JsonObject ?: return@forEachIndexed
            val rowId = "rollout-${startIndex + offset}"
            val type = payload.field("type")
            when (obj.field("type")) {
                "event_msg" -> {
                    val message = payload.field("message")
                    when (type) {
                        "user_message" -> if (message.isNotBlank()) rows += RemoteMessageItem(rowId, RemoteItemKind.USER, message)
                        "agent_message" -> if (message.isNotBlank()) rows += RemoteMessageItem(rowId, RemoteItemKind.ASSISTANT, message)
                        "agent_reasoning" -> {
                            val text = payload.field("text")
                            if (text.isNotBlank()) rows += RemoteMessageItem(rowId, RemoteItemKind.REASONING, text, title = "思考过程")
                        }
                    }
                }
                "response_item" -> when (type) {
                    "message" -> {
                        val kind = when (payload.field("role")) {
                            "assistant" -> RemoteItemKind.ASSISTANT
                            "user" -> RemoteItemKind.USER
                            else -> return@forEachIndexed
                        }
                        val text = (payload["content"] as? JsonArray).orEmpty().mapNotNull { c ->
                            (c as? JsonObject)?.field("text")?.takeIf(String::isNotEmpty)
                        }.joinToString("\n").trim()
                        if (text.isNotBlank()) rows += RemoteMessageItem(rowId, kind, text)
                    }
                    "function_call", "custom_tool_call", "function_call_output", "custom_tool_call_output" ->
                        rows.addRolloutTool(rowId, type, payload)
                }
            }
            // A single bridge page can contain 500 lines. Expire calls as we go so
            // a late result is not lost when its request falls outside the window.
            if (rows.size > limit) rows.removeFirst()
        }
        return rows
    }

    private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonElement?.displayValue(): String = when (this) {
        null -> ""
        is JsonPrimitive -> contentOrNull.orEmpty()
        else -> toString()
    }

    private fun MutableList<RemoteMessageItem>.addRolloutTool(rowId: String, type: String, payload: JsonObject) {
        val family = type.removeSuffix("_output")
        val key = (payload["call_id"] as? JsonPrimitive)?.takeIf {
            it.isString && it.content.isNotBlank() && it.content.length <= 256
        }
            ?.let { "$family:${it.content}" }
        if (type == family) {
            val args = payload[if (family == "function_call") "arguments" else "input"].displayValue()
            val name = payload.field("name").ifBlank { "工具调用" }
            val duplicate = key?.let { indexOfFirst { row -> row.rolloutCallKey == key } } ?: -1
            if (duplicate >= 0 && this[duplicate].status == "running") {
                this[duplicate] = this[duplicate].copy(status = "")
            }
            add(RemoteMessageItem(rowId, RemoteItemKind.TOOL, args.take(2000), title = name,
                status = if (key != null && duplicate < 0) "running" else "", rolloutCallKey = key))
            return
        }

        // Match only an unambiguous pending request from this session, even across polls.
        // Missing, duplicate and evicted IDs must never overwrite another tool's details.
        val index = key?.let { indices.singleOrNull { i -> this[i].rolloutCallKey == key } }
        val output = payload["output"]
        val text = output.displayValue().take(3000)
        val metadata = (payload["metadata"] ?: (output as? JsonObject)?.get("metadata")) as? JsonObject
        val code = ((payload["exit_code"] ?: metadata?.get("exit_code")) as? JsonPrimitive)?.intOrNull
        val error = (payload["is_error"] as? JsonPrimitive)?.booleanOrNull
        val reported = payload.field("status").lowercase()
        val status = when {
            error == true || (code != null && code != 0) -> "failed"
            reported in setOf("failed", "cancelled", "rejected", "error") -> "failed"
            error == false || code == 0 || reported == "completed" -> "completed"
            else -> "" // Receiving output alone does not prove success.
        }
        if (index != null && this[index].status == "running") {
            this[index] = this[index].copy(detail = text, status = status, exitCode = code)
        } else if (text.isNotBlank() || status.isNotEmpty()) {
            add(RemoteMessageItem(rowId, RemoteItemKind.COMMAND, text, title = "工具输出", status = status, exitCode = code))
        }
    }

    private fun upsertItem(list: List<RemoteMessageItem>, item: RemoteMessageItem): List<RemoteMessageItem> {
        val idx = list.indexOfFirst { it.id == item.id }
        if (idx < 0) return list + item
        return list.toMutableList().also { it[idx] = item }
    }

    private fun appendItemDelta(
        list: List<RemoteMessageItem>,
        itemId: String,
        kind: RemoteItemKind,
        delta: String,
        title: String = "",
    ): List<RemoteMessageItem> {
        val idx = list.indexOfFirst { it.id == itemId }
        if (idx < 0) return list + RemoteMessageItem(itemId, kind, delta, title = title)
        val existing = list[idx]
        return list.toMutableList().also {
            it[idx] = existing.copy(text = existing.text + delta)
        }
    }
}
