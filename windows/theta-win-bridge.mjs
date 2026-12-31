import http from 'node:http';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import readline from 'node:readline';
import { spawn, execFile } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { WebSocketServer, WebSocket } from 'ws';

const BRIDGE_VERSION = '0.3.0';
const DEFAULT_PORT = 4590;
const DEFAULT_PCBRIDGE_SERIAL = '127.0.0.1:18583';
const EVENT_BUFFER_LIMIT = 500;
const MAX_DIR_ENTRIES = 200;
const MAX_ROLLOUT_LINES_PER_PAGE = 500;
const THREAD_ID_RE = /^[A-Za-z0-9_-]{8,128}$/;

function expandHome(p) {
  if (!p) return p;
  if (p === '~') return os.homedir();
  if (p.startsWith('~/') || p.startsWith('~\\')) return path.join(os.homedir(), p.slice(2));
  return p;
}

export function normalizeIp(raw) {
  if (!raw) return '';
  const s = String(raw).trim().toLowerCase();
  if (s.startsWith('::ffff:')) return s.slice(7);
  return s;
}

function ipv4ToInt(ip) {
  const parts = ip.split('.').map((x) => Number.parseInt(x, 10));
  if (parts.length !== 4 || parts.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return null;
  return (((parts[0] << 24) >>> 0) + (parts[1] << 16) + (parts[2] << 8) + parts[3]) >>> 0;
}

function inCidr4(ip, base, bits) {
  const a = ipv4ToInt(ip);
  const b = ipv4ToInt(base);
  if (a === null || b === null) return false;
  const mask = bits === 0 ? 0 : (0xffffffff << (32 - bits)) >>> 0;
  return ((a & mask) >>> 0) === ((b & mask) >>> 0);
}

export function isIpAllowed(rawIp, { allowLan = false } = {}) {
  const ip = normalizeIp(rawIp);
  if (!ip) return false;
  if (ip === '127.0.0.1' || ip === '::1') return true;
  if (inCidr4(ip, '100.64.0.0', 10)) return true; // Tailscale CGNAT IPv4
  if (ip.startsWith('fd7a:115c:a1e0:')) return true; // Tailscale IPv6 ULA
  if (allowLan) {
    if (inCidr4(ip, '10.0.0.0', 8)) return true;
    if (inCidr4(ip, '172.16.0.0', 12)) return true;
    if (inCidr4(ip, '192.168.0.0', 16)) return true;
    if (ip.startsWith('fc') || ip.startsWith('fd') || ip.startsWith('fe80:')) return true;
  }
  return false;
}

export function verifyBearerToken(authHeader, expectedToken) {
  if (!expectedToken || !authHeader) return false;
  const m = /^Bearer\s+(.+)$/i.exec(String(authHeader).trim());
  if (!m) return false;
  const provided = Buffer.from(m[1].trim(), 'utf8');
  const expected = Buffer.from(String(expectedToken), 'utf8');
  if (provided.length !== expected.length) return false;
  return crypto.timingSafeEqual(provided, expected);
}

function isExecutableFile(candidate) {
  try {
    const st = fs.statSync(candidate);
    return st.isFile();
  } catch {
    return false;
  }
}

export function resolveBinary(binary, extraCandidates = []) {
  if (!binary) return null;
  if (path.isAbsolute(binary) || binary.includes('/') || binary.includes('\\')) {
    return isExecutableFile(binary) ? binary : null;
  }
  const exts = process.platform === 'win32'
    ? (process.env.PATHEXT || '.EXE;.CMD;.BAT;.COM').split(';').filter(Boolean)
    : [''];
  const dirs = [
    ...(process.env.PATH || '').split(path.delimiter).filter(Boolean),
    ...extraCandidates,
  ];
  for (const dir of dirs) {
    for (const ext of exts) {
      const candidate = path.join(dir, binary + ext);
      if (isExecutableFile(candidate)) return candidate;
      if (ext && candidate.toLowerCase().endsWith(ext.toLowerCase())) {
        const lower = path.join(dir, binary + ext.toLowerCase());
        if (isExecutableFile(lower)) return lower;
      }
    }
    const bare = path.join(dir, binary);
    if (isExecutableFile(bare)) return bare;
  }
  return null;
}

function buildSpawnSpec(resolvedBin, args) {
  if (process.platform === 'win32' && /\.(cmd|bat)$/i.test(resolvedBin)) {
    const cmdExe = process.env.ComSpec || 'cmd.exe';
    return { command: cmdExe, args: ['/d', '/s', '/c', resolvedBin, ...args], windowsHide: true };
  }
  return { command: resolvedBin, args, windowsHide: true };
}

function execFileText(bin, args, opts = {}) {
  return new Promise((resolve) => {
    const spec = buildSpawnSpec(bin, args);
    execFile(spec.command, spec.args, { timeout: opts.timeoutMs ?? 5000, windowsHide: true, cwd: opts.cwd }, (err, stdout, stderr) => {
      if (err) {
        resolve({ ok: false, stdout: String(stdout || ''), stderr: String(stderr || err.message || '') });
      } else {
        resolve({ ok: true, stdout: String(stdout || '').trim(), stderr: String(stderr || '').trim() });
      }
    });
  });
}

function defaultWindowsSearchDirs() {
  const home = os.homedir();
  const dirs = [path.join(home, '.local', 'bin'), path.join(home, '.npm-global', 'bin')];
  if (process.env.APPDATA) dirs.push(path.join(process.env.APPDATA, 'npm'));
  if (process.env.LOCALAPPDATA) {
    dirs.push(path.join(process.env.LOCALAPPDATA, 'agy', 'bin'));
    dirs.push(path.join(process.env.LOCALAPPDATA, 'Programs', 'OpenAI', 'Codex', 'bin'));
    dirs.push(path.join(process.env.LOCALAPPDATA, 'Programs', 'codex'));
    dirs.push(path.join(process.env.LOCALAPPDATA, 'Programs', 'Antigravity', 'resources', 'app', 'bin'));
    dirs.push(path.join(process.env.LOCALAPPDATA, 'Programs', 'antigravity'));
    dirs.push(path.join(process.env.LOCALAPPDATA, 'Microsoft', 'WinGet', 'Links'));
    dirs.push(path.join(process.env.LOCALAPPDATA, 'Android', 'Sdk', 'platform-tools'));
  }
  const vscodeExtDir = path.join(home, '.vscode', 'extensions');
  try {
    for (const name of fs.readdirSync(vscodeExtDir)) {
      if (name.startsWith('openai.chatgpt-')) {
        const candidate = path.join(vscodeExtDir, name, 'bin', 'windows-x86_64');
        if (fs.existsSync(candidate)) dirs.push(candidate);
      }
    }
  } catch {
    // ignore missing VS Code extensions directory
  }
  return dirs;
}

/**
 * Watches a PC Bridge ADB endpoint (default `127.0.0.1:18583`) and automatically
 * maintains `adb -s <serial> reverse tcp:<port> tcp:<port>` across reconnects.
 */
export class PcBridgeReverseWatcher {
  constructor({
    port,
    serial = DEFAULT_PCBRIDGE_SERIAL,
    adbBin = null,
    execFn = execFileText,
    logger = () => {},
    disconnectedPollMs = 3000,
    activePollMs = 8000,
  }) {
    this.port = port;
    this.serial = serial;
    this.adbBin = adbBin || resolveBinary('adb', defaultWindowsSearchDirs()) || '';
    this.execFn = execFn;
    this.logger = logger;
    this.disconnectedPollMs = disconnectedPollMs;
    this.activePollMs = activePollMs;
    this.timer = null;
    this.stopped = false;
    this.reverseActive = false;
    this.lastError = '';
  }

  getStatus() {
    return {
      enabled: true,
      serial: this.serial,
      reverseActive: this.reverseActive,
      lastError: this.lastError,
    };
  }

  async tick() {
    if (this.stopped) return this.getStatus();
    if (!this.adbBin) {
      this.reverseActive = false;
      this.lastError = 'adb binary not found in PATH or Android SDK platform-tools';
      return this.getStatus();
    }
    const stateRes = await this.execFn(this.adbBin, ['-s', this.serial, 'get-state'], { timeoutMs: 4000 });
    if (!stateRes.ok || stateRes.stdout.trim() !== 'device') {
      if (this.reverseActive) {
        this.logger(`[pcbridge] ADB ${this.serial} offline; waiting to restore tcp:${this.port}`);
      }
      this.reverseActive = false;
      this.lastError = stateRes.stderr || stateRes.stdout || `ADB ${this.serial} not ready`;
      return this.getStatus();
    }

    const listRes = await this.execFn(this.adbBin, ['-s', this.serial, 'reverse', '--list'], { timeoutMs: 4000 });
    const targetSpec = `tcp:${this.port}`;
    const alreadyMapped = listRes.ok && listRes.stdout.split(/\r?\n/).some((line) => {
      const parts = line.trim().split(/\s+/);
      return parts.length >= 3 && parts[1] === targetSpec && parts[2] === targetSpec;
    });
    if (alreadyMapped) {
      this.reverseActive = true;
      this.lastError = '';
      return this.getStatus();
    }

    const revRes = await this.execFn(this.adbBin, ['-s', this.serial, 'reverse', targetSpec, targetSpec], { timeoutMs: 5000 });
    if (revRes.ok) {
      this.reverseActive = true;
      this.lastError = '';
      this.logger(`[pcbridge] established adb -s ${this.serial} reverse ${targetSpec} ${targetSpec}`);
    } else {
      this.reverseActive = false;
      this.lastError = revRes.stderr || revRes.stdout || 'adb reverse failed';
    }
    return this.getStatus();
  }

  start() {
    this.stopped = false;
    const schedule = (delayMs) => {
      if (this.stopped) return;
      this.timer = setTimeout(async () => {
        if (this.stopped) return;
        await this.tick().catch((err) => {
          this.reverseActive = false;
          this.lastError = err.message || String(err);
        });
        schedule(this.reverseActive ? this.activePollMs : this.disconnectedPollMs);
      }, delayMs);
      if (typeof this.timer.unref === 'function') this.timer.unref();
    };
    this.tick().catch((err) => {
      this.reverseActive = false;
      this.lastError = err.message || String(err);
    }).finally(() => {
      schedule(this.reverseActive ? this.activePollMs : this.disconnectedPollMs);
    });
  }

  async stop() {
    this.stopped = true;
    if (this.timer) {
      clearTimeout(this.timer);
      this.timer = null;
    }
    if (this.adbBin && this.reverseActive) {
      const targetSpec = `tcp:${this.port}`;
      await this.execFn(this.adbBin, ['-s', this.serial, 'reverse', '--remove', targetSpec], { timeoutMs: 3000 }).catch(() => {});
    }
    this.reverseActive = false;
  }
}

function detectTailscaleIp() {
  const ifs = os.networkInterfaces();
  for (const entries of Object.values(ifs)) {
    for (const info of entries || []) {
      if (info.family === 'IPv4' && !info.internal && inCidr4(info.address, '100.64.0.0', 10)) {
        return info.address;
      }
    }
  }
  return '';
}

function listWindowsDrives() {
  const drives = [];
  for (let c = 67; c <= 90; c += 1) {
    const root = `${String.fromCharCode(c)}:\\`;
    try {
      if (fs.existsSync(root)) drives.push({ name: root, path: root, isDir: true, size: 0 });
    } catch {
      // ignore inaccessible drive
    }
  }
  return drives;
}

async function readGitSummary(dirPath) {
  const gitMarker = path.join(dirPath, '.git');
  if (!fs.existsSync(gitMarker)) return null;
  const gitBin = resolveBinary('git') || 'git';
  let branchRes = await execFileText(gitBin, ['branch', '--show-current'], { cwd: dirPath, timeoutMs: 2500 });
  if (!branchRes.ok || !branchRes.stdout) {
    branchRes = await execFileText(gitBin, ['rev-parse', '--abbrev-ref', 'HEAD'], { cwd: dirPath, timeoutMs: 2500 });
  }
  const statusRes = await execFileText(gitBin, ['status', '--short'], { cwd: dirPath, timeoutMs: 2500 });
  if (!statusRes.ok && !branchRes.ok) return null;
  const lines = statusRes.ok && statusRes.stdout
    ? statusRes.stdout.split(/\r?\n/).filter(Boolean)
    : [];
  return {
    isRepo: true,
    branch: branchRes.ok && branchRes.stdout ? branchRes.stdout : 'HEAD',
    changedCount: lines.length,
    statusLines: lines.slice(0, 30),
  };
}

export function findCodexRolloutFile(codexHome, threadId) {
  if (!THREAD_ID_RE.test(String(threadId || ''))) return null;
  const sessionsRoot = path.join(codexHome, 'sessions');
  if (!fs.existsSync(sessionsRoot)) return null;
  const stack = [sessionsRoot];
  let best = null;
  while (stack.length > 0) {
    const cur = stack.pop();
    let entries;
    try {
      entries = fs.readdirSync(cur, { withFileTypes: true });
    } catch {
      continue;
    }
    for (const entry of entries) {
      const full = path.join(cur, entry.name);
      if (entry.isDirectory()) {
        stack.push(full);
      } else if (entry.isFile() && entry.name.endsWith('.jsonl') && entry.name.includes(threadId)) {
        try {
          const st = fs.statSync(full);
          if (!best || st.mtimeMs > best.mtimeMs) {
            best = { fullPath: full, mtimeMs: st.mtimeMs };
          }
        } catch {
          // ignore race
        }
      }
    }
  }
  return best;
}

export function readRolloutSlice(codexHome, threadId, afterLine = 0, limit = MAX_ROLLOUT_LINES_PER_PAGE) {
  if (!THREAD_ID_RE.test(String(threadId || ''))) {
    return { invalid: true, found: false, totalLines: 0, afterLine: 0, lines: [], mtimeMs: 0 };
  }
  const hit = findCodexRolloutFile(codexHome, threadId);
  if (!hit) {
    return { invalid: false, found: false, totalLines: 0, afterLine: 0, lines: [], mtimeMs: 0 };
  }
  const raw = fs.readFileSync(hit.fullPath, 'utf8');
  const allLines = raw.split(/\r?\n/).filter((l) => l.length > 0);
  const start = Math.max(0, Math.min(Number.isFinite(afterLine) ? afterLine : 0, allLines.length));
  const count = Math.max(1, Math.min(limit, MAX_ROLLOUT_LINES_PER_PAGE));
  const slice = allLines.slice(start, start + count);
  return {
    invalid: false,
    found: true,
    totalLines: allLines.length,
    afterLine: start,
    lines: slice,
    mtimeMs: Math.round(hit.mtimeMs),
  };
}

/**
 * Persistent stdio JSON-RPC multiplexer with:
 * - request ID remapping across multiple / reconnecting WebSocket clients
 * - ring buffer replay for recent notifications
 * - tracking of unresolved server-initiated requests (e.g. approvals)
 */
export class StdioJsonRpcHub {
  constructor({ id, command, args = [], env = undefined, spawnImpl = spawn, logger = () => {} }) {
    this.id = id;
    this.command = command;
    this.args = args;
    this.env = env;
    this.spawnImpl = spawnImpl;
    this.logger = logger;
    this.child = null;
    this.rl = null;
    this.clients = new Set();
    this.pendingRequests = new Map(); // internalId -> { client, originalId, isInitialize? }
    this.openServerRequests = new Map(); // string(serverReqId) -> raw JSON line
    this.eventBuffer = []; // [{ seq, raw }]
    this.nextInternalId = 1;
    this.eventSeq = 0;
    this.stderrTail = [];
    this.shuttingDown = false;
    this.cachedInitResult = null;
    this.initRequestInternalId = null;
    this.pendingInitClients = []; // [{ client, originalId }]
    this.workerInitializedNotified = false;
  }

  get isRunning() {
    return Boolean(this.child && !this.child.killed && this.child.exitCode === null);
  }

  ensureStarted() {
    if (this.isRunning) return true;
    if (!this.command) return false;
    this.shuttingDown = false;
    const spec = buildSpawnSpec(this.command, this.args);
    const child = this.spawnImpl(spec.command, spec.args, {
      stdio: ['pipe', 'pipe', 'pipe'],
      env: this.env ? { ...process.env, ...this.env } : process.env,
      windowsHide: true,
    });
    this.child = child;
    this.rl = readline.createInterface({ input: child.stdout, crlfDelay: Infinity });
    this.rl.on('line', (line) => this.#onWorkerLine(line));
    child.stderr.on('data', (chunk) => {
      const text = String(chunk).trim();
      if (!text) return;
      for (const line of text.split(/\r?\n/)) {
        this.stderrTail.push(line.slice(0, 300));
        if (this.stderrTail.length > 50) this.stderrTail.shift();
      }
    });
    child.on('error', (err) => {
      this.logger(`[hub:${this.id}] worker error: ${err.message}`);
      this.#handleExit(`worker error: ${err.message}`);
    });
    child.on('exit', (code, signal) => {
      this.logger(`[hub:${this.id}] worker exited code=${code} signal=${signal}`);
      this.#handleExit(`worker exited (code=${code}, signal=${signal})`);
    });
    this.logger(`[hub:${this.id}] started pid=${child.pid}`);
    return true;
  }

  attach(ws, { replay = 'pending' } = {}) {
    if (!this.ensureStarted()) {
      ws.close(1011, `Agent binary not available for ${this.id}`);
      return;
    }
    this.clients.add(ws);

    if (replay === 'all') {
      for (const ev of this.eventBuffer) {
        if (ws.readyState === WebSocket.OPEN) ws.send(ev.raw);
      }
    }
    if (replay === 'pending' || replay === 'all') {
      for (const rawReq of this.openServerRequests.values()) {
        if (ws.readyState === WebSocket.OPEN) ws.send(rawReq);
      }
    }

    ws.on('message', (data) => {
      this.#onClientMessage(ws, data.toString('utf8'));
    });
    ws.on('close', () => {
      this.clients.delete(ws);
      for (const [intId, entry] of this.pendingRequests.entries()) {
        if (entry.client === ws) {
          if (entry.isInitialize) {
            entry.client = null;
          } else {
            this.pendingRequests.delete(intId);
          }
        }
      }
      this.pendingInitClients = this.pendingInitClients.filter((e) => e.client !== ws);
    });
    ws.on('error', () => {
      this.clients.delete(ws);
    });
  }

  #onClientMessage(ws, rawText) {
    const trimmed = rawText.trim();
    if (!trimmed) return;
    let msg;
    try {
      msg = JSON.parse(trimmed);
    } catch {
      if (ws.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify({ jsonrpc: '2.0', id: null, error: { code: -32700, message: 'Parse error' } }));
      }
      return;
    }
    if (!this.isRunning && !this.ensureStarted()) {
      if (msg.id !== undefined && ws.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify({ jsonrpc: '2.0', id: msg.id, error: { code: -32000, message: `${this.id} worker unavailable` } }));
      }
      return;
    }

    const hasMethod = typeof msg.method === 'string';
    const hasId = msg.id !== undefined && msg.id !== null;

    if (hasMethod && hasId) {
      if (msg.method === 'initialize') {
        // Replay cached handshake for reconnecting / additional clients so long-lived
        // stdio workers (e.g. codex app-server) never fail with "Already initialized".
        if (this.cachedInitResult !== null) {
          if (ws.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify({ jsonrpc: '2.0', id: msg.id, result: this.cachedInitResult }));
          }
          return;
        }
        if (this.initRequestInternalId !== null) {
          this.pendingInitClients.push({ client: ws, originalId: msg.id });
          return;
        }
        const internalId = this.nextInternalId++;
        this.initRequestInternalId = internalId;
        this.pendingRequests.set(internalId, { client: ws, originalId: msg.id, isInitialize: true });
        this.#writeLine(JSON.stringify({ ...msg, id: internalId }));
        return;
      }
      // Client -> Worker RPC request: remap ID so multiple/reconnecting clients never collide
      const internalId = this.nextInternalId++;
      this.pendingRequests.set(internalId, { client: ws, originalId: msg.id });
      this.#writeLine(JSON.stringify({ ...msg, id: internalId }));
    } else if (!hasMethod && hasId) {
      // Client -> Worker response to a server-initiated request (e.g. approval)
      this.openServerRequests.delete(String(msg.id));
      this.#writeLine(JSON.stringify(msg));
    } else {
      // Client -> Worker notification (deduplicate `initialized` per worker lifetime)
      if (hasMethod && msg.method === 'initialized') {
        if (this.workerInitializedNotified) return;
        this.workerInitializedNotified = true;
      }
      this.#writeLine(JSON.stringify(msg));
    }
  }

  #onWorkerLine(line) {
    const trimmed = line.trim();
    if (!trimmed) return;
    let msg;
    try {
      msg = JSON.parse(trimmed);
    } catch {
      this.logger(`[hub:${this.id}] non-JSON stdout ignored: ${trimmed.slice(0, 120)}`);
      return;
    }

    const hasMethod = typeof msg.method === 'string';
    const hasId = msg.id !== undefined && msg.id !== null;

    if (!hasMethod && hasId) {
      // Worker -> Client response to a remapped request
      const key = typeof msg.id === 'number' ? msg.id : Number.parseInt(String(msg.id), 10);
      const pending = Number.isInteger(key) ? this.pendingRequests.get(key) : undefined;
      if (pending) {
        this.pendingRequests.delete(key);
        if (pending.isInitialize) {
          this.initRequestInternalId = null;
          if (!msg.error && msg.result !== undefined) {
            this.cachedInitResult = msg.result;
          }
          if (pending.client && pending.client.readyState === WebSocket.OPEN) {
            pending.client.send(JSON.stringify({ ...msg, id: pending.originalId }));
          }
          const waiters = this.pendingInitClients.splice(0);
          for (const waiter of waiters) {
            if (waiter.client && waiter.client.readyState === WebSocket.OPEN) {
              waiter.client.send(JSON.stringify({ ...msg, id: waiter.originalId }));
            }
          }
          return;
        }
        if (pending.client && pending.client.readyState === WebSocket.OPEN) {
          pending.client.send(JSON.stringify({ ...msg, id: pending.originalId }));
        }
        return;
      }
      // Fallback: broadcast unmatched response
      this.#broadcast(trimmed);
      return;
    }

    if (hasMethod && hasId) {
      // Worker -> Client bidirectional server request (e.g. approval)
      this.openServerRequests.set(String(msg.id), trimmed);
      this.#broadcast(trimmed);
      return;
    }

    // Worker -> Client notification
    this.eventSeq += 1;
    this.eventBuffer.push({ seq: this.eventSeq, raw: trimmed });
    if (this.eventBuffer.length > EVENT_BUFFER_LIMIT) this.eventBuffer.shift();
    this.#broadcast(trimmed);
  }

  #writeLine(line) {
    try {
      if (this.child?.stdin?.writable) {
        this.child.stdin.write(`${line}\n`);
      }
    } catch (err) {
      this.logger(`[hub:${this.id}] stdin write failed: ${err.message}`);
    }
  }

  #broadcast(raw) {
    for (const client of this.clients) {
      if (client.readyState === WebSocket.OPEN) {
        client.send(raw);
      }
    }
  }

  #handleExit(reason) {
    this.child = null;
    this.cachedInitResult = null;
    this.initRequestInternalId = null;
    this.workerInitializedNotified = false;
    if (this.rl) {
      try { this.rl.close(); } catch { /* ignore */ }
      this.rl = null;
    }
    for (const [intId, entry] of this.pendingRequests.entries()) {
      if (entry.client && entry.client.readyState === WebSocket.OPEN) {
        entry.client.send(JSON.stringify({
          jsonrpc: '2.0',
          id: entry.originalId,
          error: { code: -32001, message: reason },
        }));
      }
      this.pendingRequests.delete(intId);
    }
    for (const waiter of this.pendingInitClients.splice(0)) {
      if (waiter.client && waiter.client.readyState === WebSocket.OPEN) {
        waiter.client.send(JSON.stringify({
          jsonrpc: '2.0',
          id: waiter.originalId,
          error: { code: -32001, message: reason },
        }));
      }
    }
    this.openServerRequests.clear();
  }

  stop() {
    this.shuttingDown = true;
    this.cachedInitResult = null;
    this.initRequestInternalId = null;
    this.pendingInitClients = [];
    this.workerInitializedNotified = false;
    for (const ws of this.clients) {
      try { ws.close(1001, 'Bridge shutting down'); } catch { /* ignore */ }
    }
    this.clients.clear();
    if (this.rl) {
      try { this.rl.close(); } catch { /* ignore */ }
      this.rl = null;
    }
    if (this.child) {
      try { this.child.kill(); } catch { /* ignore */ }
      this.child = null;
    }
  }
}

function attachWsProxy(clientWs, targetUrl, targetToken, logger) {
  const headers = {};
  if (targetToken) headers.Authorization = `Bearer ${targetToken}`;
  const upstream = new WebSocket(targetUrl, { headers });
  const queue = [];

  upstream.on('open', () => {
    while (queue.length > 0 && upstream.readyState === WebSocket.OPEN) {
      upstream.send(queue.shift());
    }
  });
  upstream.on('message', (data, isBinary) => {
    if (clientWs.readyState === WebSocket.OPEN) clientWs.send(data, { binary: isBinary });
  });
  upstream.on('close', (code, reason) => {
    if (clientWs.readyState === WebSocket.OPEN) {
      clientWs.close(code >= 1000 && code <= 4999 ? code : 1000, reason.toString('utf8').slice(0, 120));
    }
  });
  upstream.on('error', (err) => {
    logger(`[proxy] upstream ws error: ${err.message}`);
    if (clientWs.readyState === WebSocket.OPEN) {
      clientWs.close(1011, 'Upstream Codex WS error');
    }
  });

  clientWs.on('message', (data, isBinary) => {
    if (upstream.readyState === WebSocket.OPEN) {
      upstream.send(data, { binary: isBinary });
    } else if (upstream.readyState === WebSocket.CONNECTING) {
      queue.push(isBinary ? data : data.toString('utf8'));
    }
  });
  clientWs.on('close', () => {
    try { upstream.close(); } catch { /* ignore */ }
  });
}

function sendJson(res, status, payload) {
  const body = Buffer.from(JSON.stringify(payload), 'utf8');
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': body.length,
    'Cache-Control': 'no-store',
  });
  res.end(body);
}

export function createBridgeServer(options = {}) {
  const logger = options.logger || ((line) => console.log(`[${new Date().toISOString()}] ${line}`));
  const viaPcBridge = Boolean(options.viaPcBridge);
  const pcBridgeAdbSerial = String(options.pcBridgeAdbSerial || DEFAULT_PCBRIDGE_SERIAL).trim() || DEFAULT_PCBRIDGE_SERIAL;
  const host = options.host ?? (viaPcBridge ? '127.0.0.1' : '0.0.0.0');
  const port = options.port ?? DEFAULT_PORT;
  const token = options.token || '';
  const allowLan = Boolean(options.allowLan);
  const codexHome = expandHome(options.codexHome || process.env.CODEX_HOME || path.join(os.homedir(), '.codex'));
  const codexWsUrl = options.codexWsUrl || '';
  const codexWsToken = options.codexWsToken || '';
  const searchDirs = defaultWindowsSearchDirs();
  let pcBridgeWatcher = null;

  const codexBin = options.codexBin
    ? resolveBinary(options.codexBin, searchDirs)
    : resolveBinary('codex', searchDirs);

  const rawProfiles = Array.isArray(options.acpProfiles) && options.acpProfiles.length > 0
    ? options.acpProfiles
    : [{ id: 'agy', name: 'Antigravity', command: options.agyBin || 'agy', args: ['acp', '--stdio'] }];

  const acpProfiles = rawProfiles.map((p) => {
    const resolved = resolveBinary(p.command, searchDirs);
    return {
      id: String(p.id).trim(),
      name: String(p.name || p.id).trim(),
      command: p.command,
      args: Array.isArray(p.args) ? p.args : ['acp', '--stdio'],
      resolved,
      env: p.env,
    };
  });

  const hubs = new Map();
  if (!codexWsUrl && codexBin) {
    hubs.set('codex', new StdioJsonRpcHub({
      id: 'codex',
      command: codexBin,
      args: options.codexArgs || ['app-server', '--stdio'],
      spawnImpl: options.spawnImpl || spawn,
      logger,
    }));
  }
  for (const profile of acpProfiles) {
    if (profile.resolved) {
      hubs.set(`acp:${profile.id}`, new StdioJsonRpcHub({
        id: `acp:${profile.id}`,
        command: profile.resolved,
        args: profile.args,
        env: profile.env,
        spawnImpl: options.spawnImpl || spawn,
        logger,
      }));
    }
  }

  let versionCache = null;
  let versionCacheAt = 0;
  async function getInfoPayload() {
    const now = Date.now();
    if (!versionCache || now - versionCacheAt > 60_000) {
      const codexVer = codexBin ? (await execFileText(codexBin, ['--version'], { timeoutMs: 3000 })).stdout : '';
      const acpVers = {};
      for (const p of acpProfiles) {
        if (p.resolved) {
          acpVers[p.id] = (await execFileText(p.resolved, ['--version'], { timeoutMs: 3000 })).stdout;
        }
      }
      versionCache = { codexVer, acpVers };
      versionCacheAt = now;
    }
    const defaultRoots = Array.isArray(options.defaultRoots) && options.defaultRoots.length > 0
      ? options.defaultRoots
      : [os.homedir()];

    return {
      bridgeVersion: BRIDGE_VERSION,
      hostname: os.hostname(),
      platform: process.platform,
      tailscaleIp: detectTailscaleIp(),
      codex: {
        available: Boolean(codexWsUrl || codexBin),
        version: versionCache.codexVer || '',
        mode: codexWsUrl ? 'ws_proxy' : 'stdio',
        codexHome,
        running: Boolean(hubs.get('codex')?.isRunning),
      },
      acpProfiles: acpProfiles.map((p) => ({
        id: p.id,
        name: p.name,
        available: Boolean(p.resolved),
        version: versionCache.acpVers[p.id] || '',
        running: Boolean(hubs.get(`acp:${p.id}`)?.isRunning),
      })),
      defaultRoots,
      pcBridge: pcBridgeWatcher
        ? pcBridgeWatcher.getStatus()
        : { enabled: viaPcBridge, serial: pcBridgeAdbSerial, reverseActive: false, lastError: '' },
    };
  }

  const server = http.createServer(async (req, res) => {
    const remoteIp = req.socket.remoteAddress || '';
    if (!isIpAllowed(remoteIp, { allowLan })) {
      sendJson(res, 403, { error: 'Source IP not allowed' });
      return;
    }
    if (!verifyBearerToken(req.headers.authorization, token)) {
      sendJson(res, 401, { error: 'Unauthorized' });
      return;
    }

    const reqUrl = new URL(req.url || '/', `http://${req.headers.host || '127.0.0.1'}`);
    if (req.method === 'GET' && reqUrl.pathname === '/api/info') {
      sendJson(res, 200, await getInfoPayload());
      return;
    }

    if (req.method === 'GET' && reqUrl.pathname === '/api/dirs') {
      const requested = reqUrl.searchParams.get('path') || '';
      if (!requested && process.platform === 'win32') {
        sendJson(res, 200, { path: '', parent: '', entries: listWindowsDrives(), git: null });
        return;
      }
      const target = expandHome(requested || os.homedir());
      try {
        const resolved = path.resolve(target);
        const st = fs.statSync(resolved);
        if (!st.isDirectory()) {
          sendJson(res, 400, { error: 'Path is not a directory' });
          return;
        }
        const dirents = fs.readdirSync(resolved, { withFileTypes: true });
        const entries = dirents
          .filter((d) => !d.name.startsWith('$Recycle') && d.name !== 'System Volume Information')
          .map((d) => {
            const full = path.join(resolved, d.name);
            let size = 0;
            if (d.isFile()) {
              try { size = fs.statSync(full).size; } catch { size = 0; }
            }
            return { name: d.name, path: full, isDir: d.isDirectory(), size };
          })
          .sort((a, b) => (a.isDir === b.isDir ? a.name.localeCompare(b.name) : (a.isDir ? -1 : 1)))
          .slice(0, MAX_DIR_ENTRIES);
        const parent = path.dirname(resolved) === resolved ? '' : path.dirname(resolved);
        const git = await readGitSummary(resolved);
        sendJson(res, 200, { path: resolved, parent, entries, git });
      } catch (err) {
        sendJson(res, 404, { error: err.message || 'Failed to read directory' });
      }
      return;
    }

    if (req.method === 'GET' && reqUrl.pathname.startsWith('/api/codex/rollout/')) {
      const threadId = decodeURIComponent(reqUrl.pathname.slice('/api/codex/rollout/'.length));
      const afterLine = Number.parseInt(reqUrl.searchParams.get('afterLine') || '0', 10);
      const limit = Number.parseInt(reqUrl.searchParams.get('limit') || String(MAX_ROLLOUT_LINES_PER_PAGE), 10);
      const slice = readRolloutSlice(codexHome, threadId, Number.isFinite(afterLine) ? afterLine : 0, Number.isFinite(limit) ? limit : MAX_ROLLOUT_LINES_PER_PAGE);
      if (slice.invalid) {
        sendJson(res, 400, { error: 'Invalid threadId' });
        return;
      }
      sendJson(res, 200, {
        found: slice.found,
        totalLines: slice.totalLines,
        afterLine: slice.afterLine,
        lines: slice.lines,
        mtimeMs: slice.mtimeMs,
      });
      return;
    }

    sendJson(res, 404, { error: 'Not found' });
  });

  const wss = new WebSocketServer({ noServer: true });
  server.on('upgrade', (req, socket, head) => {
    const remoteIp = req.socket.remoteAddress || '';
    if (!isIpAllowed(remoteIp, { allowLan })) {
      socket.write('HTTP/1.1 403 Forbidden\r\n\r\n');
      socket.destroy();
      return;
    }
    if (!verifyBearerToken(req.headers.authorization, token)) {
      socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n');
      socket.destroy();
      return;
    }

    const reqUrl = new URL(req.url || '/', `http://${req.headers.host || '127.0.0.1'}`);
    const replay = reqUrl.searchParams.get('replay') || 'pending';

    let route = null;
    if (reqUrl.pathname === '/ws/codex') {
      route = { kind: 'codex' };
    } else if (reqUrl.pathname === '/ws/agy') {
      route = { kind: 'acp', profileId: 'agy' };
    } else if (reqUrl.pathname.startsWith('/ws/acp/')) {
      const profileId = decodeURIComponent(reqUrl.pathname.slice('/ws/acp/'.length));
      route = { kind: 'acp', profileId };
    }

    if (!route) {
      socket.write('HTTP/1.1 404 Not Found\r\n\r\n');
      socket.destroy();
      return;
    }

    wss.handleUpgrade(req, socket, head, (ws) => {
      if (route.kind === 'codex') {
        if (codexWsUrl) {
          attachWsProxy(ws, codexWsUrl, codexWsToken, logger);
          return;
        }
        const hub = hubs.get('codex');
        if (!hub) {
          ws.close(1011, 'codex CLI not found on host');
          return;
        }
        hub.attach(ws, { replay });
        return;
      }
      const hub = hubs.get(`acp:${route.profileId}`);
      if (!hub) {
        ws.close(1011, `ACP profile not available: ${route.profileId}`);
        return;
      }
      hub.attach(ws, { replay });
    });
  });

  return {
    server,
    wss,
    hubs,
    start: () => new Promise((resolve, reject) => {
      server.once('error', reject);
      server.listen(port, host, () => {
        server.off('error', reject);
        const addr = server.address();
        const actualPort = typeof addr === 'object' && addr ? addr.port : port;
        if (viaPcBridge && !options.disablePcBridgeWatcher) {
          pcBridgeWatcher = new PcBridgeReverseWatcher({
            port: actualPort,
            serial: pcBridgeAdbSerial,
            adbBin: options.adbBin || null,
            execFn: options.adbExecFn || execFileText,
            logger,
          });
          pcBridgeWatcher.start();
        }
        resolve(actualPort);
      });
    }),
    stop: async () => {
      if (pcBridgeWatcher) {
        await pcBridgeWatcher.stop();
        pcBridgeWatcher = null;
      }
      for (const hub of hubs.values()) hub.stop();
      await new Promise((resolve) => wss.close(() => resolve()));
      await new Promise((resolve) => server.close(() => resolve()));
    },
  };
}

function parseCliArgs(argv) {
  const out = {};
  for (let i = 0; i < argv.length; i += 1) {
    const a = argv[i];
    if (a === '--config' && argv[i + 1]) out.configPath = argv[++i];
    else if (a === '--host' && argv[i + 1]) out.host = argv[++i];
    else if (a === '--port' && argv[i + 1]) out.port = Number.parseInt(argv[++i], 10);
    else if (a === '--token' && argv[i + 1]) out.token = argv[++i];
    else if (a === '--codex-ws' && argv[i + 1]) out.codexWsUrl = argv[++i];
    else if (a === '--codex-token' && argv[i + 1]) out.codexWsToken = argv[++i];
    else if (a === '--codex-bin' && argv[i + 1]) out.codexBin = argv[++i];
    else if (a === '--agy-bin' && argv[i + 1]) out.agyBin = argv[++i];
    else if (a === '--codex-home' && argv[i + 1]) out.codexHome = argv[++i];
    else if (a === '--allow-lan') out.allowLan = true;
    else if (a === '--via-pcbridge') out.viaPcBridge = true;
    else if (a === '--pcbridge-serial' && argv[i + 1]) out.pcBridgeAdbSerial = argv[++i];
  }
  return out;
}

export function loadConfigFile(configPath) {
  const p = configPath || path.join(os.homedir(), '.theta-pc-agents', 'config.json');
  if (!fs.existsSync(p)) return {};
  const raw = fs.readFileSync(p, 'utf8').replace(/^\uFEFF/, '');
  return JSON.parse(raw);
}

const isMain = process.argv[1] && path.resolve(process.argv[1]) === path.resolve(fileURLToPath(import.meta.url));
if (isMain) {
  const cli = parseCliArgs(process.argv.slice(2));
  const fileCfg = loadConfigFile(cli.configPath);
  const merged = { ...fileCfg, ...cli };
  if (!merged.token) {
    console.error('Error: missing Bearer token. Configure ~/.theta-pc-agents/config.json or pass --token.');
    process.exit(1);
  }
  const bridge = createBridgeServer(merged);
  bridge.start().then((actualPort) => {
    const bindHost = merged.host || (merged.viaPcBridge ? '127.0.0.1' : '0.0.0.0');
    const tsIp = detectTailscaleIp();
    console.log(`Theta PC Agents Bridge v${BRIDGE_VERSION} listening on ${bindHost}:${actualPort}`);
    if (merged.viaPcBridge) {
      const serial = merged.pcBridgeAdbSerial || DEFAULT_PCBRIDGE_SERIAL;
      console.log(`PC Bridge tunnel mode: watching ADB ${serial} -> adb reverse tcp:${actualPort} tcp:${actualPort}`);
      console.log(`Phone endpoint: http://127.0.0.1:${actualPort}`);
    } else if (tsIp) {
      console.log(`Tailscale endpoint: http://${tsIp}:${actualPort}`);
    }
    console.log(`Access control: loopback + Tailscale CGNAT${merged.allowLan ? ' + LAN' : ''}, Bearer auth enabled`);
  }).catch((err) => {
    console.error(`Failed to start bridge: ${err.message}`);
    process.exit(1);
  });

  const shutdown = () => {
    bridge.stop().finally(() => process.exit(0));
  };
  process.on('SIGINT', shutdown);
  process.on('SIGTERM', shutdown);
}
