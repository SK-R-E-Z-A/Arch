// Runs one userscript. PageScripts.wrap() fills in the four places marked with two underscores.
//
// The page shares this JavaScript world and may replace any built-in after document start, or watch
// what is handed to one. So:
// - Whatever is needed later is captured now, while nothing of the page has run, and called through
//   `free`, so that the page runs no code of its own between this script and the bridge.
// - The bridge only answers messages that start with this script's token. The token is a local string:
//   it is in no object, argument or function the page can get hold of.
// - Messages have no prototype, or a toJSON on Object.prototype could rewrite them.
// - This part is strict, so f.caller and f.arguments stop here. The userscript itself is not: most
//   expect sloppy mode. It gets the GM functions as variables, because the arguments of a sloppy
//   function can be read by any page function that it calls.
// What a script puts into the page, or passes to page code, the page can see. That is inherent to a shared world.
{
let GM, GM_info, GM_getValue, GM_setValue, GM_deleteValue, GM_listValues, GM_getResourceText, GM_getResourceURL,
  GM_addElement, GM_addStyle, GM_setClipboard, GM_openInTab, GM_download, GM_registerMenuCommand,
  GM_unregisterMenuCommand, GM_log, GM_xmlhttpRequest, unsafeWindow;
(user => {
  'use strict';
  // Two ways a page can have its hands on this window before this line; both checks use only syntax and
  // properties that no page can redefine.
  // 1. document.open() makes WebView run all of this again. PageScripts locks the bridge's name to undefined
  //    after the first run, so there is none the second time.
  // 2. A same-origin parent can prepare the window of a new frame: its built-ins survive the navigation from
  //    about:blank. "null" can hide such a parent (referrerpolicy) or such a frame (about:blank, srcdoc).
  const port = window.archBridge;
  if (!port) return;
  if (window.top !== window) {
    const parent = location.ancestorOrigins[0], own = location.origin;
    if (!parent || parent === 'null' || own === 'null' || parent === own) return;
  }

  const token = __TOKEN__;
  const { apply, defineProperty: define } = Reflect, { stringify, parse } = JSON, { keys, getOwnPropertyDescriptor: described } = Object;
  const { bind, call } = Function.prototype;
  const free = f => apply(bind, call, [f]); // free(f)(self, ...args) is f.call(self, ...args), without looking up `call`
  const hasOwn = free(Object.prototype.hasOwnProperty); // Object.hasOwn is newer than the bridge
  const cfg = parse(__CONFIG__);
  if (cfg.noFrames && window.top !== window) return;
  const hit = list => list.some(r => { try { return new RegExp(r).test(location.href); } catch (e) { return false; } });
  if (!hit(cfg.include) || hit(cfg.exclude)) return;

  const post = free(port.postMessage), codeAt = free(''.charCodeAt), hrefOf = free(described(URL.prototype, 'href').get);
  const dataOf = free(described(MessageEvent.prototype, 'data').get);
  const URLs = URL, Bytes = Uint8Array, Buffers = ArrayBuffer, decode = atob, Blobs = Blob, Promises = Promise, encode = encodeURIComponent;
  const Parser = DOMParser, parseHtml = free(DOMParser.prototype.parseFromString);
  const { log, error: warn } = console, wait = setTimeout;
  const doc = `${performance.timeOrigin}`; // tells this document from the next one in the same tab
  const send = m => post(port, token + stringify(m));
  const own = (o, k) => o != null && hasOwn(o, k) ? o[k] : undefined;
  const absolute = url => hrefOf(new URLs(url, location.href));
  const waiting = { __proto__: null }, commands = { __proto__: null }, values = { __proto__: null };
  for (const k in cfg.values) values[k] = cfg.values[k]; // JSON texts
  let next = 0;

  apply(port.addEventListener, port, ['message', e => {
    // WebView passes a plain object with its own `data`; a real MessageEvent needs the untouched getter.
    const m = parse(hasOwn(e, 'data') ? e.data : dataOf(e));
    if (m.script !== cfg.id) return;
    const command = own(m, 'command');
    if (command) { const f = commands[command]; if (f) f(); return; }
    const w = waiting[m.call];
    delete waiting[m.call];
    if (w) w(m);
  }]);

  GM_info = cfg.info;
  unsafeWindow = window;
  GM_getValue = (k, d) => { const v = values[k]; return v === undefined ? d : parse(v); };
  GM_setValue = (k, v) => {
    const key = `${k}`, text = stringify(v);
    if (text === undefined) return GM_deleteValue(key);
    values[key] = text;
    send({ __proto__: null, op: 'set', key, value: text });
  };
  GM_deleteValue = k => { const key = `${k}`; delete values[key]; send({ __proto__: null, op: 'delete', key }); };
  GM_listValues = () => keys(values);
  GM_getResourceText = n => own(cfg.resources, n);
  GM_getResourceURL = n => 'data:text/plain;charset=utf-8,' + encode(own(cfg.resources, n) || '');
  GM_addElement = (a, b, c) => {
    const short = typeof a === 'string', attrs = short ? b : c;
    const el = document.createElement(short ? a : b);
    for (const k in attrs || {}) k === 'textContent' ? el.textContent = attrs[k] : el.setAttribute(k, attrs[k]);
    ((short ? null : a) || document.head || document.documentElement).appendChild(el);
    return el;
  };
  GM_addStyle = css => GM_addElement('style', { textContent: css });
  GM_setClipboard = text => send({ __proto__: null, op: 'clipboard', text: `${text}` });
  GM_openInTab = (url, o) => {
    send({ __proto__: null, op: 'open', url: absolute(url), background: o === true || own(o, 'active') === false });
    return { closed: false, close() {} };
  };
  GM_download = (a, b) => {
    const short = typeof a === 'string', name = short ? b : own(a, 'name');
    send({ __proto__: null, op: 'download', url: absolute(short ? a : own(a, 'url')), name: `${name || ''}` });
  };
  GM_registerMenuCommand = (label, f) => {
    const id = 'c' + ++next;
    commands[id] = f;
    send({ __proto__: null, op: 'menu', id, doc, label: `${label}` });
    return id;
  };
  GM_unregisterMenuCommand = id => { delete commands[id]; send({ __proto__: null, op: 'unmenu', id: `${id}`, doc }); };
  GM_log = text => log('[' + cfg.info.script.name + ']', text);
  GM_xmlhttpRequest = d => {
    const call = 'r' + ++next, type = own(d, 'responseType'), binary = type === 'blob' || type === 'arraybuffer';
    const tell = (name, r) => { const f = own(d, name); if (f) apply(f, r, [r]); };
    waiting[call] = m => {
      // Own `then`: a promise resolved with r must not run a `then` that the page put on Object.prototype.
      const error = own(m, 'error');
      const r = {
        status: m.status || 0, statusText: '', responseHeaders: m.headers || '', finalUrl: m.url || '', readyState: 4,
        context: own(d, 'context'), error, response: undefined, responseText: undefined, then: undefined,
      };
      if (!error) {
        if (binary) {
          const raw = decode(m.body), buffer = new Buffers(raw.length), b = new Bytes(buffer);
          for (let i = 0; i < raw.length; i++) b[i] = codeAt(raw, i);
          r.response = type === 'blob' ? new Blobs([b], { type: m.type || '' }) : buffer;
        } else {
          r.response = r.responseText = m.body;
          if (type === 'json') try { r.response = parse(m.body); } catch (e) { r.response = null; }
          if (type === 'document') r.response = parseHtml(new Parser(), m.body, 'text/html');
        }
      }
      tell(error ? 'onerror' : 'onload', r);
      tell('onloadend', r);
    };
    const headers = { __proto__: null }, given = own(d, 'headers'), data = own(d, 'data');
    for (const k in given || {}) if (hasOwn(given, k)) headers[k] = `${given[k]}`;
    send({
      __proto__: null, op: 'request', call, url: absolute(own(d, 'url')), method: `${own(d, 'method') || 'GET'}`, headers,
      data: data == null ? null : `${data}`, binary,
    });
    return { abort() { if (waiting[call]) { delete waiting[call]; tell('onabort', {}); } } };
  };
  // A promise asks its value for `then`, and Object.prototype.then may be the page's: it would be handed stored values.
  const later = f => async (a, b, c) => {
    const v = f(a, b, c);
    if (v && typeof v === 'object' && !hasOwn(v, 'then')) define(v, 'then', { __proto__: null, value: undefined, writable: true, configurable: true });
    return v;
  };
  GM = {
    info: GM_info, getValue: later(GM_getValue), setValue: later(GM_setValue), deleteValue: later(GM_deleteValue),
    listValues: later(GM_listValues), addStyle: later(GM_addStyle), addElement: later(GM_addElement),
    setClipboard: later(GM_setClipboard), openInTab: later(GM_openInTab), registerMenuCommand: later(GM_registerMenuCommand),
    unregisterMenuCommand: later(GM_unregisterMenuCommand), download: later(GM_download), log: GM_log,
    getResourceText: later(GM_getResourceText), getResourceUrl: later(GM_getResourceURL),
    xmlHttpRequest: d => new Promises((ok, no) => GM_xmlhttpRequest({
      ...d,
      onload(r) { const f = own(d, 'onload'); if (f) f(r); ok(r); },
      onerror(r) { const f = own(d, 'onerror'); if (f) f(r); no(r); },
      onabort(r) { const f = own(d, 'onabort'); if (f) f(r); no(r); },
    })),
  };

  const run = () => {
    try { apply(user, window, []); } catch (e) { warn('Userscript "' + cfg.info.script.name + '" failed:', e); }
  };
  if (cfg.runAt === 'document-start' || document.readyState !== 'loading') run();
  else document.addEventListener('DOMContentLoaded', () => cfg.runAt === 'document-idle' ? wait(run, 0) : run(), { once: true });
})(function () {
;__REQUIRES__
return (() => {
__CODE__
})();
});
}
