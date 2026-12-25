// Runs one userscript. Kotlin replaces __CONFIG__ and __CODE__ (see PageScripts).
//
// The page shares this JavaScript world, so nothing here may trust it: the bridge only answers
// messages that start with this script's secret token, and everything needed later is captured
// before any page code has run. The token is never put into an object, where a page-defined
// toJSON or setter could read it.
(() => {
  'use strict';
  const cfg = __CONFIG__;
  const token = cfg.token;
  delete cfg.token;
  if (cfg.noFrames && window.top !== window) return;
  const hit = list => list.some(r => new RegExp(r).test(location.href));
  if (!hit(cfg.include) || hit(cfg.exclude)) return;

  const port = window.archBridge;
  if (!port) return;
  const { apply } = Reflect, { stringify, parse } = JSON;
  const post = port.postMessage, on = port.addEventListener;
  const read = Object.getOwnPropertyDescriptor(MessageEvent.prototype, 'data').get;
  const URLs = URL, bytes = Uint8Array, decode = atob, Blobs = Blob, warn = console.error;
  const send = m => apply(post, port, [token + stringify(m)]);
  const waiting = { __proto__: null };
  const commands = { __proto__: null };
  let next = 0;

  apply(on, port, ['message', e => {
    const m = parse(apply(read, e, []));
    if (m.script !== cfg.id) return;
    if (m.command) { const f = commands[m.command]; if (f) f(); return; }
    const w = waiting[m.call];
    if (!w) return;
    delete waiting[m.call];
    w(m);
  }]);

  const values = cfg.values, copy = v => v === undefined ? undefined : parse(stringify(v));
  const GM_getValue = (k, d) => Object.hasOwn(values, k) ? copy(values[k]) : d;
  const GM_setValue = (k, v) => { values[k] = copy(v); send({ op: 'set', key: String(k), value: v === undefined ? null : v }); };
  const GM_deleteValue = k => { delete values[k]; send({ op: 'delete', key: String(k) }); };
  const GM_listValues = () => Object.keys(values);
  const GM_getResourceText = n => cfg.resources[n];
  const GM_getResourceURL = n => 'data:text/plain;charset=utf-8,' + encodeURIComponent(cfg.resources[n] || '');
  const GM_addElement = (a, b, c) => {
    const [parent, tag, attrs] = typeof a === 'string' ? [null, a, b] : [a, b, c];
    const el = document.createElement(tag);
    for (const k in attrs || {}) k === 'textContent' ? el.textContent = attrs[k] : el.setAttribute(k, attrs[k]);
    (parent || document.head || document.documentElement).appendChild(el);
    return el;
  };
  const GM_addStyle = css => GM_addElement('style', { textContent: css });
  const GM_setClipboard = text => send({ op: 'clipboard', text: String(text) });
  const GM_openInTab = (url, o) => send({ op: 'open', url: new URLs(url, location.href).href, background: o === true || !!(o && o.active === false) });
  const GM_download = (a, name) => send({ op: 'download', url: new URLs(typeof a === 'string' ? a : a.url, location.href).href, name: name || a.name || '' });
  const GM_registerMenuCommand = (label, f) => { const id = 'c' + ++next; commands[id] = f; send({ op: 'menu', id, label: String(label) }); return id; };
  const GM_unregisterMenuCommand = id => { delete commands[id]; send({ op: 'unmenu', id }); };
  const GM_log = (...a) => console.log('[' + cfg.info.script.name + ']', ...a);
  const GM_xmlhttpRequest = d => {
    const call = 'r' + ++next;
    let gone = false;
    waiting[call] = m => {
      if (gone) return;
      const r = { status: m.status || 0, statusText: '', responseHeaders: m.headers || '', finalUrl: m.url || '', readyState: 4, context: d.context, error: m.error };
      if (!m.error) {
        if (d.responseType === 'blob' || d.responseType === 'arraybuffer') {
          const raw = decode(m.body), b = new bytes(raw.length);
          for (let i = 0; i < raw.length; i++) b[i] = raw.charCodeAt(i);
          r.response = d.responseType === 'blob' ? new Blobs([b], { type: m.type || '' }) : b.buffer;
        } else {
          r.responseText = r.response = m.body;
          if (d.responseType === 'json') try { r.response = parse(m.body); } catch (e) { r.response = null; }
          if (d.responseType === 'document') r.response = new DOMParser().parseFromString(m.body, 'text/html');
        }
      }
      const f = m.error ? d.onerror : d.onload;
      if (f) f.call(r, r);
      if (d.onloadend) d.onloadend.call(r, r);
    };
    const headers = {};
    for (const k in d.headers || {}) headers[k] = String(d.headers[k]);
    send({ op: 'request', call, url: new URLs(d.url, location.href).href, method: d.method || 'GET', headers,
      data: d.data == null ? null : String(d.data), binary: d.responseType === 'blob' || d.responseType === 'arraybuffer' });
    return { abort() { gone = true; if (d.onabort) d.onabort(); } };
  };
  const GM_info = cfg.info;
  const later = f => async (...a) => f(...a);
  const GM = {
    info: GM_info, getValue: later(GM_getValue), setValue: later(GM_setValue), deleteValue: later(GM_deleteValue),
    listValues: later(GM_listValues), addStyle: later(GM_addStyle), addElement: later(GM_addElement),
    setClipboard: later(GM_setClipboard), openInTab: later(GM_openInTab), registerMenuCommand: later(GM_registerMenuCommand),
    getResourceUrl: later(GM_getResourceURL), log: GM_log,
    xmlHttpRequest: d => new Promise((ok, no) => GM_xmlhttpRequest({ ...d,
      onload(r) { if (d.onload) d.onload(r); ok(r); }, onerror(r) { if (d.onerror) d.onerror(r); no(r); } })),
  };

  const run = () => {
    try {
      (function (GM, GM_info, GM_getValue, GM_setValue, GM_deleteValue, GM_listValues, GM_getResourceText, GM_getResourceURL,
        GM_addElement, GM_addStyle, GM_setClipboard, GM_openInTab, GM_download, GM_registerMenuCommand, GM_unregisterMenuCommand,
        GM_log, GM_xmlhttpRequest, unsafeWindow) { __CODE__
      }).call(window, GM, GM_info, GM_getValue, GM_setValue, GM_deleteValue, GM_listValues, GM_getResourceText, GM_getResourceURL,
        GM_addElement, GM_addStyle, GM_setClipboard, GM_openInTab, GM_download, GM_registerMenuCommand, GM_unregisterMenuCommand,
        GM_log, GM_xmlhttpRequest, window);
    } catch (e) { warn('Userscript "' + GM_info.script.name + '" failed:', e); }
  };
  if (cfg.runAt === 'document-start') run();
  else if (document.readyState !== 'loading') run();
  else document.addEventListener('DOMContentLoaded', () => cfg.runAt === 'document-idle' ? setTimeout(run, 0) : run(), { once: true });
})();
