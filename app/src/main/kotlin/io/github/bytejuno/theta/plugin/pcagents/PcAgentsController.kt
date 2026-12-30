package io.github.bytejuno.theta.plugin.pcagents

import io.github.bytejuno.thetacore.sdk.KeepAliveLease
import io.github.bytejuno.thetacore.sdk.PluginContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private class ManagedClient(
    val ws: JsonRpcWebSocketClient,
    val mutex: Mutex = Mutex(),
    @Volatile var initialized: Boolean = false,
    @Volatile var acpCaps: AcpCapabilities? = null,
    val detachCallbacks: MutableList<() -> Unit> = mutableListOf(),
) {
    fun close() {
        detachCallbacks.forEach { runCatching { it() } }
        detachCallbacks.clear()
        initialized = false
        ws.close()
    }
}

class PcAgentsController(
    private val ctx: PluginContext,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build(),
) {
    private val bridgeHttp = BridgeHttpClient(
        httpClient.newBuilder().readTimeout(15, TimeUnit.SECONDS).build(),
    )
    private val json = Json { ignoreUnknownKeys = true }
    private val clientsLock = Mutex()
    private val codexClients = ConcurrentHashMap<String, ManagedClient>()
    private val acpClients = ConcurrentHashMap<String, ManagedClient>() // key = "$hostId|$profileId"
    private val pendingApprovalsBySession = ConcurrentHashMap<RemoteSessionKey, MutableMap<String, PendingApproval>>()
    private val hostErrors = ConcurrentHashMap<String, String>()
    private val hostInfos = ConcurrentHashMap<String, BridgeHostInfo>()
    private val bridgeReachable = ConcurrentHashMap<String, Boolean>()

    private val _settings = MutableStateFlow(PcAgentsSettings())
    val settings: StateFlow<PcAgentsSettings> = _settings.asStateFlow()

    private val _hostStatuses = MutableStateFlow<List<HostRuntimeStatus>>(emptyList())
    val hostStatuses: StateFlow<List<HostRuntimeStatus>> = _hostStatuses.asStateFlow()

    private val _sessions = MutableStateFlow<List<RemoteSessionSummary>>(emptyList())
    val sessions: StateFlow<List<RemoteSessionSummary>> = _sessions.asStateFlow()

    private val _activeSession = MutableStateFlow<RemoteSessionDetailState?>(null)
    val activeSession: StateFlow<RemoteSessionDetailState?> = _activeSession.asStateFlow()

    private val _loadingSessions = MutableStateFlow(false)
    val loadingSessions: StateFlow<Boolean> = _loadingSessions.asStateFlow()

    @Volatile
    private var keepAliveLease: KeepAliveLease? = null

    @Volatile
    private var rolloutPollJob: Job? = null

    @Volatile
    private var currentOpenedKey: RemoteSessionKey? = null

    @Volatile
    private var shutdown = false

    fun initializeAsync() {
        ctx.scope.launch(Dispatchers.IO) {
            loadSettings()
            refreshAllHosts()
        }
    }

    private suspend fun loadSettings() = withContext(Dispatchers.IO) {
        val raw = runCatching { ctx.prefs.get(PcAgentsConfig.PREF_SETTINGS) }.getOrNull()
        _settings.value = PcAgentsConfig.decodeSettings(raw)
    }

    private suspend fun persistSettings(updated: PcAgentsSettings) = withContext(Dispatchers.IO) {
        ctx.prefs.put(PcAgentsConfig.PREF_SETTINGS, PcAgentsConfig.encodeSettings(updated))
        _settings.value = updated
    }

    fun getHostToken(hostId: String): String =
        runCatching { ctx.secrets.get(PcAgentsConfig.tokenSecretKey(hostId)).orEmpty() }.getOrDefault("")

    fun getHostConfig(hostId: String): PcHostConfig? =
        _settings.value.hosts.firstOrNull { it.id == hostId }

    fun hasToken(hostId: String): Boolean = getHostToken(hostId).isNotBlank()

    suspend fun saveHost(config: PcHostConfig, newToken: String?): Result<PcHostConfig> = runCatching {
        val normUrl = PcAgentsConfig.normalizeBaseUrl(config.baseUrl)
        require(normUrl.isNotEmpty()) { "请输入有效的 Tailscale 或局域网地址（例如 http://100.x.y.z:4590）" }
        val clean = config.copy(
            id = config.id.ifBlank { UUID.randomUUID().toString() },
            name = config.name.trim().ifBlank { "Windows PC" },
            baseUrl = normUrl,
            defaultCwd = config.defaultCwd.trim(),
            desktopAgyUrl = PcAgentsConfig.normalizeHttpUrl(config.desktopAgyUrl, DEFAULT_DESKTOP_AGY_URL),
            desktopCodexUrl = PcAgentsConfig.normalizeHttpUrl(config.desktopCodexUrl, DEFAULT_DESKTOP_CODEX_URL),
            acpProfileIds = config.acpProfileIds.map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("agy") },
        )
        val prev = getHostConfig(clean.id)
        val endpointChanged = prev != null && prev.baseUrl != clean.baseUrl
        val trimmedToken = newToken?.trim().orEmpty()
        withContext(Dispatchers.IO) {
            if (trimmedToken.isNotEmpty()) {
                ctx.secrets.put(PcAgentsConfig.tokenSecretKey(clean.id), trimmedToken)
            } else if (endpointChanged) {
                throw IllegalArgumentException("更换主机地址后必须重新填写 Bearer Token")
            }
        }
        val current = _settings.value
        val existingIdx = current.hosts.indexOfFirst { it.id == clean.id }
        val newList = if (existingIdx >= 0) {
            current.hosts.toMutableList().also { it[existingIdx] = clean }
        } else {
            current.hosts + clean
        }
        persistSettings(
            current.copy(
                hosts = newList,
                selectedHostId = current.selectedHostId ?: clean.id,
            ),
        )
        resetHostConnections(clean.id)
        hostErrors.remove(clean.id)
        runCatching { refreshHost(clean) }
            .onFailure { err ->
                hostErrors[clean.id] = err.message ?: err.javaClass.simpleName
                rebuildHostStatuses()
            }
        clean
    }

    suspend fun importPairingUri(raw: String): Result<PcHostConfig> = runCatching {
        val parsed = PcAgentsConfig.parsePairingUri(raw)
            ?: throw IllegalArgumentException("无法识别配对串，请粘贴 install-windows.ps1 输出的 theta-pc:// 链接或 JSON")
        val existing = _settings.value.hosts.firstOrNull { it.baseUrl == parsed.url }
        val cfg = (existing ?: PcHostConfig(id = UUID.randomUUID().toString())).copy(
            name = parsed.name,
            baseUrl = parsed.url,
            defaultCwd = parsed.defaultCwd.ifBlank { existing?.defaultCwd.orEmpty() },
            connectionMode = parsed.connectionMode,
            enabled = true,
        )
        saveHost(cfg, parsed.token).getOrThrow()
    }

    suspend fun deleteHost(hostId: String) {
        resetHostConnections(hostId)
        hostErrors.remove(hostId)
        hostInfos.remove(hostId)
        bridgeReachable.remove(hostId)
        pendingApprovalsBySession.keys.filter { it.hostId == hostId }.forEach { pendingApprovalsBySession.remove(it) }
        withContext(Dispatchers.IO) {
            runCatching { ctx.secrets.remove(PcAgentsConfig.tokenSecretKey(hostId)) }
        }
        val current = _settings.value
        val newList = current.hosts.filterNot { it.id == hostId }
        persistSettings(
            current.copy(
                hosts = newList,
                selectedHostId = if (current.selectedHostId == hostId) newList.firstOrNull()?.id else current.selectedHostId,
            ),
        )
        _sessions.value = _sessions.value.filterNot { it.key.hostId == hostId }
        rebuildHostStatuses()
        syncKeepAlive()
    }

    suspend fun setKeepAliveEnabled(enabled: Boolean) {
        persistSettings(_settings.value.copy(keepAliveEnabled = enabled))
        syncKeepAlive()
    }

    suspend fun setSidebarSessionLimit(limit: Int) {
        persistSettings(_settings.value.copy(sidebarSessionLimit = limit.coerceIn(0, 20)))
    }

    suspend fun setHideSubagentThreads(hide: Boolean) {
        persistSettings(_settings.value.copy(hideSubagentThreads = hide))
        refreshAllHosts()
    }

    suspend fun setSidebarProjectFilter(filter: String) {
        persistSettings(_settings.value.copy(sidebarProjectFilter = filter.trim()))
    }

    suspend fun setHostEnabled(hostId: String, enabled: Boolean) {
        val current = _settings.value
        val updated = current.hosts.map { if (it.id == hostId) it.copy(enabled = enabled) else it }
        persistSettings(current.copy(hosts = updated))
        if (!enabled) {
            resetHostConnections(hostId)
            _sessions.value = _sessions.value.filterNot { it.key.hostId == hostId }
        } else {
            updated.firstOrNull { it.id == hostId }?.let { refreshHost(it) }
        }
        rebuildHostStatuses()
        syncKeepAlive()
    }

    suspend fun testHost(hostId: String): Result<String> = runCatching {
        val cfg = getHostConfig(hostId) ?: throw IllegalStateException("未找到主机配置")
        val token = getHostToken(hostId)
        if (cfg.connectionMode == HostConnectionMode.BRIDGE) {
            val info = runCatching { bridgeHttp.fetchInfo(cfg.baseUrl, token) }
                .onSuccess {
                    hostInfos[cfg.id] = it
                    bridgeReachable[cfg.id] = true
                }
                .onFailure { bridgeReachable[cfg.id] = false }
                .getOrThrow()
            val codexCheck = if (info.codex.available) {
                runCatching {
                    val client = ensureCodexClient(cfg)
                    val threads = CodexProtocol.listThreads(client.ws, limit = 5)
                    "Codex ✓ (${info.codex.version.ifBlank { "OK" }}, ${threads.size} 会话)"
                }.getOrElse { "Codex ✗ (${it.message})" }
            } else "Codex 未安装"
            val acpChecks = info.acpProfiles.map { p ->
                if (!p.available) "${p.name} 未安装"
                else runCatching {
                    val client = ensureAcpClient(cfg, p.id)
                    val sessions = AcpProtocol.listSessions(client.ws, cfg.id, cfg.name, p.id)
                    "${p.name} ✓ (${p.version.ifBlank { client.acpCaps?.agentVersion.orEmpty() }}, ${sessions.size} 会话)"
                }.getOrElse { "${p.name} ✗ (${it.message})" }
            }
            hostErrors.remove(cfg.id)
            rebuildHostStatuses()
            buildString {
                append("桥接 v${info.bridgeVersion} · ${info.hostname} (${info.platform})")
                if (info.pcBridge.enabled) {
                    append("\nPC Bridge 隧道: ")
                    append(if (info.pcBridge.reverseActive) "✓ (${info.pcBridge.serial})" else "等待重连 (${info.pcBridge.serial})")
                    if (info.pcBridge.lastError.isNotBlank()) append(" · ${info.pcBridge.lastError}")
                } else if (info.tailscaleIp.isNotBlank()) {
                    append("\nTailscale: ${info.tailscaleIp}")
                }
                append("\n").append(codexCheck)
                if (acpChecks.isNotEmpty()) append("\n").append(acpChecks.joinToString("\n"))
            }
        } else {
            val client = ensureCodexClient(cfg)
            val threads = CodexProtocol.listThreads(client.ws, limit = 5)
            hostErrors.remove(cfg.id)
            rebuildHostStatuses()
            "Codex 原生 WS 直连 ✓ (${threads.size} 会话)"
        }
    }.onFailure { err ->
        hostErrors[hostId] = err.message ?: err.javaClass.simpleName
        rebuildHostStatuses()
    }

    suspend fun listRemoteDirs(hostId: String, path: String = ""): Result<RemoteDirListing> = runCatching {
        val cfg = getHostConfig(hostId) ?: throw IllegalStateException("未找到主机配置")
        if (cfg.connectionMode != HostConnectionMode.BRIDGE) {
            throw IllegalStateException("仅桥接模式支持浏览 Windows 目录")
        }
        bridgeHttp.listDirs(cfg.baseUrl, getHostToken(hostId), path)
    }

    suspend fun refreshAllHosts(): List<RemoteSessionSummary> {
        _loadingSessions.value = true
        return try {
            val all = mutableListOf<RemoteSessionSummary>()
            for (cfg in _settings.value.hosts) {
                if (cfg.enabled) {
                    all += refreshHost(cfg)
                }
            }
            val sorted = all.sortedWith(
                compareByDescending<RemoteSessionSummary> { it.pendingApprovalCount > 0 }
                    .thenByDescending { it.active }
                    .thenByDescending { it.updatedAtMs },
            )
            _sessions.value = sorted
            rebuildHostStatuses()
            syncKeepAlive()
            sorted
        } finally {
            _loadingSessions.value = false
        }
    }

    suspend fun refreshHost(cfg: PcHostConfig): List<RemoteSessionSummary> {
        if (!cfg.enabled) return emptyList()
        val collected = mutableListOf<RemoteSessionSummary>()
        val token = getHostToken(cfg.id)
        var anyError: String? = null

        if (cfg.connectionMode == HostConnectionMode.BRIDGE) {
            runCatching { bridgeHttp.fetchInfo(cfg.baseUrl, token) }
                .onSuccess {
                    hostInfos[cfg.id] = it
                    bridgeReachable[cfg.id] = true
                }
                .onFailure {
                    bridgeReachable[cfg.id] = false
                    anyError = it.message ?: it.javaClass.simpleName
                }
        }

        // Codex threads
        val codexAvailable = cfg.connectionMode == HostConnectionMode.CODEX_DIRECT_WS ||
            (hostInfos[cfg.id]?.codex?.available ?: true)
        if (codexAvailable) {
            runCatching {
                val client = ensureCodexClient(cfg)
                val hideSubagents = _settings.value.hideSubagentThreads
                val loaded = runCatching { CodexProtocol.listLoadedThreadIds(client.ws) }.getOrDefault(emptySet())
                val threads = CodexProtocol.listThreads(
                    client.ws,
                    limit = 40,
                    includeSubagents = !hideSubagents,
                )
                val pendingMap = pendingCountMapFor(cfg.id, AgentEngineKind.CODEX, "codex")
                threads.mapNotNull { CodexProtocol.parseThreadSummary(it, cfg.id, cfg.name, loaded, pendingMap) }
                    .let { list ->
                        if (hideSubagents) list.filterNot { CodexProtocol.isInternalThreadSource(it.source) }
                        else list
                    }
            }.onSuccess { collected += it }
                .onFailure { anyError = anyError ?: it.message ?: it.javaClass.simpleName }
        }

        // ACP profiles (bridge mode only)
        if (cfg.connectionMode == HostConnectionMode.BRIDGE) {
            val info = hostInfos[cfg.id]
            val profileIds = info?.acpProfiles?.filter { it.available }?.map { it.id } ?: cfg.acpProfileIds
            for (pid in profileIds) {
                runCatching {
                    val client = ensureAcpClient(cfg, pid)
                    val pendingMap = pendingCountMapFor(cfg.id, AgentEngineKind.ACP, pid)
                    AcpProtocol.listSessions(client.ws, cfg.id, cfg.name, pid, pendingMap)
                }.onSuccess { collected += it }
                    .onFailure { anyError = anyError ?: it.message ?: it.javaClass.simpleName }
            }
        }

        if (anyError == null) hostErrors.remove(cfg.id) else hostErrors[cfg.id] = anyError
        // Merge host slice into global session list so single-host refresh stays fresh
        val merged = (_sessions.value.filterNot { it.key.hostId == cfg.id } + collected)
            .sortedWith(
                compareByDescending<RemoteSessionSummary> { it.pendingApprovalCount > 0 }
                    .thenByDescending { it.active }
                    .thenByDescending { it.updatedAtMs },
            )
        _sessions.value = merged
        rebuildHostStatuses()
        syncKeepAlive()
        return collected
    }

    suspend fun openSession(key: RemoteSessionKey): Result<RemoteSessionDetailState> = runCatching {
        stopRolloutPolling()
        currentOpenedKey = key
        val cfg = getHostConfig(key.hostId) ?: throw IllegalStateException("主机不存在或已删除")
        val initialSummary = _sessions.value.firstOrNull { it.key == key }
        val existingApprovals = pendingApprovalsBySession[key]?.values?.toList().orEmpty()
        _activeSession.value = RemoteSessionDetailState(
            key = key,
            hostName = cfg.name,
            title = initialSummary?.title.orEmpty().ifBlank { "加载中…" },
            cwd = initialSummary?.cwd.orEmpty(),
            loading = true,
            pendingApprovals = existingApprovals,
        )

        when (key.engine) {
            AgentEngineKind.CODEX -> openCodexSession(cfg, key)
            AgentEngineKind.ACP -> openAcpSession(cfg, key, initialSummary?.cwd.orEmpty().ifBlank { cfg.defaultCwd })
        }
    }.onFailure { err ->
        val cur = _activeSession.value
        if (cur?.key == key) {
            _activeSession.value = cur.copy(loading = false, lastError = err.message ?: err.javaClass.simpleName)
        }
    }

    private suspend fun openCodexSession(cfg: PcHostConfig, key: RemoteSessionKey): RemoteSessionDetailState {
        val client = ensureCodexClient(cfg)
        val models = runCatching { CodexProtocol.listModels(client.ws) }.getOrDefault(emptyList())
        val readRes = CodexProtocol.readThread(client.ws, key.sessionId, includeTurns = true)
        val thread = (readRes["thread"] as? JsonObject) ?: readRes
        val items = CodexProtocol.extractThreadItems(thread)
        val activeTurnId = CodexProtocol.extractActiveTurnId(thread)
        val title = thread["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: thread["preview"]?.jsonPrimitive?.contentOrNull?.lineSequence()?.firstOrNull()?.take(72)
            ?: "Codex 会话"
        val cwd = thread["cwd"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val model = thread["model"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val effort = thread["reasoningEffort"]?.jsonPrimitive?.contentOrNull.orEmpty()

        var readOnly = false
        var lockReason = ""
        runCatching { CodexProtocol.resumeThread(client.ws, key.sessionId) }
            .onFailure { err ->
                if (CodexProtocol.isActiveWriterConflict(err.message)) {
                    readOnly = true
                    lockReason = "Codex 桌面端正在占用此会话写锁，已切换为只读实时追踪"
                }
            }

        val state = RemoteSessionDetailState(
            key = key,
            hostName = cfg.name,
            title = title,
            cwd = cwd,
            loading = false,
            isRunning = activeTurnId != null,
            desktopReadOnly = readOnly,
            desktopLockReason = lockReason,
            activeTurnId = activeTurnId,
            items = items,
            pendingApprovals = pendingApprovalsBySession[key]?.values?.toList().orEmpty(),
            availableModels = models,
            activeModelId = model,
            activeEffort = effort,
            statusNotice = if (readOnly) lockReason else null,
        )
        _activeSession.value = state
        if (readOnly && cfg.connectionMode == HostConnectionMode.BRIDGE) {
            startRolloutPolling(cfg, key)
        }
        syncKeepAlive()
        return state
    }

    private suspend fun openAcpSession(
        cfg: PcHostConfig,
        key: RemoteSessionKey,
        cwdHint: String,
    ): RemoteSessionDetailState {
        val client = ensureAcpClient(cfg, key.profileId)
        val caps = client.acpCaps
        val targetCwd = cwdHint.ifBlank { hostInfos[cfg.id]?.defaultRoots?.firstOrNull().orEmpty() }

        // Clear local buffer BEFORE session/load so synchronous replay notifications rebuild clean history.
        _activeSession.value = _activeSession.value?.copy(items = emptyList(), loading = true, lastError = null)
        val res = if (caps?.loadSession == true) {
            AcpProtocol.loadSession(client.ws, key.sessionId, targetCwd)
        } else {
            AcpProtocol.resumeSession(client.ws, key.sessionId, targetCwd)
        }
        val (activeModel, models) = AcpProtocol.parseModelsFromSessionResult(res)
        val (activeMode, modes) = AcpProtocol.parseModesFromSessionResult(res)
        val cur = _activeSession.value
        val finalState = (cur?.takeIf { it.key == key } ?: RemoteSessionDetailState(key = key, hostName = cfg.name)).copy(
            hostName = cfg.name,
            cwd = targetCwd,
            loading = false,
            availableModels = models,
            activeModelId = activeModel,
            availableModes = modes,
            activeModeId = activeMode,
            pendingApprovals = pendingApprovalsBySession[key]?.values?.toList().orEmpty(),
            lastError = null,
        )
        _activeSession.value = finalState
        syncKeepAlive()
        return finalState
    }

    suspend fun createSession(
        hostId: String,
        engine: AgentEngineKind,
        profileId: String,
        cwd: String,
        model: String? = null,
        effort: String? = null,
        initialPrompt: String = "",
    ): Result<RemoteSessionKey> = runCatching {
        val cfg = getHostConfig(hostId) ?: throw IllegalStateException("未找到主机配置")
        val targetCwd = cwd.trim().ifBlank { cfg.defaultCwd.trim() }
            .ifBlank { hostInfos[cfg.id]?.defaultRoots?.firstOrNull().orEmpty() }
        require(targetCwd.isNotBlank()) { "请选择或填写 Windows 工作目录" }

        val key = when (engine) {
            AgentEngineKind.CODEX -> {
                val client = ensureCodexClient(cfg)
                val res = CodexProtocol.startThread(client.ws, targetCwd, model?.takeIf { it.isNotBlank() })
                val thread = (res["thread"] as? JsonObject) ?: res
                val threadId = thread["id"]?.jsonPrimitive?.contentOrNull
                    ?: throw IOException("Codex 未返回 threadId")
                val k = RemoteSessionKey(cfg.id, AgentEngineKind.CODEX, "codex", threadId)
                val title = initialPrompt.trim().lineSequence().firstOrNull()?.take(72)?.ifBlank { "新 Codex 会话" } ?: "新 Codex 会话"
                val models = runCatching { CodexProtocol.listModels(client.ws) }.getOrDefault(emptyList())
                currentOpenedKey = k
                _activeSession.value = RemoteSessionDetailState(
                    key = k,
                    hostName = cfg.name,
                    title = title,
                    cwd = targetCwd,
                    availableModels = models,
                    activeModelId = model.orEmpty().ifBlank { res["model"]?.jsonPrimitive?.contentOrNull.orEmpty() },
                    activeEffort = effort.orEmpty(),
                )
                if (initialPrompt.isNotBlank()) {
                    sendMessage(k, initialPrompt).getOrThrow()
                }
                k
            }
            AgentEngineKind.ACP -> {
                val pid = profileId.ifBlank { "agy" }
                val client = ensureAcpClient(cfg, pid)
                val res = AcpProtocol.newSession(client.ws, targetCwd)
                val sid = res["sessionId"]?.jsonPrimitive?.contentOrNull
                    ?: throw IOException("ACP 未返回 sessionId")
                val (activeModel, models) = AcpProtocol.parseModelsFromSessionResult(res)
                val (activeMode, modes) = AcpProtocol.parseModesFromSessionResult(res)
                val k = RemoteSessionKey(cfg.id, AgentEngineKind.ACP, pid, sid)
                currentOpenedKey = k
                _activeSession.value = RemoteSessionDetailState(
                    key = k,
                    hostName = cfg.name,
                    title = initialPrompt.trim().lineSequence().firstOrNull()?.take(72)?.ifBlank { "新 $pid 会话" } ?: "新 $pid 会话",
                    cwd = targetCwd,
                    availableModels = models,
                    activeModelId = activeModel,
                    availableModes = modes,
                    activeModeId = activeMode,
                )
                if (!model.isNullOrBlank() && model != activeModel) {
                    runCatching { AcpProtocol.setModel(client.ws, sid, model) }
                        .onSuccess {
                            _activeSession.value = _activeSession.value?.copy(activeModelId = model)
                        }
                }
                if (initialPrompt.isNotBlank()) {
                    sendMessage(k, initialPrompt).getOrThrow()
                }
                k
            }
        }
        ctx.scope.launch(Dispatchers.IO) { runCatching { refreshHost(cfg) } }
        key
    }

    suspend fun sendMessage(
        key: RemoteSessionKey,
        rawText: String,
        preferSteer: Boolean = true,
    ): Result<Unit> = runCatching {
        val text = rawText.trim()
        require(text.isNotEmpty()) { "消息不能为空" }
        val cfg = getHostConfig(key.hostId) ?: throw IllegalStateException("未找到主机配置")
        val cur = _activeSession.value?.takeIf { it.key == key }
        if (cur?.desktopReadOnly == true) {
            throw IllegalStateException("此会话正被 Codex 桌面端占用，当前为只读追踪模式")
        }

        when (key.engine) {
            AgentEngineKind.CODEX -> {
                val client = ensureCodexClient(cfg)
                if (cur != null) {
                    _activeSession.value = cur.copy(sending = true, lastError = null)
                }
                try {
                    val activeTurnId = cur?.activeTurnId
                    if (preferSteer && cur?.isRunning == true && !activeTurnId.isNullOrBlank()) {
                        CodexProtocol.steerTurn(client.ws, key.sessionId, activeTurnId, text)
                        appendNoticeIfActive(key, "已发送运行中插话")
                    } else {
                        val resp = try {
                            CodexProtocol.startTurn(
                                client = client.ws,
                                threadId = key.sessionId,
                                text = text,
                                model = cur?.activeModelId?.takeIf { it.isNotBlank() },
                                effort = cur?.activeEffort?.takeIf { it.isNotBlank() },
                            )
                        } catch (e: JsonRpcException) {
                            val msg = e.message.lowercase()
                            when {
                                CodexProtocol.isActiveWriterConflict(e.message) -> {
                                    transitionToReadOnly(cfg, key, "桌面端正在运行此会话，已自动切换为只读追踪")
                                    throw IllegalStateException("Codex 桌面端正在占用此会话，已切换为只读追踪")
                                }
                                msg.contains("not loaded") || msg.contains("not found") -> {
                                    CodexProtocol.resumeThread(client.ws, key.sessionId)
                                    CodexProtocol.startTurn(
                                        client = client.ws,
                                        threadId = key.sessionId,
                                        text = text,
                                        model = cur?.activeModelId?.takeIf { it.isNotBlank() },
                                        effort = cur?.activeEffort?.takeIf { it.isNotBlank() },
                                    )
                                }
                                else -> throw e
                            }
                        }
                        val turnId = (resp["turn"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
                        _activeSession.value?.takeIf { it.key == key }?.let { st ->
                            _activeSession.value = st.copy(
                                sending = false,
                                isRunning = true,
                                activeTurnId = turnId ?: st.activeTurnId,
                            )
                        }
                    }
                } finally {
                    _activeSession.value?.takeIf { it.key == key }?.let { st ->
                        if (st.sending) _activeSession.value = st.copy(sending = false)
                    }
                }
            }
            AgentEngineKind.ACP -> {
                val client = ensureAcpClient(cfg, key.profileId)
                _activeSession.value?.takeIf { it.key == key }?.let { st ->
                    _activeSession.value = st.copy(
                        items = st.items + RemoteMessageItem("local-user-${UUID.randomUUID()}", RemoteItemKind.USER, text),
                        isRunning = true,
                        sending = false,
                        lastError = null,
                    )
                }
                syncKeepAlive()
                ctx.scope.launch(Dispatchers.IO) {
                    runCatching { AcpProtocol.prompt(client.ws, key.sessionId, text) }
                        .onFailure { err ->
                            _activeSession.value?.takeIf { it.key == key }?.let { st ->
                                _activeSession.value = st.copy(
                                    isRunning = false,
                                    lastError = err.message ?: err.javaClass.simpleName,
                                )
                            }
                        }
                        .onSuccess { res ->
                            val stopReason = res["stopReason"]?.jsonPrimitive?.contentOrNull
                            _activeSession.value?.takeIf { it.key == key }?.let { st ->
                                _activeSession.value = st.copy(
                                    isRunning = false,
                                    statusNotice = stopReason?.let { "完成 ($it)" },
                                )
                            }
                        }
                    syncKeepAlive()
                }
            }
        }
        syncKeepAlive()
    }

    suspend fun interruptSession(key: RemoteSessionKey): Result<Unit> = runCatching {
        val cfg = getHostConfig(key.hostId) ?: throw IllegalStateException("未找到主机配置")
        when (key.engine) {
            AgentEngineKind.CODEX -> {
                val client = ensureCodexClient(cfg)
                val turnId = _activeSession.value?.takeIf { it.key == key }?.activeTurnId
                    ?: throw IllegalStateException("当前没有运行中的 Turn")
                CodexProtocol.interruptTurn(client.ws, key.sessionId, turnId)
            }
            AgentEngineKind.ACP -> {
                val client = ensureAcpClient(cfg, key.profileId)
                AcpProtocol.cancel(client.ws, key.sessionId)
                _activeSession.value?.takeIf { it.key == key }?.let { st ->
                    _activeSession.value = st.copy(isRunning = false, statusNotice = "已发送中断指令")
                }
            }
        }
        syncKeepAlive()
    }

    suspend fun respondApproval(
        key: RemoteSessionKey,
        requestIdKey: String,
        optionId: String,
        answers: Map<String, String> = emptyMap(),
    ): Result<Unit> = runCatching {
        val cfg = getHostConfig(key.hostId) ?: throw IllegalStateException("未找到主机配置")
        val approval = pendingApprovalsBySession[key]?.get(requestIdKey)
            ?: throw IllegalStateException("该审批请求已过期或已处理")
        val rawId: JsonElement = json.parseToJsonElement(approval.rawRequestIdJson)
        val payload = when (key.engine) {
            AgentEngineKind.CODEX -> CodexProtocol.buildApprovalResponse(approval, optionId, answers)
            AgentEngineKind.ACP -> AcpProtocol.buildPermissionResponse(optionId)
        }
        val client = when (key.engine) {
            AgentEngineKind.CODEX -> ensureCodexClient(cfg)
            AgentEngineKind.ACP -> ensureAcpClient(cfg, key.profileId)
        }
        val ok = client.ws.respond(rawId, payload)
        if (!ok) throw IOException("WebSocket 未就绪，无法发送审批结果")
        pendingApprovalsBySession[key]?.remove(requestIdKey)
        if (pendingApprovalsBySession[key]?.isEmpty() == true) {
            pendingApprovalsBySession.remove(key)
        }
        _activeSession.value?.takeIf { it.key == key }?.let { st ->
            _activeSession.value = st.copy(
                pendingApprovals = st.pendingApprovals.filterNot { it.requestIdKey == requestIdKey },
            )
        }
        syncKeepAlive()
    }

    suspend fun selectModel(key: RemoteSessionKey, modelId: String, effort: String? = null): Result<Unit> = runCatching {
        val cfg = getHostConfig(key.hostId) ?: throw IllegalStateException("未找到主机配置")
        when (key.engine) {
            AgentEngineKind.CODEX -> {
                _activeSession.value?.takeIf { it.key == key }?.let { st ->
                    _activeSession.value = st.copy(activeModelId = modelId, activeEffort = effort ?: st.activeEffort)
                }
            }
            AgentEngineKind.ACP -> {
                val client = ensureAcpClient(cfg, key.profileId)
                AcpProtocol.setModel(client.ws, key.sessionId, modelId)
                _activeSession.value?.takeIf { it.key == key }?.let { st ->
                    _activeSession.value = st.copy(activeModelId = modelId)
                }
            }
        }
    }

    suspend fun readSessionSnapshot(key: RemoteSessionKey): Result<RemoteSessionDetailState> = runCatching {
        openSession(key).getOrThrow()
    }

    private fun transitionToReadOnly(cfg: PcHostConfig, key: RemoteSessionKey, reason: String) {
        _activeSession.value?.takeIf { it.key == key }?.let { st ->
            _activeSession.value = st.copy(desktopReadOnly = true, desktopLockReason = reason, statusNotice = reason)
        }
        if (cfg.connectionMode == HostConnectionMode.BRIDGE) startRolloutPolling(cfg, key)
    }

    private fun startRolloutPolling(cfg: PcHostConfig, key: RemoteSessionKey) {
        stopRolloutPolling()
        val token = getHostToken(cfg.id)
        rolloutPollJob = ctx.scope.launch(Dispatchers.IO) {
            var afterLine = _activeSession.value?.takeIf { it.key == key }?.rolloutLinesRead ?: 0
            while (isActive && currentOpenedKey == key && !shutdown) {
                try {
                    val chunk = bridgeHttp.readCodexRollout(cfg.baseUrl, token, key.sessionId, afterLine)
                    if (chunk.found && chunk.lines.isNotEmpty()) {
                        val parsed = CodexProtocol.parseRolloutLines(chunk.lines, afterLine)
                        afterLine += chunk.lines.size
                        _activeSession.value?.takeIf { it.key == key }?.let { st ->
                            val merged = if (st.rolloutLinesRead == 0 && st.items.isNotEmpty() && parsed.isEmpty()) {
                                st.items
                            } else {
                                st.items + parsed
                            }
                            _activeSession.value = st.copy(
                                items = merged.takeLast(200),
                                rolloutLinesRead = afterLine,
                            )
                        }
                    }
                    // Periodically probe whether desktop lock has been released
                    if (afterLine > 0) {
                        val unlocked = runCatching {
                            val client = ensureCodexClient(cfg)
                            CodexProtocol.resumeThread(client.ws, key.sessionId)
                            true
                        }.getOrDefault(false)
                        if (unlocked) {
                            _activeSession.value?.takeIf { it.key == key }?.let { st ->
                                _activeSession.value = st.copy(
                                    desktopReadOnly = false,
                                    desktopLockReason = "",
                                    statusNotice = "桌面端已释放写锁，可直接续聊",
                                )
                            }
                            break
                        }
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    // keep polling silently while read-only
                }
                delay(2_000L)
            }
        }
    }

    private fun stopRolloutPolling() {
        rolloutPollJob?.cancel()
        rolloutPollJob = null
    }

    private suspend fun ensureCodexClient(cfg: PcHostConfig): ManagedClient {
        val existing = codexClients[cfg.id]
        if (existing != null && existing.initialized && existing.ws.connectionState.value == WsConnectionState.CONNECTED) {
            return existing
        }
        val managed = clientsLock.withLock {
            codexClients[cfg.id] ?: createCodexClient(cfg).also { codexClients[cfg.id] = it }
        }
        return managed.mutex.withLock {
            waitForConnected(managed.ws)
            if (!managed.initialized) {
                CodexProtocol.initialize(managed.ws)
                managed.initialized = true
            }
            managed
        }
    }

    private fun createCodexClient(cfg: PcHostConfig): ManagedClient {
        val token = getHostToken(cfg.id)
        val wsUrl = when (cfg.connectionMode) {
            HostConnectionMode.BRIDGE -> PcAgentsConfig.toWebSocketUrl(cfg.baseUrl, "/ws/codex", "replay=pending")
            HostConnectionMode.CODEX_DIRECT_WS -> PcAgentsConfig.toWebSocketUrl(cfg.baseUrl, "")
        }
        lateinit var holder: ManagedClient
        val ws = JsonRpcWebSocketClient(
            url = wsUrl,
            bearerToken = token,
            scope = ctx.scope,
            httpClient = httpClient,
            onConnected = { client ->
                holder.mutex.withLock {
                    if (!holder.initialized) {
                        runCatching {
                            CodexProtocol.initialize(client)
                            holder.initialized = true
                        }.onFailure { err ->
                            hostErrors[cfg.id] = err.message ?: err.javaClass.simpleName
                        }
                    }
                }
                rebuildHostStatuses()
            },
            onDisconnected = { holder.initialized = false },
        )
        holder = ManagedClient(ws)
        holder.detachCallbacks += ws.addNotificationListener { note ->
            val active = _activeSession.value
            if (active != null && active.key.hostId == cfg.id && active.key.engine == AgentEngineKind.CODEX) {
                _activeSession.value = CodexProtocol.applyNotification(active, note)
            }
            if (note.method == "serverRequest/resolved") {
                val rid = note.params["requestId"]?.let(JsonRpcWebSocketClient::idKey)
                if (rid != null) {
                    pendingApprovalsBySession.values.forEach { it.remove(rid) }
                    syncKeepAlive()
                }
            }
            if (note.method == "turn/started" || note.method == "turn/completed") {
                syncKeepAlive()
            }
        }
        holder.detachCallbacks += ws.addServerRequestListener { req ->
            val approval = CodexProtocol.parseApprovalRequest(req) ?: return@addServerRequestListener
            val key = RemoteSessionKey(cfg.id, AgentEngineKind.CODEX, "codex", approval.threadId)
            pendingApprovalsBySession.computeIfAbsent(key) { ConcurrentHashMap() }[approval.requestIdKey] = approval
            _activeSession.value?.takeIf { it.key == key }?.let { st ->
                val list = st.pendingApprovals.filterNot { it.requestIdKey == approval.requestIdKey } + approval
                _activeSession.value = st.copy(pendingApprovals = list)
            }
            rebuildHostStatuses()
            syncKeepAlive()
        }
        ws.connect()
        return holder
    }

    private suspend fun ensureAcpClient(cfg: PcHostConfig, profileId: String): ManagedClient {
        val mapKey = "${cfg.id}|$profileId"
        val existing = acpClients[mapKey]
        if (existing != null && existing.initialized && existing.ws.connectionState.value == WsConnectionState.CONNECTED) {
            return existing
        }
        val managed = clientsLock.withLock {
            acpClients[mapKey] ?: createAcpClient(cfg, profileId).also { acpClients[mapKey] = it }
        }
        return managed.mutex.withLock {
            waitForConnected(managed.ws)
            if (!managed.initialized) {
                val caps = AcpProtocol.initialize(managed.ws)
                managed.acpCaps = caps
                managed.initialized = true
            }
            managed
        }
    }

    private fun createAcpClient(cfg: PcHostConfig, profileId: String): ManagedClient {
        val token = getHostToken(cfg.id)
        val wsUrl = PcAgentsConfig.toWebSocketUrl(cfg.baseUrl, "/ws/acp/$profileId", "replay=pending")
        lateinit var holder: ManagedClient
        val ws = JsonRpcWebSocketClient(
            url = wsUrl,
            bearerToken = token,
            scope = ctx.scope,
            httpClient = httpClient,
            onConnected = { client ->
                holder.mutex.withLock {
                    if (!holder.initialized) {
                        runCatching {
                            holder.acpCaps = AcpProtocol.initialize(client)
                            holder.initialized = true
                        }.onFailure { err ->
                            hostErrors[cfg.id] = err.message ?: err.javaClass.simpleName
                        }
                    }
                }
                rebuildHostStatuses()
            },
            onDisconnected = { holder.initialized = false },
        )
        holder = ManagedClient(ws)
        holder.detachCallbacks += ws.addNotificationListener { note ->
            val active = _activeSession.value
            if (active != null && active.key.hostId == cfg.id &&
                active.key.engine == AgentEngineKind.ACP && active.key.profileId == profileId
            ) {
                _activeSession.value = AcpProtocol.applySessionUpdate(active, note)
            }
        }
        holder.detachCallbacks += ws.addServerRequestListener { req ->
            val approval = AcpProtocol.parsePermissionRequest(req) ?: return@addServerRequestListener
            val key = RemoteSessionKey(cfg.id, AgentEngineKind.ACP, profileId, approval.threadId)
            pendingApprovalsBySession.computeIfAbsent(key) { ConcurrentHashMap() }[approval.requestIdKey] = approval
            _activeSession.value?.takeIf { it.key == key }?.let { st ->
                val list = st.pendingApprovals.filterNot { it.requestIdKey == approval.requestIdKey } + approval
                _activeSession.value = st.copy(pendingApprovals = list)
            }
            rebuildHostStatuses()
            syncKeepAlive()
        }
        ws.connect()
        return holder
    }

    private suspend fun waitForConnected(ws: JsonRpcWebSocketClient, timeoutMs: Long = 10_000L) {
        if (ws.connectionState.value == WsConnectionState.CONNECTED) return
        ws.connect()
        val state = withTimeout(timeoutMs) {
            ws.connectionState.first {
                it == WsConnectionState.CONNECTED || it == WsConnectionState.FAILED
            }
        }
        if (state != WsConnectionState.CONNECTED) {
            throw IOException(ws.lastError ?: "无法连接 WebSocket")
        }
    }

    private fun pendingCountMapFor(hostId: String, engine: AgentEngineKind, profileId: String): Map<String, Int> {
        val out = mutableMapOf<String, Int>()
        pendingApprovalsBySession.forEach { (key, map) ->
            if (key.hostId == hostId && key.engine == engine && key.profileId == profileId && map.isNotEmpty()) {
                out[key.sessionId] = map.size
            }
        }
        return out
    }

    private fun appendNoticeIfActive(key: RemoteSessionKey, notice: String) {
        _activeSession.value?.takeIf { it.key == key }?.let { st ->
            _activeSession.value = st.copy(statusNotice = notice)
        }
    }

    private fun rebuildHostStatuses() {
        val sessionList = _sessions.value
        val list = _settings.value.hosts.map { cfg ->
            val hs = sessionList.filter { it.key.hostId == cfg.id }
            val codexState = codexClients[cfg.id]?.ws?.connectionState?.value ?: WsConnectionState.DISCONNECTED
            val acpMap = mutableMapOf<String, WsConnectionState>()
            acpClients.forEach { (k, client) ->
                if (k.startsWith("${cfg.id}|")) {
                    acpMap[k.substringAfter('|')] = client.ws.connectionState.value
                }
            }
            HostRuntimeStatus(
                hostId = cfg.id,
                name = cfg.name,
                baseUrl = cfg.baseUrl,
                mode = cfg.connectionMode,
                enabled = cfg.enabled,
                bridgeOnline = bridgeReachable[cfg.id] == true,
                codexWsState = codexState,
                acpWsStates = acpMap,
                info = hostInfos[cfg.id],
                lastError = hostErrors[cfg.id],
                sessionCount = hs.size,
                activeCount = hs.count { it.active },
                attentionCount = hs.sumOf { it.pendingApprovalCount },
            )
        }
        _hostStatuses.value = list
    }

    private fun syncKeepAlive() {
        if (shutdown || !_settings.value.keepAliveEnabled || !ctx.keepAlive.supported) {
            keepAliveLease?.release()
            keepAliveLease = null
            return
        }
        val activeRun = _activeSession.value?.isRunning == true || _sessions.value.any { it.active }
        val pendingCount = pendingApprovalsBySession.values.sumOf { it.size }
        if (activeRun || pendingCount > 0) {
            val detail = when {
                pendingCount > 0 -> "有 $pendingCount 项操作等待审批"
                else -> "正在保持 Tailscale 远端会话连接"
            }
            val lease = keepAliveLease
            if (lease == null) {
                keepAliveLease = ctx.keepAlive.acquire("pc_agents_active", "PC Agents", detail)
            } else {
                lease.updateStatus("PC Agents", detail)
            }
        } else {
            keepAliveLease?.release()
            keepAliveLease = null
        }
    }

    private fun resetHostConnections(hostId: String) {
        codexClients.remove(hostId)?.close()
        val acpKeys = acpClients.keys.filter { it.startsWith("$hostId|") }
        acpKeys.forEach { acpClients.remove(it)?.close() }
        if (currentOpenedKey?.hostId == hostId) stopRolloutPolling()
    }

    fun shutdownForDisable() {
        shutdown = true
        stopRolloutPolling()
        codexClients.values.forEach { it.close() }
        codexClients.clear()
        acpClients.values.forEach { it.close() }
        acpClients.clear()
        keepAliveLease?.release()
        keepAliveLease = null
    }
}
