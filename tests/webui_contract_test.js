#!/usr/bin/env node
'use strict';
// Offline check of the WebUI <-> root backend contract.
//
// It loads the real module/webroot/app.js inside a stub DOM, so the exact validators that run
// on the phone are exercised here. The regression this guards: a status snapshot written by
// the previously installed build made every page read "模块响应字段不符合接口契约".

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const root = path.join(__dirname, '..');
const source = fs.readFileSync(path.join(root, 'module', 'webroot', 'app.js'), 'utf8');
let checks = 0;

function assert(condition, message) {
  checks++;
  if (!condition) throw new Error(message);
}
function same(actual, expected, message) {
  assert(JSON.stringify(actual) === JSON.stringify(expected), `${message}: ${JSON.stringify(actual)}`);
}
function expectSchema(run, message) {
  checks++;
  let rejected = false;
  try { run(); } catch (error) { rejected = error && error.code === 'schema'; }
  if (!rejected) throw new Error(`expected a schema rejection: ${message}`);
}
function expectAccepted(run, message) {
  checks++;
  try { run(); } catch (error) { throw new Error(`${message}: rejected with ${error && (error.code || error.message)}`); }
}

function element() {
  const node = {
    textContent: '', className: '', innerHTML: '', hidden: false, disabled: false, value: '2026-12',
    classList: { add() {}, remove() {}, toggle() {}, contains() { return false; } },
    style: {}, dataset: {}, children: [], parentNode: null,
    append(...items) { this.children.push(...items); },
    replaceChildren(...items) { this.children = items; },
    addEventListener() {}, removeEventListener() {},
    close() {}, showModal() {}, focus() {}, remove() {}, click() {},
    setAttribute() {}, getAttribute() { return null; }, querySelectorAll() { return []; }
  };
  return node;
}

const elements = new Map();
const documentStub = {
  hidden: false,
  body: element(),
  documentElement: element(),
  getElementById(id) {
    if (!elements.has(id)) elements.set(id, element());
    return elements.get(id);
  },
  querySelectorAll() { return []; },
  createElement() { return element(); },
  createTextNode(text) { return { textContent: text }; },
  addEventListener() {},
  removeEventListener() {}
};

// Timers never fire: the page's 4s poll would keep the process alive, and every command is
// answered through the bridge stub below instead.
const timers = [];
const sandbox = {
  document: documentStub,
  navigator: { clipboard: { writeText: () => Promise.resolve() } },
  URL: { createObjectURL: () => 'blob:stub', revokeObjectURL() {} },
  Blob: class Blob { constructor(parts, options) { this.parts = parts; this.type = options && options.type; } },
  setTimeout: (fn, ms) => { timers.push({ fn, ms }); return timers.length; },
  clearTimeout() {},
  console,
  addEventListener() {}, removeEventListener() {},
  matchMedia: () => ({ matches: false, addEventListener() {}, removeEventListener() {} })
};
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(source, sandbox, { filename: 'app.js' });

const api = sandbox.__localledgerContract;
assert(api && typeof api.validateStatus === 'function', 'app.js must expose its contract validators');
const packageVersion = (fs.readFileSync(path.join(root, 'module', 'module.prop'), 'utf8').match(/^version=(.+)$/m) || [])[1];
const rootVersion = (fs.readFileSync(path.join(root, 'src', 'org', 'localledger', 'module', 'RootMain.java'), 'utf8').match(/VERSION\s*=\s*"([^"]+)"/) || [])[1];
assert(packageVersion && rootVersion && api.version === packageVersion && api.version === rootVersion,
  'package, WebUI and backend versions must all match');
const layout = fs.readFileSync(path.join(root, 'src', 'org', 'localledger', 'module', 'CapsuleLayout.java'), 'utf8');
assert(layout.includes('DISPLAY_MILLIS = 3500L')
  && layout.includes('return new int[]{0, 0, screenWidth, screenHeight}'),
  'static capsule layer covers the full display and rests 3.5s');
const theme = fs.readFileSync(path.join(root, 'module', 'webroot', 'style.css'), 'utf8');
assert(theme.includes('--bg:#fff') && theme.includes('color-scheme:only light'), 'WebUI remains white in dark-mode devices');
const html = fs.readFileSync(path.join(root, 'module', 'webroot', 'index.html'), 'utf8');
assert(html.includes('id="month-dialog"') && html.includes('id="year-wheel"') && html.includes('id="month-wheel"'),
  'custom month dialog exposes separate year and month wheels');
assert(html.includes('id="month-open"') && html.includes('id="month-clear"') && html.includes('id="month-set"'),
  'month picker exposes open, clear and set actions');
assert(theme.includes('backdrop-filter:blur(6px)') && theme.includes('-webkit-backdrop-filter:blur(6px)'),
  'month dialog blurs the screen behind its translucent backdrop');
assert(html.includes('class="month-sub"') && html.includes('class="month-unit"'),
  'month picker keeps the compact subtitle and unit labels');
assert(source.includes('function openMonthPicker()') && source.includes("commitMonth('')"),
  'month picker supports opening and clearing selection');

// The duplicate definition that shipped in rc5 silently shadowed the first one.
const definitions = source.match(/function validateStatus\s*\(/g) || [];
same(definitions.length, 1, 'app.js must define validateStatus exactly once');

// The stage token alone ("BLOCKED_CHAT") told the user nothing about what to do next.
assert(typeof api.stageText === 'function', 'stageText must be exposed');
assert(api.stageText('BLOCKED_CHAT').indexOf('聊天页') >= 0, 'a blocked chat is explained');
assert(api.stageText('ENTRY_SAVED').indexOf('已自动记账') >= 0, 'a saved entry is explained');
same(api.stageText('SOMETHING_NEW'), 'SOMETHING_NEW', 'an unknown stage passes through unchanged');
same(api.stageText(null), '—', 'a missing stage stays unknown');

// ---------- version alignment across the three files that carry it ----------
const version = api.version;
const moduleProp = fs.readFileSync(path.join(root, 'module', 'module.prop'), 'utf8');
const propVersion = (moduleProp.match(/^version=(.+)$/m) || [])[1];
assert(propVersion && propVersion.trim().endsWith(version), `module.prop version must carry ${version}, got ${propVersion}`);
const rootMain = fs.readFileSync(path.join(root, 'src', 'org', 'localledger', 'module', 'RootMain.java'), 'utf8');
const javaVersion = (rootMain.match(/VERSION\s*=\s*"([^"]+)"/) || [])[1];
same(javaVersion, version, 'RootMain.VERSION must match app.js VERSION');

// ---------- happy path: what the current backend actually writes ----------
const status = {
  ok: true, enabled: true, running: true,
  state: {
    version, state: 'RUN', error: 'NONE', phase: 'COLLECT', sdk: 36,
    flags: 3, started: 1796000000000, backend: 'sqlite', backendNote: 'NONE',
    updated: 1796000000000, inserted: 2, writeErrors: 0,
    scanStage: 'COLLECT', scanMs: 42, rootNulls: 0,
    wechat: { events: 2, scans: 40, eventAt: 1796000000000, scanAt: 1796000000000, stage: 'ENTRY_SAVED', nodes: 12 },
    alipay: { events: 0, scans: 0, eventAt: 0, scanAt: 0, stage: 'IDLE', nodes: 0 }
  },
  bootstrap: {
    version, sdk: 36, uid: 0, state: 'PASSED', step: 'COMPLETE',
    exception: 'NONE', causes: [], powerService: true, keyguardService: true, updated: 1796000000000
  },
  commandDiagnostic: null
};
expectAccepted(() => api.validateStatus(JSON.parse(JSON.stringify(status))), 'current rc status snapshot');

// ---------- the rc5 regression: a snapshot from the build installed a minute earlier ----------
const carried = JSON.parse(JSON.stringify(status));
carried.bootstrap.version = '1.0.0-rc4';
carried.commandDiagnostic = { version: '1.0.0-rc4', command: 'ledger', step: 'LEDGER', exception: 'NULL_POINTER', causes: ['JAVA_NULL_POINTER'], frames: [], updated: 1796000000000 };
expectAccepted(() => api.validateStatus(carried), 'snapshot written by the previous build');

// Version strings are still shape-checked: they must stay printable metadata.
const forged = JSON.parse(JSON.stringify(status));
forged.bootstrap.version = '<img src=x onerror=alert(1)>';
expectSchema(() => api.validateStatus(forged), 'non-version metadata must not pass as a version');
forge:
for (const bad of ['', '1.0', '1.0.0.0', 'x'.repeat(40), 105, null]) {
  const probe = JSON.parse(JSON.stringify(status));
  probe.commandDiagnostic = { version: bad, command: 'ledger', step: 'LEDGER', exception: 'NONE', causes: [], updated: 1 };
  expectSchema(() => api.validateStatus(probe), `illegal version ${JSON.stringify(bad)}`);
}

// ---------- status shape ----------
const broken = [
  ['state as a bare string', s => { s.state = 'RUN'; }],
  ['missing sdk', s => { delete s.state.sdk; }],
  ['sdk zero', s => { s.state.sdk = 0; }],
  ['non-boolean enabled', s => { s.enabled = 'true'; }],
  ['state code with a space', s => { s.state.wechat.stage = 'NOT A TOKEN'; }],
  ['state code lowercase', s => { s.state.error = 'none'; }],
  ['negative counter', s => { s.state.wechat.events = -1; }],
  ['fractional counter', s => { s.state.alipay.scans = 1.5; }],
  ['fractional scan time', s => { s.state.scanMs = 1.5; }],
  ['negative root nulls', s => { s.state.rootNulls = -1; }],
  ['channel as array', s => { s.state.wechat = []; }],
  ['more than eight causes', s => { s.state.causes = new Array(9).fill('A'); }],
  ['bootstrap without uid', s => { delete s.bootstrap.uid; }],
  ['bootstrap unknown state', s => { s.bootstrap.state = 'MAYBE'; }],
  ['command outside the allow-list', s => { s.commandDiagnostic = { version, command: 'shell', step: 'RUN', exception: 'NONE', causes: [], updated: 1 }; }],
  ['command missing timestamp', s => { s.commandDiagnostic = { version, command: 'ledger', step: 'RUN', exception: 'NONE', causes: [] }; }]
];
for (const [label, mutate] of broken) {
  const probe = JSON.parse(JSON.stringify(status));
  mutate(probe);
  expectSchema(() => api.validateStatus(probe), label);
}

// A backend that has not written status.json yet reports null, and that is not an error.
const virgin = { ok: true, enabled: false, running: false, state: null, bootstrap: null, commandDiagnostic: null };
expectAccepted(() => api.validateStatus(virgin), 'fresh install without any snapshot');

// Rejections name the field, so a screenshot of the notice is already a bug report.
try {
  const probe = JSON.parse(JSON.stringify(status));
  delete probe.state.sdk;
  api.validateStatus(probe);
  throw new Error('expected state.sdk rejection');
} catch (error) {
  if (error.message === 'expected state.sdk rejection') throw error;
  same(error.field, 'state.sdk', 'schema errors must carry the offending field');
}
try {
  const probe = JSON.parse(JSON.stringify(status));
  probe.bootstrap.version = 'not a version';
  api.validateStatus(probe);
  throw new Error('expected bootstrap.version rejection');
} catch (error) {
  if (error.message === 'expected bootstrap.version rejection') throw error;
  same(error.field, 'bootstrap.version', 'diagnostic schema errors must name the field');
}

// ---------- ledger shape ----------
const ledger = {
  ok: true, truncated: false,
  entries: [
    { id: 1, created: 1796000000000, cents: 439, status: 'confirmed', merchant: '瑞幸咖啡', channel: 'alipay', kind: 'payment', source: 'screen' },
    { id: 2, created: 1796000000100, cents: 3120, status: 'pending', merchant: '燃气费', channel: 'wechat', kind: 'transfer', source: 'notification' }
  ]
};
const accepted = api.validateLedger(JSON.parse(JSON.stringify(ledger)));
same(accepted.entries.map(entry => entry.id), [2, 1], 'entries are sorted newest first');

const badLedger = [
  ['missing entries', d => { delete d.entries; }],
  ['id zero', d => { d.entries[0].id = 0; }],
  ['duplicate id', d => { d.entries[1].id = 1; }],
  ['negative cents', d => { d.entries[0].cents = -1; }],
  ['unknown status', d => { d.entries[0].status = 'done'; }],
  ['missing merchant', d => { delete d.entries[0].merchant; }],
  ['truncated not boolean', d => { d.truncated = 'no'; }],
  ['more than a thousand rows', d => { d.entries = new Array(1001).fill(ledger.entries[0]); }]
];
for (const [label, mutate] of badLedger) {
  const probe = JSON.parse(JSON.stringify(ledger));
  mutate(probe);
  expectSchema(() => api.validateLedger(probe), label);
}

// ---------- live page: an unusable snapshot must never lock the user out ----------
(async () => {
  const payloads = {};
  sandbox.ksu = {
    exec(command, options, callback) {
      const name = (/control\.sh (\w+)/.exec(command) || [])[1] || 'status';
      const payload = payloads[name] === undefined ? { ok: true, truncated: false, entries: [] } : payloads[name];
      Promise.resolve().then(() => {
        const cb = sandbox[callback];
        if (typeof cb === 'function') cb(0, typeof payload === 'string' ? payload : JSON.stringify(payload));
      });
    }
  };

  // (a) Snapshot fails a field check: the bridge is alive, so restart must stay possible.
  payloads.status = {
    ok: true, enabled: true, running: false,
    state: { version, state: 'IDLE', error: 'NONE', phase: 'PRECHECK' },
    bootstrap: null, commandDiagnostic: null
  };
  await api.refresh(true);
  assert(api.state.connected === true, 'bridge answer must count as connected');
  assert(api.element('start').disabled === false, '启用并启动 must stay tappable when the snapshot is unusable');
  assert(api.element('stop').disabled === false, '停用并停止 must stay tappable when the snapshot is unusable');
  same(api.element('connection-text').textContent, '已连接 · 状态快照不可用', 'connection label for an unusable snapshot');
  same(api.element('run-state').textContent, '状态未知', 'run state must read unknown, never fabricated');

  // (b) Snapshot carried over from the previous build: accepted, and it renders as data.
  payloads.status = {
    ok: true, enabled: true, running: true,
    state: {
      version: '1.0.0-rc4', state: 'RUN', error: 'NONE', phase: 'COLLECT', sdk: 36,
      wechat: { events: 1, scans: 8, stage: 'ENTRY_SAVED', nodes: 7 },
      alipay: { events: 0, scans: 0, stage: 'IDLE', nodes: 0 }
    },
    bootstrap: {
      version: '1.0.0-rc4', sdk: 36, uid: 0, state: 'PASSED', step: 'COMPLETE',
      exception: 'NONE', causes: [], powerService: true, keyguardService: true, updated: 1796000000000
    },
    commandDiagnostic: null
  };
  await api.refresh(true);
  same(api.element('enabled-state').textContent, '已启用', 'previous-build snapshot must render its enabled state');
  same(api.element('running-state').textContent, '运行中', 'previous-build snapshot must render its running state');
  assert(api.element('start').disabled === true, 'start stays disabled while the daemon is already running');

  // (c) Ledger backend down while status is healthy: status stays visible, writes stay blocked.
  payloads.status = {
    ok: true, enabled: true, running: true,
    state: { version, state: 'RUN', error: 'NONE', phase: 'COLLECT', sdk: 36 },
    bootstrap: null, commandDiagnostic: null
  };
  payloads.ledger = '<!doctype html>';
  await api.refresh(true);
  assert(api.state.ready === false, 'a broken ledger must not mark the ledger ready');
  assert(api.element('export-open').disabled === true, 'export must stay blocked without a ledger');
  same(api.element('enabled-state').textContent, '已启用', 'status stays rendered when only the ledger fails');

  // The self-drawn capsule state must be legible in the diagnosis panel.
  assert(typeof api.noticeText === 'function', 'noticeText must be exposed');
  assert(api.noticeText({ state: 'POSTED', live: 'SHOWN' }).includes('胶囊')
    && api.noticeText({ state: 'POSTED', live: 'SHOWN' }).includes('首帧'),
    'a submitted capsule is not reported as guaranteed visible');
  assert(api.noticeText({ state: 'READY', live: 'READY' }).includes('等待记账'),
    'ready capsule state is explained');
  assert(api.noticeText({ state: 'POSTED', live: 'FAILED', liveDetail: 'SecurityException' })
    .includes('SecurityException'), 'overlay failure carries the exception class');
  assert(api.noticeText({ state: 'POSTED', live: 'NO_WINDOW_MANAGER' }).includes('胶囊'),
    'missing window service still names the capsule');
  same(api.noticeText({ state: 'POSTED', live: 'ELIGIBLE' }).includes('自绘胶囊'), true,
    'a legacy fluid-cloud token renders as the self-drawn capsule');

  assert(api.noticeText({ state: 'CAPSULE_ONLY', live: 'SHOWN' }).includes('首帧'),
    'SHOWN confirms a frame instead of guaranteeing compositor visibility');
  assert(api.noticeText({ state: 'CAPSULE_ONLY', live: 'TIMEOUT', liveDetail: 'FIRST_FRAME' })
    .includes('FIRST_FRAME'), 'timeout retains its diagnostic stage');
  assert(api.noticeText({ state: 'CAPSULE_ONLY', live: 'FAILED', liveDetail: 'FONT_INIT IllegalStateException' })
    .includes('FONT_INIT'), 'font initialization failure stage remains visible');
  assert(!api.noticeText({ state: 'CAPSULE_ONLY', live: 'TIMEOUT', buzz: 'UNKNOWN' })
    .includes('已振动'), 'timeout never fabricates a vibration');

  assert(api.noticeText({ state: 'CAPSULE_ONLY', live: 'SHOWN', liveDetail: 'ROOT_SURFACE_BUFFER_COMMITTED' })
    .includes('ROOT_SURFACE_BUFFER_COMMITTED'), 'submitted result keeps the actual renderer route');
  assert(api.noticeText({ state: 'CAPSULE_ONLY', live: 'SKIPPED', liveDetail: 'SCREEN_SESSION_BLOCKED' })
    .includes('安全跳过'), 'screen gate skips are not portrayed as rendering failure');
  assert(source.includes('最近通知自检（本次页面）'), 'one-shot test result is separate from daemon READY');
  assert(source.includes('state.lastNotifyTest = report'), 'probe result retained after status polling');

  api.state.lastNotifyTest = { state: 'CAPSULE_ONLY', live: 'FAILED',
    liveDetail: 'ADD_VIEW IllegalStateException Unknown pid=26898 uid=2000' };
  api.renderDiagnostics({ state: { notify: { state: 'CAPSULE_ONLY', live: 'READY' } } });
  function textTree(node) {
    return [node.textContent, ...(node.children || []).map(textTree)].join(' ');
  }
  const diagnosticText = textTree(api.element('diagnostic-facts'));
  assert(diagnosticText.includes('Unknown pid=26898 uid=2000'),
    'daemon READY polling must not erase the actual manual probe failure');
  assert(diagnosticText.includes('最近通知自检（本次页面）'), 'probe has its own labeled row');
  assert(diagnosticText.includes('自动记账胶囊（常驻进程）'), 'daemon row names its separate origin');

  console.log(`WebUI contract tests: ${checks} checks passed`);
})().catch(error => {
  console.error(error);
  process.exit(1);
});
