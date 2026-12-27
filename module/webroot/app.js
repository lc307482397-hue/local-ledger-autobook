'use strict';

(() => {
  const VERSION = '1.0.0-rc61';
  const CONTROL = 'sh /data/adb/modules/localledger_autobook/control.sh ';
  const FIXED = Object.freeze({
    status: CONTROL + 'status', start: CONTROL + 'start', stop: CONTROL + 'stop',
    ledger: CONTROL + 'ledger', export: CONTROL + 'export', diagnostics: CONTROL + 'diagnostics',
    bootcheck: CONTROL + 'bootcheck', notifytest: CONTROL + 'notifytest'
  });
  const POLL_MS = 4000;
  const TIMEOUT_MS = 30000;
  const PAGE_SIZE = 50;
  const $ = id => document.getElementById(id);
  const state = {
    connected: false, busy: false, ready: false, entries: [], truncated: false,
    status: null, tab: 'ledger', poll: null, sequence: 0, ledgerLimit: PAGE_SIZE,
    pendingLimit: PAGE_SIZE, dialogAction: null, csv: null, objectUrl: null,
    downloadTimer: null, late: new Set(), disposed: false, ledgerState: 'unknown', lastNotifyTest: null
  };
  const currency = new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY' });
  const dateTime = new Intl.DateTimeFormat('zh-CN', {
    month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false
  });
  const fullTime = new Intl.DateTimeFormat('zh-CN', {
    year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false
  });
  class UIError extends Error {
    constructor(code, field) { super(code); this.code = code; if (field) this.field = field; }
  }
  const ownObject = value => value !== null && typeof value === 'object' && !Array.isArray(value);
  const positiveId = value => Number.isSafeInteger(value) && value > 0;
  const bridgeAvailable = () => Boolean(window.ksu && typeof window.ksu.exec === 'function');
  // rc57: true immersive status bar. KernelSU / SukiSU keep the WebView inside the safe area by
  // default, so the page can never paint under the status bar and its colour is decided by the
  // manager theme. ksu.enableEdgeToEdge(true) lets the WebView fill the whole window and the
  // manager then injects --safe-area-inset-* on <html>; html.edge switches the stylesheet to
  // those values so the header sits below the status bar while the glass shows through it.
  const enterEdgeToEdge = () => {
    try {
      if (window.ksu && typeof window.ksu.enableEdgeToEdge === 'function') {
        window.ksu.enableEdgeToEdge(true);
        document.documentElement.classList.add('edge');
      }
    } catch (error) { /* older managers keep the default safe-area layout */ }
  };
  const money = cents => currency.format(cents / 100);
  const monthKey = date => `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}`;
  const notice = (text, tone = '') => {
    const el = $('notice');
    // rc47: no routine "connected / auto-refresh" banner. Empty text hides the strip so the
    // three panels fit one screen; errors and warnings still show via a non-empty tone/text.
    el.hidden = !text;
    el.textContent = text;
    el.className = `notice${tone ? ' ' + tone : ''}`;
  };
  const errorText = error => {
    const code = error && error.code;
    // Naming the offending field turns a dead end into a one-line bug report; the field is
    // only shown when it is a short identifier produced by our own validators.
    if (code === 'schema' && error.field && /^[A-Za-z][A-Za-z0-9_.]{0,31}$/.test(error.field)) {
      return `模块响应字段不符合接口契约（${error.field}）。为避免误报，未使用这次数据。`;
    }
    return {
      preview: '预览模式，未连接模块。请在 SukiSU / KernelSU 管理器中打开；不会生成模拟账目。',
      bridge: '管理器桥接不可用或拒绝调用。请从管理器重新打开模块 WebUI。',
      timeout: '模块响应超时，执行结果未知。不要重复提交确认或删除；请先刷新核对账本与运行状态。',
      exit: '模块命令返回失败。未显示原始输出以保护账目隐私；请检查模块安装及管理器授权后刷新。',
      json: '模块响应不是约定的一行 JSON。已停止显示账目，请检查控制后端版本。',
      schema: '模块响应字段不符合接口契约。为避免误报，未使用这次数据。',
      action: '操作参数无效，未向模块发送命令。',
      pending: '此前命令尚未返回，结果未知。为防止并发重复操作，已暂停新命令；稍后刷新，或关闭页面后重新打开。'
    }[code] || '操作未能完成。请重新连接后核对，不要把界面操作视为实际支付成功。';
  };

  // Native KernelSU/SukiSU API: exec(command, JSON options, global callback name).
  // No Promise is returned by the native bridge. It invokes (errno, stdout, stderr).
  function execCommand(action, id) {
    let command;
    if (Object.prototype.hasOwnProperty.call(FIXED, action) && id === undefined) {
      command = FIXED[action];
    } else if ((action === 'confirm' || action === 'delete') && positiveId(id)) {
      command = action === 'confirm' ? CONTROL + 'confirm ' + String(id) : CONTROL + 'delete ' + String(id);
    } else {
      return Promise.reject(new UIError('action'));
    }
    if (!bridgeAvailable()) return Promise.reject(new UIError('preview'));
    if (state.late.size) return Promise.reject(new UIError('pending'));
    return new Promise((resolve, reject) => {
      const callback = `__localledger_exec_${Date.now()}_${++state.sequence}`;
      let settled = false;
      const timer = setTimeout(() => {
        settled = true;
        state.late.add(callback);
        // Keep a no-logging callback until the native command actually finishes.
        // A timeout does not cancel a root command and must not trigger a retry.
        reject(new UIError('timeout'));
      }, TIMEOUT_MS);
      window[callback] = (errno, stdout) => {
        clearTimeout(timer);
        delete window[callback];
        state.late.delete(callback);
        if (settled || state.disposed) {
          if (!state.disposed) {
            controls();
            notice('此前命令现已返回，尚未采用迟到数据。请点击右上角刷新，核对实际账本和运行状态。', 'warning');
          }
          return;
        }
        settled = true;
        if (Number(errno) !== 0) { reject(new UIError('exit')); return; }
        const limit = action === 'export' ? 16 * 1024 * 1024 : action === 'ledger' ? 6 * 1024 * 1024 : 262144;
        if (typeof stdout !== 'string' || stdout.length > limit) { reject(new UIError('json')); return; }
        const text = stdout.trim();
        if (!text || /[\r\n]/.test(text)) { reject(new UIError('json')); return; }
        let result;
        try { result = JSON.parse(text); } catch (_) { reject(new UIError('json')); return; }
        if (!ownObject(result) || result.ok !== true) { reject(new UIError('exit')); return; }
        // A well-formed envelope proves the module answered, whatever the field checks below
        // decide. Controls stay usable so the user can restart the daemon and rewrite a bad
        // snapshot instead of being locked out by it.
        state.connected = true;
        resolve(result);
      };
      try {
        window.ksu.exec(command, '{}', callback);
      } catch (_) {
        clearTimeout(timer);
        delete window[callback];
        settled = true;
        reject(new UIError('bridge'));
      }
    });
  }

  // Shape check, not a value allow-list: the collector legitimately emits codes such as
  // TEXT_AVAILABLE / NO_TEXT / INPUT_ONLY, and every new diagnostic code used to make the
  // whole page fail schema validation. A strict alphabet + length bound is equally safe
  // because these strings are only ever rendered with textContent.
  const TOKEN_PATTERN = /^[A-Z][A-Z0-9_]{0,63}$/;
  const isToken = value => typeof value === 'string' && TOKEN_PATTERN.test(value);
  const validCauses = value => Array.isArray(value) && value.length <= 8 && value.every(isToken);
  // A backend version string is metadata, never a contract gate. An upgraded module can
  // legitimately read snapshots written by the build that was installed a minute earlier,
  // and treating that as a schema violation blanked the whole module tab.
  const VERSION_PATTERN = /^\d{1,3}\.\d{1,3}\.\d{1,3}(?:-[0-9A-Za-z.]{1,16})?$/;
  const isVersion = value => typeof value === 'string' && VERSION_PATTERN.test(value);
  function validateStatus(data) {
    if (typeof data.enabled !== 'boolean') throw new UIError('schema', 'enabled');
    if (typeof data.running !== 'boolean') throw new UIError('schema', 'running');
    if (data.state !== null && !ownObject(data.state)) throw new UIError('schema', 'state');
    if (data.state !== null && (!Number.isInteger(data.state.sdk) || data.state.sdk < 1)) throw new UIError('schema', 'state.sdk');
    if (Object.prototype.hasOwnProperty.call(data, 'bootstrap')) validateDiagnostic(data.bootstrap, 'bootstrap');
    const command = data.command === undefined ? data.commandDiagnostic : data.command;
    if (command !== undefined) validateDiagnostic(command, 'command');
    if (data.state) {
      ['state', 'error', 'phase', 'exception', 'scanStage'].forEach(key => {
        if (data.state[key] !== undefined && data.state[key] !== null && data.state[key] !== '' && !isToken(data.state[key])) throw new UIError('schema', 'state.' + key);
      });
      ['scanMs', 'rootNulls'].forEach(key => {
        if (data.state[key] !== undefined && (!Number.isSafeInteger(data.state[key]) || data.state[key] < 0)) throw new UIError('schema', 'state.' + key);
      });
      if (data.state.causes !== undefined && !validCauses(data.state.causes)) throw new UIError('schema', 'state.causes');
      ['wechat', 'alipay'].forEach(key => {
        const channel = data.state[key];
        if (channel !== undefined && channel !== null && (!ownObject(channel)
          || ['events', 'scans', 'nodes'].some(field => channel[field] !== undefined && (!Number.isSafeInteger(channel[field]) || channel[field] < 0))
          || (channel.stage !== undefined && channel.stage !== null && channel.stage !== '' && !isToken(channel.stage))
          || (channel.lastWindow !== undefined && channel.lastWindow !== null
              && (typeof channel.lastWindow !== 'string' || channel.lastWindow.length > 128)))) throw new UIError('schema', 'state.' + key);
      });
    }
    // A freshly installed backend may not have written its first status snapshot.
    // Null means unknown, never a fabricated running state or fabricated API level.
    return data;
  }
  function validateDiagnostic(value, kind) {
    if (value === null) return;
    const label = kind === 'bootstrap' ? 'bootstrap' : 'command';
    if (!ownObject(value)) throw new UIError('schema', label);
    if (!isVersion(value.version)) throw new UIError('schema', label + '.version');
    if (!isToken(value.step) || !isToken(value.exception)
      || !Number.isSafeInteger(value.updated) || value.updated <= 0
      || !validCauses(value.causes)) throw new UIError('schema', label);
    if (kind === 'bootstrap') {
      if (!['PASSED', 'FAILED'].includes(value.state)) throw new UIError('schema', 'bootstrap.state');
      if (!Number.isInteger(value.sdk) || value.sdk < 1 || value.sdk > 200) throw new UIError('schema', 'bootstrap.sdk');
      if (!Number.isSafeInteger(value.uid) || value.uid < 0) throw new UIError('schema', 'bootstrap.uid');
    } else if (!['ledger', 'export', 'confirm', 'delete'].includes(value.command)) {
      throw new UIError('schema', 'command.command');
    }
  }
  function validateLedger(data) {
    if (!Array.isArray(data.entries) || data.entries.length > 1000 || typeof data.truncated !== 'boolean') {
      throw new UIError('schema', 'entries');
    }
    const ids = new Set();
    const entries = data.entries.map(entry => {
      if (!ownObject(entry) || !positiveId(entry.id) || ids.has(entry.id)
        || !Number.isSafeInteger(entry.created) || entry.created <= 0
        || !Number.isSafeInteger(entry.cents) || entry.cents <= 0
        || !['confirmed', 'pending'].includes(entry.status)
        || !['merchant', 'channel', 'kind', 'source'].every(key => typeof entry[key] === 'string')) {
        throw new UIError('schema', 'entry');
      }
      ids.add(entry.id);
      // Android producers normally use epoch milliseconds. Epoch seconds are also accepted.
      const stamp = entry.created < 100000000000 ? entry.created * 1000 : entry.created;
      if (!Number.isFinite(new Date(stamp).getTime())) throw new UIError('schema');
      return { ...entry, stamp };
    });
    entries.sort((a, b) => b.stamp - a.stamp || b.id - a.id);
    return { entries, truncated: data.truncated };
  }
  function channelKey(channel) {
    return ({ '微信': 'wechat', wechat: 'wechat', 'com.tencent.mm': 'wechat',
      '支付宝': 'alipay', alipay: 'alipay', 'com.eg.android.AlipayGphone': 'alipay' })[channel] || 'other';
  }
  function kindKey(kind) {
    return ({ '付款': 'payment', payment: 'payment', '转账': 'transfer', transfer: 'transfer' })[kind] || 'other';
  }
  const channelName = channel => ({ wechat: '微信', alipay: '支付宝', other: '其他渠道' })[channelKey(channel)];
  const kindName = kind => ({ payment: '付款', transfer: '转账', other: '其他类型' })[kindKey(kind)];
  function node(tag, className, text) {
    const element = document.createElement(tag);
    if (className) element.className = className;
    if (text !== undefined) element.textContent = text;
    return element;
  }
  function controls() {
    document.querySelectorAll('[data-connected]').forEach(button => {
      button.disabled = !state.connected || state.busy || state.late.size > 0;
    });
    document.querySelectorAll('[data-ledger-required]').forEach(button => {
      button.disabled = !state.connected || !state.ready || state.busy || state.late.size > 0;
    });
    document.querySelectorAll('.entry-actions button').forEach(button => {
      button.disabled = !state.connected || !state.ready || state.busy || state.late.size > 0;
    });
    $('refresh').disabled = state.busy || state.late.size > 0;
    if (state.status && ((state.status.state !== null && state.status.state.sdk < 34) || (state.status.enabled && state.status.running))) $('start').disabled = true;
    if (state.status && !state.status.enabled && !state.status.running) $('stop').disabled = true;
    $('confirm-submit').disabled = !state.connected || !state.ready || state.busy || state.late.size > 0;
    $('export-open').disabled = !state.connected || !state.ready || state.busy || state.late.size > 0;
    $('export-load').disabled = !state.connected || !state.ready || state.busy || state.late.size > 0;
    $('export-copy').disabled = state.csv === null || state.busy;
    $('export-download').disabled = state.csv === null || state.busy;
  }
  function markDisconnected(error) {
    state.connected = false;
    state.ready = false;
    state.ledgerState = 'unknown';
    state.entries = [];
    state.status = null;
    state.truncated = false;
    $('connection-text').textContent = bridgeAvailable() ? '未连接模块 · 请刷新重试' : '预览模式，未连接模块';
    $('connection-dot').classList.remove('online');
    $('run-state').textContent = '未连接';
    $('run-state').className = 'pill';
    $('enabled-state').textContent = '—';
    $('running-state').textContent = '—';
    $('status-api').textContent = '—';
    $('status-backend').textContent = '—';
    $('updated-at').textContent = '尚未同步';
    $('sdk-warning').hidden = true;
    $('diagnostic-facts').replaceChildren();
    $('channel-stats').replaceChildren();
    addFact($('diagnostic-facts'), '桥接', bridgeAvailable() ? '桥存在，模块响应未验证' : '预览模式，未连接模块');
    renderLedger();
    notice(errorText(error), error && error.code === 'preview' ? '' : 'error');
    controls();
  }
  // Bridge answered but the snapshot failed a field check. The module is reachable, so every
  // bridge-only control stays enabled: 启用并启动 must remain tappable, otherwise the only
  // action that could rewrite the bad snapshot is disabled by the snapshot itself.
  function statusUnknown(error) {
    state.ready = false;
    state.ledgerState = 'unknown';
    state.entries = [];
    state.status = null;
    state.truncated = false;
    $('connection-text').textContent = '已连接 · 状态快照不可用';
    $('connection-dot').classList.add('online');
    $('run-state').textContent = '状态未知';
    $('run-state').className = 'pill warning';
    $('enabled-state').textContent = '—';
    $('running-state').textContent = '—';
    $('status-api').textContent = '—';
    $('status-backend').textContent = '—';
    $('updated-at').textContent = '状态快照不可用';
    $('sdk-warning').hidden = true;
    $('diagnostic-facts').replaceChildren();
    $('channel-stats').replaceChildren();
    addFact($('diagnostic-facts'), '桥接', '桥可用，但状态快照未通过校验');
    if (error && error.field) addFact($('diagnostic-facts'), '失败字段', error.field);
    addFact($('diagnostic-facts'), '恢复方式', '可直接重启模块，重写状态快照');
    renderLedger();
    controls();
  }
  function addFact(target, key, value) {
    const row = node('div');
    row.append(node('dt', '', key), node('dd', '', value));
    target.append(row);
  }
  const count = value => Number.isSafeInteger(value) && value >= 0 ? String(value) : '—';
  function statusCode(value) {
    return isToken(value) ? value : '—';
  }
  function statusTime(value) {
    if (!Number.isSafeInteger(value) || value <= 0) return '—';
    const date = new Date(value < 100000000000 ? value * 1000 : value);
    return Number.isFinite(date.getTime()) ? fullTime.format(date) : '—';
  }
  function renderStatus(data) {
    state.status = data;
    state.connected = true;
    $('connection-dot').classList.add('online');
    $('connection-text').textContent = '状态桥接已连接 · 账本可用性单独检查';
    $('enabled-state').textContent = data.enabled ? '已启用' : '已禁用';
    $('running-state').textContent = data.running ? '运行中' : '未运行';
    $('run-state').textContent = data.running ? '运行中' : data.enabled ? '已启用 · 未运行' : '已停用';
    $('run-state').className = 'pill' + (data.running ? ' good' : '');
    $('status-api').textContent = data.state && Number.isInteger(data.state.sdk) ? String(data.state.sdk) : '—';
    $('status-backend').textContent = data.state && data.state.backend === 'file' ? '文件账本'
      : data.state && data.state.backend === 'sqlite' ? 'SQLite' : '—';
    $('sdk-warning').hidden = data.state === null || data.state.sdk >= 34;
    $('updated-at').textContent = '状态快照 · ' + (data.state ? statusTime(data.state.updated) : '—');
    renderDiagnostics(data);
    controls();
  }
  function renderDiagnosticBlock(facts, label, value, kind) {
    if (!value || value === null) {
      // A missing command snapshot is the normal case: the file only exists after a failed
      // command. "Unknown" made every healthy install look like it had a broken backend.
      addFact(facts, label, kind === 'command' ? '无失败记录' : '未知（后端未提供）');
      return;
    }
    if (kind === 'bootstrap') {
      addFact(facts, '启动自检', value.state);
      addFact(facts, '自检系统 API / UID', Number.isInteger(value.sdk) && Number.isSafeInteger(value.uid) ? `${value.sdk} / ${value.uid}` : '—');
      addFact(facts, '自检步骤', statusCode(value.step));
      addFact(facts, '自检异常类别', statusCode(value.exception));
      addFact(facts, '自检原因码', validCauses(value.causes) && value.causes.length ? value.causes.join(' · ') : value.causes && value.causes.length === 0 ? '无' : '—');
      addFact(facts, '系统服务', typeof value.powerService === 'boolean' && typeof value.keyguardService === 'boolean' ? `电源 ${value.powerService ? '可用' : '不可用'} · 锁屏 ${value.keyguardService ? '可用' : '不可用'}` : '—');
      addFact(facts, '自检更新时间', statusTime(value.updated));
      return;
    }
    addFact(facts, label, `${value.command} · ${statusCode(value.step)}`);
    addFact(facts, '命令异常类别', statusCode(value.exception));
    addFact(facts, '命令原因码', validCauses(value.causes) && value.causes.length ? value.causes.join(' · ') : value.causes && value.causes.length === 0 ? '无' : '—');
    addFact(facts, '命令诊断更新时间', statusTime(value.updated));
  }
  // The stage token is what the daemon writes; the sentence is what the user can act on.
  const STAGE_TEXT = {
    ENTRY_SAVED: '已自动记账',
    PENDING_SAVED: '已记账',
    DUPLICATE_SKIPPED: '重复页面，已跳过',
    TEXT_NO_MATCH: '有文本，但没匹配到规则',
    BLOCKED_SURFACE: '非结果页，已跳过',
    BLOCKED_CHAT: '聊天页，未见结果卡',
    PASSWORD_BLOCKED: '密码页，不读取',
    SENSITIVE_BLOCKED: '敏感页面，不读取',
    FOREIGN_BLOCKED: '不是目标应用的窗口',
    LIMIT_REACHED: '节点太多，已截断',
    INPUT_ONLY: '只有输入框，无可读文本',
    NO_TEXT: '无可读文本',
    TEXT_AVAILABLE: '文本已读取，正在判断'
  };
  function stageText(value) {
    const code = statusCode(value);
    return STAGE_TEXT[code] ? `${STAGE_TEXT[code]}（${code}）` : code;
  }

  function renderDiagnostics(data) {
    const info = data.state || {};
    const facts = $('diagnostic-facts');
    facts.replaceChildren();
    addFact(facts, '诊断来源', '状态快照；缺失数据为未知');
    addFact(facts, '桥接', 'KernelSU / SukiSU · ksu.exec');
    addFact(facts, 'WebUI 版本', VERSION);
    // Showing the snapshot's own version is what tells the user whether the running daemon is
    // still the previous build after an in-place update.
    addFact(facts, '后端版本', typeof info.version === 'string'
      ? (info.version === VERSION ? VERSION : info.version + '（旧，重启后更新）') : '—');
    addFact(facts, 'Android API', Number.isInteger(info.sdk) ? String(info.sdk) : '—');
    addFact(facts, '账本后端', info.backend === 'file'
      ? '文件（SQLite 不可用，已自动降级）'
      : info.backend === 'sqlite' ? 'SQLite' : '—');
    addFact(facts, '自动记账胶囊（常驻进程）', noticeText(info.notify));
    if (state.lastNotifyTest) {
      addFact(facts, '最近通知自检（本次页面）', noticeText(state.lastNotifyTest));
    }
    addFact(facts, '固定状态码', statusCode(info.state));
    addFact(facts, '阶段 / 异常类别', `${statusCode(info.phase)} / ${statusCode(info.exception || info.error)}`);
    if (typeof info.scanStage === 'string' && info.scanStage) {
      addFact(facts, '扫描阶段', statusCode(info.scanStage));
    }
    if (Number.isSafeInteger(info.scanMs)) {
      addFact(facts, '最近扫描耗时', info.scanMs + ' ms');
    }
    if (Number.isSafeInteger(info.rootNulls)) {
      addFact(facts, '空窗口次数', String(info.rootNulls));
    }
    addFact(facts, '原因码', validCauses(info.causes) && info.causes.length ? info.causes.join(' · ') : info.causes && info.causes.length === 0 ? '无' : '—');
    addFact(facts, '启动时间', statusTime(info.started));
    addFact(facts, '后端更新时间', statusTime(info.updated));
    renderDiagnosticBlock(facts, '启动自检', data.bootstrap, 'bootstrap');
    renderDiagnosticBlock(facts, '最近后端命令', data.command === undefined ? data.commandDiagnostic : data.command, 'command');
    renderUnmatched(info);
    const channels = $('channel-stats');
    channels.replaceChildren();
    [['wechat', '微信'], ['alipay', '支付宝']].forEach(([key, label]) => {
      const channel = ownObject(info[key]) ? info[key] : {};
      const box = node('section', 'channel-stat');
      box.append(node('h4', '', label));
      box.append(node('p', '', '事件 ' + count(channel.events) + ' · 扫描 ' + count(channel.scans)));
      box.append(node('p', '', '节点 ' + count(channel.nodes)));
      box.append(node('p', '', '阶段 ' + stageText(channel.stage)));
      if (typeof channel.lastWindow === 'string' && channel.lastWindow) {
        box.append(node('p', '', '最近读到窗口 ' + channel.lastWindow.slice(0, 64)));
      }
      channels.append(box);
    });
  }

  const NOTICE_TEXT = {
    POSTED: '已发送（高优先级，会弹横幅）',
    POSTED_QUIET: '已发送，但渠道优先级低于“高”，只进通知栏',
    POSTED_DND: '已发送，但系统处于勿扰模式，被静默',
    POSTED_SHELL_UID: '已发送（Shell 身份，通知栏「Shell」分组）',
    POSTED_SHELL_ROOT: '已发送（系统服务兜底）',
    POSTED_SHELL: '已发送（系统服务兜底）',
    READY: '已就绪，尚未记账',
    NOT_ATTACHED: '未接入（daemon 未运行时不会发送）',
    NO_SERVICE: '系统通知服务不可用',
    DISABLED: '被系统关闭，通知无法弹出',
    CHANNEL_BLOCKED: '通知渠道被关闭，横幅不会出现',
    ATTACH_FAILED: '接入失败',
    POST_FAILED: '发送失败',
    TEXT_FAILED: '通知文案生成失败',
    CAPSULE_ONLY: '沉浸式胶囊（通知栏通知已关闭）'
  };
  // ColorOS 流体云 is an app whitelist a root process cannot join, so the capsule is now drawn
  // directly with WindowManager. These states report that overlay, not a vendor notification.
  const LIVE_TEXT = {
    READY: '胶囊已就绪，等待记账',
    NOT_ATTACHED: '未接入（daemon 未运行）',
    NO_WINDOW_MANAGER: '无窗口服务，无法显示胶囊',
    SHOWN: '胶囊首帧已提交（请目视确认）',
    FAILED: '显示失败',
    // rc24 breaker: three consecutive failures stop the attempts so a payment never pays the
    // fork cost again. The test button resets it.
    GAVE_UP: '连续失败已暂停尝试',
    TIMEOUT: '等待胶囊缓冲提交超时',
    SKIPPED: '已安全跳过（息屏、锁屏或会话变化）',
    NO_OUTPUT: '测试进程未返回结果',
    // Legacy tokens kept so an older status snapshot still renders without a schema break.
    API_BELOW_36: '系统流体云不可用（已改用自绘胶囊）',
    SWITCH_OFF: '系统未授权上岛（已改用自绘胶囊）',
    CHECK_FAILED: '上岛检测失败（已改用自绘胶囊）',
    ELIGIBLE: '已改用自绘胶囊',
    POSTED_ELIGIBLE: '已改用自绘胶囊',
    POSTED_NO_ELIGIBILITY: '已改用自绘胶囊',
    POST_FAILED: '上岛失败（已改用自绘胶囊）',
    UNSUPPORTED: '未检测'
  };
  // The toast runs beside the notification; it is the signal that survives a muted channel.
  const TOAST_TEXT = { SHOWN: '已弹出', QUEUED: '已请求', FAILED: '失败', NOT_ATTACHED: '未接入' };
  function noticeText(notice) {
    if (!ownObject(notice)) return '—（后端未提供）';
    const label = NOTICE_TEXT[notice.state] || statusCode(notice.state);
    // A Java class name is not a status token: show it verbatim, bounded.
    const detail = typeof notice.detail === 'string' && notice.detail
      ? `（${notice.detail.slice(0, 40)}）` : '';
    const at = Number.isSafeInteger(notice.at) && notice.at > 0 ? ` · ${statusTime(notice.at)}` : '';
    // rc20 removed the toast path entirely; a stale "屏幕提示未接入" would only confuse, so
    // hide it for the new capsule-only state (and for old snapshots that never had a toast).
    const toast = notice.state === 'CAPSULE_ONLY' || !TOAST_TEXT[notice.toast]
      ? ''
      : ` · 屏幕提示${TOAST_TEXT[notice.toast]}${notice.toast === 'FAILED' && typeof notice.toastDetail === 'string' && notice.toastDetail ? `（${notice.toastDetail.slice(0, 24)}）` : ''}`;
    const buzz = notice.buzz === 'VIBRATED' ? ' · 已振动' : '';
    const live = LIVE_TEXT[notice.live]
      ? ` · ${LIVE_TEXT[notice.live]}${notice.live === 'FAILED' || notice.live === 'SHOWN' || notice.live === 'SKIPPED' || notice.live === 'TIMEOUT' || notice.live === 'GAVE_UP' || notice.live === 'CHECK_FAILED' || notice.live === 'POST_FAILED' || notice.live === 'NO_WINDOW_MANAGER'
          ? `（${String(notice.liveDetail || '').slice(0, 120)}）` : ''}`
      : '';
    return `${label}${detail}${at}${toast}${buzz}${live}`;
  }
  function renderUnmatched(info) {
    const box = $('unmatched-page');
    if (!box) return;
    box.replaceChildren();
    const page = ownObject(info.unmatched) ? info.unmatched : null;
    const lines = page && Array.isArray(page.lines) ? page.lines : [];
    if (!lines.length) { box.hidden = true; return; }
    box.hidden = false;
    const head = node('div', 'unmatched-head');
    head.append(node('strong', '', '最近一次没读懂的页面文本'));
    const copy = node('button', 'text-button', '复制');
    copy.type = 'button';
    copy.addEventListener('click', () => {
      const text = lines.join('\n');
      try {
        navigator.clipboard.writeText(text).then(() => notice('页面文本已复制', ''));
      } catch (ignored) {
        notice('复制失败，请长按选择文本', 'error');
      }
    });
    head.append(copy);
    box.append(head);
    box.append(node('p', 'muted', `共 ${lines.length} 行 · ${statusTime(page.at)} · 仅保存在本机，用于补充规则`));
    box.append(node('pre', 'unmatched-text', lines.join('\n')));
  }

  function entryNode(entry, pending) {
    const item = node('li', 'entry');
    const row = node('div', 'entry-main');
    const icon = node('span', 'channel-icon ' + channelKey(entry.channel), channelKey(entry.channel) === 'wechat' ? '微' : channelKey(entry.channel) === 'alipay' ? '支' : '账');
    icon.setAttribute('aria-hidden', 'true');
    const info = node('div', 'entry-info');
    info.append(node('span', 'merchant', entry.merchant || '未提供商户'));
    info.append(node('div', 'entry-meta', `${pending ? fullTime.format(new Date(entry.stamp)) : dateTime.format(new Date(entry.stamp))} · ${channelName(entry.channel)} · ${kindName(entry.kind)}`));
    const amount = node('div', 'entry-money', (pending ? '' : '−') + money(entry.cents));
    if (pending) amount.append(node('small', '', '候选 · 不计入支出'));
    row.append(icon, info, amount);
    const actions = node('div', 'entry-actions');
    if (pending) {
      const confirm = node('button', 'primary', '确认入账');
      confirm.type = 'button';
      confirm.addEventListener('click', () => openConfirm('confirm', entry));
      actions.append(confirm);
    }
    const remove = node('button', 'danger-quiet', '删除');
    remove.type = 'button';
    remove.setAttribute('aria-label', '删除这条' + (pending ? '候选' : '账目'));
    remove.addEventListener('click', () => openConfirm('delete', entry));
    actions.append(remove);
    item.append(row, actions);
    return item;
  }
  function renderLedger() {
    const ready = state.connected && state.ready;
    // rc55: the red "已自动入账" seal is only stamped when a real ledger is on screen.
    document.body.classList.toggle('is-ready', ready);
    const month = $('month').value;
    // rc47: every recognised record is a booked expense. Include any legacy pending row too,
    // so all money is counted in the monthly summary regardless of its stored status.
    const current = ready ? state.entries.filter(entry => monthKey(new Date(entry.stamp)) === month) : [];
    const sum = list => {
      let total = 0;
      for (const entry of list) {
        total += entry.cents;
        if (!Number.isSafeInteger(total)) return null;
      }
      return total;
    };
    const total = sum(current);
    const payments = sum(current.filter(entry => kindKey(entry.kind) === 'payment'));
    const transfers = sum(current.filter(entry => kindKey(entry.kind) === 'transfer'));
    const showSum = value => !ready ? '—' : value === null ? '金额超出精度' : money(value);
    $('month-total').textContent = showSum(total);
    $('payment-total').textContent = showSum(payments);
    $('transfer-total').textContent = showSum(transfers);
    $('month-count').textContent = ready ? String(current.length) : '—';
    $('summary-title').textContent = month ? '本月支出' : '请选择月份';
    // rc56: month deck side cards (previous / next month) and brand subtitle.
    const prevKey = shiftMonthKey(month, -1);
    const nextKey = shiftMonthKey(month, 1);
    const monthCents = key => {
      if (!key || !ready) return null;
      let sumCents = 0;
      for (const entry of state.entries) {
        if (monthKey(new Date(entry.stamp)) !== key) continue;
        sumCents += entry.cents;
        if (!Number.isSafeInteger(sumCents)) return null;
      }
      return sumCents;
    };
    const setMonthSide = (prefix, key) => {
      const button = $(prefix);
      if (button) button.disabled = !key;
      const label = $(prefix + '-label');
      if (label) label.textContent = key ? shortMonth(key) : '—';
      const total = $(prefix + '-total');
      const value = monthCents(key);
      if (total) total.textContent = key ? (!ready ? '—' : value === null ? '超出精度' : money(value)) : '';
    };
    setMonthSide('month-prev', prevKey);
    setMonthSide('month-next', nextKey);
    if ($('brand-sub')) $('brand-sub').textContent = month ? shortMonth(month) + '账本' : '本地账本';
    const channel = $('filter-channel').value;
    const kind = $('filter-kind').value;
    const filtered = current.filter(entry => (channel === 'all' || channelKey(entry.channel) === channel)
      && (kind === 'all' || kindKey(entry.kind) === kind));
    const ledger = $('ledger-list');
    ledger.replaceChildren(...filtered.slice(0, state.ledgerLimit).map(entry => entryNode(entry, false)));
    $('ledger-more').hidden = filtered.length <= state.ledgerLimit;
    $('ledger-empty').hidden = filtered.length > 0;
    // Three distinct reasons the list can be empty; calling a reachable module "not connected"
    // sent users looking for a wiring fault that did not exist.
    const emptyReason = !state.connected ? '预览模式，未连接模块'
      : state.ledgerState === 'unavailable' ? '账本后端暂不可用，不显示旧缓存。'
      : '状态快照不可用，账本暂不显示。';
    $('ledger-empty').replaceChildren(document.createTextNode(ready ? '当前月份与筛选条件下，暂无账目。' : emptyReason), node('span', '', ready ? '识别到的付款和转账会自动记在这里。' : '不显示模拟金额或账目。'));
    $('ledger-scope').textContent = ready ? `已载入 ${state.entries.length} 笔 · 当前筛选 ${filtered.length} 笔 · 月汇总不随渠道/类型筛选改变`
      : !state.connected ? '未连接模块，不显示账目或汇总。' : '已连接模块，但账本暂不可用；不显示旧缓存。';
    $('truncated').hidden = !ready || !state.truncated;
    renderStats(current, ready, month);
    controls();
  }

  // rc47: the former "pending" page is now a four-category monthly breakdown:
  // Alipay payment / Alipay transfer / WeChat payment / WeChat transfer.
  const STAT_CATS = [
    { key: 'alipay-payment', label: '支付宝付款', channel: 'alipay', kind: 'payment', color: '#2456c9', grad: 'apay', icon: '支' },
    { key: 'alipay-transfer', label: '支付宝转账', channel: 'alipay', kind: 'transfer', color: '#12808f', grad: 'apay-t', icon: '支' },
    { key: 'wechat-payment', label: '微信付款', channel: 'wechat', kind: 'payment', color: '#1e8a5e', grad: 'wpay', icon: '微' },
    { key: 'wechat-transfer', label: '微信转账', channel: 'wechat', kind: 'transfer', color: '#c97a1c', grad: 'wpay-t', icon: '微' }
  ];
  function renderStats(current, ready, month) {
    const showSum = value => !ready ? '—' : value === null ? '金额超出精度' : money(value);
    const sumOf = list => {
      let total = 0;
      for (const entry of list) {
        total += entry.cents;
        if (!Number.isSafeInteger(total)) return null;
      }
      return total;
    };
    const bucket = (ch, kind) => current.filter(entry => channelKey(entry.channel) === ch && kindKey(entry.kind) === kind);
    const cats = STAT_CATS.map(cat => {
      const list = bucket(cat.channel, cat.kind);
      return { ...cat, count: list.length, cents: sumOf(list) };
    });
    const grand = sumOf(current);
    const grandNum = grand && grand > 0 ? grand : 0;
    const denom = grandNum || 1;
    const pctText = cents => (ready && grandNum && cents > 0 ? (cents / denom * 100).toFixed(1) + '%' : '0.0%');

    $('stats-month-label').textContent = month ? month.replace('-', '年') + '月' : '—';
    $('stats-title').textContent = '本月总支出';
    $('stats-total').textContent = showSum(grand);
    $('stats-count').textContent = ready ? `${current.length} 笔` : '—';

    // rc56 (concept C): 100% stacked bar replaces the donut ring.
    $('stats-stack').replaceChildren(...cats.map(cat => {
      const seg = node('i');
      const share = ready && grandNum && cat.cents && cat.cents > 0 ? cat.cents / denom * 100 : 0;
      seg.style.width = share.toFixed(2) + '%';
      seg.style.background = cat.color;
      return seg;
    }));

    // rc56 (concept C): four legend cells (label / share + amount / count).
    $('stats-legend').replaceChildren(...cats.map(cat => {
      const cell = node('div', 'stat-cell');
      const head = node('span', 'stat-cell-head');
      const dot = node('i', 'stat-cell-dot');
      dot.style.background = cat.color;
      head.append(dot, node('span', '', cat.label));
      cell.append(head);
      const amount = cat.cents === null ? '金额超出精度' : money(cat.cents || 0);
      cell.append(node('b', 'stat-cell-val', ready ? `${pctText(cat.cents || 0)} · ${amount}` : '—'));
      cell.append(node('em', 'stat-cell-meta', ready ? `${cat.count} 笔` : '—'));
      return cell;
    }));

    // rc56 (concept C): the 2×2 category tiles live on the ledger page.
    cats.forEach(cat => {
      const amt = $('tile-' + cat.key + '-amt');
      const meta = $('tile-' + cat.key + '-meta');
      if (amt) amt.textContent = showSum(cat.cents);
      if (meta) meta.textContent = ready ? `${cat.count} 笔 · ${pctText(cat.cents || 0)}` : '—';
    });

    // rc56 (concept C): two channel cards on the stats page.
    const channelOf = ch => {
      const list = current.filter(entry => channelKey(entry.channel) === ch);
      return { count: list.length, cents: sumOf(list) };
    };
    const setChannel = (prefix, value) => {
      const total = $(prefix + '-total');
      const meta = $(prefix + '-meta');
      if (total) total.textContent = showSum(value.cents);
      if (meta) meta.textContent = ready ? `${value.count} 笔 · ${pctText(value.cents || 0)}` : '—';
    };
    setChannel('stats-alipay', channelOf('alipay'));
    setChannel('stats-wechat', channelOf('wechat'));
  }

  function clearPoll() {
    if (state.poll !== null) clearTimeout(state.poll);
    state.poll = null;
  }
  function schedulePoll() {
    clearPoll();
    if (state.disposed || !state.connected || document.hidden || state.busy || state.late.size
      || $('confirm-dialog').open || $('export-dialog').open) return;
    state.poll = setTimeout(() => refresh(false), POLL_MS);
  }
  async function guarded(work, retainConnection = false) {
    if (state.busy || state.disposed) return;
    clearPoll();
    state.busy = true;
    controls();
    try { await work(); }
    catch (error) {
      // A schema failure still means the bridge answered. Blanking the connection here used to
      // disable 启用并启动, so the daemon could never rewrite the snapshot that failed.
      if (error && error.code === 'schema' && state.connected) {
        statusUnknown(error);
        notice(errorText(error), 'error');
      } else if (retainConnection && state.connected) notice(errorText(error), 'error');
      else markDisconnected(error);
    }
    finally {
      state.busy = false;
      controls();
      schedulePoll();
    }
  }
  async function syncData() {
    if (document.hidden) return false;
    const status = validateStatus(await execCommand('status'));
    if (document.hidden) return false;
    // Keep shell-only status visible even when Java/SQLite ledger access is unavailable.
    renderStatus(status);
    try {
      const ledger = validateLedger(await execCommand('ledger'));
      state.entries = ledger.entries;
      state.truncated = ledger.truncated;
      state.ready = true;
      state.ledgerState = 'ready';
      renderLedger();
      return true;
    } catch (_) {
      state.entries = [];
      state.truncated = false;
      state.ready = false;
      state.ledgerState = 'unavailable';
      renderLedger();
      notice('模块状态可读取，但账本后端暂不可用。未显示旧缓存；请查看诊断状态后刷新。', 'warning');
      return false;
    }
  }
  async function refresh(manual) {
    if (document.hidden) return;
    await guarded(async () => {
      if (manual) notice('正在连接本机模块…');
      const ready = await syncData();
      if (ready) notice('');
    });
  }
  function showTab(tab, focus = false) {
    if (!['ledger', 'pending', 'module'].includes(tab)) return;
    state.tab = tab;
    ['ledger', 'pending', 'module'].forEach(name => {
      const selected = name === tab;
      $('tab-' + name).setAttribute('aria-selected', String(selected));
      $('tab-' + name).tabIndex = selected ? 0 : -1;
      $('panel-' + name).hidden = !selected;
    });
    if (focus) $('tab-' + tab).focus();
  }
  function openConfirm(action, entry) {
    if (state.busy || !state.connected || !positiveId(entry.id)) return;
    clearPoll();
    state.dialogAction = { action, id: entry.id };
    const remove = action === 'delete';
    $('confirm-title').textContent = remove ? '确定删除这条记录？' : '确认候选已实际完成？';
    $('confirm-description').textContent = `${entry.merchant || '未提供商户'}\n${money(entry.cents)} · ${channelName(entry.channel)} · ${kindName(entry.kind)}\n${fullTime.format(new Date(entry.stamp))}`;
    $('confirm-hint').textContent = remove ? '删除仅影响本地账本，不会退款。此操作不可撤销；点击下方“确认删除”才会发送删除命令。' : '请先核对支付应用账单。确认后计入支出，不会发起支付或转账。';
    $('confirm-submit').textContent = remove ? '确认删除' : '确认入账';
    $('confirm-submit').className = 'button ' + (remove ? 'danger' : 'primary');
    $('confirm-dialog').showModal();
    $('confirm-cancel').focus();
  }
  async function submitConfirmation() {
    const target = state.dialogAction;
    if (!target || state.busy || !state.connected) return;
    state.dialogAction = null;
    $('confirm-dialog').close();
    await guarded(async () => {
      const result = await execCommand(target.action, target.id);
      await syncData();
      const refreshed = state.entries.find(entry => entry.id === target.id);
      if (result.changed === false) {
        notice('模块未改变该记录，可能已被处理。已重新读取账本，请核对当前状态。', 'warning');
      } else if (target.action === 'confirm' && (!refreshed || refreshed.status !== 'confirmed')) {
        notice('命令已返回，但未在当前载入记录中核实已确认状态，请刷新核对。', 'warning');
      } else if (target.action === 'delete' && refreshed) {
        notice('命令已返回，但记录仍在账本中，请刷新核对。', 'warning');
      } else {
        notice(target.action === 'delete' ? '已删除本地记录，账本已重新读取。' : '候选已确认入账，账本已重新读取。');
      }
    });
  }
  async function runControl(action) {
    if (!state.connected || state.busy) return;
    await guarded(async () => {
      const result = await execCommand(action);
      if (typeof result.message !== 'string') throw new UIError('schema');
      await syncData();
      const verified = state.connected && (action === 'start' ? state.status.enabled && state.status.running : !state.status.enabled && !state.status.running);
      notice(verified ? action === 'start' ? '模块已启用并启动，已核对实际运行状态。' : '模块已禁用自动启动并停止，账本保留。' : '命令已返回，但实际状态尚未达到目标；请查看模块诊断后刷新。', verified ? '' : 'warning');
    });
  }

  let exportGeneration = 0;
  function revokeDownload() {
    if (state.downloadTimer !== null) clearTimeout(state.downloadTimer);
    if (state.objectUrl !== null) URL.revokeObjectURL(state.objectUrl);
    state.downloadTimer = null;
    state.objectUrl = null;
  }
  function clearExport() {
    exportGeneration++;
    state.csv = null;
    $('csv-preview').value = '';
    revokeDownload();
    controls();
  }
  function openExport() {
    if (!state.connected || state.busy) return;
    clearPoll();
    clearExport();
    $('export-status').textContent = '点击“读取 CSV”后才会读取账目。';
    $('export-dialog').showModal();
    $('export-load').focus();
  }
  async function loadExport() {
    if (!state.connected || state.busy) return;
    await guarded(async () => {
      const generation = ++exportGeneration;
      state.csv = null;
      $('csv-preview').value = '';
      $('export-status').textContent = '正在读取本机账本 CSV…';
      controls();
      try {
        const result = await execCommand('export');
        if (typeof result.csv !== 'string' || result.csv.length > 12 * 1024 * 1024) throw new UIError('schema');
        if (!$('export-dialog').open || generation !== exportGeneration) return;
        state.csv = result.csv;
        $('csv-preview').value = result.csv;
        $('export-status').textContent = 'CSV 已读取。最多导出 10000 笔；请点击下载或复制。未自动保存、未自动复制。';
      } catch (error) {
        if ($('export-dialog').open && generation === exportGeneration) $('export-status').textContent = errorText(error);
        throw error;
      }
    });
  }
  function downloadExport() {
    if (state.csv === null || state.busy) return;
    try {
      revokeDownload();
      const blob = new Blob([state.csv.charCodeAt(0) === 0xFEFF ? state.csv : '\uFEFF' + state.csv], { type: 'text/csv;charset=utf-8' });
      state.objectUrl = URL.createObjectURL(blob);
      const link = node('a');
      link.href = state.objectUrl;
      link.download = 'localledger_autobook-' + monthKey(new Date()) + '.csv';
      link.hidden = true;
      document.body.append(link);
      link.click();
      link.remove();
      // Give Android WebView's download handler time to consume the Blob URL.
      state.downloadTimer = setTimeout(revokeDownload, 120000);
      $('export-status').textContent = '已发起 CSV 下载请求，无法确认 WebView 是否保存成功。请检查下载目录；若未保存，请点击“复制 CSV”或手动复制下方文本。';
    } catch (_) {
      $('export-status').textContent = '此 WebView 不支持 Blob 下载。请点击“复制 CSV”或手动选择下方文本复制。';
    }
  }
  async function copyExport() {
    if (state.csv === null || state.busy) return;
    const generation = exportGeneration;
    const csv = state.csv;
    try {
      if (!navigator.clipboard || typeof navigator.clipboard.writeText !== 'function') throw new Error('clipboard_unavailable');
      await navigator.clipboard.writeText(csv);
      if (generation === exportGeneration && $('export-dialog').open) $('export-status').textContent = '已复制 CSV。剪贴板包含账目敏感信息，粘贴保存后请自行清除。';
    } catch (_) {
      if (generation !== exportGeneration || !$('export-dialog').open) return;
      $('csv-preview').focus();
      $('csv-preview').select();
      $('csv-preview').setSelectionRange(0, $('csv-preview').value.length);
      $('export-status').textContent = '当前 WebView 限制剪贴板写入。已选中 CSV，请长按文本并选择“复制”，再粘贴到可信的本地文件。';
    }
  }

  const WHEEL_ROW = 44;
  const FIRST_MONTH = { year: 2026, month: 12 };
  const YEAR_SPAN = 60; // 2026-12 through 2086-12
  const ALL_MONTHS = Array.from({ length: 12 }, (_, i) => i + 1);
  const LAST_MONTH_KEY = `${FIRST_MONTH.year + YEAR_SPAN}-12`;
  const FIRST_MONTH_KEY = `${FIRST_MONTH.year}-${String(FIRST_MONTH.month).padStart(2, '0')}`;
  // rc56: month deck arrows / swipe step through the same selectable window as the wheel.
  function shiftMonthKey(value, delta) {
    const match = /^(\d{4,})-(\d{2})$/.exec(value || '');
    if (!match) return '';
    let year = Number(match[1]);
    let month = Number(match[2]) + delta;
    if (month < 1) { month = 12; year -= 1; } else if (month > 12) { month = 1; year += 1; }
    const key = `${year}-${String(month).padStart(2, '0')}`;
    if (key < FIRST_MONTH_KEY || key > LAST_MONTH_KEY) return '';
    return key;
  }
  function shortMonth(key) {
    const match = /^(\d{4,})-(\d{2})$/.exec(key || '');
    return match ? `${Number(match[2])}月` : '—';
  }
  const monthChoice = { year: new Date().getFullYear(), month: new Date().getMonth() + 1 };
  let monthSet = '';
  let centerMonthWheel = null;
  function updateMonthLabel() {
    const value = $('month').value;
    const match = /^(\d{4,})-(\d{2})$/.exec(value);
    $('month-label').textContent = match ? `${match[1]}年${Number(match[2])}月` : '选择月份';
    $('month-open').setAttribute('aria-label', match ? `汇总月份：${match[1]}年${Number(match[2])}月` : '选择汇总月份');
  }
  function drawMonthWheel(id, values, selected, format, onChoose) {
    const wheel = $(id);
    wheel.replaceChildren(...values.map(value => {
      const option = document.createElement('button');
      option.type = 'button';
      option.className = 'month-wheel-option';
      option.dataset.value = String(value);
      option.setAttribute('role', 'option');
      option.setAttribute('aria-selected', String(value === selected));
      option.textContent = format(value);
      option.addEventListener('click', () => {
        onChoose(value);
        wheel.scrollTo({ top: values.indexOf(value) * WHEEL_ROW, behavior: 'smooth' });
      });
      return option;
    }));
    let settle = null;
    wheel.onscroll = () => {
      if (settle !== null) clearTimeout(settle);
      settle = setTimeout(() => updateWheelSelection(wheel, values, onChoose), 90);
    };
    // The dialog has no layout until showModal(), so centring must happen after it opens.
    return value => {
      wheel.scrollTop = Math.max(0, values.indexOf(value)) * WHEEL_ROW;
      updateWheelSelection(wheel, values, onChoose);
    };
  }
  function updateWheelSelection(wheel, values, onChoose) {
    const index = Math.max(0, Math.min(values.length - 1, Math.round(wheel.scrollTop / WHEEL_ROW)));
    const selected = values[index];
    wheel.querySelectorAll('[role="option"]').forEach((option, i) => option.setAttribute('aria-selected', String(i === index)));
    onChoose(selected);
  }
  function ensureMonthWheel(year) {
    // 2026 only offers December; later years offer all twelve months.
    const key = year <= FIRST_MONTH.year ? 'first' : 'full';
    if (key === monthSet) return;
    monthSet = key;
    const values = key === 'first' ? [FIRST_MONTH.month] : ALL_MONTHS;
    if (values.indexOf(monthChoice.month) < 0) monthChoice.month = FIRST_MONTH.month;
    centerMonthWheel = drawMonthWheel('month-wheel', values, monthChoice.month,
      value => String(value).padStart(2, '0'), value => { monthChoice.month = value; });
    // While the dialog is closed there is no scroll geometry; centring happens after showModal().
    if ($('month-dialog').open) centerMonthWheel(monthChoice.month);
  }
  function openMonthPicker() {
    const match = /^(\d{4,})-(\d{2})$/.exec($('month').value);
    const now = new Date();
    const lastYear = FIRST_MONTH.year + YEAR_SPAN;
    monthChoice.year = match ? Number(match[1]) : now.getFullYear();
    monthChoice.month = match ? Number(match[2]) : now.getMonth() + 1;
    if (monthChoice.year < FIRST_MONTH.year) { monthChoice.year = FIRST_MONTH.year; monthChoice.month = FIRST_MONTH.month; }
    if (monthChoice.year > lastYear) { monthChoice.year = lastYear; monthChoice.month = 12; }
    if (monthChoice.year === FIRST_MONTH.year && monthChoice.month < FIRST_MONTH.month) monthChoice.month = FIRST_MONTH.month;
    const years = [];
    for (let year = FIRST_MONTH.year; year <= lastYear; year++) years.push(year);
    monthSet = '';
    const centerYear = drawMonthWheel('year-wheel', years, monthChoice.year, String, value => {
      monthChoice.year = value;
      ensureMonthWheel(value);
    });
    ensureMonthWheel(monthChoice.year);
    $('month-dialog').showModal();
    requestAnimationFrame(() => {
      centerYear(monthChoice.year);
      ensureMonthWheel(monthChoice.year);
      if (centerMonthWheel) centerMonthWheel(monthChoice.month);
    });
  }
  function commitMonth(value) {
    $('month').value = value;
    updateMonthLabel();
    $('month-dialog').close();
    $('month').dispatchEvent(new Event('change', { bubbles: true }));
    $('month-open').focus();
  }
  function applyMonth(value) {
    if (!value) return;
    $('month').value = value;
    updateMonthLabel();
    state.ledgerLimit = PAGE_SIZE;
    renderLedger();
  }

  // rc49: custom glass filter picker replaces the system-rendered <select> popup
  // (white sheet + green radio dots) that broke the unified liquid-glass look.
  const FILTERS = {
    'filter-channel': [
      ['all', '全部渠道'], ['wechat', '微信'], ['alipay', '支付宝'], ['other', '其他渠道']
    ],
    'filter-kind': [
      ['all', '全部类型'], ['payment', '付款'], ['transfer', '转账'], ['other', '其他类型']
    ]
  };
  let activeFilter = null;
  function openFilterPicker(id) {
    const config = FILTERS[id];
    if (!config) return;
    activeFilter = id;
    const current = $(id).value;
    $('filter-hint').textContent = id === 'filter-channel' ? '按记账渠道筛选明细' : '按付款或转账类型筛选明细';
    const options = config.map(([value, label]) => {
      const option = document.createElement('button');
      option.type = 'button';
      option.className = 'filter-option';
      option.setAttribute('role', 'radio');
      option.setAttribute('aria-checked', String(value === current));
      const check = document.createElement('span');
      check.className = 'opt-check';
      check.textContent = value === current ? '✓' : '';
      const text = document.createElement('span');
      text.textContent = label;
      option.append(check, text);
      option.addEventListener('click', () => commitFilter(id, value));
      return option;
    });
    $('filter-options').replaceChildren(...options);
    $(id + '-open').setAttribute('aria-expanded', 'true');
    $('filter-dialog').showModal();
  }
  function commitFilter(id, value) {
    $(id).value = value;
    const hit = FILTERS[id].find(pair => pair[0] === value);
    const labelId = id === 'filter-channel' ? 'filter-channel-label' : 'filter-kind-label';
    if (hit) $(labelId).textContent = hit[1];
    state.ledgerLimit = PAGE_SIZE;
    renderLedger();
    if (activeFilter) $(activeFilter + '-open').setAttribute('aria-expanded', 'false');
    activeFilter = null;
    $('filter-dialog').close();
  }
  function closeFilterPicker() {
    if (activeFilter) $(activeFilter + '-open').setAttribute('aria-expanded', 'false');
    activeFilter = null;
    $('filter-dialog').close();
  }

  $('month').value = monthKey(new Date());
  updateMonthLabel();
  // 同步隐藏 select 的初始值到自定义筛选按钮标签
  Object.keys(FILTERS).forEach(id => {
    const hit = FILTERS[id].find(pair => pair[0] === $(id).value);
    const labelId = id === 'filter-channel' ? 'filter-channel-label' : 'filter-kind-label';
    if (hit) $(labelId).textContent = hit[1];
  });
  $('month-open').addEventListener('click', openMonthPicker);
  const stepMonth = delta => {
    const next = shiftMonthKey($('month').value, delta);
    if (next) applyMonth(next);
  };
  $('month-prev').addEventListener('click', () => stepMonth(-1));
  $('month-next').addEventListener('click', () => stepMonth(1));
  (function enableMonthSwipe() {
    const deck = $('month-deck');
    if (!deck) return;
    let startX = null, startY = null;
    deck.addEventListener('touchstart', event => {
      if (!event.touches || event.touches.length !== 1) { startX = null; return; }
      startX = event.touches[0].clientX;
      startY = event.touches[0].clientY;
    }, { passive: true });
    deck.addEventListener('touchend', event => {
      if (startX === null) return;
      const sx = startX, sy = startY;
      startX = null; startY = null;
      const touch = event.changedTouches && event.changedTouches[0];
      if (!touch) return;
      const dx = touch.clientX - sx;
      const dy = touch.clientY - sy;
      if (Math.abs(dx) < 40 || Math.abs(dx) <= Math.abs(dy) * 1.2) return;
      stepMonth(dx < 0 ? 1 : -1);
    }, { passive: true });
  })();
  $('month-cancel').addEventListener('click', () => $('month-dialog').close());
  $('month-clear').addEventListener('click', () => commitMonth(''));
  $('month-set').addEventListener('click', () => commitMonth(`${monthChoice.year}-${String(monthChoice.month).padStart(2, '0')}`));
  $('month-dialog').addEventListener('click', event => {
    if (event.target === $('month-dialog')) $('month-dialog').close();
  });
  $('refresh').addEventListener('click', () => refresh(true));
  document.querySelectorAll('[data-tab]').forEach(button => {
    button.addEventListener('click', () => showTab(button.dataset.tab));
    button.addEventListener('keydown', event => {
      const tabs = ['ledger', 'pending', 'module'];
      const index = tabs.indexOf(state.tab);
      let next;
      if (event.key === 'ArrowRight') next = (index + 1) % tabs.length;
      else if (event.key === 'ArrowLeft') next = (index + tabs.length - 1) % tabs.length;
      else if (event.key === 'Home') next = 0;
      else if (event.key === 'End') next = tabs.length - 1;
      else return;
      event.preventDefault();
      showTab(tabs[next], true);
    });
  });
  // rc47: swipe left/right across the content area to switch the three tabs.
  // Uses the same tab order as the keyboard arrows; ignores vertical scrolls and
  // interactive controls so lists and form fields keep their native behaviour.
  (function enableSwipeTabs() {
    const TABS = ['ledger', 'pending', 'module'];
    let startX = null, startY = null, tracking = false;
    const main = $('main');
    main.addEventListener('touchstart', event => {
      if (!event.touches || event.touches.length !== 1 || state.dialogAction) { tracking = false; return; }
      const target = event.target;
      if (target && target.closest && target.closest('input,select,button,dialog,.month-wheel,.entry-list,.month-deck')) {
        tracking = false; return;
      }
      const touch = event.touches[0];
      startX = touch.clientX; startY = touch.clientY; tracking = true;
    }, { passive: true });
    main.addEventListener('touchend', event => {
      if (!tracking || startX === null) return;
      tracking = false;
      const touch = event.changedTouches && event.changedTouches[0];
      if (!touch) return;
      const dx = touch.clientX - startX;
      const dy = touch.clientY - startY;
      startX = null; startY = null;
      if (Math.abs(dx) < 55 || Math.abs(dx) <= Math.abs(dy) * 1.2) return;
      const index = TABS.indexOf(state.tab);
      if (index < 0) return;
      const next = dx < 0 ? index + 1 : index - 1;
      if (next < 0 || next >= TABS.length) return;
      showTab(TABS[next]);
    }, { passive: true });
  })();
  ['month', 'filter-channel', 'filter-kind'].forEach(id => $(id).addEventListener('change', () => {
    if (id === 'month') {
      if ($('month').value && !/^\d{4,}-\d{2}$/.test($('month').value)) $('month').value = monthKey(new Date());
      updateMonthLabel();
    } else {
      const config = FILTERS[id];
      const hit = config && config.find(pair => pair[0] === $(id).value);
      const labelId = id === 'filter-channel' ? 'filter-channel-label' : 'filter-kind-label';
      if (hit) $(labelId).textContent = hit[1];
    }
    state.ledgerLimit = PAGE_SIZE;
    renderLedger();
  }));
  $('filter-channel-open').addEventListener('click', () => openFilterPicker('filter-channel'));
  $('filter-kind-open').addEventListener('click', () => openFilterPicker('filter-kind'));
  $('filter-close').addEventListener('click', closeFilterPicker);
  $('filter-dialog').addEventListener('click', event => {
    if (event.target === $('filter-dialog')) closeFilterPicker();
  });
  $('ledger-more').addEventListener('click', () => { state.ledgerLimit += PAGE_SIZE; renderLedger(); });
  $('start').addEventListener('click', () => runControl('start'));
  $('stop').addEventListener('click', () => runControl('stop'));
  $('diagnose').addEventListener('click', () => guarded(async () => {
    const status = validateStatus(await execCommand('diagnostics'));
    renderStatus(status);
    notice('固定诊断状态已刷新；没有读取原始日志或向控制台输出账目。');
  }));
  $('bootcheck').addEventListener('click', () => guarded(async () => {
    notice('正在运行一次性启动自检；不会启用采集或读取账本…');
    const result = await execCommand('bootcheck');
    if (!ownObject(result.bootstrap)) throw new UIError('schema', 'bootstrap');
    const status = validateStatus(await execCommand('diagnostics'));
    renderStatus(status);
    notice(result.bootstrap.state === 'PASSED'
      ? '启动自检通过；未启动采集。可再按需启用模块。'
      : '启动自检失败；未启动采集。请查看诊断中的步骤和固定异常类别。',
      result.bootstrap.state === 'PASSED' ? '' : 'warning');
  }));
  $('notifytest').addEventListener('click', () => guarded(async () => {
    notice('正在启动测试胶囊，最多约 8 秒返回，请看屏幕顶部、状态栏下方…');
    const result = await execCommand('notifytest');
    if (!ownObject(result.notify)) throw new UIError('schema', 'notify');
    const report = result.notify;
    state.lastNotifyTest = report;
    if (state.status) renderDiagnostics(state.status);
    const text = noticeText(report);
    const visible = report.live === 'SHOWN';
    // control.sh gives the probe 8s and reports `slow` when it had to stop waiting, so a wedged
    // child never leaves the page spinning.
    const hint = visible
      ? '迷你胶囊首帧已提交：顶部按支付宝样式显示“支 + 已消费0.01元”，3.5 秒后收起。真实记账会换成对应渠道图标与实际金额（微信为“微信支付…元”），仍不含商户名。'
      : result.slow === true
        ? '自检超过 8 秒未完成，已结束等待；没有确认显示，也不能确认振动成功。'
        : report.live === 'GAVE_UP'
          ? '该进程已连续 3 次失败并暂停尝试；修复原因后重新启用采集可重置常驻进程计数。'
          : report.live === 'TIMEOUT'
            ? '等待图层缓冲提交超时，未计入连续失败熔断；请复制上方诊断，无需再付款。'
            : report.live === 'SKIPPED'
              ? '当前息屏、锁屏或用户会话已变化，本次没有显示，不计入失败。'
              : '胶囊未能显示；请复制诊断中的失败阶段和异常，无需再付款。';
    notice(`测试胶囊：${text}。${hint}`, visible ? '' : 'warning');
  }));
  $('confirm-cancel').addEventListener('click', () => $('confirm-dialog').close());
  $('confirm-submit').addEventListener('click', submitConfirmation);
  $('confirm-dialog').addEventListener('close', () => {
    state.dialogAction = null;
    $('confirm-description').textContent = '';
    schedulePoll();
  });
  $('export-open').addEventListener('click', openExport);
  $('export-load').addEventListener('click', loadExport);
  $('export-download').addEventListener('click', downloadExport);
  $('export-copy').addEventListener('click', copyExport);
  $('export-close').addEventListener('click', () => $('export-dialog').close());
  $('export-dialog').addEventListener('close', () => { clearExport(); schedulePoll(); });
  document.addEventListener('visibilitychange', () => {
    clearPoll();
    // Do not issue root commands immediately on every visibility toggle.
    if (!document.hidden) schedulePoll();
  });
  window.addEventListener('pagehide', () => {
    clearPoll();
    clearExport();
    state.entries = [];
    state.ready = false;
    state.connected = false;
    state.disposed = true;
    $('confirm-dialog').close();
    $('export-dialog').close();
    renderLedger();
  });
  window.addEventListener('pageshow', event => {
    if (!event.persisted) return;
    state.disposed = false;
    markDisconnected(new UIError(bridgeAvailable() ? 'bridge' : 'preview'));
  });
  // Offline contract tests read this handle; the page itself never does. Kept
  // non-enumerable so it cannot collide with Manager-injected globals.
  Object.defineProperty(window, '__localledgerContract', {
    value: Object.freeze({
      version: VERSION, validateStatus, validateDiagnostic, validateLedger, isToken, isVersion,
      refresh, state, renderDiagnostics, stageText, noticeText, element: id => $(id)
    }),
    enumerable: false, configurable: false, writable: false
  });
  enterEdgeToEdge();
  renderLedger();
  if (bridgeAvailable()) refresh(true);
  else markDisconnected(new UIError('preview'));
})();
