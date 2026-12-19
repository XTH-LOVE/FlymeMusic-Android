/*
 * Flyme Music LX 自定义音源沙箱前置脚本（宿主注入，非用户脚本）。
 *
 * 协议对齐 LX Music 自定义音源公开格式：
 *   const { EVENT_NAMES, request, on, send, utils, env, version,
 *           currentScriptInfo } = globalThis.lx
 *   on(EVENT_NAMES.request, ({ action, source, info }) => Promise<...>)
 *   send(EVENT_NAMES.inited, { sources: { wy: { name, type: 'music',
 *          actions: ['musicUrl', 'lyric', 'pic'], qualitys: ['128k'] } } })
 *
 * 隔离：页面无文件/存储/账号访问；fetch/XHR/WebSocket/Worker 被禁用，
 * 联网只能走 lx.request（宿主执行，带域名记录、超时与限流）。
 * 脚本信息与 App 版本占位符由宿主注入前替换。
 */
'use strict';
(function () {
  const bridge = globalThis.__lxBridge;
  const post = (type, data) => {
    bridge.postMessage(JSON.stringify({ type: type, data: data === undefined ? null : data }));
  };
  const callSync = (payload) => {
    const raw = bridge.callSync(JSON.stringify(payload));
    const res = JSON.parse(raw);
    if (!res.ok) throw new Error(res.error || '宿主工具调用失败');
    return res.value;
  };

  // ---- bytes <-> base64（桥只传 JSON 字符串） ----
  const bytesToB64 = (bytes) => {
    let bin = '';
    const chunk = 0x8000;
    for (let i = 0; i < bytes.length; i += chunk) {
      bin += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
    }
    return btoa(bin);
  };
  const b64ToBytes = (b64) => {
    const bin = atob(b64 || '');
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  };
  const toBytes = (v) => {
    if (v instanceof Uint8Array) return v;
    if (v instanceof ArrayBuffer) return new Uint8Array(v);
    if (Array.isArray(v)) return Uint8Array.from(v);
    if (typeof v === 'string') return new TextEncoder().encode(v);
    if (v && typeof v === 'object' && v.type === 'Buffer' && Array.isArray(v.data)) {
      return Uint8Array.from(v.data);
    }
    throw new Error('不支持的 Buffer 参数类型');
  };

  // ---- lx.request：宿主执行 HTTP，回调 (err, resp) ----
  const pendingHttp = new Map();
  let httpSeq = 0;
  const request = (url, options, callback) => {
    if (typeof options === 'function') { callback = options; options = {}; }
    options = options || {};
    const reqId = ++httpSeq;
    pendingHttp.set(reqId, callback);
    let body = options.body;
    const headers = {};
    Object.keys(options.headers || {}).forEach((k) => {
      const v = options.headers[k];
      if (v !== undefined && v !== null) headers[k] = String(v);
    });
    if (typeof URLSearchParams !== 'undefined' && body instanceof URLSearchParams) {
      body = body.toString();
      if (!Object.keys(headers).some((k) => k.toLowerCase() === 'content-type')) {
        headers['Content-Type'] = 'application/x-www-form-urlencoded';
      }
    } else if (body !== undefined && body !== null && typeof body === 'object' &&
        !(body instanceof Uint8Array) && !(body instanceof ArrayBuffer)) {
      body = JSON.stringify(body);
      if (!Object.keys(headers).some((k) => k.toLowerCase() === 'content-type')) {
        headers['Content-Type'] = 'application/json';
      }
    } else if (body instanceof Uint8Array || body instanceof ArrayBuffer) {
      body = { __lxB64: bytesToB64(toBytes(body)) };
    }
    post('http', {
      reqId: reqId,
      url: String(url),
      options: {
        method: options.method || (body !== undefined || options.form || options.formData ? 'POST' : 'GET'),
        headers: headers,
        body: body === undefined ? null : body,
        form: options.form || null,
        formData: options.formData || null,
        timeout: options.timeout || null,
        // 脚本显式要求不跟随重定向时透传（靠 302 Location 取直链的脚本）
        followRedirects: options.followRedirects === false ||
            options.followRedirect === false ? false : null,
      },
    });
    // LX 桌面端返回取消函数；这里删除回调即视为取消（宿主请求仍会跑完但结果丢弃）
    return () => { pendingHttp.delete(reqId); };
  };
  globalThis.__lxHttpDone = (reqId, err, resp) => {
    const cb = pendingHttp.get(reqId);
    if (!cb) return;
    pendingHttp.delete(reqId);
    if (err) { cb(new Error(err), null); return; }
    if (resp && resp.bodyIsJson && typeof resp.body === 'string') {
      try { resp.body = JSON.parse(resp.body); } catch (e) { /* 保持原文 */ }
    }
    cb(null, resp);
  };

  // ---- on / send / 动作分发 ----
  let requestHandler = null;
  const on = (eventName, handler) => {
    if (eventName === 'request') requestHandler = handler;
    return () => { if (requestHandler === handler) requestHandler = null; };
  };
  const send = (eventName, data) => { post(eventName, data); };
  globalThis.__lxDispatch = (payload) => {
    const id = payload.id;
    const fail = (e) => post('result', {
      id: id, ok: false,
      error: String((e && e.message) || e || '脚本执行失败'),
    });
    if (!requestHandler) { fail(new Error('脚本未注册 request 处理器')); return; }
    Promise.resolve()
      .then(() => requestHandler({
        action: payload.action, source: payload.source, info: payload.info,
      }))
      .then((value) => {
        let safe = value === undefined ? null : value;
        // 结果必须可 JSON 序列化（字符串/普通对象/数组），否则明确报错
        try { JSON.stringify(safe); } catch (e) {
          fail(new Error('脚本返回值不可序列化，请返回字符串或普通对象'));
          return;
        }
        post('result', { id: id, ok: true, value: safe });
      })
      .catch(fail);
  };

  // ---- utils（宿主同步实现，见 LxCrypto） ----
  const utils = {
    crypto: {
      md5: (str) => callSync({ op: 'md5', data: String(str) }),
      aesEncrypt: (buffer, mode, key, iv) => b64ToBytes(callSync({
        op: 'aesEncrypt',
        dataB64: bytesToB64(toBytes(buffer)),
        mode: String(mode || 'aes-128-ecb'),
        keyB64: bytesToB64(toBytes(key)),
        ivB64: iv ? bytesToB64(toBytes(iv)) : '',
      })),
      rsaEncrypt: (buffer, key) => b64ToBytes(callSync({
        op: 'rsaEncrypt',
        dataB64: bytesToB64(toBytes(buffer)),
        key: String(key),
      })),
      randomBytes: (size) => b64ToBytes(callSync({
        op: 'randomBytes', size: Math.max(0, Math.min(4096, size | 0)),
      })),
    },
    buffer: {
      from: (data, encoding) => {
        if (typeof data !== 'string') return toBytes(data);
        return b64ToBytes(callSync({
          op: 'bufferFrom', data: data, encoding: String(encoding || 'utf8'),
        }));
      },
      bufToString: (buf, encoding) => callSync({
        op: 'bufToString',
        dataB64: bytesToB64(toBytes(buf)),
        encoding: String(encoding || 'utf8'),
      }),
    },
    zlib: {
      inflate: (buf) => Promise.resolve().then(() => b64ToBytes(callSync({
        op: 'zlibInflate', dataB64: bytesToB64(toBytes(buf)),
      }))),
      deflate: (buf) => Promise.resolve().then(() => b64ToBytes(callSync({
        op: 'zlibDeflate', dataB64: bytesToB64(toBytes(buf)),
      }))),
    },
  };
  utils.buffer.toString = utils.buffer.bufToString;

  globalThis.lx = Object.freeze({
    EVENT_NAMES: Object.freeze({
      request: 'request', inited: 'inited', updateAlert: 'updateAlert',
    }),
    request: request,
    on: on,
    send: send,
    utils: utils,
    env: 'mobile',
    version: '__LX_APP_VERSION__',
    currentScriptInfo: __LX_SCRIPT_INFO_JSON__,
  });

  // ---- 日志与未捕获错误回传宿主（详情页可见，不弹窗） ----
  const stringifyArg = (a) => {
    if (typeof a === 'string') return a;
    try { return JSON.stringify(a); } catch (e) { return String(a); }
  };
  ['log', 'info', 'warn', 'error'].forEach((level) => {
    const orig = console[level] ? console[level].bind(console) : null;
    console[level] = function () {
      const text = Array.prototype.map.call(arguments, stringifyArg).join(' ');
      post('log', { level: level, text: text.slice(0, 1000) });
      if (orig) orig.apply(null, arguments);
    };
  });
  if (typeof globalThis.addEventListener === 'function') {
    globalThis.addEventListener('error', (e) => {
      post('scriptError', { message: String((e && e.message) || '脚本错误') });
    });
    globalThis.addEventListener('unhandledrejection', (e) => {
      const r = e && e.reason;
      post('scriptError', { message: String((r && r.message) || r || '未处理的 Promise 拒绝') });
    });
  }

  // ---- 封死旁路联网与存储：只能走 lx.request ----
  const blocked = (name) => function () {
    throw new Error(name + ' 在音源沙箱中不可用，请使用 lx.request');
  };
  try { globalThis.fetch = blocked('fetch'); } catch (e) { /* 只读则靠宿主拦截 */ }
  try { globalThis.XMLHttpRequest = blocked('XMLHttpRequest'); } catch (e) { }
  try { globalThis.WebSocket = blocked('WebSocket'); } catch (e) { }
  try { globalThis.EventSource = blocked('EventSource'); } catch (e) { }
  try { globalThis.Worker = blocked('Worker'); } catch (e) { }
  ['localStorage', 'sessionStorage', 'indexedDB'].forEach((name) => {
    try {
      Object.defineProperty(globalThis, name, {
        configurable: true,
        get() { throw new Error(name + ' 在音源沙箱中不可用'); },
      });
    } catch (e) { }
  });
})();
