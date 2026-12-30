package io.github.bytejuno.theta.plugin.pcagents

import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal fun buildPcAgentsTools(controller: PcAgentsController): List<Tool> = listOf(
    PcAgentHostsTool(controller),
    PcAgentSessionsTool(controller),
    PcAgentStartTool(controller),
    PcAgentSendTool(controller),
    PcAgentReadTool(controller),
    PcAgentControlTool(controller),
)

private fun resolveTargetHostId(controller: PcAgentsController, requested: String?): String? {
    val clean = requested?.trim().orEmpty()
    val hosts = controller.settings.value.hosts.filter { it.enabled }
    if (clean.isEmpty()) return hosts.firstOrNull()?.id
    return hosts.firstOrNull { it.id == clean || it.name.equals(clean, ignoreCase = true) }?.id
}

private fun parseEngine(raw: String?): AgentEngineKind? = when (raw?.trim()?.lowercase()) {
    "codex" -> AgentEngineKind.CODEX
    "agy", "antigravity", "acp" -> AgentEngineKind.ACP
    else -> null
}

private fun findSessionKey(
    controller: PcAgentsController,
    sessionKeyOrId: String,
    hostIdHint: String?,
): RemoteSessionKey? {
    RemoteSessionKey.decode(sessionKeyOrId)?.let { return it }
    val all = controller.sessions.value
    val byId = all.filter { it.key.sessionId == sessionKeyOrId }
    if (byId.size == 1) return byId.first().key
    if (!hostIdHint.isNullOrBlank()) {
        byId.firstOrNull { it.key.hostId == hostIdHint }?.let { return it.key }
    }
    return byId.firstOrNull()?.key
}

class PcAgentHostsTool(private val controller: PcAgentsController) : Tool {
    override val id: String = "pc_agent_hosts"
    override val spec: ToolSpec = ToolSpec(
        name = "pc_agent_hosts",
        description = "List configured Windows PC hosts (over Tailscale) and inspect Codex / Antigravity ACP connectivity and versions.",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("refresh") {
                    put("type", "boolean")
                    put("description", "Refresh live host status before returning.")
                }
            }
            put("additionalProperties", false)
        },
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = true,
        timeoutMs = 20_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        if (args["refresh"]?.jsonPrimitive?.booleanOrNull == true) {
            controller.refreshAllHosts()
        }
        val statuses = controller.hostStatuses.value
        val structured = buildJsonObject {
            putJsonArray("hosts") {
                statuses.forEach { h ->
                    addJsonObject {
                        put("id", h.hostId)
                        put("name", h.name)
                        put("baseUrl", h.baseUrl)
                        put("mode", h.mode.name)
                        put("enabled", h.enabled)
                        put("bridgeOnline", h.bridgeOnline)
                        put("codexWsState", h.codexWsState.name)
                        put("sessionCount", h.sessionCount)
                        put("activeCount", h.activeCount)
                        put("attentionCount", h.attentionCount)
                        h.info?.codex?.let { c ->
                            put("codexAvailable", c.available)
                            put("codexVersion", c.version)
                        }
                        h.info?.acpProfiles?.let { profiles ->
                            putJsonArray("acpProfiles") {
                                profiles.forEach { p ->
                                    addJsonObject {
                                        put("id", p.id)
                                        put("name", p.name)
                                        put("available", p.available)
                                        put("version", p.version)
                                    }
                                }
                            }
                        }
                        h.lastError?.let { put("lastError", it) }
                    }
                }
            }
        }
        val summary = if (statuses.isEmpty()) {
            "No PC hosts configured yet. Open Settings -> PC Agents to pair a Windows machine."
        } else {
            statuses.joinToString("\n") { h ->
                "- ${h.name} (${h.hostId}): sessions=${h.sessionCount}, active=${h.activeCount}, attention=${h.attentionCount}" +
                    (h.lastError?.let { ", error=$it" } ?: "")
            }
        }
        return ToolResult(text = summary, structured = structured, effect = ToolEffect.NONE)
    }
}

class PcAgentSessionsTool(private val controller: PcAgentsController) : Tool {
    override val id: String = "pc_agent_sessions"
    override val spec: ToolSpec = ToolSpec(
        name = "pc_agent_sessions",
        description = "List active and historical Codex and Antigravity (ACP) sessions on configured Windows hosts.",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("host_id") { put("type", "string") }
                putJsonObject("engine") {
                    put("type", "string")
                    putJsonArray("enum") { add("codex"); add("agy"); add("acp") }
                }
                putJsonObject("cwd_filter") { put("type", "string") }
                putJsonObject("limit") { put("type", "integer") }
            }
            put("additionalProperties", false)
        },
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = true,
        timeoutMs = 25_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        controller.refreshAllHosts()
        val hostId = args["host_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val engineFilter = parseEngine(args["engine"]?.jsonPrimitive?.contentOrNull)
        val cwdFilter = args["cwd_filter"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 100)

        val filtered = controller.sessions.value
            .filter { hostId.isEmpty() || it.key.hostId == hostId }
            .filter { engineFilter == null || it.key.engine == engineFilter }
            .filter { cwdFilter.isEmpty() || it.cwd.contains(cwdFilter, ignoreCase = true) }
            .take(limit)

        val structured = buildJsonObject {
            putJsonArray("sessions") {
                filtered.forEach { s ->
                    addJsonObject {
                        put("sessionKey", s.key.encode())
                        put("sessionId", s.key.sessionId)
                        put("hostId", s.key.hostId)
                        put("hostName", s.hostName)
                        put("engine", s.key.engine.name.lowercase())
                        put("profileId", s.key.profileId)
                        put("title", s.title)
                        put("cwd", s.cwd)
                        put("status", s.statusText)
                        put("active", s.active)
                        put("pendingApprovals", s.pendingApprovalCount)
                    }
                }
            }
        }
        val text = if (filtered.isEmpty()) "No matching remote sessions."
        else filtered.joinToString("\n") { s ->
            "[${s.key.engine.name}/${s.key.profileId}] ${s.title} (${s.statusText}) key=${s.key.encode()} cwd=${s.cwd}"
        }
        return ToolResult(text = text, structured = structured, effect = ToolEffect.NONE)
    }
}

class PcAgentStartTool(private val controller: PcAgentsController) : Tool {
    override val id: String = "pc_agent_start"
    override val spec: ToolSpec = ToolSpec(
        name = "pc_agent_start",
        description = "Start a new Codex or Antigravity (ACP) session on a Windows host in a specific project directory and send the initial instruction.",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("host_id") { put("type", "string") }
                putJsonObject("engine") {
                    put("type", "string")
                    putJsonArray("enum") { add("codex"); add("agy"); add("acp") }
                }
                putJsonObject("profile_id") { put("type", "string") }
                putJsonObject("cwd") { put("type", "string") }
                putJsonObject("prompt") { put("type", "string") }
                putJsonObject("model") { put("type", "string") }
                putJsonObject("effort") { put("type", "string") }
            }
            putJsonArray("required") { add("engine"); add("prompt") }
            put("additionalProperties", false)
        },
        risk = ToolRisk.WRITE,
        timeoutMs = 60_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        val hostId = resolveTargetHostId(controller, args["host_id"]?.jsonPrimitive?.contentOrNull)
            ?: return ToolResult("No enabled PC host found.", isError = true, effect = ToolEffect.NONE)
        val engine = parseEngine(args["engine"]?.jsonPrimitive?.contentOrNull)
            ?: return ToolResult("Invalid engine. Use codex or agy.", isError = true, effect = ToolEffect.NONE)
        val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (prompt.isEmpty()) return ToolResult("Prompt cannot be empty.", isError = true, effect = ToolEffect.NONE)

        val profileId = args["profile_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "agy" }
        val cwd = args["cwd"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val model = args["model"]?.jsonPrimitive?.contentOrNull
        val effort = args["effort"]?.jsonPrimitive?.contentOrNull

        val res = controller.createSession(hostId, engine, profileId, cwd, model, effort, prompt)
        return res.fold(
            onSuccess = { key ->
                val structured = buildJsonObject {
                    put("sessionKey", key.encode())
                    put("sessionId", key.sessionId)
                    put("hostId", key.hostId)
                    put("engine", key.engine.name.lowercase())
                    put("profileId", key.profileId)
                }
                ToolResult("Started remote ${key.engine.name} session: ${key.encode()}", structured = structured, effect = ToolEffect.APPLIED)
            },
            onFailure = { e -> ToolResult(e.message ?: "Failed to start remote session.", isError = true, effect = ToolEffect.UNKNOWN) },
        )
    }
}

class PcAgentSendTool(private val controller: PcAgentsController) : Tool {
    override val id: String = "pc_agent_send"
    override val spec: ToolSpec = ToolSpec(
        name = "pc_agent_send",
        description = "Send a follow-up message to an existing Codex or Antigravity session (automatically steers active Codex turns).",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("session_key") { put("type", "string") }
                putJsonObject("host_id") { put("type", "string") }
                putJsonObject("message") { put("type", "string") }
                putJsonObject("steer") { put("type", "boolean") }
            }
            putJsonArray("required") { add("session_key"); add("message") }
            put("additionalProperties", false)
        },
        risk = ToolRisk.WRITE,
        timeoutMs = 45_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        val rawKey = args["session_key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val hostHint = args["host_id"]?.jsonPrimitive?.contentOrNull
        val key = findSessionKey(controller, rawKey, hostHint)
            ?: return ToolResult("Session not found: $rawKey", isError = true, effect = ToolEffect.NONE)
        val message = args["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (message.isEmpty()) return ToolResult("Message cannot be empty.", isError = true, effect = ToolEffect.NONE)
        val steer = args["steer"]?.jsonPrimitive?.booleanOrNull ?: true

        // Ensure target session is loaded before sending
        if (controller.activeSession.value?.key != key) {
            controller.openSession(key).getOrElse {
                return ToolResult("Failed to open session: ${it.message}", isError = true, effect = ToolEffect.NONE)
            }
        }
        return controller.sendMessage(key, message, preferSteer = steer).fold(
            onSuccess = { ToolResult("Sent message to ${key.encode()}.", effect = ToolEffect.APPLIED) },
            onFailure = { ToolResult(it.message ?: "Failed to send message.", isError = true, effect = ToolEffect.UNKNOWN) },
        )
    }
}

class PcAgentReadTool(private val controller: PcAgentsController) : Tool {
    override val id: String = "pc_agent_read"
    override val spec: ToolSpec = ToolSpec(
        name = "pc_agent_read",
        description = "Read status, recent messages, command outputs, diff, and pending approval requests from a remote Codex or Antigravity session.",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("session_key") { put("type", "string") }
                putJsonObject("host_id") { put("type", "string") }
                putJsonObject("max_items") { put("type", "integer") }
            }
            putJsonArray("required") { add("session_key") }
            put("additionalProperties", false)
        },
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = true,
        timeoutMs = 30_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        val rawKey = args["session_key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val key = findSessionKey(controller, rawKey, args["host_id"]?.jsonPrimitive?.contentOrNull)
            ?: return ToolResult("Session not found: $rawKey", isError = true, effect = ToolEffect.NONE)
        val maxItems = (args["max_items"]?.jsonPrimitive?.intOrNull ?: 15).coerceIn(1, 50)
        val state = controller.readSessionSnapshot(key).getOrElse {
            return ToolResult(it.message ?: "Failed to read session.", isError = true, effect = ToolEffect.NONE)
        }
        val tail = state.items.takeLast(maxItems)
        val structured = buildJsonObject {
            put("sessionKey", state.key.encode())
            put("title", state.title)
            put("cwd", state.cwd)
            put("isRunning", state.isRunning)
            put("desktopReadOnly", state.desktopReadOnly)
            put("diffPreview", state.diffText.take(4000))
            putJsonArray("items") {
                tail.forEach { item ->
                    addJsonObject {
                        put("id", item.id)
                        put("kind", item.kind.name)
                        put("title", item.title)
                        put("text", item.text.take(2000))
                        put("status", item.status)
                    }
                }
            }
            putJsonArray("pendingApprovals") {
                state.pendingApprovals.forEach { a ->
                    addJsonObject {
                        put("requestId", a.requestIdKey)
                        put("kind", a.kind.name)
                        put("title", a.title)
                        put("detail", a.detail.take(1000))
                        putJsonArray("options") {
                            a.options.forEach { o ->
                                addJsonObject {
                                    put("id", o.id)
                                    put("label", o.label)
                                }
                            }
                        }
                    }
                }
            }
        }
        val text = buildString {
            append("${state.title} [${if (state.isRunning) "RUNNING" else if (state.desktopReadOnly) "DESKTOP_READONLY" else "IDLE"}]\n")
            if (state.pendingApprovals.isNotEmpty()) {
                append("Pending approvals: ${state.pendingApprovals.size}\n")
            }
            tail.forEach { item ->
                append("- ${item.kind}: ${item.title.ifBlank { "" }} ${item.text.take(400)}\n")
            }
            if (state.diffText.isNotBlank()) {
                append("\nDiff (${state.diffText.length} chars)")
            }
        }
        return ToolResult(text = text.trim(), structured = structured, effect = ToolEffect.NONE)
    }
}

class PcAgentControlTool(private val controller: PcAgentsController) : Tool {
    override val id: String = "pc_agent_control"
    override val spec: ToolSpec = ToolSpec(
        name = "pc_agent_control",
        description = "Interrupt an active remote Codex/Antigravity turn or respond to a pending approval request.",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("session_key") { put("type", "string") }
                putJsonObject("action") {
                    put("type", "string")
                    putJsonArray("enum") { add("interrupt"); add("approve") }
                }
                putJsonObject("request_id") { put("type", "string") }
                putJsonObject("option_id") { put("type", "string") }
            }
            putJsonArray("required") { add("session_key"); add("action") }
            put("additionalProperties", false)
        },
        risk = ToolRisk.DEVICE_CONTROL,
        timeoutMs = 20_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        val rawKey = args["session_key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val key = findSessionKey(controller, rawKey, null)
            ?: return ToolResult("Session not found: $rawKey", isError = true, effect = ToolEffect.NONE)
        return when (val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()) {
            "interrupt" -> controller.interruptSession(key).fold(
                onSuccess = { ToolResult("Interrupted ${key.encode()}.", effect = ToolEffect.APPLIED) },
                onFailure = { ToolResult(it.message ?: "Failed to interrupt.", isError = true, effect = ToolEffect.UNKNOWN) },
            )
            "approve" -> {
                val reqId = args["request_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val optId = args["option_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (reqId.isBlank() || optId.isBlank()) {
                    return ToolResult("Both request_id and option_id are required for approve.", isError = true, effect = ToolEffect.NONE)
                }
                controller.respondApproval(key, reqId, optId).fold(
                    onSuccess = { ToolResult("Responded to approval $reqId with $optId.", effect = ToolEffect.APPLIED) },
                    onFailure = { ToolResult(it.message ?: "Failed to respond to approval.", isError = true, effect = ToolEffect.UNKNOWN) },
                )
            }
            else -> ToolResult("Unsupported action: $action", isError = true, effect = ToolEffect.NONE)
        }
    }
}
