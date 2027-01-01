package io.github.bytejuno.theta.plugin.pcagents

import kotlinx.serialization.Serializable

@Serializable
enum class HostConnectionMode {
    BRIDGE,
    CODEX_DIRECT_WS,
}

@Serializable
enum class AgentEngineKind {
    CODEX,
    ACP,
}

enum class WsConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    FAILED,
}

enum class RemoteItemKind {
    USER,
    ASSISTANT,
    REASONING,
    COMMAND,
    TOOL,
    FILE_CHANGE,
    PLAN,
    STATUS,
}

data class RemoteMessageItem(
    val id: String,
    val kind: RemoteItemKind,
    val text: String,
    val title: String = "",
    val detail: String = "",
    val status: String = "",
    val exitCode: Int? = null,
    // Only desktop rollout requests carry this key. RPC item IDs are a separate namespace.
    val rolloutCallKey: String? = null,
)

enum class ApprovalKind {
    CODEX_COMMAND,
    CODEX_FILE_CHANGE,
    CODEX_PERMISSIONS,
    CODEX_USER_INPUT,
    ACP_PERMISSION,
}

data class ApprovalOption(
    val id: String,
    val label: String,
    val kind: String = "",
)

data class UserInputQuestion(
    val id: String,
    val header: String,
    val question: String,
    val options: List<String> = emptyList(),
)

data class PendingApproval(
    val requestIdKey: String,
    val rawRequestIdJson: String,
    val kind: ApprovalKind,
    val threadId: String,
    val turnId: String = "",
    val itemId: String = "",
    val title: String,
    val detail: String = "",
    val options: List<ApprovalOption> = emptyList(),
    val questions: List<UserInputQuestion> = emptyList(),
    val permissionsJson: String? = null,
    // JSON-RPC IDs can be reused after reconnection. Do not reuse an older form or callback.
    val instance: String = java.util.UUID.randomUUID().toString(),
)

data class RemoteModelOption(
    val id: String,
    val name: String,
    val description: String = "",
    val supportedEfforts: List<String> = emptyList(),
)

data class RemoteModeOption(
    val id: String,
    val name: String,
)

data class RemoteSessionKey(
    val hostId: String,
    val engine: AgentEngineKind,
    val profileId: String,
    val sessionId: String,
) {
    fun encode(): String = listOf(hostId, engine.name.lowercase(), profileId, sessionId)
        .joinToString("|") { encodeComponent(it) }

    companion object {
        fun decode(encoded: String): RemoteSessionKey? {
            val parts = encoded.split("|")
            if (parts.size != 4) return null
            val hostId = decodeComponent(parts[0])
            val engine = when (parts[1]) {
                "codex" -> AgentEngineKind.CODEX
                "acp" -> AgentEngineKind.ACP
                else -> return null
            }
            val profileId = decodeComponent(parts[2])
            val sessionId = decodeComponent(parts[3])
            if (hostId.isBlank() || sessionId.isBlank()) return null
            return RemoteSessionKey(hostId, engine, profileId, sessionId)
        }

        private fun encodeComponent(s: String): String =
            s.replace("%", "%25").replace("|", "%7C")

        private fun decodeComponent(s: String): String =
            s.replace("%7C", "|").replace("%25", "%")
    }
}

data class RemoteSessionSummary(
    val key: RemoteSessionKey,
    val hostName: String,
    val title: String,
    val cwd: String = "",
    val updatedAtMs: Long = 0L,
    val statusText: String = "",
    val active: Boolean = false,
    val loaded: Boolean = false,
    val pendingApprovalCount: Int = 0,
    val source: String = "",
)

data class RemoteSessionDetailState(
    val key: RemoteSessionKey,
    val hostName: String = "",
    val title: String = "",
    val cwd: String = "",
    val loading: Boolean = false,
    val sending: Boolean = false,
    val isRunning: Boolean = false,
    val desktopReadOnly: Boolean = false,
    val desktopLockReason: String = "",
    val activeTurnId: String? = null,
    val diffText: String = "",
    val items: List<RemoteMessageItem> = emptyList(),
    val pendingApprovals: List<PendingApproval> = emptyList(),
    val availableModels: List<RemoteModelOption> = emptyList(),
    val activeModelId: String = "",
    val activeEffort: String = "",
    val availableModes: List<RemoteModeOption> = emptyList(),
    val activeModeId: String = "",
    val rolloutLinesRead: Int = 0,
    val generation: Long = 0L,
    val lastError: String? = null,
    val statusNotice: String? = null,
)

data class BridgeCodexInfo(
    val available: Boolean = false,
    val version: String = "",
    val mode: String = "",
    val codexHome: String = "",
    val running: Boolean = false,
)

data class BridgeAcpProfileInfo(
    val id: String,
    val name: String,
    val available: Boolean = false,
    val version: String = "",
    val running: Boolean = false,
)

data class BridgePcBridgeInfo(
    val enabled: Boolean = false,
    val serial: String = "",
    val reverseActive: Boolean = false,
    val lastError: String = "",
)

data class BridgeHostInfo(
    val bridgeVersion: String = "",
    val hostname: String = "",
    val platform: String = "",
    val tailscaleIp: String = "",
    val codex: BridgeCodexInfo = BridgeCodexInfo(),
    val acpProfiles: List<BridgeAcpProfileInfo> = emptyList(),
    val defaultRoots: List<String> = emptyList(),
    val pcBridge: BridgePcBridgeInfo = BridgePcBridgeInfo(),
)

data class RemoteDirEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long = 0L,
)

data class RemoteGitSummary(
    val isRepo: Boolean = false,
    val branch: String = "",
    val changedCount: Int = 0,
    val statusLines: List<String> = emptyList(),
)

data class RemoteDirListing(
    val path: String = "",
    val parent: String = "",
    val entries: List<RemoteDirEntry> = emptyList(),
    val git: RemoteGitSummary? = null,
)

data class RolloutChunk(
    val found: Boolean = false,
    val totalLines: Int = 0,
    val afterLine: Int = 0,
    val lines: List<String> = emptyList(),
    val mtimeMs: Long = 0L,
)

data class HostRuntimeStatus(
    val hostId: String,
    val name: String,
    val baseUrl: String,
    val mode: HostConnectionMode,
    val enabled: Boolean,
    val bridgeOnline: Boolean = false,
    val codexWsState: WsConnectionState = WsConnectionState.DISCONNECTED,
    val acpWsStates: Map<String, WsConnectionState> = emptyMap(),
    val info: BridgeHostInfo? = null,
    val lastError: String? = null,
    val sessionCount: Int = 0,
    val activeCount: Int = 0,
    val attentionCount: Int = 0,
)
