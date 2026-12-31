package io.github.bytejuno.theta.plugin.pcagents

import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicBoolean
import android.content.Context
import io.github.bytejuno.theta.plugin.pcagents.ui.MarkdownBlock
import io.github.bytejuno.theta.plugin.pcagents.ui.parseMarkdownBlocks
import io.github.bytejuno.thetacore.sdk.Extension
import io.github.bytejuno.thetacore.sdk.KeepAliveBridge
import io.github.bytejuno.thetacore.sdk.KeepAliveLease
import io.github.bytejuno.thetacore.sdk.PluginContext
import io.github.bytejuno.thetacore.sdk.PluginPrefs
import io.github.bytejuno.thetacore.sdk.PluginSecrets
import io.github.bytejuno.thetacore.sdk.Registration
import io.github.bytejuno.thetacore.sdk.ToolEnv
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class PcAgentsPluginTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun configNormalizesUrlsRejectsCredentialsAndParsesPairingUri() {
        assertEquals("http://100.64.0.10:4590", PcAgentsConfig.normalizeBaseUrl("100.64.0.10:4590/"))
        assertEquals("wss://pc.ts.net/ws/codex", PcAgentsConfig.toWebSocketUrl("https://pc.ts.net", "/ws/codex"))
        assertEquals(
            "ws://100.64.0.10:4590/ws/acp/agy?replay=pending",
            PcAgentsConfig.toWebSocketUrl("http://100.64.0.10:4590", "/ws/acp/agy", "replay=pending"),
        )
        assertEquals("http://100.64.0.10:4590", PcAgentsConfig.toHttpBaseUrl("ws://100.64.0.10:4590"))
        assertEquals("", PcAgentsConfig.normalizeBaseUrl("ftp://bad.host"))
        assertEquals("", PcAgentsConfig.normalizeBaseUrl("http://user:pass@100.64.0.10:4590"))
        assertEquals("https://antigravity.google", PcAgentsConfig.normalizeHttpUrl("javascript:alert(1)", DEFAULT_DESKTOP_AGY_URL))

        val payload = """{"name":"Workstation","url":"http://100.99.88.77:4590","token":"tok123","defaultCwd":"D:\\Code"}"""
        val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray(Charsets.UTF_8))
        val parsed = PcAgentsConfig.parsePairingUri("theta-pc://pair?v=1&data=$b64")
        assertNull(PcAgentsConfig.parsePairingUri("theta-pc://other?v=1&data=$b64"))
        assertNull(PcAgentsConfig.parsePairingUri("theta-pc://pair?v=2&data=$b64"))
        assertNull(PcAgentsConfig.parsePairingUri("theta-pc://pair?data=$b64&data=$b64"))
        assertNull(PcAgentsConfig.parsePairingUri("""{"url":[],"token":"demo"}"""))
        assertNotNull(parsed)
        assertEquals("Workstation", parsed!!.name)
        assertEquals("http://100.99.88.77:4590", parsed.url)
        assertEquals("tok123", parsed.token)
        assertEquals("D:\\Code", parsed.defaultCwd)

        val key = RemoteSessionKey("h|1", AgentEngineKind.ACP, "agy%x", "sess|99")
        val decoded = RemoteSessionKey.decode(key.encode())
        assertEquals(key, decoded)
    }

    @Test
    fun codexProtocolHandlesStreamingApprovalsConflictAndRollout() {
        val threadJson = json.parseToJsonElement(
            """
            {
              "id": "th-12345678",
              "name": "Fix login bug",
              "cwd": "D:\\Projects\\app",
              "status": {"type": "active", "activeFlags": ["waitingOnApproval"]},
              "updatedAt": 1767000000,
              "source": "vscode"
            }
            """.trimIndent(),
        ).jsonObject
        val summary = CodexProtocol.parseThreadSummary(threadJson, "h1", "PC", setOf("th-12345678"))
        assertNotNull(summary)
        assertEquals("Fix login bug", summary!!.title)
        assertTrue(summary.active)
        assertTrue(summary.loaded)
        assertEquals(1, summary.pendingApprovalCount)
        assertEquals("待审批", summary.statusText)

        var state = RemoteSessionDetailState(
            key = RemoteSessionKey("h1", AgentEngineKind.CODEX, "codex", "th-12345678"),
        )
        state = CodexProtocol.applyNotification(
            state,
            JsonRpcNotification(
                "turn/started",
                json.parseToJsonElement("""{"threadId":"th-12345678","turn":{"id":"turn-1"}}""").jsonObject,
            ),
        )
        assertTrue(state.isRunning)
        assertEquals("turn-1", state.activeTurnId)

        state = CodexProtocol.applyNotification(
            state,
            JsonRpcNotification(
                "item/agentMessage/delta",
                json.parseToJsonElement("""{"threadId":"th-12345678","turnId":"turn-1","itemId":"m1","delta":"Hello "}""").jsonObject,
            ),
        )
        state = CodexProtocol.applyNotification(
            state,
            JsonRpcNotification(
                "item/agentMessage/delta",
                json.parseToJsonElement("""{"threadId":"th-12345678","turnId":"turn-1","itemId":"m1","delta":"Codex"}""").jsonObject,
            ),
        )
        state = CodexProtocol.applyNotification(
            state,
            JsonRpcNotification(
                "turn/diff/updated",
                json.parseToJsonElement("""{"threadId":"th-12345678","turnId":"turn-1","diff":"--- a\n+++ b"}""").jsonObject,
            ),
        )
        assertEquals("Hello Codex", state.items.single().text)
        assertTrue(state.diffText.contains("+++ b"))

        val apprReq = JsonRpcServerRequest(
            id = json.parseToJsonElement("7"),
            method = "item/commandExecution/requestApproval",
            params = json.parseToJsonElement("""{"threadId":"th-12345678","turnId":"turn-1","itemId":"c1","command":"npm test"}""").jsonObject,
        )
        val appr = CodexProtocol.parseApprovalRequest(apprReq)
        assertNotNull(appr)
        assertEquals("accept", CodexProtocol.buildApprovalResponse(appr!!, "accept").jsonObject["decision"]?.jsonPrimitive?.contentOrNull)

        assertTrue(CodexProtocol.isActiveWriterConflict("Error: thread already has an active writer"))
        assertFalse(CodexProtocol.isActiveWriterConflict("network timeout"))

        val rollout = CodexProtocol.parseRolloutLines(
            listOf(
                """{"type":"event_msg","payload":{"type":"user_message","message":"run tests"}}""",
                """{"type":"response_item","payload":{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Running now."}]}}""",
            ),
        )
        assertEquals(2, rollout.size)
        assertEquals(RemoteItemKind.USER, rollout[0].kind)
        assertEquals("Running now.", rollout[1].text)
    }

    @Test
    fun acpProtocolHandlesReplayUpdatesAndPermissionResponses() {
        val listJson = json.parseToJsonElement(
            """{"sessions":[{"sessionId":"s-1","cwd":"D:\\App","title":"Refactor","updatedAt":"2026-12-30T08:00:00Z"}]}""",
        ).jsonObject
        val list = AcpProtocol.parseSessionList(listJson, "h1", "PC", "agy")
        assertEquals(1, list.size)
        assertEquals("Refactor", list[0].title)

        var state = RemoteSessionDetailState(RemoteSessionKey("h1", AgentEngineKind.ACP, "agy", "s-1"))
        state = AcpProtocol.applySessionUpdate(
            state,
            JsonRpcNotification(
                "session/update",
                json.parseToJsonElement("""{"sessionId":"s-1","update":{"sessionUpdate":"user_message_chunk","content":{"type":"text","text":"Hi"}}}""").jsonObject,
            ),
        )
        state = AcpProtocol.applySessionUpdate(
            state,
            JsonRpcNotification(
                "session/update",
                json.parseToJsonElement("""{"sessionId":"s-1","update":{"sessionUpdate":"agent_message_chunk","messageId":"step-1","content":{"type":"text","text":"Hel"}}}""").jsonObject,
            ),
        )
        state = AcpProtocol.applySessionUpdate(
            state,
            JsonRpcNotification(
                "session/update",
                json.parseToJsonElement("""{"sessionId":"s-1","update":{"sessionUpdate":"agent_message_chunk","messageId":"step-1","content":{"type":"text","text":"lo!"}}}""").jsonObject,
            ),
        )
        state = AcpProtocol.applySessionUpdate(
            state,
            JsonRpcNotification(
                "session/update",
                json.parseToJsonElement("""{"sessionId":"s-1","update":{"sessionUpdate":"tool_call","toolCallId":"tc-1","title":"Read file","status":"in_progress"}}""").jsonObject,
            ),
        )
        state = AcpProtocol.applySessionUpdate(
            state,
            JsonRpcNotification(
                "session/update",
                json.parseToJsonElement("""{"sessionId":"s-1","update":{"sessionUpdate":"tool_call_update","toolCallId":"tc-1","status":"completed","content":[{"type":"content","content":{"type":"text","text":"done"}}]}}""").jsonObject,
            ),
        )
        assertEquals(3, state.items.size)
        assertEquals("Hello!", state.items[1].text)
        assertEquals("completed", state.items[2].status)
        assertEquals("done", state.items[2].text)

        val permReq = JsonRpcServerRequest(
            id = json.parseToJsonElement("99"),
            method = "session/request_permission",
            params = json.parseToJsonElement(
                """{"sessionId":"s-1","title":"Write file?","options":[{"optionId":"opt_ok","kind":"allow_once","name":"Allow"}]}""",
            ).jsonObject,
        )
        val parsedPerm = AcpProtocol.parsePermissionRequest(permReq)
        assertNotNull(parsedPerm)
        val resp = AcpProtocol.buildPermissionResponse("opt_ok").jsonObject["outcome"]!!.jsonObject
        assertEquals("selected", resp["outcome"]?.jsonPrimitive?.contentOrNull)
        assertEquals("opt_ok", resp["optionId"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun bridgeHttpAndWebSocketEndToEndWithControllerAndTools() = runBlocking {
        val server = MockWebServer()
        val seenAuths = CopyOnWriteArrayList<String>()
        val receivedServerResponses = CopyOnWriteArrayList<JsonObject>()
        val receivedListParams = CopyOnWriteArrayList<JsonObject>()
        var initializedNotified = false
        val pauseNext = AtomicBoolean(false)
        val delayedRead = CompletableDeferred<Pair<WebSocket, String>>()
        val starts = CopyOnWriteArrayList<String>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seenAuths += request.headers["Authorization"].orEmpty()
                val path = request.target
                return when {
                    path.startsWith("/api/info") -> MockResponse.Builder()
                        .code(200)
                        .addHeader("Content-Type", "application/json")
                        .body(
                            """
                            {
                              "bridgeVersion": "0.1.0",
                              "hostname": "WIN-TEST",
                              "platform": "win32",
                              "tailscaleIp": "100.64.0.9",
                              "codex": {"available": true, "version": "0.180.0", "mode": "stdio"},
                              "acpProfiles": [{"id": "agy", "name": "Antigravity", "available": true, "version": "1.6.4"}],
                              "defaultRoots": ["D:\\Projects"]
                            }
                            """.trimIndent(),
                        )
                        .build()
                    path.startsWith("/api/dirs") -> MockResponse.Builder()
                        .code(200)
                        .addHeader("Content-Type", "application/json")
                        .body(
                            """{"path":"D:\\Projects","parent":"D:\\","entries":[{"name":"demo","path":"D:\\Projects\\demo","isDir":true,"size":0}],"git":{"isRepo":true,"branch":"main","changedCount":2}}""",
                        )
                        .build()
                    path.startsWith("/api/codex/rollout/") -> MockResponse.Builder()
                        .code(200)
                        .addHeader("Content-Type", "application/json")
                        .body(
                            """{"found":true,"totalLines":1,"afterLine":0,"lines":["{\"type\":\"event_msg\",\"payload\":{\"type\":\"agent_message\",\"message\":\"tail ok\"}}"],"mtimeMs":1000}""",
                        )
                        .build()
                    path.startsWith("/ws/codex") -> MockResponse.Builder()
                        .webSocketUpgrade(object : WebSocketListener() {
                            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                                webSocket.close(code, reason)
                            }
                            override fun onMessage(webSocket: WebSocket, text: String) {
                                val msg = json.parseToJsonElement(text).jsonObject
                                val method = msg["method"]?.jsonPrimitive?.contentOrNull
                                val id = msg["id"]
                                when (method) {
                                    "initialize" -> webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{"codexHome":"C:\\codex","platformFamily":"windows","platformOs":"windows","userAgent":"codex"}}""")
                                    "initialized" -> initializedNotified = true
                                    "thread/loaded/list" -> webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{"data":["codex-th-1"]}}""")
                                    "thread/list" -> {
                                        receivedListParams += msg["params"]?.jsonObject ?: buildJsonObject {}
                                        webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{"data":[{"id":"codex-th-1","name":"Build App","cwd":"D:\\Projects\\demo","status":{"type":"idle"},"updatedAt":1767000100,"source":"vscode"},{"id":"codex-sub-1","name":"Internal review","cwd":"D:\\Projects\\demo","status":{"type":"idle"},"updatedAt":1767000120,"source":{"subAgent":"review"}}]}}""")
                                    }
                                    "model/list" -> webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{"data":[{"id":"gpt-5-codex","displayName":"GPT-5 Codex"}]}}""")
                                    "thread/read" -> when {
                                        pauseNext.compareAndSet(true, false) -> delayedRead.complete(webSocket to id.toString())
                                        msg["params"]?.jsonObject?.get("threadId")?.jsonPrimitive?.content == "busy" ->
                                            webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{"thread":{"id":"busy","turns":[]}}}""")
                                        else -> webSocket.send(
                                        """{"jsonrpc":"2.0","id":$id,"result":{"thread":{"id":"codex-th-1","name":"Build App","cwd":"D:\\Projects\\demo","model":"gpt-5-codex","turns":[{"id":"u1","status":"completed","items":[{"id":"i1","type":"agentMessage","text":"All green"}]}]}}}""",
                                        )
                                    }
                                    "thread/resume" -> {
                                        if (msg["params"]?.jsonObject?.get("threadId")?.jsonPrimitive?.content == "busy") {
                                            webSocket.send("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32000,"message":"active writer"}}""")
                                            return
                                        }
                                        webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{"thread":{"id":"codex-th-1"}}}""")
                                        webSocket.send("""{"jsonrpc":"2.0","id":"appr-1","method":"item/commandExecution/requestApproval","params":{"threadId":"codex-th-1","turnId":"u2","itemId":"c2","command":"dir"}}""")
                                    }
                                    "turn/start" -> {
                                        starts += text
                                        webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{"turn":{"id":"u2","status":"inProgress"}}}""")
                                    }
                                    "turn/interrupt" -> webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{}}""")
                                    null -> if (id != null) receivedServerResponses += msg
                                }
                            }
                        })
                        .build()
                    path.startsWith("/ws/acp/agy") -> MockResponse.Builder()
                        .webSocketUpgrade(object : WebSocketListener() {
                            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                                webSocket.close(code, reason)
                            }
                            override fun onMessage(webSocket: WebSocket, text: String) {
                                val msg = json.parseToJsonElement(text).jsonObject
                                val method = msg["method"]?.jsonPrimitive?.contentOrNull
                                val id = msg["id"]
                                when (method) {
                                    "initialize" -> webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":1,"agentCapabilities":{"loadSession":true,"sessionCapabilities":{"list":{}}},"agentInfo":{"name":"Antigravity ACP","version":"1.6.4"}}}""")
                                    "session/list" -> webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{"sessions":[{"sessionId":"agy-s-1","cwd":"D:\\Projects","title":"Review PR","updatedAt":"2026-12-30T08:10:00Z"}]}}""")
                                }
                            }
                        })
                        .build()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
        val fakeCtx = FakePluginContext()
        val controller = PcAgentsController(fakeCtx)
        try {
            val baseUrl = "http://127.0.0.1:${server.port}"
            val saved = controller.saveHost(
                PcHostConfig(id = "pc1", name = "Main PC", baseUrl = baseUrl, defaultCwd = "D:\\Projects"),
                newToken = "secret-tok",
            )
            assertTrue(saved.exceptionOrNull()?.stackTraceToString() ?: "saveHost failed", saved.isSuccess)
            assertEquals("secret-tok", fakeCtx.secrets.get(PcAgentsConfig.tokenSecretKey("pc1")))
            assertTrue(fakeCtx.prefs.get(PcAgentsConfig.PREF_SETTINGS)?.contains("secret-tok") != true)

            val dirs = controller.listRemoteDirs("pc1", "D:\\Projects").getOrThrow()
            assertEquals("main", dirs.git?.branch)
            assertEquals(2, dirs.git?.changedCount)

            val diag = controller.testHost("pc1").getOrThrow()
            assertTrue(diag.contains("Codex ✓"))
            assertTrue(diag.contains("Antigravity ✓"))
            assertTrue(initializedNotified)
            assertTrue(seenAuths.all { it == "Bearer secret-tok" })

            // Verify merged session list via Tool
            val env = ToolEnv("r1", "s1", "c1", unattended = false, onProgress = { _, _ -> })
            val tools = buildPcAgentsTools(controller).associateBy { it.id }
            val listResult = tools.getValue("pc_agent_sessions").call(buildJsonObject {}, env)
            val arr = listResult.structured!!.jsonObject["sessions"]!!.jsonArray
            assertEquals(2, arr.size)
            val defaultListParams = receivedListParams.first()
            assertEquals("false", defaultListParams["archived"]?.jsonPrimitive?.contentOrNull)
            assertEquals("updated_at", defaultListParams["sortKey"]?.jsonPrimitive?.contentOrNull)
            val sourceKinds = defaultListParams["sourceKinds"]!!.jsonArray.map { it.jsonPrimitive.content }
            assertEquals(listOf("cli", "vscode", "appServer"), sourceKinds)

            // Open Codex session and wait for pending approval notification
            val codexKey = RemoteSessionKey("pc1", AgentEngineKind.CODEX, "codex", "codex-th-1")
            val detail = controller.openSession(codexKey).getOrThrow()
            assertEquals("All green", detail.items.single().text)
            assertTrue(fakeCtx.keepAliveImpl.activeLeaseIds().isEmpty() || fakeCtx.keepAliveImpl.activeLeaseIds().contains("pc_agents_active"))

            val withApproval = withTimeout(5_000L) {
                controller.activeSession.first { it?.key == codexKey && it.pendingApprovals.isNotEmpty() }!!
            }
            assertEquals("appr-1", withApproval.pendingApprovals.single().requestIdKey)

            // A stale page cannot write, stop, change model or approve after an A -> B -> A switch.
            val stale = detail.generation - 1
            assertTrue(controller.sendMessage(codexKey, "stale", generation = stale).isFailure)
            assertTrue(controller.interruptSession(codexKey, stale).isFailure)
            assertTrue(controller.selectModel(codexKey, "other", generation = stale).isFailure)
            assertTrue(controller.respondApproval(codexKey, "appr-1", "accept", generation = stale).isFailure)
            val expired = withApproval.pendingApprovals.single().copy()
            assertTrue(controller.respondApproval(codexKey, "appr-1", "accept", expected = expired,
                generation = detail.generation).isFailure)
            assertTrue(receivedServerResponses.isEmpty())

            // Respond to approval through tool
            val apprToolRes = tools.getValue("pc_agent_control").call(
                buildJsonObject {
                    put("session_key", codexKey.encode())
                    put("action", "approve")
                    put("request_id", "appr-1")
                    put("option_id", "accept")
                },
                env,
            )
            assertFalse(apprToolRes.isError)
            withTimeout(5_000L) {
                while (receivedServerResponses.isEmpty()) kotlinx.coroutines.delay(25)
            }
            assertEquals("accept", receivedServerResponses.first()["result"]?.jsonObject?.get("decision")?.jsonPrimitive?.contentOrNull)

            // A background read with an unexpected thread id must not replace the selected page.
            assertTrue(controller.readSessionSnapshot(codexKey.copy(sessionId = "another")).isFailure)
            assertEquals(codexKey, controller.activeSession.value?.key)
            assertEquals(detail.generation, controller.activeSession.value?.generation)

            // Hold A's original read, open a desktop-locked B, then return to A before that
            // response arrives. Neither the older A nor background tools may write into B.
            pauseNext.set(true)
            val firstOpen = async { controller.openSession(codexKey) }
            val (socket, oldId) = withTimeout(5_000L) { delayedRead.await() }
            val busyKey = codexKey.copy(sessionId = "busy")
            val busy = controller.openSession(busyKey).getOrThrow()
            assertTrue(busy.desktopReadOnly)
            assertTrue(controller.sendMessage(busyKey, "blocked", generation = busy.generation).isFailure)
            assertTrue(controller.interruptSession(busyKey, busy.generation).isFailure)
            val latest = controller.openSession(codexKey).getOrThrow()
            assertTrue(controller.sendMessage(busyKey, "background").isFailure)
            socket.send("""{"jsonrpc":"2.0","id":$oldId,"result":{"thread":{"id":"codex-th-1","name":"stale"}}}""")
            assertTrue(withTimeout(5_000L) { firstOpen.await() }.isFailure)
            assertEquals(latest.generation, controller.activeSession.value?.generation)
            assertEquals("Build App", controller.activeSession.value?.title)
            assertTrue(starts.isEmpty())

            // Rollout HTTP parsing check
            val rollout = BridgeHttpClient().readCodexRollout(baseUrl, "secret-tok", "codex-th-1", 0)
            assertEquals(1, rollout.totalLines)
            assertEquals("tail ok", CodexProtocol.parseRolloutLines(rollout.lines).single().text)
        } finally {
            controller.shutdownForDisable()
            fakeCtx.scope.cancel()
            kotlinx.coroutines.delay(150)
            server.close()
        }
    }

    @Test
    fun codexFilteringSidebarCapSettingsMigrationAndMarkdownParser() {
        // Legacy v0.1.0 settings JSON migration
        val migrated = PcAgentsConfig.decodeSettings("""{"hosts":[],"keepAliveEnabled":false}""")
        assertFalse(migrated.keepAliveEnabled)
        assertEquals(3, migrated.sidebarSessionLimit)
        assertTrue(migrated.hideSubagentThreads)
        assertEquals("", migrated.sidebarProjectFilter)

        // SessionSource parsing for string & object variants
        assertEquals("vscode", CodexProtocol.parseSessionSource(json.parseToJsonElement(""""vscode"""")))
        assertEquals("subAgent:review", CodexProtocol.parseSessionSource(json.parseToJsonElement("""{"subAgent":"review"}""")))
        assertEquals("custom:my-tool", CodexProtocol.parseSessionSource(json.parseToJsonElement("""{"custom":"my-tool"}""")))
        assertTrue(CodexProtocol.isInternalThreadSource("subAgent"))
        assertTrue(CodexProtocol.isInternalThreadSource("subAgent:review"))
        assertTrue(CodexProtocol.isInternalThreadSource("exec"))
        assertFalse(CodexProtocol.isInternalThreadSource("vscode"))
        assertFalse(CodexProtocol.isInternalThreadSource("cli"))

        val subThread = CodexProtocol.parseThreadSummary(
            json.parseToJsonElement("""{"id":"s-sub","name":"Sub","source":{"subAgent":"review"},"updatedAt":1767000000}""").jsonObject,
            "h1",
            "PC",
            emptySet(),
        )
        assertEquals("subAgent:review", subThread!!.source)

        // Sidebar capping & urgent preservation
        val sessions = listOf(
            RemoteSessionSummary(RemoteSessionKey("h1", AgentEngineKind.CODEX, "codex", "idle-1"), "PC", "Idle 1", cwd = "D:\\app-a", updatedAtMs = 1000L),
            RemoteSessionSummary(RemoteSessionKey("h1", AgentEngineKind.CODEX, "codex", "idle-2"), "PC", "Idle 2", cwd = "D:\\app-b", updatedAtMs = 3000L),
            RemoteSessionSummary(RemoteSessionKey("h1", AgentEngineKind.CODEX, "codex", "idle-3"), "PC", "Idle 3", cwd = "D:\\app-a", updatedAtMs = 2000L),
            RemoteSessionSummary(RemoteSessionKey("h1", AgentEngineKind.CODEX, "codex", "run-1"), "PC", "Running", cwd = "D:\\other", active = true, updatedAtMs = 500L),
            RemoteSessionSummary(RemoteSessionKey("h1", AgentEngineKind.CODEX, "codex", "wait-1"), "PC", "Approval", cwd = "D:\\other", pendingApprovalCount = 1, updatedAtMs = 400L),
        )
        val onlyUrgent = PcAgentsSessionGroup.selectSidebarSessions(sessions, PcAgentsSettings(sidebarSessionLimit = 0))
        assertEquals(listOf("wait-1", "run-1"), onlyUrgent.map { it.key.sessionId })

        val capped2 = PcAgentsSessionGroup.selectSidebarSessions(sessions, PcAgentsSettings(sidebarSessionLimit = 2))
        assertEquals(listOf("wait-1", "run-1", "idle-2", "idle-3"), capped2.map { it.key.sessionId })

        val filteredA = PcAgentsSessionGroup.selectSidebarSessions(
            sessions,
            PcAgentsSettings(sidebarSessionLimit = 5, sidebarProjectFilter = "app-a"),
        )
        assertEquals(listOf("wait-1", "run-1", "idle-3", "idle-1"), filteredA.map { it.key.sessionId })

        // Markdown block parser (incl. unclosed streaming fence)
        val md = """
            # Title

            Intro paragraph with `code`.

            - one
            - two

            1. first
            2. second

            > quoted

            ---

            ```kotlin
            val x = 1
            ```

            ```diff
            +added
        """.trimIndent()
        val blocks = parseMarkdownBlocks(md)
        assertEquals(MarkdownBlock.Heading(1, "Title"), blocks[0])
        assertEquals(MarkdownBlock.Paragraph("Intro paragraph with `code`."), blocks[1])
        assertEquals(MarkdownBlock.BulletList(listOf("one", "two")), blocks[2])
        assertEquals(MarkdownBlock.OrderedList(listOf("1." to "first", "2." to "second")), blocks[3])
        assertEquals(MarkdownBlock.Quote("quoted"), blocks[4])
        assertEquals(MarkdownBlock.Divider, blocks[5])
        assertEquals(MarkdownBlock.CodeBlock("kotlin", "val x = 1"), blocks[6])
        assertEquals(MarkdownBlock.CodeBlock("diff", "+added"), blocks[7])
    }

    @Test
    fun acpPromptRequiresAnOpenSocketAndDoesNotWaitForTurnEnd() = runBlocking {
        val server = MockWebServer()
        val incoming = kotlinx.coroutines.CompletableDeferred<Pair<WebSocket, JsonObject>>()
        server.enqueue(MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                incoming.complete(webSocket to json.parseToJsonElement(text).jsonObject)
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }
        }).build())
        server.start()
        val ws = JsonRpcWebSocketClient("ws://127.0.0.1:" + server.port + "/ws", "demo", this, autoReconnect = false)
        try {
            assertTrue(runCatching { AcpProtocol.enqueuePrompt(ws, "sid", "hello") }.isFailure)
            ws.connect()
            withTimeout(5000) { ws.connectionState.first { it == WsConnectionState.CONNECTED } }
            val awaitReply = AcpProtocol.enqueuePrompt(ws, "sid", "hello")
            val (socket, frame) = withTimeout(5000) { incoming.await() }
            assertEquals("session/prompt", frame["method"]?.jsonPrimitive?.content)
            assertEquals("sid", frame["params"]?.jsonObject?.get("sessionId")?.jsonPrimitive?.content)
            socket.send(buildJsonObject {
                put("id", frame.getValue("id"))
                put("jsonrpc", "2.0")
                put("result", buildJsonObject { put("stopReason", "end_turn") })
            }.toString())
            assertEquals("end_turn", withTimeout(5000) { awaitReply() }["stopReason"]?.jsonPrimitive?.content)
        } finally {
            ws.close()
            server.close()
        }
    }

    @Test
    fun codexAlreadyInitializedAndLegacyThreadListFallback() = runBlocking {
        val server = MockWebServer()
        val listCalls = CopyOnWriteArrayList<JsonObject>()
        var initializedNotifications = 0

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.target
                return when {
                    path.startsWith("/api/info") -> MockResponse.Builder()
                        .code(200)
                        .addHeader("Content-Type", "application/json")
                        .body(
                            """
                            {
                              "bridgeVersion": "0.1.0",
                              "hostname": "WIN-LEGACY",
                              "platform": "win32",
                              "codex": {"available": true, "version": "codex-cli 0.162.0-alpha.17.2", "mode": "stdio"},
                              "acpProfiles": [],
                              "defaultRoots": ["C:\\Users\\Dev"]
                            }
                            """.trimIndent(),
                        )
                        .build()
                    path.startsWith("/ws/codex") -> MockResponse.Builder()
                        .webSocketUpgrade(object : WebSocketListener() {
                            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                                webSocket.close(code, reason)
                            }
                            override fun onMessage(webSocket: WebSocket, text: String) {
                                val msg = json.parseToJsonElement(text).jsonObject
                                val method = msg["method"]?.jsonPrimitive?.contentOrNull
                                val id = msg["id"]
                                when (method) {
                                    "initialize" -> webSocket.send(
                                        """{"jsonrpc":"2.0","id":$id,"error":{"code":-32600,"message":"Already initialized"}}""",
                                    )
                                    "initialized" -> initializedNotifications += 1
                                    "thread/loaded/list" -> webSocket.send(
                                        """{"jsonrpc":"2.0","id":$id,"result":{"data":[]}}""",
                                    )
                                    "thread/list" -> {
                                        val params = msg["params"]?.jsonObject ?: buildJsonObject {}
                                        listCalls += params
                                        if ("sortDirection" in params || "sourceKinds" in params) {
                                            webSocket.send(
                                                """{"jsonrpc":"2.0","id":$id,"error":{"code":-32602,"message":"Invalid params: unknown field `sortDirection`"}}""",
                                            )
                                        } else {
                                            webSocket.send(
                                                """{"jsonrpc":"2.0","id":$id,"result":{"data":[{"id":"th-user-1","name":"Real Session","cwd":"C:\\Users\\Dev","status":{"type":"idle"},"updatedAt":1767000200,"source":"cli"},{"id":"th-sub-1","name":"Subagent","cwd":"C:\\Users\\Dev","status":{"type":"idle"},"updatedAt":1767000300,"source":{"subAgent":"review"}}]}}""",
                                            )
                                        }
                                    }
                                }
                            }
                        })
                        .build()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
        val fakeCtx = FakePluginContext()
        val controller = PcAgentsController(fakeCtx)
        try {
            val saved = controller.saveHost(
                PcHostConfig(id = "pc-legacy", name = "Legacy PC", baseUrl = "http://127.0.0.1:${server.port}"),
                newToken = "tok",
            )
            assertTrue(saved.exceptionOrNull()?.stackTraceToString() ?: "saveHost failed", saved.isSuccess)
            val sessions = controller.sessions.value
            assertEquals(1, sessions.size)
            assertEquals("th-user-1", sessions.single().key.sessionId)
            val status = controller.hostStatuses.value.single()
            assertTrue(status.bridgeOnline)
            assertNull(status.lastError)
            assertEquals(1, status.sessionCount)
            assertEquals(0, initializedNotifications)
            assertEquals(2, listCalls.size)
            assertTrue("sortDirection" in listCalls[0])
            assertFalse("sortDirection" in listCalls[1])
        } finally {
            controller.shutdownForDisable()
            fakeCtx.scope.cancel()
            kotlinx.coroutines.delay(150)
            server.close()
        }
    }
}

private class FakePluginContext : PluginContext {
    override val pluginId: String = "io.github.bytejuno.theta.plugin.pcagents"
    override val hostApiLevel: Int = 2
    override val appContext: Context get() = error("unused in JVM unit test")
    override val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override val dataDir: File = File(System.getProperty("java.io.tmpdir"), "theta-pcagents-test")
    val prefsMap = ConcurrentHashMap<String, String>()
    val secretsMap = ConcurrentHashMap<String, String>()
    val keepAliveImpl = object : KeepAliveBridge {
        override val supported: Boolean = true
        private val leases = ConcurrentHashMap<String, KeepAliveLease>()
        override fun acquire(id: String, title: String, detail: String): KeepAliveLease {
            val lease = object : KeepAliveLease {
                override val id: String = id
                override fun updateStatus(title: String, detail: String) {}
                override fun release() { leases.remove(id) }
            }
            leases[id] = lease
            return lease
        }
        override fun activeLeaseIds(): Set<String> = leases.keys.toSet()
    }
    override val keepAlive: KeepAliveBridge = keepAliveImpl
    override val prefs: PluginPrefs = object : PluginPrefs {
        override fun get(key: String): String? = prefsMap[key]
        override fun put(key: String, value: String?) {
            if (value == null) prefsMap.remove(key) else prefsMap[key] = value
        }
        override fun remove(key: String) { prefsMap.remove(key) }
    }
    override val secrets: PluginSecrets = object : PluginSecrets {
        override fun get(key: String): String? = secretsMap[key]
        override fun put(key: String, value: String?) {
            if (value == null) secretsMap.remove(key) else secretsMap[key] = value
        }
        override fun remove(key: String) { secretsMap.remove(key) }
    }
    override fun register(extension: Extension): Registration = Registration {}
    override fun onCleanup(action: () -> Unit): Registration = Registration {}
}
