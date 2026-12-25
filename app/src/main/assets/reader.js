// Reader mode. Value: "on" (page replaced), "already" or "none" (no article, page untouched).
//
// The article is rebuilt from text and a short list of tags and attributes; no node of the page is
// moved or cloned. It is built in an inert document, so nothing loads before we know it is an article.
(() => {
  'use strict';
  let swapping = false;
  try {
    const KEY = Symbol.for('arch-reader');
    if (document[KEY]) return 'already';
    const html = document.documentElement, page = document.body;
    if (!page || html.localName !== 'html') return 'none';

    const words = s => new Set(s.split(' '));
    const KEEP = words('h1 h2 h3 h4 h5 h6 p ul ol li dl dt dd blockquote pre code table caption thead tbody tfoot tr td th ' +
      'figure figcaption img a em strong b i sub sup br hr time video audio mark kbd samp var s del ins u small q cite abbr ruby rt rp bdi bdo');
    const DROP = words('script style noscript template iframe frame object embed applet svg math canvas button input select textarea ' +
      'option progress meter nav aside dialog link meta title map');
    const TABLE = words('table caption thead tbody tfoot tr td th');
    const BLOCK = 'p,div,ul,ol,dl,li,blockquote,pre,table,figure,h1,h2,h3,h4,h5,h6,hr,video';
    const ROLES = /^(navigation|complementary|contentinfo|search|dialog|alertdialog|menu|menubar|toolbar|tablist|banner)$/;
    const NOISE = new RegExp('(^|[\\s_-])(ads?|adsbygoogle|adslot|advert\\w*|sponsor\\w*|promo\\w*|share|sharing|shares|sharebar|social|related|' +
      'recommend\\w*|newsletter|subscribe|subscription|signup|cookies?|consent|gdpr|popup|modal|overlay|sidebar|nav|navbar|navigation|menu|' +
      'breadcrumbs?|footer|pagination|pager|toolbar|widget|outbrain|taboola|editsection|noprint)(?=$|[\\s_-])', 'i');
    const COMMENTS = /(^|[\s_-])(comments?|commentlist|disqus\w*|respond)(?=$|[\s_-])/i;
    const GOOD = /(^|[\s_-])(article|articlebody|body|content|entry|hentry|main|post|story|text|blog)(?=$|[\s_-])/i;

    const attr = (el, name) => el.getAttribute(name) || '';
    const clean = s => (s || '').replace(/\s+/g, ' ').trim();
    // Chinese and Japanese say more per character
    const size = s => s.length + 2 * (s.match(/[\u3040-\u30ff\u3400-\u9fff]/g) || []).length;
    const add = (map, key, n) => map.set(key, (map.get(key) || 0) + n);
    const style = (map => el => map.get(el) || (map.set(el, getComputedStyle(el)), map.get(el)))(new Map());

    // ---- where the text is ----

    const total = new Map(); // element -> size of all paragraphs in it
    const blocks = [];
    for (const el of page.parentNode.querySelectorAll('p,pre,body,div,section,article,main,li,td,dd,blockquote,span,font,center')) {
      const para = el.localName === 'p' || el.localName === 'pre';
      if (!para && el.closest('p,pre')) continue;
      let text = '';
      if (para) text = el.textContent;
      else for (const n of el.childNodes) if (n.nodeType === 3) text += n.data;
      text = clean(text);
      const length = size(text);
      if (length < 25) continue;
      blocks.push({ el, para, text, length });
      for (let a = el; a; a = a.parentElement) add(total, a, length);
    }

    const hidden = el => {
      const s = style(el);
      if (s.display === 'none' || s.visibility === 'hidden' || s.visibility === 'collapse') return true;
      if (s.position !== 'absolute' && s.position !== 'fixed') return false;
      const r = el.getBoundingClientRect(); // text for screen readers only, or pushed off the page
      return r.width <= 1 || r.height <= 1 || r.right + scrollX <= 0 || r.bottom + scrollY <= 0;
    };
    const noise = el => {
      const tag = el.localName;
      if (el === page || el === html) return false;
      if (DROP.has(tag) || ROLES.test(attr(el, 'role')) || (tag === 'footer' && !el.closest('blockquote'))) return true;
      if (el.hasAttribute('hidden') || (tag !== 'img' && (attr(el, 'aria-hidden') === 'true' || hidden(el)))) return true;
      const names = (attr(el, 'class') + ' ' + attr(el, 'id')).replace(/([a-z])([A-Z])/g, '$1-$2');
      const comments = COMMENTS.test(names);
      if (!comments && !NOISE.test(names) && style(el).position !== 'fixed') return false;
      // a wrapper such as "content-with-sidebar" is not a sidebar
      if (tag === 'main' || el.querySelector('h1,main,[itemprop=articleBody]')) return false;
      return comments || (total.get(el) || 0) * 2 < (total.get(page) || 0);
    };
    const known = new Map();
    const skip = el => {
      if (!known.has(el)) known.set(el, noise(el));
      return known.get(el);
    };
    const outside = new Map(); // element -> it or a parent is skipped
    const lost = el => {
      if (!el) return false;
      if (!outside.has(el)) outside.set(el, skip(el) || lost(el.parentElement));
      return outside.get(el);
    };

    // ---- scoring ----

    const score = new Map(), prose = new Map(), links = new Map();
    for (const { el, para, text, length } of blocks) {
      if (lost(el)) continue;
      for (let a = el; a; a = a.parentElement) add(prose, a, length);
      // text split by <br> right in a container: the container itself is the candidate
      const own = !para && (el === page || !!el.querySelector('br,p,div,ul,h2,h3'));
      const points = 1 + (text.match(/[,\u060c\u3001\uff0c]/g) || []).length + Math.min(length / 100, own ? 30 : 3);
      let a = own ? el : el.parentElement;
      for (let level = 0; a && a !== html && level < 5; level++, a = a.parentElement) add(score, a, points / (level < 2 ? level + 1 : level * 3));
    }
    for (const a of page.querySelectorAll('a')) {
      const n = size(clean(a.textContent));
      if (n && !lost(a)) for (let p = a; p; p = p.parentElement) add(links, p, n);
    }
    const density = el => Math.min(1, (links.get(el) || 0) / Math.max(prose.get(el) || 0, 1));
    let top = null, best = 0;
    for (const [el, points] of score) {
      let n = points * (1 - density(el));
      if (attr(el, 'itemprop') === 'articleBody') n *= 1.5;
      else if (el.localName === 'article' || el.localName === 'main') n *= 1.25;
      if (GOOD.test(attr(el, 'class') + ' ' + attr(el, 'id'))) n *= 1.2;
      score.set(el, n);
      if (n > best) { best = n; top = el; }
    }
    if (!top) return 'none';
    // the winner was one section of several
    while (top !== page && prose.get(top) < 0.6 * prose.get(top.parentElement)) top = top.parentElement;

    const parts = top === page ? [page] : [...top.parentElement.children].filter(el => el === top || (!lost(el) && (
      (score.get(el) || 0) >= Math.max(10, best * 0.2) || el.localName === 'figure' ||
      (el.localName === 'p' && size(clean(el.textContent)) > 80 && density(el) < 0.25))));

    // ---- title ----

    const meta = (...names) => {
      for (const n of names) {
        const m = document.querySelector(`meta[property="${n}"],meta[name="${n}"]`);
        const v = m && clean(attr(m, 'content'));
        if (v) return v;
      }
      return '';
    };
    const site = meta('og:site_name') || location.hostname.replace(/^www\./, '');
    const reference = meta('og:title') || clean(document.title);
    const same = s => clean(s).toLowerCase();
    const heads = [...page.querySelectorAll('h1')].filter(h => !lost(h)).map(h => clean(h.textContent)).filter(t => t && same(t) !== same(site));
    const title = heads.filter(t => same(reference).includes(same(t)) || same(t).includes(same(reference))).sort((a, b) => b.length - a.length)[0] ||
      reference || heads[0] || site;
    const writer = document.querySelector('[itemprop=author],[rel=author],.byline,.author');
    const byline = [meta('author'), writer && !lost(writer) ? clean(writer.textContent) : ''].find(s => s && s.length < 100 && !/^https?:/.test(s)) || '';

    // ---- the clean copy ----

    const inert = document.implementation.createHTMLDocument('');
    const make = (tag, text) => {
      const el = inert.createElement(tag);
      if (text) el.textContent = text;
      return el;
    };
    const resolve = (url, allowed) => {
      try {
        const u = new URL(url.trim(), document.baseURI).href;
        return url.trim() && allowed.test(u) ? u : '';
      } catch (e) { return ''; }
    };
    const WEB = /^https?:/i, LINK = /^(https?|mailto):/i, IMAGE = /^(https?:|data:image\/)/i;

    // the smallest image that is still sharp on this screen, else the biggest
    const fromSet = set => {
      const want = Math.min(innerWidth, 800) * Math.min(devicePixelRatio || 1, 2);
      const list = [...set.slice(0, 20000).matchAll(/(\S*[^,\s])(?:\s+([\d.]+)([wx])[^,]*)?\s*(?:,|$)/g)]
        .map(m => ({ url: m[1], width: m[3] === 'w' ? +m[2] : (+m[2] || 1) * innerWidth })).sort((a, b) => a.width - b.width);
      const hit = list.find(c => c.width >= want) || list[list.length - 1];
      return hit ? hit.url : '';
    };
    const image = el => {
      const lazy = [fromSet(attr(el, 'data-srcset') || attr(el, 'data-lazy-srcset')), attr(el, 'data-src'), attr(el, 'data-lazy-src'), attr(el, 'data-original')];
      const sources = el.parentElement && el.parentElement.localName === 'picture' ? [...el.parentElement.querySelectorAll('source')]
        .filter(s => !/avif|jxl/.test(attr(s, 'type')) && (!attr(s, 'media') || matchMedia(attr(s, 'media')).matches)) : [];
      const early = sources.map(s => fromSet(attr(s, 'data-srcset')));
      const real = [...lazy, ...early].some(Boolean);
      const w = attr(el, 'width'), h = attr(el, 'height');
      if ((w && parseFloat(w) <= 2) || (h && parseFloat(h) <= 2) || (!real && el.naturalWidth && (el.naturalWidth <= 2 || el.naturalHeight <= 2))) return null;
      const src = [...lazy, ...early, el.currentSrc || '', ...sources.map(s => fromSet(attr(s, 'srcset'))), fromSet(attr(el, 'srcset')), attr(el, 'src')]
        .map(u => resolve(u, IMAGE)).find(u => u && !(u.startsWith('data:') && u.length < 400)); // short data: images are placeholders
      if (!src) return null;
      const img = make('img');
      img.setAttribute('loading', 'lazy');
      img.setAttribute('alt', attr(el, 'alt'));
      if (/^\d+$/.test(w) && /^\d+$/.test(h)) { img.setAttribute('width', w); img.setAttribute('height', h); }
      img.setAttribute('src', src);
      return img;
    };
    const media = el => {
      const out = make(el.localName);
      const urls = [...new Set([attr(el, 'src'), ...[...el.querySelectorAll('source')].map(s => attr(s, 'src'))].map(u => resolve(u, WEB)).filter(Boolean))];
      if (!urls.length) return null;
      out.setAttribute('controls', '');
      out.setAttribute('preload', 'metadata');
      if (el.localName === 'video') {
        out.setAttribute('playsinline', '');
        const poster = resolve(attr(el, 'poster'), WEB);
        if (poster) out.setAttribute('poster', poster);
      }
      for (const url of urls) out.appendChild(make('source')).setAttribute('src', url);
      return out;
    };
    const copyAttrs = (el, out, tag) => {
      const put = (name, ok) => { const v = attr(el, name); if (v && ok.test(v)) out.setAttribute(name, v); };
      put('id', /^\S{1,200}$/); // so that footnote links still work
      put('dir', /^(ltr|rtl|auto)$/i);
      put('lang', /^[\w-]{1,35}$/);
      if (tag === 'time') put('datetime', /^[\w:.+\- ]{1,40}$/);
      if (tag === 'td' || tag === 'th') { put('colspan', /^\d{1,3}$/); put('rowspan', /^\d{1,4}$/); }
      if (tag === 'ol') { put('start', /^-?\d{1,6}$/); if (el.hasAttribute('reversed')) out.setAttribute('reversed', ''); }
      if (tag === 'li') put('value', /^-?\d{1,6}$/);
    };
    const layouts = new Map();
    const layout = t => { // a table that only arranges the page
      if (t && !layouts.has(t)) layouts.set(t, /^(presentation|none)$/.test(attr(t, 'role')) ||
        (!t.querySelector('th,caption') && (!!t.querySelector('table') || t.rows.length < 2 || [...t.rows].every(r => r.cells.length < 2))));
      return !t || layouts.get(t);
    };
    const filled = el => !!el.textContent.trim() || !!el.querySelector('img,video,audio');

    const copy = (node, to) => {
      if (node.nodeType === 3) { to.appendChild(inert.createTextNode(node.data)); return; }
      if (node.nodeType !== 1 || skip(node) || (node === writer && clean(node.textContent) === byline)) return;
      let tag = node.localName;
      if (tag === 'br' || tag === 'hr') { to.appendChild(make(tag)); return; }
      if (tag === 'img' || tag === 'video' || tag === 'audio') {
        const el = tag === 'img' ? image(node) : media(node);
        if (el) to.appendChild(el);
        return;
      }
      if (tag === 'pre') { // innerText keeps the lines of code viewers that use one block per line
        const pre = make('pre', node.innerText);
        if (filled(pre)) to.appendChild(pre);
        return;
      }
      const href = tag === 'a' ? resolve(attr(node, 'href'), LINK) : '';
      if (KEEP.has(tag) && !(tag === 'a' && !href) && !(TABLE.has(tag) && layout(node.closest('table')))) {
        if (tag === 'h1') tag = 'h2';
        const el = make(tag);
        copyAttrs(node, el, tag);
        if (href) el.setAttribute('href', href);
        for (const n of node.childNodes) copy(n, el);
        if (!filled(el) && tag !== 'td' && tag !== 'th') return;
        if (tag === 'h2' && same(el.textContent) === same(title)) return; // shown above already
        if (tag === 'table') { const box = make('div'); box.className = 'scroll'; box.appendChild(el); to.appendChild(box); }
        else to.appendChild(el);
        return;
      }
      if (/^(inline|contents)/.test(style(node).display)) { for (const n of node.childNodes) copy(n, to); return; }
      // some other block: a paragraph if it holds text only, else just its content
      let box = make('div');
      for (const n of node.childNodes) copy(n, box);
      if (!filled(box)) return;
      const loose = [...box.childNodes].some(n => n.nodeType === 3 ? n.data.trim() : !n.matches(BLOCK));
      if (loose && !box.querySelector(BLOCK)) { const p = make('p'); p.append(...box.childNodes); box = p; }
      if (attr(node, 'dir')) copyAttrs(node, box, '');
      loose || box.hasAttribute('dir') ? to.appendChild(box) : to.append(...box.childNodes);
    };
    const article = make('article');
    for (const el of parts) copy(el, article);

    // ---- is it an article at all? ----

    const text = clean(article.textContent), length = size(text);
    let linked = 0, headlines = 0;
    for (const a of article.querySelectorAll('a')) {
      const own = clean(a.textContent);
      linked += size(own);
      if (own.length >= 15 && own.length >= 0.8 * clean(a.parentNode.textContent).length) headlines++;
    }
    const headings = [...article.querySelectorAll('h2,h3,h4')];
    const teasers = headings.filter(h => h.closest('a') ||
      [...h.querySelectorAll('a')].some(a => clean(a.textContent).length >= 0.8 * clean(h.textContent).length)).length;
    if (length - linked < 400 || linked > 0.5 * length || headlines * 200 > length || (teasers >= 3 && teasers * 2 >= headings.length)) return 'none';

    // ---- swap ----

    const sheet = new CSSStyleSheet();
    sheet.replaceSync(`
      :root { color-scheme: light dark; --bg: #fff; --fg: #161616; --dim: #5f5f5f; --line: #ddd; --soft: #f3f3f3; --link: #c40812 }
      @media (prefers-color-scheme: dark) { :root { --bg: #0a0a0a; --fg: #f5f5f5; --dim: #a0a0a0; --line: #2c2c2c; --soft: #161616; --link: #ff5a61 } }
      html { background: var(--bg); -webkit-text-size-adjust: 100% }
      body { margin: 0; background: var(--bg); color: var(--fg); font: 18px/1.6 system-ui, sans-serif; overflow-wrap: break-word }
      main { max-width: 42em; margin: 0 auto; padding: 24px 20px 64px; box-sizing: border-box }
      header { border-bottom: 1px solid var(--line); margin-bottom: 1.5em; padding-bottom: 1em }
      h1 { font-size: 1.6em } h2 { font-size: 1.3em } h3 { font-size: 1.15em } h4, h5, h6 { font-size: 1em }
      h1, h2, h3, h4, h5, h6 { line-height: 1.25; margin: 1.4em 0 .5em } header h1 { margin: .2em 0 .4em }
      .dim, figcaption, caption { color: var(--dim); font-size: .85em }
      p, ul, ol, dl, blockquote, pre, figure, .scroll { margin: 0 0 1em }
      a { color: var(--link) }
      img, video { max-width: 100%; height: auto } audio { width: 100% }
      figure img, p > img:only-child { display: block; margin: 0 auto }
      blockquote { border-inline-start: 3px solid var(--link); padding-inline-start: 1em; margin-inline: 0 }
      ul, ol { padding-inline-start: 1.4em }
      pre, .scroll { overflow-x: auto } pre { background: var(--soft); padding: 12px; border-radius: 8px; line-height: 1.45; direction: ltr; text-align: left }
      pre, code, kbd, samp { font-family: monospace; font-size: .9em }
      table { border-collapse: collapse } td, th { border: 1px solid var(--line); padding: .35em .6em; text-align: start; vertical-align: top; overflow-wrap: normal }
      hr { border: 0; border-top: 1px solid var(--line); margin: 2em 0 }`);
    const head = make('head'), body = make('body'), main = make('main'), header = make('header');
    head.appendChild(make('meta')).setAttribute('charset', 'utf-8');
    const viewport = head.appendChild(make('meta'));
    viewport.setAttribute('name', 'viewport');
    viewport.setAttribute('content', 'width=device-width, initial-scale=1');
    head.appendChild(make('title', document.title));
    const lines = [['div', site], ['h1', title], ['div', byline]];
    for (const [tag, line] of lines) if (line) header.appendChild(make(tag, line)).className = tag === 'div' ? 'dim' : '';
    main.append(header, article);
    body.appendChild(main);
    const lang = attr(html, 'lang') || attr(page, 'lang'), dir = style(top).direction;

    swapping = true;
    document[KEY] = 1;
    for (const m of document.querySelectorAll('video,audio')) try { m.pause(); } catch (e) { /* the page's own element class */ }
    for (const a of [...html.attributes]) html.removeAttribute(a.name);
    if (lang) html.setAttribute('lang', lang);
    html.setAttribute('dir', dir === 'rtl' ? 'rtl' : 'ltr');
    while (html.firstChild) html.removeChild(html.firstChild);
    document.adoptedStyleSheets = [sheet];
    html.append(head, body);
    scrollTo(0, 0);
    // the page's router still listens on document and would swallow taps on links
    addEventListener('click', e => e.stopPropagation(), true);
    return 'on';
  } catch (e) {
    return swapping ? 'on' : 'none';
  }
})()
