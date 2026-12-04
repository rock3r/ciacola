// Section demos: a Magic Move with a spring and a stagger whose distribution you choose,
// and a text and code morph by word or by character. Both reuse the hero's easing and
// morph helpers, so they move the same way the hero timeline does.
(() => {
  'use strict';

  const C = window.Ciacola;
  if (!C) return;
  const { E, seg, lerp, clamp, Morph } = C;
  const reduce = matchMedia('(prefers-reduced-motion: reduce)');
  const $ = (s, r = document) => r.querySelector(s);

  function animate(ms, frame, done) {
    if (reduce.matches) { frame(1); if (done) done(); return () => {}; }
    let start = null, id = 0;
    const tick = (now) => {
      if (start == null) start = now;
      const p = clamp((now - start) / ms, 0, 1);
      frame(p);
      if (p < 1) id = requestAnimationFrame(tick);
      else if (done) done();
    };
    id = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(id);
  }

  function radio(group, onPick) {
    const buttons = [...group.querySelectorAll('[role="radio"]')];
    const pick = (b, focus) => {
      buttons.forEach((x) => {
        const on = x === b;
        x.setAttribute('aria-checked', String(on));
        x.tabIndex = on ? 0 : -1;
      });
      if (focus) b.focus();
      onPick(b);
    };
    buttons.forEach((b, i) => {
      b.tabIndex = b.getAttribute('aria-checked') === 'true' ? 0 : -1;
      b.addEventListener('click', () => pick(b, false));
      b.addEventListener('keydown', (e) => {
        const d = { ArrowRight: 1, ArrowDown: 1, ArrowLeft: -1, ArrowUp: -1 }[e.key];
        if (!d) return;
        e.preventDefault();
        pick(buttons[(i + d + buttons.length) % buttons.length], true);
      });
    });
  }

  function onFirstView(el, fn) {
    new IntersectionObserver((entries, io) => {
      if (entries[0].isIntersecting) { io.disconnect(); fn(); }
    }, { threshold: 0.55 }).observe(el);
  }

  // ---------- Magic Move: twelve tiles, two layouts, one spring ----------
  const mm = $('[data-mm]');
  if (mm) {
    const stage = $('[data-mm-stage]', mm);
    const json = $('[data-mm-json]', mm);
    const playBtn = $('[data-mm-play]', mm);
    const COLORS = ['#FF6B5E', '#71D7C5', '#D59BF6', '#F5A623', '#7B93DB', '#66C285'];
    const N = 12;
    // Layouts in stage fractions [x, y, w, h]. A: a 4 x 3 grid. B: a 6 x 2 strip under a band.
    const A = Array.from({ length: N }, (_, i) => {
      const c = i % 4, r = Math.floor(i / 4);
      return [0.08 + c * 0.215, 0.1 + r * 0.275, 0.19, 0.235];
    });
    const B = Array.from({ length: N }, (_, i) => {
      const c = i % 6, r = Math.floor(i / 6);
      return [0.06 + c * 0.148, 0.42 + r * 0.25, 0.128, 0.2];
    });
    const RB = Array.from({ length: N }, (_, i) => (i % 2 ? 50 : 14));
    const RA = Array.from({ length: N }, () => 10);
    const tiles = Array.from({ length: N }, (_, i) => {
      const t = document.createElement('i');
      t.className = 'tile';
      t.style.background = COLORS[i % COLORS.length];
      stage.append(t);
      return t;
    });
    // A seeded order keeps "random" the same between plays.
    const RANDOM = [7, 2, 10, 0, 5, 11, 3, 8, 1, 9, 6, 4];
    const ORDER = {
      linear: (i) => i,
      fromCenter: (i, from) => { const c = from[i]; return Math.hypot(c[0] + c[2] / 2 - 0.5, c[1] + c[3] / 2 - 0.45); },
      fromEdges: (i, from) => { const c = from[i]; return -Math.hypot(c[0] + c[2] / 2 - 0.5, c[1] + c[3] / 2 - 0.45); },
      random: (i) => RANDOM[i],
    };
    const STAGGER = 40, MOVE = 900;
    let dist = 'fromCenter', at = 0, cancel = () => {};

    function delays(from) {
      const keys = tiles.map((_, i) => ORDER[dist](i, from));
      const sorted = [...keys].sort((a, b) => a - b);
      return keys.map((k) => sorted.indexOf(k) * STAGGER);
    }
    function place(from, to, rFrom, rTo, p, del) {
      const w = stage.clientWidth, h = stage.clientHeight;
      const total = MOVE + STAGGER * (N - 1);
      tiles.forEach((t, i) => {
        const q = seg(p * total, del[i], del[i] + MOVE);
        const m = E.spring(q);
        const a = from[i], b = to[i];
        const x = lerp(a[0], b[0], m) * w, y = lerp(a[1], b[1], m) * h;
        t.style.width = `${Math.max(1, lerp(a[2], b[2], m) * w)}px`;
        t.style.height = `${Math.max(1, lerp(a[3], b[3], m) * h)}px`;
        t.style.borderRadius = `${lerp(rFrom[i], rTo[i], clamp(m, 0, 1))}%`;
        t.style.transform = `translate3d(${x}px,${y}px,0)`;
      });
    }
    function writeJson() {
      const s = (v) => `<span class="j-s">"${v}"</span>`;
      const k = (v) => `<span class="j-k">"${v}"</span>`;
      const n = (v) => `<span class="j-n">${v}</span>`;
      const p = (v) => `<span class="j-p">${v}</span>`;
      json.innerHTML = [
        `${p('{')}`,
        `  ${k('type')}${p(':')} ${s('magicMove')}${p(',')}`,
        `  ${k('durationMs')}${p(':')} ${n(900)}${p(',')}`,
        `  ${k('curve')}${p(': {')} ${k('spring')}${p(': {')}`,
        `    ${k('damping')}${p(':')} ${n('0.72')}${p(',')} ${k('stiffness')}${p(':')} ${n('380.0')} ${p('} },')}`,
        `  ${k('stagger')}${p(': {')}`,
        `    ${k('ms')}${p(':')} ${n(STAGGER)}${p(',')}`,
        `    ${k('distribution')}${p(':')} ${s(dist)}`,
        `  ${p('}')}`,
        `${p('}')}`,
      ].join('\n');
    }
    function play() {
      cancel();
      const from = at ? B : A, to = at ? A : B;
      const rFrom = at ? RB : RA, rTo = at ? RA : RB;
      const del = delays(from);
      at = 1 - at;
      const total = MOVE + STAGGER * (N - 1);
      cancel = animate(total, (p) => place(from, to, rFrom, rTo, p, del));
    }
    radio($('[data-mm-dist]', mm), (b) => { dist = b.dataset.dist; writeJson(); play(); });
    playBtn.addEventListener('click', play);
    new ResizeObserver(() => { const L = at ? B : A, R = at ? RB : RA; place(L, L, R, R, 1, tiles.map(() => 0)); }).observe(stage);
    writeJson();
    place(A, A, RA, RA, 1, tiles.map(() => 0));
    onFirstView(stage, () => { if (!reduce.matches) play(); });
  }

  // ---------- Text and code morph ----------
  const tc = $('[data-tc]');
  if (tc) {
    const textRoot = $('[data-tc-text]', tc);
    const codeRoot = $('[data-tc-code]', tc);
    const caption = $('[data-tc-caption]');
    const playBtn = $('[data-tc-play]', tc);
    const PHRASES = ['The deck is the JSON.', 'The JSON is the deck.'];

    function byWord(str) {
      const seen = {};
      return str.split(/(\s+)/).filter(Boolean).map((w) => {
        if (/^\s+$/.test(w)) return w;
        const base = w.replace(/[.,]/g, '');
        seen[base] = (seen[base] || 0) + 1;
        return [`${base}#${seen[base]}`, w];
      });
    }
    function byChar(str) {
      const seen = {};
      return [...str].map((ch) => {
        if (ch === ' ') return ' ';
        const k = ch;
        seen[k] = (seen[k] || 0) + 1;
        return [`${k}#${seen[k]}`, ch];
      });
    }
    // Word keys ignore punctuation, so "code." and "code" pair; the full stop is its own word piece.
    function words(str) {
      const out = [];
      for (const part of byWord(str)) {
        if (typeof part === 'string') { out.push(part); continue; }
        const [key, w] = part;
        const dot = /[.,]$/.test(w);
        out.push([key, dot ? w.slice(0, -1) : w]);
        if (dot) out.push([`p${w.slice(-1)}`, w.slice(-1)]);
      }
      return out;
    }
    const sp = ' ';
    const code = new Morph(codeRoot, [
      [['val', 'val', 'k-kw'], sp, ['deck', 'deck', 'k-id'], sp, ['eq', '=', 'k-pn'], sp, ['Deck', 'Deck', 'k-fn'], ['lp', '(', 'k-pn'], ['rp', ')', 'k-pn']],
      [['val', 'val', 'k-kw'], sp, ['deck', 'deck', 'k-id'], sp, ['eq', '=', 'k-pn'], sp, ['load', 'loadDeck', 'k-fn'], ['lp', '(', 'k-pn'], ['str', '"talk.deck.json"', 'k-str'], ['rp', ')', 'k-pn']],
    ], true);

    let mode = 'word', at = 0, text = null, cancel = () => {};
    const WINDOWS = {
      word: { exit: [0, 0.4], move: [0.1, 0.85], enter: [0.35, 0.8], moveEase: E.fosi, stagger: 0.06, rise: 10 },
      character: { exit: [0, 0.35], move: [0.05, 0.9], enter: [0.4, 0.8], moveEase: E.inOut, stagger: 0.012, rise: 8 },
    };
    const CODE = { exit: [0, 0.48], move: [0.15, 0.85], enter: [0.43, 0.88], moveEase: E.fosi };

    function build() {
      textRoot.replaceChildren();
      const split = mode === 'word' ? words : byChar;
      text = new Morph(textRoot, PHRASES.map(split), false);
      text.measure();
      code.measure();
      caption.textContent = `by ${mode}`;
      show(at, at, 1);
    }
    function show(from, to, p) {
      text.render(from, to, p, WINDOWS[mode]);
      code.render(from, to, p, CODE);
    }
    function play() {
      cancel();
      const from = at, to = 1 - at;
      at = to;
      cancel = animate(mode === 'word' ? 1100 : 1300, (p) => show(from, to, p));
    }
    radio($('[data-tc-by]', tc), (b) => { mode = b.dataset.by; build(); play(); });
    playBtn.addEventListener('click', play);
    new ResizeObserver(() => { if (text) { text.measure(); code.measure(); show(at, at, 1); } }).observe(tc);
    document.fonts.ready.then(() => {
      build();
      onFirstView(textRoot.parentElement, () => { if (!reduce.matches) play(); });
    });
  }
})();
