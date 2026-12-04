// Hero timeline: one clock drives every element on the stage. Autoplay, dragging the
// playhead and Step back / Step forward all call render(t), so every path shows the same
// frames. Dragging scrubs both ways, the way Ciacola's Studio scrubs a deck.
(() => {
  'use strict';

  const T = 11000;
  const END_HOLD = 1400;
  const reduce = matchMedia('(prefers-reduced-motion: reduce)');

  // ---------- easing ----------
  function bezier(p1x, p1y, p2x, p2y) {
    const cx = 3 * p1x, bx = 3 * (p2x - p1x) - cx, ax = 1 - cx - bx;
    const cy = 3 * p1y, by = 3 * (p2y - p1y) - cy, ay = 1 - cy - by;
    const sx = (s) => ((ax * s + bx) * s + cx) * s;
    const sy = (s) => ((ay * s + by) * s + cy) * s;
    const dx = (s) => (3 * ax * s + 2 * bx) * s + cx;
    return (x) => {
      if (x <= 0) return 0;
      if (x >= 1) return 1;
      let s = x;
      for (let i = 0; i < 8; i++) {
        const e = sx(s) - x;
        if (Math.abs(e) < 1e-5) break;
        const d = dx(s);
        if (Math.abs(d) < 1e-6) break;
        s -= e / d;
      }
      return sy(Math.min(1, Math.max(0, s)));
    };
  }
  const E = {
    out: bezier(0.23, 1, 0.32, 1),
    inOut: bezier(0.77, 0, 0.175, 1),
    fosi: bezier(0.4, 0, 0.2, 1),
    outCubic: (x) => 1 - (1 - x) ** 3,
    inCubic: (x) => x ** 3,
    spring: (x) => (x <= 0 ? 0 : x >= 1 ? 1 : 1 - Math.exp(-6.5 * x) * Math.cos(11 * x)),
    springSoft: (x) => (x <= 0 ? 0 : x >= 1 ? 1 : 1 - Math.exp(-7 * x) * Math.cos(8 * x)),
    sine: (x) => Math.sin(Math.PI * x),
  };
  const clamp = (v, a, b) => Math.min(b, Math.max(a, v));
  const seg = (t, a, b) => clamp((t - a) / (b - a), 0, 1);
  const lerp = (a, b, p) => a + (b - a) * p;
  const hex = (h) => [1, 3, 5].map((i) => parseInt(h.slice(i, i + 2), 16));
  const mix = (a, b, p) => {
    const x = hex(a), y = hex(b);
    return `rgb(${x.map((v, i) => Math.round(lerp(v, y[i], p))).join(' ')})`;
  };

  // ---------- the sequence ----------
  const SLIDES = [
    { a: 0, b: 3000, name: 'Kinetic type', cap: 'Kinetic type → axis rise → line draw' },
    { a: 3600, b: 6800, name: 'Magic Move', cap: 'Twelve tiles → Magic Move ripple → word morph' },
    { a: 7400, b: T, name: 'Code morph', cap: 'Code morph → provisional → block body' },
  ];
  const TRANSITIONS = [{ a: 3000, b: 3600, name: 'cube' }, { a: 6800, b: 7400, name: 'push' }];
  const STEPS = [
    { at: 0, settle: 1650 },
    { at: 1700, settle: 2850 },
    { at: 3000, settle: 4400 },
    { at: 4600, settle: 5750 },
    { at: 6800, settle: 7750 },
    { at: 8000, settle: 8950 },
    { at: 9600, settle: 10550 },
  ];

  const TITLE = 'Choreograph every letter.';
  const TITLE_STAGGER = 30;
  const SUB_WORDS = ['Springs,', 'staggers', 'and', 'font', 'axes,', 'on', 'one', 'clock.'];

  const LANES = [
    { name: 'Title', kind: 'Enter', el: 'type', bars: [
      { a: 150, b: 150 + 24 * TITLE_STAGGER + 700, c: 'default', label: 'axisRise · char', curve: E.spring, stagger: { from: 150, n: 25, step: TITLE_STAGGER } },
      { a: 1900, b: 1900 + 7 * 60 + 500, c: 'default', label: 'rise · word', curve: E.out, stagger: { from: 1900, n: 8, step: 60 } },
    ] },
    { name: 'Title', kind: 'Emphasis', el: 'type', bars: [
      { a: 1700, b: 1700 + 24 * 22 + 520, c: 'default', label: 'axisWave · wght', curve: E.sine, stagger: { from: 1700, n: 25, step: 22 } },
    ] },
    { name: 'Swoosh', kind: 'Enter', el: 'swoosh', bars: [
      { a: 1800, b: 2500, c: 'default', label: 'lineDraw', curve: E.out },
    ] },
    { name: 'Tiles', kind: 'Move', el: 'shapes', bars: [
      { a: 3650, b: 3650 + 5 * 45 + 550, c: 'default', label: 'pop', curve: E.spring, stagger: { from: 3650, n: 6, step: 45 } },
      { a: 4600, b: 4600 + 210 + 900, c: 'move', label: 'Magic Move', curve: E.springSoft, stagger: { from: 4600, n: 6, step: 42 } },
    ] },
    { name: 'Caption', kind: 'Text', el: 'caption', bars: [
      { a: 3900, b: 4300, c: 'default', label: 'rise', curve: E.out },
      { a: 4650, b: 5450, c: 'text', label: 'morph · word', curve: E.fosi },
    ] },
    { name: 'Code', kind: 'Code', el: 'code', bars: [
      { a: 7400, b: 7700, c: 'default', label: 'fade', curve: E.out },
      { a: 8000, b: 8900, c: 'code', label: 'warp', curve: E.fosi },
      { a: 9600, b: 10500, c: 'code', label: 'warp', curve: E.fosi },
    ] },
    { name: 'Backdrop', kind: 'Loop', el: 'backdrop', bars: [
      { a: 0, b: T, c: 'loop', label: 'shader · loop', period: 4000 },
    ] },
  ];

  // ---------- DOM ----------
  const $ = (s, r = document) => r.querySelector(s);
  const $$ = (s, r = document) => Array.from(r.querySelectorAll(s));
  const stage = $('[data-stage]');
  if (!stage) return;
  const cube = $('[data-cube]');
  const slideEls = $$('[data-slide]', stage);
  const canvas = $('[data-backdrop]');
  const ctx = canvas.getContext('2d');
  const titleEl = $('[data-title]');
  const subEl = $('[data-subtitle]');
  // The swoosh is a lineDraw path rendered on the stage canvas, trimmed across its two
  // contours in order (the curve, then the arrowhead).
  const swooshCanvas = $('[data-swoosh]');
  const sctx = swooshCanvas.getContext('2d');
  const SWOOSH = ['M70 268 C 260 304, 560 302, 790 280 S 948 252, 1000 236', 'M966 226 L 1002 235 L 982 266'].map((d) => {
    const probe = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    probe.setAttribute('d', d);
    return { path: new Path2D(d), len: probe.getTotalLength() };
  });
  const tilesRoot = $('[data-tiles]');
  const sceneNo = $('[data-scene-no]');
  const sceneCap = $('[data-scene-caption]');
  const timeline = $('[data-timeline]');
  const body = $('[data-tl-body]');
  const playhead = $('[data-playhead]');
  const timecode = $('[data-timecode]');
  const buildOut = $('[data-build]');
  const playBtn = $('[data-play]');
  const playLabel = $('[data-play-label]');

  // Title characters and subtitle words become individually animated pieces.
  titleEl.setAttribute('aria-label', TITLE);
  titleEl.textContent = '';
  const chars = Array.from(TITLE).map((ch) => {
    const s = document.createElement('span');
    s.className = 'ch';
    s.setAttribute('aria-hidden', 'true');
    s.textContent = ch === ' ' ? ' ' : ch;
    titleEl.append(s);
    return s;
  });
  subEl.setAttribute('aria-label', SUB_WORDS.join(' '));
  subEl.textContent = '';
  const words = SUB_WORDS.map((w, i) => {
    const s = document.createElement('span');
    s.className = 'w';
    s.setAttribute('aria-hidden', 'true');
    s.textContent = i < SUB_WORDS.length - 1 ? w + ' ' : w;
    subEl.append(s);
    return s;
  });

  // ---------- morphs (MagicText-style words, Warp-style code) ----------
  class Morph {
    constructor(root, states, ghosts) {
      this.root = root;
      this.states = states;
      this.layouts = [];
      this.probes = states.map((st) => {
        const p = document.createElement('div');
        p.className = 'probe';
        p.setAttribute('aria-hidden', 'true');
        for (const part of st) {
          if (typeof part === 'string') p.append(part);
          else {
            const s = document.createElement('span');
            s.dataset.k = part[0];
            s.className = part[2] || '';
            s.textContent = part[1];
            p.append(s);
          }
        }
        root.append(p);
        return p;
      });
      this.tokens = new Map();
      for (const st of states) {
        for (const part of st) {
          if (typeof part === 'string' || this.tokens.has(part[0])) continue;
          const make = (cls) => {
            const s = document.createElement('span');
            s.className = `tok ${part[2] || ''} ${cls}`;
            s.setAttribute('aria-hidden', 'true');
            s.textContent = part[1];
            root.append(s);
            return s;
          };
          const ghostEls = ghosts ? [make('ghost'), make('ghost')] : [];
          this.tokens.set(part[0], { el: make(''), ghosts: ghostEls });
        }
      }
    }
    measure() {
      this.layouts = this.probes.map((p) => {
        const m = new Map();
        for (const s of p.querySelectorAll('[data-k]')) m.set(s.dataset.k, [s.offsetLeft, s.offsetTop, s.offsetWidth, s.offsetHeight]);
        return m;
      });
    }
    // from/to: state indices; p: 0..1 through the morph. Timing windows follow Warp.
    render(from, to, p, w) {
      const A = this.layouts[from], B = this.layouts[to];
      if (!A || !B) return;
      let added = 0;
      for (const [k, tok] of this.tokens) {
        const a = A.get(k), b = B.get(k);
        let x, y, o, gs = 0;
        if (a && b) {
          const q = seg(p, w.move[0], w.move[1]);
          const m = w.moveEase(q);
          x = lerp(a[0], b[0], m); y = lerp(a[1], b[1], m); o = 1;
          gs = (a[0] !== b[0] || a[1] !== b[1]) ? E.sine(q) : 0;
          tok.ghosts.forEach((g, gi) => {
            const mg = w.moveEase(clamp(q - 0.09 * (gi + 1), 0, 1));
            g.style.transform = `translate3d(${lerp(a[0], b[0], mg)}px,${lerp(a[1], b[1], mg)}px,0)`;
            g.style.opacity = (gs * (gi ? 0.16 : 0.34)).toFixed(3);
          });
        } else if (a) {
          const q = seg(p, w.exit[0], w.exit[1]);
          x = a[0]; y = a[1]; o = 1 - E.inCubic(q);
          tok.ghosts.forEach((g) => (g.style.opacity = 0));
        } else if (b) {
          const d = (w.stagger || 0) * added++;
          const q = seg(p, w.enter[0] + d, w.enter[1] + d);
          x = b[0]; y = b[1] + (1 - E.outCubic(q)) * (w.rise || 0); o = E.outCubic(q);
          tok.ghosts.forEach((g) => (g.style.opacity = 0));
        } else {
          tok.el.style.opacity = 0;
          tok.ghosts.forEach((g) => (g.style.opacity = 0));
          continue;
        }
        tok.el.style.transform = `translate3d(${x}px,${y}px,0)`;
        tok.el.style.opacity = o.toFixed(3);
      }
    }
  }

  window.Ciacola = { E, seg, lerp, clamp, Morph };

  const sp = ' ';
  const caption = new Morph($('[data-morph="caption"]'), [
    [['twelve', 'Twelve'], sp, ['tiles', 'tiles'], ['dot', '.']],
    [['twelve', 'Twelve'], sp, ['tiles', 'tiles'], ['comma', ','], sp, ['one', 'one'], sp, ['magic', 'Magic', 'k-kw'], sp, ['move', 'Move', 'k-kw'], ['dot', '.']],
  ], false);
  const code = new Morph($('[data-morph="code"]'), [
    [['fun', 'fun', 'k-kw'], sp, ['name', 'provisional', 'k-fn'], ['lp', '(', 'k-pn'], ['rp', ')', 'k-pn'], sp, ['eq', '=', 'k-pn'], sp, ['unit', 'Unit', 'k-ty']],
    [['fun', 'fun', 'k-kw'], sp, ['name', 'provisional', 'k-fn'], ['lp', '(', 'k-pn'], ['rp', ')', 'k-pn'], sp, ['lb', '{', 'k-pn'], '\n    ',
      ['pl', 'println', 'k-fn'], ['plp', '(', 'k-pn'], ['str', '"foundation"', 'k-str'], ['prp', ')', 'k-pn'], '\n', ['rb', '}', 'k-pn']],
    [['fun', 'fun', 'k-kw'], sp, ['name', 'provisional', 'k-fn'], ['lp', '(', 'k-pn'], ['param', 'message', 'k-id'], ['colon', ':', 'k-pn'], sp, ['type', 'String', 'k-ty'], ['rp', ')', 'k-pn'], sp, ['lb', '{', 'k-pn'], '\n    ',
      ['pl', 'println', 'k-fn'], ['plp', '(', 'k-pn'], ['arg', 'message', 'k-id'], ['prp', ')', 'k-pn'], '\n', ['rb', '}', 'k-pn']],
  ], true);
  // Pencil motion paths: page annotations that trace where pieces travel during a morph.
  const NS = 'http://www.w3.org/2000/svg';
  const arrowSvg = document.createElementNS(NS, 'svg');
  arrowSvg.setAttribute('class', 'motion-paths');
  arrowSvg.setAttribute('aria-hidden', 'true');
  code.root.append(arrowSvg);
  const ARROWS = [
    { from: 0, to: 1, pairs: [['unit', 'str', 'right']] },
    { from: 1, to: 2, pairs: [['rp', 'rp', 'above'], ['lb', 'lb', 'above'], ['prp', 'prp', 'below']] },
  ];
  const arrowEls = [0, 1, 2].map(() => {
    const g = document.createElementNS(NS, 'g');
    const line = document.createElementNS(NS, 'path');
    const head = document.createElementNS(NS, 'path');
    g.append(line, head);
    arrowSvg.append(g);
    return { g, line, head };
  });
  function arrows(set, p) {
    const A = code.layouts[set.from], B = code.layouts[set.to];
    arrowEls.forEach((el, i) => {
      const pair = set.pairs[i];
      if (!pair || !A || !B || !A.get(pair[0]) || !B.get(pair[1])) { el.g.style.opacity = 0; return; }
      const a = A.get(pair[0]), b = B.get(pair[1]), u = scale;
      let x1, y1, x2, y2, cx, cy;
      if (pair[2] === 'right') {
        x1 = a[0] + a[2] + 14 * u; y1 = a[1] + a[3] * 0.5;
        x2 = b[0] + b[2] + 14 * u; y2 = b[1] + b[3] * 0.5;
        cx = Math.max(x1, x2) + 120 * u; cy = (y1 + y2) / 2;
      } else {
        const up = pair[2] === 'above';
        const off = up ? -8 * u : 8 * u;
        x1 = a[0] + a[2] / 2; y1 = (up ? a[1] : a[1] + a[3]) + off;
        x2 = b[0] + b[2] / 2; y2 = (up ? b[1] : b[1] + b[3]) + off;
        cx = (x1 + x2) / 2;
        cy = (up ? Math.min(y1, y2) : Math.max(y1, y2)) + (up ? -1 : 1) * (34 * u + Math.abs(x2 - x1) * 0.22);
      }
      el.line.setAttribute('d', `M${x1} ${y1} Q${cx} ${cy} ${x2} ${y2}`);
      const ang = Math.atan2(y2 - cy, x2 - cx), hl = 15 * u;
      el.head.setAttribute('d', `M${x2 - hl * Math.cos(ang - 0.5)} ${y2 - hl * Math.sin(ang - 0.5)} L${x2} ${y2} L${x2 - hl * Math.cos(ang + 0.5)} ${y2 - hl * Math.sin(ang + 0.5)}`);
      const L = el.line.getTotalLength();
      const d = E.out(seg(p, 0.04 + i * 0.06, 0.5 + i * 0.06));
      el.line.style.strokeDasharray = `${L} ${L}`;
      el.line.style.strokeDashoffset = L * (1 - d);
      el.head.style.opacity = d > 0.96 ? 1 : 0;
      el.g.style.opacity = p > 0 && p < 1 ? (1 - seg(p, 0.82, 1)).toFixed(3) : 0;
    });
  }

  const WARP = { exit: [0, 0.48], move: [0.15, 0.85], enter: [0.43, 0.88], moveEase: E.fosi };
  const WORDS = { exit: [0, 0.4], move: [0.1, 0.85], enter: [0.12, 0.55], moveEase: E.fosi, stagger: 0.08, rise: 0 };

  // ---------- timeline DOM ----------
  const pct = (ms) => `${(ms / T) * 100}%`;
  const curvePath = (f) => {
    let d = '';
    for (let i = 0; i <= 16; i++) {
      const x = i / 16;
      d += `${i ? 'L' : 'M'}${(x * 18).toFixed(2)} ${(10 - f(x) * 10).toFixed(2)}`;
    }
    return d;
  };
  const colorVar = { default: '--bar-default', move: '--bar-move', text: '--bar-text', code: '--bar-code', loop: '--bar-loop' };

  const ruler = $('[data-ruler]');
  for (let ms = 0; ms <= T; ms += 250) {
    const tick = document.createElement('span');
    tick.className = ms % 1000 === 0 ? 'tl-tick major' : 'tl-tick';
    tick.style.left = pct(ms);
    ruler.append(tick);
    if (ms % 1000 === 0 && ms < T) {
      const l = document.createElement('span');
      l.className = 'tl-sec';
      l.style.left = pct(ms);
      l.textContent = `${ms / 1000}s`;
      ruler.append(l);
    }
  }
  const marks = STEPS.map((s, i) => {
    const m = document.createElement('span');
    m.className = 'tl-mark';
    m.style.left = pct(s.at);
    m.innerHTML = `<span>${i + 1}</span>`;
    ruler.append(m);
    return m;
  });
  const slidesBand = $('[data-slides]');
  SLIDES.forEach((s, i) => {
    const el = document.createElement('span');
    el.className = 'tl-slide';
    el.style.left = pct(s.a);
    el.style.width = pct(s.b - s.a);
    el.textContent = `${i + 1} · ${s.name}`;
    slidesBand.append(el);
  });
  TRANSITIONS.forEach((tr) => {
    const el = document.createElement('span');
    el.className = 'tl-trans';
    el.style.left = pct(tr.a);
    el.style.width = pct(tr.b - tr.a);
    el.innerHTML = `<span>${tr.name}</span>`;
    slidesBand.append(el);
  });
  const labels = $('.tl-labels');
  const tracks = $('[data-tracks]');
  const laneEls = LANES.map((lane) => {
    const lab = document.createElement('span');
    lab.className = 'tl-lane-label';
    lab.innerHTML = `<span class="tl-swatch" style="background:var(${colorVar[lane.bars[lane.bars.length - 1].c]})"></span><b>${lane.name}</b><i>${lane.kind}</i>`;
    labels.append(lab);
    const row = document.createElement('div');
    row.className = 'tl-lane';
    for (const bar of lane.bars) {
      const b = document.createElement('span');
      b.className = bar.c === 'loop' ? 'tl-bar loop' : 'tl-bar';
      b.style.left = pct(bar.a);
      b.style.width = pct(bar.b - bar.a);
      b.style.setProperty('--c', `var(${colorVar[bar.c]})`);
      if (bar.period) b.style.setProperty('--period', `${(bar.period / (bar.b - bar.a)) * 100}%`);
      b.innerHTML = (bar.curve && bar.b - bar.a >= 900 ? `<svg viewBox="0 -2 18 14" aria-hidden="true"><path d="${curvePath(bar.curve)}"/></svg>` : '') + `<span class="tl-bar-label">${bar.label}</span>`;
      if (bar.stagger) {
        for (let i = 1; i < bar.stagger.n; i++) {
          const tk = document.createElement('span');
          tk.className = 'tl-stag';
          tk.style.left = `${((bar.stagger.from + i * bar.stagger.step - bar.a) / (bar.b - bar.a)) * 100}%`;
          b.append(tk);
        }
      }
      row.append(b);
    }
    tracks.append(row);
    // Isolation: pointing at a track dims everything on the stage except its element.
    const on = () => isolate(lane.el, row);
    const off = () => isolate(null, null);
    for (const n of [lab, row]) {
      n.addEventListener('pointerenter', on);
      n.addEventListener('pointerleave', off);
    }
    return row;
  });
  function isolate(el, row) {
    stage.classList.toggle('isolating', !!el);
    timeline.classList.toggle('isolating', !!el);
    $$('[data-el]', stage).forEach((n) => n.classList.toggle('is-focus', n.dataset.el === el));
    laneEls.forEach((r) => r.classList.toggle('is-focus', r === row));
  }

  // ---------- backdrop (a looping shader stand-in, drawn from t) ----------
  let cw = 0, ch = 0, W = 1, H = 1, scale = 1;
  function resize() {
    const r = stage.getBoundingClientRect();
    W = r.width; H = r.height;
    scale = W / 1112;
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    cw = Math.round(W * dpr); ch = Math.round(H * dpr);
    canvas.width = cw; canvas.height = ch;
    caption.measure();
    code.measure();
    swooshCanvas.width = cw; swooshCanvas.height = ch;
  }
  function backdrop(t) {
    const ph = ((t % 4000) / 4000) * Math.PI * 2;
    ctx.fillStyle = '#0B0D12';
    ctx.fillRect(0, 0, cw, ch);
    const blob = (x, y, r, col, a) => {
      const g = ctx.createRadialGradient(x * cw, y * ch, 0, x * cw, y * ch, r * cw);
      g.addColorStop(0, `rgba(${col},${a})`);
      g.addColorStop(1, `rgba(${col},0)`);
      ctx.fillStyle = g;
      ctx.fillRect(0, 0, cw, ch);
    };
    blob(0.18 + 0.07 * Math.sin(ph), 0.25 + 0.1 * Math.cos(ph), 0.5, '255,107,94', 0.09);
    blob(0.86 + 0.06 * Math.cos(ph * 2), 0.78 + 0.08 * Math.sin(ph), 0.45, '113,215,197', 0.08);
    blob(0.55 + 0.1 * Math.sin(ph + 2), 0.05 + 0.06 * Math.cos(ph * 2 + 1), 0.4, '123,147,219', 0.07);
  }

  // ---------- render ----------
  // Twelve tiles in a 4 x 3 grid. Tile 5 grows into a feature; the rest reflow beside it,
  // each delayed by its distance from the feature, so the move ripples outward.
  const FEATURE = 5;
  const TILE_COLORS = ['#202634', '#2B3345', '#202634', '#71D7C5', '#2B3345', '#FF6B5E', '#202634', '#7B93DB', '#2B3345', '#202634', '#D59BF6', '#2B3345'];
  const TILES = TILE_COLORS.map((c, i) => {
    const col = i % 4, row = Math.floor(i / 4);
    const a = { x: 64 + col * 224, y: 64 + row * 134, w: 200, h: 110, r: 14 };
    let b;
    if (i === FEATURE) b = { x: 64, y: 64, w: 424, h: 378, r: 30 };
    else {
      const k = i < FEATURE ? i : i - 1;
      b = { x: 512 + (k % 4) * 140, y: 64 + Math.floor(k / 4) * 134, w: 116, h: 110, r: 14 };
    }
    const fc = FEATURE % 4, fr = Math.floor(FEATURE / 4);
    const el = document.createElement('div');
    el.className = 'shape';
    tilesRoot.append(el);
    return { el, a, b, c, col, row, delay: Math.round(Math.hypot(col - fc, row - fr) * 94) };
  });

  let lastScene = -1;

  function render(t) {
    const u = scale;
    backdrop(t);

    // slides and transitions
    const c = E.inOut(seg(t, 3000, 3600));
    const push = E.inOut(seg(t, 6800, 7400));
    slideEls[0].style.visibility = t < 3600 ? 'visible' : 'hidden';
    slideEls[1].style.visibility = t >= 3000 && t < 7400 ? 'visible' : 'hidden';
    slideEls[2].style.visibility = t >= 6800 ? 'visible' : 'hidden';
    cube.style.transform = `translateX(${-push * W}px) translateZ(${-W / 2}px) rotateY(${-90 * c}deg)`;
    slideEls[0].style.transform = `translateZ(${W / 2}px)`;
    slideEls[1].style.transform = `rotateY(90deg) translateZ(${W / 2}px)`;
    slideEls[2].style.transform = `translateX(${(1 - push) * W}px)`;

    // slide 1: axisRise by character, then an axisWave on wght
    chars.forEach((s, i) => {
      const st = 150 + i * TITLE_STAGGER;
      const p = seg(t, st, st + 700);
      const sp1 = E.spring(p);
      const q = seg(t, 1700 + i * 22, 1700 + i * 22 + 520);
      const wave = E.sine(q);
      const wght = 250 + 450 * E.out(p) + 200 * wave;
      s.style.opacity = E.outCubic(seg(t, st, st + 260)).toFixed(3);
      s.style.transform = `translate3d(0,${((1 - sp1) * 70 - wave * 8) * u}px,0) rotate(${(1 - sp1) * -10}deg)`;
      s.style.fontVariationSettings = `"wght" ${wght.toFixed(0)}, "opsz" 32`;
      s.style.color = wave > 0.02 ? mix('#F4F1EA', '#FF6B5E', wave * 0.7) : '';
    });
    words.forEach((s, i) => {
      const st = 1900 + i * 60;
      const p = seg(t, st, st + 500);
      s.style.opacity = E.outCubic(p).toFixed(3);
      s.style.transform = `translate3d(0,${(1 - E.out(p)) * 18 * u}px,0)`;
    });
    const drawn = E.out(seg(t, 1800, 2500));
    const L0 = SWOOSH[0].len, L1 = SWOOSH[1].len;
    const len = drawn * (L0 + L1);
    sctx.setTransform(1, 0, 0, 1, 0, 0);
    sctx.clearRect(0, 0, cw, ch);
    sctx.setTransform(cw / 1112, 0, 0, ch / 598, 0, 0);
    sctx.strokeStyle = '#FF6B5E';
    sctx.lineWidth = 7;
    sctx.lineCap = 'round';
    sctx.lineJoin = 'round';
    [[SWOOSH[0], Math.min(len, L0)], [SWOOSH[1], clamp(len - L0, 0, L1)]].forEach(([sw, d]) => {
      if (d <= 0) return;
      sctx.setLineDash([d, sw.len + 1]);
      sctx.stroke(sw.path);
    });

    // slide 2: a diagonal pop-in wave, then a rippling Magic Move on a soft spring
    TILES.forEach((tl, i) => {
      const pst = 3650 + (tl.col + tl.row) * 45;
      const pop = seg(t, pst, pst + 550);
      const mst = 4600 + tl.delay;
      const q = seg(t, mst, mst + 900);
      const mv = E.springSoft(q);
      const travel = E.sine(q);
      const x = lerp(tl.a.x, tl.b.x, mv), y = lerp(tl.a.y, tl.b.y, mv);
      const w = lerp(tl.a.w, tl.b.w, mv), h = lerp(tl.a.h, tl.b.h, mv);
      const dir = Math.sign(tl.b.x - tl.a.x) || 1;
      const rot = (1 - E.spring(pop)) * -14 + (i === FEATURE ? 0 : travel * 5 * dir);
      const sc = (0.2 + 0.8 * E.spring(pop)) * (1 - 0.07 * travel);
      tl.el.style.width = `${Math.max(0, w) * u}px`;
      tl.el.style.height = `${Math.max(0, h) * u}px`;
      tl.el.style.borderRadius = `${lerp(tl.a.r, tl.b.r, E.out(q)) * u}px`;
      tl.el.style.background = i === FEATURE ? mix('#2B3345', tl.c, E.out(q)) : tl.c;
      tl.el.style.opacity = E.outCubic(seg(t, pst, pst + 220)).toFixed(3);
      tl.el.style.transform = `translate3d(${x * u}px,${y * u}px,0) rotate(${rot}deg) scale(${sc})`;
    });
    const capIn = E.outCubic(seg(t, 3900, 4300));
    caption.root.style.opacity = capIn.toFixed(3);
    caption.root.style.transform = `translate3d(0,${(1 - capIn) * 16 * u}px,0)`;
    caption.render(0, 1, seg(t, 4650, 5450), WORDS);

    // slide 3: the real foundation deck's code, morphed with Warp timing
    const codeIn = E.outCubic(seg(t, 7400, 7700));
    code.root.style.opacity = codeIn.toFixed(3);
    if (t < 8900) { const p = seg(t, 8000, 8900); code.render(0, 1, p, WARP); arrows(ARROWS[0], p); }
    else { const p = seg(t, 9600, 10500); code.render(1, 2, p, WARP); arrows(ARROWS[1], p); }

    // timeline chrome
    playhead.style.left = pct(t);
    const build = Math.max(1, STEPS.filter((s) => s.at <= t + 0.5).length);
    marks.forEach((m, i) => m.classList.toggle('done', STEPS[i].at <= t + 0.5));
    timecode.textContent = (t / 1000).toFixed(2).padStart(5, '0');
    buildOut.textContent = build;
    const scene = t < 3300 ? 0 : t < 7100 ? 1 : 2;
    if (scene !== lastScene) {
      lastScene = scene;
      sceneNo.textContent = `0${scene + 1}`;
      sceneCap.textContent = SLIDES[scene].cap;
    }
    body.setAttribute('aria-valuenow', (t / 1000).toFixed(1));
    body.setAttribute('aria-valuetext', `${(t / 1000).toFixed(1)} seconds, slide ${scene + 1} of 3, Build Step ${build} of 7`);
  }

  // ---------- clock ----------
  let t = 0, hold = 0, playing = false, target = null, last = null, raf = 0, visible = true;

  function frame(now) {
    raf = 0;
    const dt = last == null ? 0 : Math.min(64, now - last);
    last = now;
    if (target != null) {
      const dir = Math.sign(target - t);
      t += dir * dt;
      if (dir === 0 || (dir > 0 && t >= target) || (dir < 0 && t <= target)) { t = target; target = null; }
    } else if (playing) {
      if (t >= T) {
        hold += dt;
        if (hold >= END_HOLD) { hold = 0; t = 0; }
      } else t = Math.min(T, t + dt);
    }
    render(t);
    if (visible && (playing || target != null)) raf = requestAnimationFrame(frame);
    else last = null;
  }
  const kick = () => { if (!raf && visible) { last = null; raf = requestAnimationFrame(frame); } };
  function setPlaying(v) {
    playing = v;
    playBtn.setAttribute('aria-pressed', String(v));
    playLabel.textContent = v ? 'Pause' : 'Play';
    if (v) { target = null; if (t >= T) t = 0; kick(); }
  }
  function seek(v) {
    t = clamp(v, 0, T);
    target = null;
    render(t);
  }
  function step(dir) {
    setPlaying(false);
    let goal;
    if (dir > 0) goal = STEPS.find((s) => s.settle > t + 5);
    else goal = [...STEPS].reverse().find((s) => s.settle < t - 5);
    const to = goal ? goal.settle : dir > 0 ? STEPS[0].settle : 0;
    if (dir > 0 && !goal) t = 0;
    // Like Ciacola's live navigation: forward plays the next Build Step, backward rests on
    // the previous one at once. Dragging the playhead still scrubs both ways.
    if (dir < 0 || reduce.matches) seek(to);
    else { target = to; kick(); }
  }

  // ---------- input ----------
  const tFromX = (x) => {
    const r = body.getBoundingClientRect();
    return ((x - r.left) / r.width) * T;
  };
  body.addEventListener('pointerdown', (e) => {
    if (e.button !== 0) return;
    body.setPointerCapture(e.pointerId);
    setPlaying(false);
    seek(tFromX(e.clientX));
  });
  body.addEventListener('pointermove', (e) => {
    if (body.hasPointerCapture(e.pointerId)) seek(tFromX(e.clientX));
  });
  body.addEventListener('keydown', (e) => {
    const k = e.key.toLowerCase();
    if (k === 'arrowleft' || k === 'arrowright') {
      setPlaying(false);
      seek(t + (k === 'arrowright' ? 1 : -1) * (e.shiftKey ? 1000 : 100));
    } else if (k === 'home' || k === 'end') { setPlaying(false); seek(k === 'home' ? 0 : T); }
    else if (k === 'j' || k === 'l') step(k === 'l' ? 1 : -1);
    else if (k === ' ' || k === 'k') setPlaying(!playing);
    else return;
    e.preventDefault();
  });
  playBtn.addEventListener('click', () => setPlaying(!playing));
  $$('[data-step]').forEach((b) => b.addEventListener('click', () => step(+b.dataset.step)));

  new IntersectionObserver((entries) => {
    visible = entries[0].isIntersecting && !document.hidden;
    if (visible) kick();
  }).observe(stage);
  document.addEventListener('visibilitychange', () => {
    visible = !document.hidden;
    if (visible) kick();
  });
  new ResizeObserver(() => { resize(); render(t); }).observe(stage);

  // ?t=<ms> opens the timeline paused at that time (used for review captures).
  const qt = new URLSearchParams(location.search).get('t');
  document.fonts.ready.then(() => {
    resize();
    if (qt != null) { seek(+qt); setPlaying(false); }
    else if (reduce.matches) { t = STEPS[1].settle; render(t); setPlaying(false); }
    else { render(t); setPlaying(true); }
  });
})();
