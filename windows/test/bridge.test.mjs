import test from 'node:test';
import { fileURLToPath } from 'node:url';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { WebSocket } from 'ws';
import {
  createBridgeServer,
  isIpAllowed,
  verifyBearerToken,
  readRolloutSlice,
  PcBridgeReverseWatcher,
  loadConfigFile,
} from '../theta-win-bridge.mjs';

const TEST_TOKEN = 'a'.repeat(64);

function makeTempDir(prefix) {
  return fs.mkdtempSync(path.join(os.tmpdir(), prefix));
}

function writeFakeRpcWorker(dir) {
  const script = path.join(dir, 'fake-worker.mjs');
  fs.writeFileSync(script, `
import readline from 'node:readline';
const rl = readline.createInterface({ input: process.stdin });
rl.on('line', (line) => {
  const msg = JSON.parse(line);
  if (msg.method === 'initialize') {
    console.log(JSON.stringify({ jsonrpc: '2.0', id: msg.id, result: { ok: true, worker: 'fake' } }));
    console.log(JSON.stringify({ jsonrpc: '2.0', method: 'worker/ready', params: { step: 1 } }));
  } else if (msg.method === 'askApproval') {
    console.log(JSON.stringify({ jsonrpc: '2.0', id: msg.id, result: { started: true } }));
    console.log(JSON.stringify({
      jsonrpc: '2.0',
      id: 'srv-approval-1',
      method: 'item/commandExecution/requestApproval',
      params: { threadId: 't1', turnId: 'u1', itemId: 'i1', startedAtMs: 1234, command: 'echo hi' },
    }));
  } else if (msg.method === 'emitNote') {
    console.log(JSON.stringify({ jsonrpc: '2.0', id: msg.id, result: { emitted: true } }));
    console.log(JSON.stringify({ jsonrpc: '2.0', method: 'note/event', params: { text: msg.params.text } }));
  } else if (!msg.method && msg.id === 'srv-approval-1') {
    console.log(JSON.stringify({ jsonrpc: '2.0', method: 'approval/resolved', params: msg.result }));
  }
});
`);
  return script;
}

function openWs(url, token) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(url, { headers: { Authorization: `Bearer ${token}` } });
    const inbox = [];
    const waiters = [];
    ws.on('message', (data) => {
      const parsed = JSON.parse(data.toString('utf8'));
      const idx = waiters.findIndex((w) => w.pred(parsed));
      if (idx >= 0) {
        const w = waiters.splice(idx, 1)[0];
        clearTimeout(w.timer);
        w.resolve(parsed);
      } else {
        inbox.push(parsed);
      }
    });
    const waitFor = (pred, timeoutMs = 8000) => {
      const hit = inbox.findIndex(pred);
      if (hit >= 0) return Promise.resolve(inbox.splice(hit, 1)[0]);
      return new Promise((res, rej) => {
        const timer = setTimeout(() => {
          const i = waiters.findIndex((x) => x.resolve === res);
          if (i >= 0) waiters.splice(i, 1);
          rej(new Error('Timed out waiting for WS message'));
        }, timeoutMs);
        waiters.push({ pred, resolve: res, timer });
      });
    };
    ws.once('open', () => resolve({ ws, waitFor, inbox }));
    ws.once('error', reject);
  });
}

test('IP allowlist permits loopback and Tailscale CGNAT, rejects public IPs', () => {
  assert.equal(isIpAllowed('127.0.0.1'), true);
  assert.equal(isIpAllowed('::1'), true);
  assert.equal(isIpAllowed('::ffff:127.0.0.1'), true);
  assert.equal(isIpAllowed('100.64.0.1'), true);
  assert.equal(isIpAllowed('::ffff:100.127.255.254'), true);
  assert.equal(isIpAllowed('fd7a:115c:a1e0::1234'), true);
  assert.equal(isIpAllowed('192.168.1.20', { allowLan: false }), false);
  assert.equal(isIpAllowed('192.168.1.20', { allowLan: true }), true);
  assert.equal(isIpAllowed('8.8.8.8', { allowLan: true }), false);
});

test('Bearer token validation uses exact match', () => {
  assert.equal(verifyBearerToken(`Bearer ${TEST_TOKEN}`, TEST_TOKEN), true);
  assert.equal(verifyBearerToken(`Bearer ${TEST_TOKEN.slice(1)}x`, TEST_TOKEN), false);
  assert.equal(verifyBearerToken('Basic abc', TEST_TOKEN), false);
  assert.equal(verifyBearerToken('', TEST_TOKEN), false);
});

test('HTTP endpoints enforce auth, list dirs with git info, and protect rollout lookup', async () => {
  const dir = makeTempDir('theta-bridge-http-');
  const codexHome = path.join(dir, 'codex-home');
  const sessionsDir = path.join(codexHome, 'sessions', '2026', '12', '30');
  fs.mkdirSync(sessionsDir, { recursive: true });
  const threadId = 'thread-12345678-abcd';
  fs.writeFileSync(
    path.join(sessionsDir, `rollout-2026-${threadId}.jsonl`),
    '{"type":"msg","text":"one"}\n{"type":"msg","text":"two"}\n',
  );

  // Initialize a tiny git repo for /api/dirs git status check
  const repoDir = path.join(dir, 'repo');
  fs.mkdirSync(repoDir);
  execFileSync('git', ['init', '-b', 'main'], { cwd: repoDir });
  fs.writeFileSync(path.join(repoDir, 'hello.txt'), 'world');

  const bridge = createBridgeServer({
    host: '127.0.0.1',
    port: 0,
    token: TEST_TOKEN,
    codexHome,
    codexBin: process.execPath,
    acpProfiles: [{ id: 'agy', name: 'Antigravity', command: process.execPath, args: ['-e', ''] }],
    defaultRoots: [repoDir],
    logger: () => {},
  });

  const port = await bridge.start();
  try {
    const base = `http://127.0.0.1:${port}`;
    const unauth = await fetch(`${base}/api/info`);
    assert.equal(unauth.status, 401);

    const infoRes = await fetch(`${base}/api/info`, { headers: { Authorization: `Bearer ${TEST_TOKEN}` } });
    assert.equal(infoRes.status, 200);
    const info = await infoRes.json();
    assert.equal(info.codex.available, true);
    assert.equal(info.acpProfiles[0].id, 'agy');
    assert.deepEqual(info.defaultRoots, [repoDir]);
    assert.equal(info.pcBridge.enabled, false);

    const dirRes = await fetch(`${base}/api/dirs?path=${encodeURIComponent(repoDir)}`, {
      headers: { Authorization: `Bearer ${TEST_TOKEN}` },
    });
    assert.equal(dirRes.status, 200);
    const dirJson = await dirRes.json();
    assert.equal(dirJson.git.isRepo, true);
    assert.equal(dirJson.git.branch, 'main');
    assert.equal(dirJson.git.changedCount, 1);
    assert.ok(dirJson.entries.some((e) => e.name === 'hello.txt' && !e.isDir));

    const badRollout = await fetch(`${base}/api/codex/rollout/${encodeURIComponent('../secret')}`, {
      headers: { Authorization: `Bearer ${TEST_TOKEN}` },
    });
    assert.equal(badRollout.status, 400);

    const goodRollout = await fetch(`${base}/api/codex/rollout/${threadId}?afterLine=1`, {
      headers: { Authorization: `Bearer ${TEST_TOKEN}` },
    });
    assert.equal(goodRollout.status, 200);
    const rolloutJson = await goodRollout.json();
    assert.equal(rolloutJson.found, true);
    assert.equal(rolloutJson.totalLines, 2);
    assert.equal(rolloutJson.lines.length, 1);
    assert.ok(rolloutJson.lines[0].includes('"two"'));

    assert.equal(readRolloutSlice(codexHome, '../../etc/passwd').invalid, true);
  } finally {
    await bridge.stop();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('WebSocket hub multiplexes requests, replays pending approvals, and replays notifications', async () => {
  const dir = makeTempDir('theta-bridge-ws-');
  const fakeWorker = writeFakeRpcWorker(dir);
  const bridge = createBridgeServer({
    host: '127.0.0.1',
    port: 0,
    token: TEST_TOKEN,
    codexBin: process.execPath,
    codexArgs: [fakeWorker],
    acpProfiles: [{ id: 'agy', name: 'FakeACP', command: process.execPath, args: [fakeWorker] }],
    logger: () => {},
  });
  const port = await bridge.start();
  try {
    // Reject unauthorized WS upgrade
    await assert.rejects(() => openWs(`ws://127.0.0.1:${port}/ws/codex`, 'bad-token'));

    // Client 1 initializes and triggers a pending approval + notification
    const c1 = await openWs(`ws://127.0.0.1:${port}/ws/codex`, TEST_TOKEN);
    c1.ws.send(JSON.stringify({ jsonrpc: '2.0', id: 42, method: 'initialize', params: {} }));
    const initResp = await c1.waitFor((m) => m.id === 42 && m.result);
    assert.equal(initResp.result.worker, 'fake');
    const readyNote = await c1.waitFor((m) => m.method === 'worker/ready');
    assert.equal(readyNote.params.step, 1);

    c1.ws.send(JSON.stringify({ jsonrpc: '2.0', id: 43, method: 'askApproval', params: {} }));
    const approvalReq = await c1.waitFor((m) => m.method === 'item/commandExecution/requestApproval');
    assert.equal(approvalReq.id, 'srv-approval-1');

    // Client 2 reconnects with replay=all and receives buffered notification AND pending approval
    const c2 = await openWs(`ws://127.0.0.1:${port}/ws/codex?replay=all`, TEST_TOKEN);
    const replayedNote = await c2.waitFor((m) => m.method === 'worker/ready');
    assert.equal(replayedNote.params.step, 1);
    const replayedApproval = await c2.waitFor((m) => m.method === 'item/commandExecution/requestApproval');
    assert.equal(replayedApproval.id, 'srv-approval-1');

    // Client 2 responds to the pending approval; worker broadcasts approval/resolved to both
    c2.ws.send(JSON.stringify({ jsonrpc: '2.0', id: 'srv-approval-1', result: { decision: 'accept' } }));
    const resolvedOnC1 = await c1.waitFor((m) => m.method === 'approval/resolved');
    assert.equal(resolvedOnC1.params.decision, 'accept');

    // Same request ID (1) from Client 2 does not collide with Client 1
    c2.ws.send(JSON.stringify({ jsonrpc: '2.0', id: 42, method: 'emitNote', params: { text: 'hello' } }));
    const emitResp = await c2.waitFor((m) => m.id === 42 && m.result);
    assert.equal(emitResp.result.emitted, true);
    const noteOnC1 = await c1.waitFor((m) => m.method === 'note/event');
    assert.equal(noteOnC1.params.text, 'hello');

    c1.ws.close();
    c2.ws.close();
  } finally {
    await bridge.stop();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('PcBridgeReverseWatcher establishes, restores after reconnect, and removes adb reverse', async () => {
  const calls = [];
  let deviceOnline = false;
  let reverseMapped = false;
  const fakeExec = async (_bin, args) => {
    calls.push(args.join(' '));
    const cmd = args.slice(2).join(' ');
    if (cmd === 'get-state') {
      return deviceOnline ? { ok: true, stdout: 'device', stderr: '' } : { ok: false, stdout: '', stderr: 'device not found' };
    }
    if (cmd === 'reverse --list') {
      return { ok: true, stdout: reverseMapped ? 'host-1 tcp:4590 tcp:4590' : '', stderr: '' };
    }
    if (cmd === 'reverse tcp:4590 tcp:4590') {
      reverseMapped = true;
      return { ok: true, stdout: '4590', stderr: '' };
    }
    if (cmd === 'reverse --remove tcp:4590') {
      reverseMapped = false;
      return { ok: true, stdout: '', stderr: '' };
    }
    return { ok: false, stdout: '', stderr: 'unexpected' };
  };

  const watcher = new PcBridgeReverseWatcher({
    port: 4590,
    serial: '127.0.0.1:18583',
    adbBin: 'adb',
    execFn: fakeExec,
    logger: () => {},
  });

  const s1 = await watcher.tick();
  assert.equal(s1.reverseActive, false);
  assert.match(s1.lastError, /not found/i);

  deviceOnline = true;
  const s2 = await watcher.tick();
  assert.equal(s2.reverseActive, true);
  assert.equal(s2.lastError, '');

  // Simulate PC Bridge reconnect clearing adb reverse mapping
  reverseMapped = false;
  const s3 = await watcher.tick();
  assert.equal(s3.reverseActive, true);
  assert.equal(calls.filter((c) => c.endsWith('reverse tcp:4590 tcp:4590')).length, 2);

  await watcher.stop();
  assert.equal(reverseMapped, false);
  assert.ok(calls.some((c) => c.endsWith('reverse --remove tcp:4590')));
});

test('loadConfigFile parses UTF-8 BOM-prefixed JSON written by PowerShell 5.1', () => {
  const dir = makeTempDir('theta-bridge-bom-');
  const cfgPath = path.join(dir, 'config.json');
  try {
    fs.writeFileSync(cfgPath, '\uFEFF{"host":"127.0.0.1","port":4590,"viaPcBridge":true}\r\n', 'utf8');
    const cfg = loadConfigFile(cfgPath);
    assert.equal(cfg.host, '127.0.0.1');
    assert.equal(cfg.port, 4590);
    assert.equal(cfg.viaPcBridge, true);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('StdioJsonRpcHub caches initialize handshake and deduplicates initialized across reconnects', async () => {
  const dir = makeTempDir('theta-bridge-init-cache-');
  const strictWorker = path.join(dir, 'strict-worker.mjs');
  fs.writeFileSync(strictWorker, `
import readline from 'node:readline';
const rl = readline.createInterface({ input: process.stdin });
let initCount = 0;
let initializedNotifCount = 0;
rl.on('line', (line) => {
  const msg = JSON.parse(line);
  if (msg.method === 'initialize') {
    initCount += 1;
    if (initCount > 1) {
      console.log(JSON.stringify({ jsonrpc: '2.0', id: msg.id, error: { code: -32600, message: 'Already initialized' } }));
    } else {
      setTimeout(() => {
        console.log(JSON.stringify({ jsonrpc: '2.0', id: msg.id, result: { ok: true, initCount } }));
      }, 40);
    }
  } else if (msg.method === 'initialized') {
    initializedNotifCount += 1;
  } else if (msg.method === 'stats') {
    console.log(JSON.stringify({ jsonrpc: '2.0', id: msg.id, result: { initCount, initializedNotifCount } }));
  }
});
`);
  const bridge = createBridgeServer({
    host: '127.0.0.1',
    port: 0,
    token: TEST_TOKEN,
    codexBin: process.execPath,
    codexArgs: [strictWorker],
    acpProfiles: [],
    logger: () => {},
  });
  const port = await bridge.start();
  try {
    // Concurrent initialize from two clients must coalesce into one worker call
    const c1 = await openWs(`ws://127.0.0.1:${port}/ws/codex`, TEST_TOKEN);
    const c2 = await openWs(`ws://127.0.0.1:${port}/ws/codex`, TEST_TOKEN);
    c1.ws.send(JSON.stringify({ jsonrpc: '2.0', id: 10, method: 'initialize', params: {} }));
    c2.ws.send(JSON.stringify({ jsonrpc: '2.0', id: 20, method: 'initialize', params: {} }));
    const [r1, r2] = await Promise.all([
      c1.waitFor((m) => m.id === 10),
      c2.waitFor((m) => m.id === 20),
    ]);
    assert.equal(r1.error, undefined);
    assert.equal(r2.error, undefined);
    assert.equal(r1.result.initCount, 1);
    assert.equal(r2.result.initCount, 1);

    c1.ws.send(JSON.stringify({ jsonrpc: '2.0', method: 'initialized' }));
    c2.ws.send(JSON.stringify({ jsonrpc: '2.0', method: 'initialized' }));
    c1.ws.close();
    c2.ws.close();

    // Reconnecting client gets cached initialize response without hitting Already initialized
    const c3 = await openWs(`ws://127.0.0.1:${port}/ws/codex`, TEST_TOKEN);
    c3.ws.send(JSON.stringify({ jsonrpc: '2.0', id: 30, method: 'initialize', params: {} }));
    const r3 = await c3.waitFor((m) => m.id === 30);
    assert.equal(r3.error, undefined);
    assert.equal(r3.result.initCount, 1);
    c3.ws.send(JSON.stringify({ jsonrpc: '2.0', method: 'initialized' }));

    c3.ws.send(JSON.stringify({ jsonrpc: '2.0', id: 31, method: 'stats', params: {} }));
    const stats = await c3.waitFor((m) => m.id === 31);
    assert.equal(stats.result.initCount, 1);
    assert.equal(stats.result.initializedNotifCount, 1);
    c3.ws.close();
  } finally {
    await bridge.stop();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('Live smoke test: bridge connects to real codex app-server and agy acp when installed', async (t) => {
  const bridge = createBridgeServer({
    host: '127.0.0.1',
    port: 0,
    token: TEST_TOKEN,
    logger: () => {},
  });
  const port = await bridge.start();
  try {
    const infoRes = await fetch(`http://127.0.0.1:${port}/api/info`, {
      headers: { Authorization: `Bearer ${TEST_TOKEN}` },
    });
    const info = await infoRes.json();

    if (info.codex.available) {
      const c = await openWs(`ws://127.0.0.1:${port}/ws/codex`, TEST_TOKEN);
      c.ws.send(JSON.stringify({
        jsonrpc: '2.0',
        id: 1,
        method: 'initialize',
        params: {
          clientInfo: { name: 'theta-pc-agents-test', title: 'Theta Test', version: '0.1.0' },
          capabilities: { experimentalApi: true },
        },
      }));
      const initResp = await c.waitFor((m) => m.id === 1, 15000);
      assert.ok(initResp.result && !initResp.error, `Codex init failed: ${JSON.stringify(initResp)}`);
      c.ws.send(JSON.stringify({ jsonrpc: '2.0', method: 'initialized' }));
      c.ws.send(JSON.stringify({ jsonrpc: '2.0', id: 2, method: 'thread/list', params: { limit: 5 } }));
      const listResp = await c.waitFor((m) => m.id === 2, 15000);
      assert.ok(Array.isArray(listResp.result?.data), `Codex thread/list failed: ${JSON.stringify(listResp)}`);
      c.ws.close();
    } else {
      t.diagnostic('codex CLI not found; skipping live codex smoke test');
    }

    const agyProfile = info.acpProfiles.find((p) => p.id === 'agy');
    if (agyProfile?.available) {
      const a = await openWs(`ws://127.0.0.1:${port}/ws/acp/agy`, TEST_TOKEN);
      a.ws.send(JSON.stringify({
        jsonrpc: '2.0',
        id: 1,
        method: 'initialize',
        params: {
          protocolVersion: 1,
          clientCapabilities: {},
          clientInfo: { name: 'theta-pc-agents-test', version: '0.1.0' },
        },
      }));
      const initResp = await a.waitFor((m) => m.id === 1, 15000);
      assert.equal(initResp.result?.protocolVersion, 1, `ACP init failed: ${JSON.stringify(initResp)}`);
      a.ws.send(JSON.stringify({ jsonrpc: '2.0', id: 2, method: 'session/list', params: {} }));
      const listResp = await a.waitFor((m) => m.id === 2, 15000);
      assert.ok(Array.isArray(listResp.result?.sessions), `ACP session/list failed: ${JSON.stringify(listResp)}`);
      a.ws.close();
    } else {
      t.diagnostic('agy CLI not found; skipping live agy smoke test');
    }
  } finally {
    await bridge.stop();
  }
});

test('pairing QR uses a local renderer and never echoes its input on errors', () => {
  const renderer = new URL('../pair-qr.mjs', import.meta.url);
  const input = 'theta-pc://pair?v=1&data=' + Buffer.from('{"token":"mock-only"}').toString('base64url');
  const render = value => execFileSync(process.execPath, [fileURLToPath(renderer)], {
    input: value, encoding: 'utf8', stdio: 'pipe',
  });
  const rows = render(input).trimEnd().split('\n');
  assert.ok(rows.length >= 16);
  assert.ok(rows.every(row => /^[ █▀▄]+$/.test(row) && row.length === rows[0].length));
  assert.throws(() => render('invalid-private-input'), err =>
    err.status === 1 && !String(err.stderr).includes('invalid-private-input') && !err.stdout);
});
