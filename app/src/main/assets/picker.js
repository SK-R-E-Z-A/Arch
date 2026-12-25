// Element picker. Value: true when installed. The browser polls window[Symbol.for('arch-picker')].read().
//
// A transparent sheet over the whole page takes the taps, so nothing in the page is activated and
// an ad's iframe can be chosen like anything else.
(() => {
  'use strict';
  try {
    const KEY = Symbol.for('arch-picker');
    try { if (window[KEY]) window[KEY].stop(); } catch (e) { /* not ours */ }

    const css = (el, props) => { for (const k in props) el.style.setProperty(k, props[k], 'important'); };
    // own tag names: page CSS does not aim at them and they do not disturb :nth-of-type
    const sheet = document.createElement('arch-picker'), box = document.createElement('arch-picked');
    css(sheet, { all: 'initial', display: 'block', position: 'fixed', top: '0', left: '0', width: '100%', height: '100%', 'z-index': '2147483647', cursor: 'crosshair' });
    css(box, { all: 'initial', display: 'none', position: 'absolute', 'box-sizing': 'border-box', border: '2px solid #E50914',
      background: 'rgba(229,9,20,.18)', 'pointer-events': 'none' });
    sheet.appendChild(box);
    if (sheet.showPopover) sheet.setAttribute('popover', 'manual');

    let chosen = null, frame = 0;

    // Everything outside an open modal dialog is inert, even the top layer, so the sheet has to sit inside it.
    const home = () => {
      const open = [...document.querySelectorAll('dialog[open]')].filter(d => {
        try { return d.matches(':modal'); } catch (e) { return true; } // before Chromium 105
      });
      return open[open.length - 1] || document.documentElement; // ponytail: the last in the page, not the last opened
    };
    const place = () => {
      const parent = home();
      if (sheet.parentNode === parent) return;
      parent.appendChild(sheet);
      if (sheet.showPopover) try { sheet.showPopover(); } catch (e) { sheet.removeAttribute('popover'); }
    };
    const outline = () => {
      if (chosen && !chosen.isConnected) chosen = null;
      if (!chosen) { css(box, { display: 'none' }); return; }
      const r = chosen.getBoundingClientRect(), s = sheet.getBoundingClientRect();
      css(box, { display: 'block', left: r.left - s.left + 'px', top: r.top - s.top + 'px', width: r.width + 'px', height: r.height + 'px' });
    };
    // One look per frame covers scrolling in any box, resizing, moving content and dialogs that open or close.
    const follow = () => { try { place(); outline(); } catch (e) { /* next frame */ } frame = requestAnimationFrame(follow); };

    const under = (x, y) => {
      css(sheet, { 'pointer-events': 'none' });
      let el = document.elementFromPoint(x, y);
      css(sheet, { 'pointer-events': 'auto' });
      while (el && el.ownerSVGElement) el = el.ownerSVGElement; // the drawing, not one line of it
      return !el || el === document.documentElement || el === document.body || sheet.contains(el) ? null : el;
    };

    // ---- touch ----

    // The document scrolls by itself under the sheet; a scrolling box inside the page needs help.
    // ponytail: without the fling after lifting the finger.
    let last = null, scroller;
    const scrollable = (x, y, vertical) => {
      for (let el = under(x, y); el && el !== document.body && el !== document.scrollingElement; el = el.parentElement) {
        const s = getComputedStyle(el);
        if (vertical ? el.scrollHeight > el.clientHeight && /auto|scroll/.test(s.overflowY) : el.scrollWidth > el.clientWidth && /auto|scroll/.test(s.overflowX)) return el;
      }
      return null;
    };
    const touch = e => {
      const t = e.touches[0];
      if (e.type !== 'touchmove' || e.touches.length !== 1 || !last) {
        last = e.touches.length === 1 ? { x: t.clientX, y: t.clientY } : null;
        scroller = undefined;
        return;
      }
      const dx = last.x - t.clientX, dy = last.y - t.clientY;
      if (scroller === undefined) scroller = scrollable(last.x, last.y, Math.abs(dy) >= Math.abs(dx));
      last = { x: t.clientX, y: t.clientY };
      if (!scroller) return;
      if (e.cancelable) e.preventDefault();
      scroller.scrollBy({ left: dx, top: dy, behavior: 'instant' });
    };

    // On window and capturing, to be ahead of the page's own listeners.
    const EVENTS = ['click', 'dblclick', 'auxclick', 'contextmenu', 'mousedown', 'mouseup', 'pointerdown', 'pointerup',
      'touchstart', 'touchmove', 'touchend', 'touchcancel'];
    const OPTIONS = { capture: true, passive: false };
    const onEvent = e => {
      if (e.target !== sheet) return;
      e.stopImmediatePropagation();
      if (e.type.startsWith('touch')) { touch(e); return; }
      if (!e.type.startsWith('pointer')) e.preventDefault();
      if (e.type !== 'click' || !e.isTrusted) return;
      const el = under(e.clientX, e.clientY);
      if (el) { chosen = el; outline(); }
    };

    // ---- selector ----

    // What the browser accepts; anything else is refused there.
    const GRAMMAR = /^(?:[\w\-#. >]|[^\x00-\xA0\u2028\u2029]|\\[0-9a-f]{1,6} ?|\\[^\r\n{}0-9a-f]|:nth-of-type\(\d{1,4}\))+$/;
    const fits = s => s.length <= 500 && GRAMMAR.test(s);
    const STATE = /^(is|has|js)-|^(active|open|opened|show|shown|visible|hidden|selected|current|focus|hover|loaded|loading|lazyloaded|lazyload)$/i;
    const stable = name => {
      if (!/^[a-z_][\w-]*$/i.test(name) || name.length > 40 || STATE.test(name)) return false;
      if (/\d{4}|^(css|sc|jsx|svelte|emotion)-|^(jss|ember|yui)\W?\d/i.test(name)) return false;
      // parts like "1x2y3z", "3kX9a" and "bdVaJa" come from a build tool
      return !name.split(/[-_]+/).some(p => p.length >= 5 && (/\d[a-z]/i.test(p) || p.length / p.split(/(?=[A-Z])/).length < 3));
    };
    const only = (s, el) => {
      try { const all = document.querySelectorAll(s); return all.length === 1 && all[0] === el; } catch (e) { return false; }
    };
    const short = el => {
      const id = el.getAttribute('id');
      if (id && stable(id) && only('#' + id, el)) return '#' + id;
      const tag = CSS.escape(el.localName), names = [...el.classList].filter(stable).slice(0, 6);
      const tries = names.map(c => `${tag}.${c}`);
      names.forEach((a, i) => names.slice(i + 1).forEach(b => tries.push(`${tag}.${a}.${b}`)));
      if (names.length > 2) tries.push(tag + names.map(c => '.' + c).join(''));
      return tries.find(s => fits(s) && only(s, el)) || '';
    };
    const step = el => {
      const tag = CSS.escape(el.localName), alike = [...el.parentNode.children].filter(c => c.localName === el.localName);
      return alike.length === 1 ? tag : `${tag}:nth-of-type(${alike.indexOf(el) + 1})`;
    };
    const selector = el => {
      const s = short(el);
      if (s) return s;
      let path = step(el), unique = only(path, el) ? path : '';
      for (let p = el.parentElement; p; p = p.parentElement) {
        const anchor = p === document.body ? 'body' : short(p);
        if (anchor && fits(`${anchor} > ${path}`) && only(`${anchor} > ${path}`, el)) return `${anchor} > ${path}`;
        if (p === document.documentElement) break;
        path = `${step(p)} > ${path}`;
        if (!unique && fits(path) && only(path, el)) unique = path; // for pages nested too deep for the full path
      }
      return fits(unique) ? unique : '';
    };

    // ---- for the browser ----

    const state = {
      read() {
        try {
          if (!chosen || !chosen.isConnected) return null;
          const r = chosen.getBoundingClientRect();
          let html = chosen.outerHTML;
          if (chosen.contains(sheet)) html = html.split(sheet.outerHTML).join('');
          // One string, so that the browser can limit it. The selector and tag have no line break; html comes last.
          return [selector(chosen), chosen.localName.slice(0, 60), Math.round(r.width), Math.round(r.height), html.slice(0, 100000)].join('\n');
        } catch (e) { return null; }
      },
      stop() {
        cancelAnimationFrame(frame);
        for (const type of EVENTS) removeEventListener(type, onEvent, OPTIONS);
        sheet.remove();
        chosen = null;
        if (window[KEY] === state) delete window[KEY];
      },
    };
    window[KEY] = state;
    if (window[KEY] !== state) return false;
    for (const type of EVENTS) addEventListener(type, onEvent, OPTIONS);
    follow();
    return sheet.isConnected === true; // the page may have replaced createElement
  } catch (e) {
    return false;
  }
})()
