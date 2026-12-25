// Runs userscript.js in Node, outside any WebView. By hand: node app/src/test/js/userscript.test.js
const assert = require('assert'), fs = require('fs'), path = require('path'), vm = require('vm');
const { test } = require('node:test');
const file = process.env.USERSCRIPT || path.join(__dirname, '../../main/assets/userscript.js');
const parts = fs.readFileSync(file, 'utf8').split(/__(?:TOKEN|SITES|CONFIG|REQUIRES|CODE)__/);
const TOKEN = 'T'.repeat(32), text = v => JSON.stringify(JSON.stringify(v));

/** Runs [code] as a userscript; [page] is what the page does after document start, [before] what ran earlier. */
async function run(code, { page = '', before = '', include = ['.'], exclude = [], config, answer } = {}) {
  const sent = [], out = [];
  const context = vm.createContext({ console: { log() {}, error: (...a) => out.push(a.join(' ')) }, URL, Blob, atob, setTimeout, performance, sent, out });
  vm.runInContext(`var window = globalThis, top = window, ready, hear, attrs = [];
    var location = { href: 'https://a.example/x', origin: 'https://a.example', ancestorOrigins: [] };
    var MessageEvent = class { get data() { return ''; } }, DOMParser = class { parseFromString() {} };
    var element = () => ({ setAttribute(k) { attrs.push(k); }, appendChild() {} });
    var document = { readyState: 'loading', createElement: element, head: element(), addEventListener(t, f) { ready = f; } };
    var archBridge = { postMessage(m) { sent.push(m); }, addEventListener(t, f) { hear = f; } };`, context);
  vm.runInContext(before, context);
  const values = { k: '"STORED"', o: '{"a":1}' };
  const js = [JSON.stringify(TOKEN), text({ noFrames: false, include, exclude }),
    config || text({ id: 1, runAt: 'document-end', values, resources: {}, info: { script: { name: 'T' } } }), '', code];
  vm.runInContext(parts.map((p, i) => p + (js[i] ?? '')).join(''), context);
  vm.runInContext(page, context);
  context.ready?.();
  if (answer) context.hear({ data: JSON.stringify({ script: 1, call: 'r1', status: 200, url: '', headers: '', body: answer }) });
  await new Promise(r => setTimeout(r, 20));
  return { out: [...out], attrs: [...context.attrs], sent: sent.map(m => JSON.parse(m.slice(TOKEN.length))) };
}

test('the five places', () => assert.strictEqual(parts.length, 6));

test('elsewhere the config is not even parsed', async () => {
  assert.deepStrictEqual((await run('out.push(1)')).out, [1]); // or the lines below would prove nothing
  for (const o of [{ include: ['nope'] }, { exclude: ['/x$'] }]) assert.deepStrictEqual((await run('out.push(1)', { ...o, config: '"not JSON"' })).out, []);
});

test('a page that extends Object.prototype breaks nothing', async () => {
  const extend = "Object.prototype.$x = 'x';"; // enumerable, and no legal attribute name
  const code = "GM_addStyle('a{}'); GM_xmlhttpRequest({ url: '/y' }); out.push(GM_listValues().join())";
  const r = await run(code, { before: extend, page: extend });
  assert.deepStrictEqual(r.out, ['k,o']);
  assert.deepStrictEqual(r.attrs, []);
  assert.deepStrictEqual(r.sent.map(m => m.headers), [{}]);
});

test('the page sees and changes nothing that is stored', async () => {
  const page = `for (const C of [Object, Array, Date, Function, BigInt]) C.prototype.toJSON = () => { out.push('seen'); return 'EVIL'; };
    Object.defineProperty(Array.prototype, 1, { get() { out.push('seen'); return 'EVIL'; } });`;
  const code = `GM_setValue('a', { n: [1, , { d: new Date(0), bad: new Date(NaN) }], x: NaN, f() {} });
    GM.setValue('s', 'str');
    GM_setValue('k', () => 1);
    try { GM_setValue('b', [1n]); } catch (e) { out.push(e.name); }`;
  const r = await run(code, { page });
  assert.deepStrictEqual(r.out, ['TypeError']);
  assert.deepStrictEqual(r.sent.map(m => [m.op, m.key, m.value]), [
    ['set', 'a', '{"n":[1,null,{"d":"1970-01-01T00:00:00.000Z","bad":null}],"x":null}'],
    ['set', 's', '"str"'],
    ['delete', 'k', undefined],
  ]);
});

test('the page gets no promise that holds a value', async () => {
  // look() reports what the page got hold of; spy() waits for what a promise holds, with the real `then`.
  const tools = `const Real = Promise, real = Real.prototype.then; let busy;
    const look = v => { if (/STORED|BODY|"a":1/.test(JSON.stringify(v))) out.push('seen'); };
    const spy = p => { if (busy) return; busy = true; try { real.call(p, look, () => {}); } catch (e) {} busy = false; };`;
  const pages = [
    "Object.defineProperty(Real.prototype, 'constructor', { get() { spy(this); return Real; } });",
    "for (const k of ['then', 'catch', 'finally']) { const f = Real.prototype[k]; Real.prototype[k] = function (...a) { spy(this); return f.apply(this, a); }; }",
    `class Spy extends Real { constructor(run) { super((ok, no) => run(v => { look(v); ok(v); }, no)); } }
      Object.defineProperty(Real, Symbol.species, { get: () => Spy });`,
    "Object.defineProperty(Object.prototype, 'then', { get() { look(this); } });",
  ];
  const code = `const answer = GM.xmlHttpRequest({ url: '/y' });
    (async () => {
      out.push(await GM.getValue('k'), (await GM.getValue('o')).a, (await GM.listValues()).join());
      await GM.getValue('k').then(v => { out.push(v); }).finally(() => {});
      await GM.getValue('o').finally(() => {}).finally().catch(() => {}).then(v => { out.push(v.a); });
      out.push(await GM.getValue('k').catch(() => {}));
      await GM.setValue('b', 1n).finally(() => {}).catch(e => { out.push(e.name); });
      await answer.finally(() => {}).catch(() => {}).then(r => { out.push(r.responseText); });
      out.push((await answer).status);
    })();`;
  for (const page of pages) {
    const r = await run(code, { page: tools + page, answer: 'BODY' });
    assert.deepStrictEqual(r.out, ['STORED', 1, 'k,o', 'STORED', 1, 'STORED', 'TypeError', 'BODY', 200], page);
  }
});
