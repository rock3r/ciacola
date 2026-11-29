# Sebastiano's Presentation Style Guide

An opinionated reference style guide distilled from Sebastiano Poggi's three ported Keynote talks (`shaders-quickie-2025`, `jewel-talk-2024`, and `not-just-plain-text-2024` — **259 slides**, **502 beats**, **739 builds**, and **36 live Compose/SkSL specimens**).

Every rule below separates **cross-deck invariants** (consistent craft standards across talks) from **talk-specific flavors** (choices that adapt to each talk's topic and mood) and explicitly strips out Keynote/KPF importer artifacts. Use this guide as the craft reference for Sebastiano's own decks and as an example calibration rubric for automated design critique (other speakers should distill their own guide rather than adopting these opinionated defaults verbatim).

---

## 1. Core Ethos & Visual Philosophy

Six principles govern slide craft across talks:

1. **The slide is a stage partner, never a teleprompter.** Slides carry a pooled median of **6 prose words** (`74.5%` have `<= 10` words). They provide visual anchors, live code, diagrams, and punchlines — never sentences the audience has to read while the speaker talks.
2. **Whitespace is the primary layout material.** Foreground content leaves **70%–91% median open canvas** on `1920×1080`. Elements float directly on a flat color field with zero bureaucratic chrome (no slide numbers, running headers, eyebrows, or footers).
3. **Show live software, not static screenshots.** Whenever a talk discusses visuals, UI, shaders, or rendering (`59 / 259` slides), the deck embeds live, smoothly looping specimens (`1.4 s – 16 s` cycles) or interactive canvases rather than baked images.
4. **Incremental micro-steps over cognitive dumps.** Complex code, UIs, and AST trees are unpacked one tiny delta at a time across rapid `1–2`-beat slides (`1.94` mean beats/slide), often glued by click-free end-of-slide bridge beats.
5. **Color and motion carry meaning, never ornament.** A deck stays on one home canvas for `75%–93%` of its runtime; switching canvas color always signals a structural shift (bookend, chapter divider, or code-language layer). `91%` of transitions are hard cuts or spatial Magic Moves; theatrical effects are rationed to `< 1%` for bookends and single gags.
6. **Warm, human, self-deprecating developer voice.** Typography, parenthetical asides, oversized monochrome emojis, and brief visual gags act as pressure-release valves inside dense technical sequences without ever turning cartoonish or losing craft polish.

---

## 2. Color, Canvas & Theme Architecture

### What Stays Invariant
- **Single-home-canvas commitment:** Pick one calm, low-glare home background and live on it for **`75%–93%` of slides** (long contiguous runs of `21–39` slides). Never cycle colors slide-to-slide.
- **Off-white or tinted dark — avoid harsh pure black/white prose combos:**
  - Light home canvases are **warm paper** (`#EBEDEC`, `#F2F2F0`), never sterile `#FFFFFF` glare.
  - Dark home canvases are **rich tinted darks** (`#29223A` deep eggplant, `#594548` warm espresso) with **soft tinted ink** (`#C7B3F1` lavender on eggplant; warm taupe `#D7D9D8` for secondary text) rather than harsh `#FFFFFF` on `#000000`.
- **Tight 3–4 role semantic palette:** Each deck runs on a strict 3–4 role system (home canvas, primary ink, muted/structural tone, and **1–2 disciplined accents**), keeping total deck hexes low (`16–30` including diegetic UI mockups).
- **Structural canvas shifts only:** Changing the full slide background is reserved strictly for three deliberate narrative roles:
  1. **Bookend canvas** (opening title & closing thank-you): e.g., `#EF5350` coral (`jewel-talk-2024` `s01`–`s03`, `s75`) or `#594548` espresso (`shaders-quickie-2025` `s01`, `s45`–`s47`).
  2. **Act / chapter divider canvas:** e.g., `#313325` olive (`jewel-talk-2024` `s04`, `s15`, `s37`, `s65`) or `#626972` cool slate (`not-just-plain-text-2024`, 9 chapter slides).
  3. **Context / language-layer canvas:** e.g., `#50BFA0` mint-teal (`shaders-quickie-2025` `s24`–`s25`, `s28`–`s32`) dedicated exclusively to Kotlin/Compose host code so the audience immediately distinguishes host wiring from `#EBEDEC` AGSL shader code.
- **Stage vs. specimen polarity contrast:** Let embedded UI specimens pop naturally against the stage — crisp light UI windows floating over a dark stage (`18/20` specimens in `jewel-talk-2024`), dark IDE tool windows framed on warm paper (`not-just-plain-text-2024` `s128`), or neutral paper mattes framing vivid live shaders (`shaders-quickie-2025`).
- **Flat solid fills:** Slide-level shapes and typography use clean flat fills — zero decorative gradients or drop shadows. Localized colors outside the palette appear *only* inside diegetic mockups (macOS traffic lights, Pixel weather widget, HTML `<font color>` demos).

### What Adapts Per Talk
- **Polarity (light vs. dark home canvas):** Choose based on the talk's subject matter and specimen contrast (warm paper for code/diagrams/Markdown; deep tinted dark when showcasing light desktop UI components).
- **Palette personality:** Each talk invents its own cohesive color story (warm paper + terracotta + mint; eggplant + lavender + chartreuse + coral; paper + cool slate + ochre). Do not recycle one talk's hex codes mechanically.

---

## 3. Typography & Editorial Hierarchy

### What Stays Invariant
- **Expressive display + clean humanist body + JetBrains Mono:** Pair at most **2 primary prose/display families** (or 1 versatile variable grotesk across weights `400–900`) plus `JetBrains Mono` whenever code or API identifiers appear.
- **Hard legibility floor (`>= 20 px`, typically `>= 28–35 px`):** Across all **822 text nodes** in the 3 reference decks, **zero** drop below `20 px` (`28 px` min in Shaders, `20 px` min in Jewel release micro-pills, `35 px` min in NJPT).
- **Standardized `48 px` working register + `4–6×` hero contrast:**
  - **Working prose / diagram / list copy:** clusters tightly around **`48 px`** (`85.7%` of all `Oscine` nodes in NJPT; bullet/annotation tier in Jewel & Shaders).
  - **Section headers & statements:** **`68–116 px`**.
  - **Act dividers & poster impact words:** **`155–297 px`** (`s04` `WHY` `155 px` Black; `s001` `NOT JUST PLAIN TEXT` `180 px`; `s20` `AI` / `s33` `JCEF` / `s45` `WEEKS→DAYS` `250 px`; `s31` `PREVIEW` `297 px`).
  - **Consistent line height:** `1.26–1.31×` font size.
- **Emphasis without boxes or underlines:** Highlight a single keyword or transition focus via **color swap** (`#9B3A0E` terracotta, `#8C6200` ochre, `#E3F272` chartreuse, `#A74EBF` orchid), **typeface/weight swap**, or **opacity dimming** of prior lines (`opacity: 0.50–0.68`, e.g., Jewel `s05`–`s08`, Shaders `s03`–`s04`, NJPT `s027`).
- **Tinted monochrome `Noto Emoji` as graphic punctuation:** Emojis are rendered as flat vector-style `Noto Emoji` tinted to the deck's accent or muted ink at graphic scale (`34–225 px` — `🖱️`/`📐`/`🎢`/`🧩` at `225 px` in Jewel; `🐰`/`👻`/`🙄` at `98–138 px` in NJPT; `🥰` at `115 px` in Shaders), never small glossy bitmap system emojis.
- **Zero bureaucratic chrome:** Zero slide numbers, zero progress bars, zero persistent top headers/eyebrows, zero recurring footers or speaker handles. Speaker identity lives strictly on the opener and/or outro.
  - *Single earned exception:* Contextual **bottom-only** metadata when the narrative genuinely requires live tracking — specifically Jewel Act 2's bottom-left `78 px` feature title + bottom-right `#E3F272` Android Studio release pill (`🐨 Koala.2` → `🐞 Ladybug.2` → `🔜 Meerkat.1` → `🔮 ??????`), or Shaders' bare `28 px` bottom-right attribution URL on third-party shader demos.

### What Adapts Per Talk
- **Typeface voice:** Match the subject — playful rounded geometric + humanist (`Fredoka` + `Assistant` for a quick, fun shaders talk), crisp modern grotesk (`Hanken Grotesk` for a design-system/IDE talk), or bold ALL-CAPS editorial display + humanist (`Novecento Sans` + `Oscine` for a typography/Markdown talk).
- **One-off voice fonts:** A single ironic script or handwritten aside (`Snell Roundhand` on NJPT `s003`, `Nanum Pen Script` `"...how?"` on NJPT `s077`) works *because* it appears once per talk.

---

## 4. Composition, Whitespace & Slide Archetypes

### Compositional Rules
- **Bare canvas over cards:** Text statements, lists, and headers float directly on the canvas (`58%–88%` of non-code slides use zero card containers). Filled surfaces are reserved strictly for code cards, compact pills/badges, diagram nodes, or readability scrims over full-bleed shaders.
- **Alignment nuance (paragraph vs. stage):** Multi-line copy, code, and stacked lists are overwhelmingly **left-aligned (`start`)**. Stage placement intentionally alternates between **centered focal moments** (~`30–33%` of top-level text nodes sit within `±100 px` of horizontal center for dividers, punchlines, and single-hero showcases) and **generous left-anchored editorial grids** (median outer margins `225–534 px` left, `144–330 px` right).
- **Custom composables are the exception, not the norm — and when used, keep them atomic:** Default to declarative `.deck.json` nodes, layouts, themes, transitions, and built-in effects/presets. Only reach for a custom Compose specimen to demonstrate real live code behavior (actual UI, text shaping, rendering pipelines, live shaders, or interactive demos) or to achieve a bespoke visual effect that built-in nodes and effects genuinely cannot express. When a custom specimen *is* warranted, keep it strictly scoped to a single independent dynamic widget (e.g., one streaming text box, one live shader, one telemetry chart, one rolling counter, or one custom glyph-slicing canvas). Never bundle side-by-side comparisons (such as Web + divider + Android), a live preview + its telemetry HUD, static headings, hairlines, accent underlines, or callout columns inside one monolithic composable — doing so collapses unrelated elements into a single Studio selection box and destroys independent positioning, resizing, styling, and Timeline choreography. Place multiple independent specimen nodes alongside native `.deck.json` `text`, `shape`, and `connector` nodes instead. Only group sub-elements inside one composable when they share tightly coupled geometry or physics (such as damped inter-element spring ripples, canvas glyph slicing, or pointer-linked overlays).

### Seven Recurring Slide Blueprints

| Archetype | Structural Blueprint | Canonical Examples |
|---|---|---|
| **1. Title & Speaker Lockup** | Bold asymmetric or staggered typographic hero (expressive display, 1 accent word/element) + quiet subtitle + clean speaker identity (bottom-right handles, bottom-left co-speaker cutout portrait tiles on accent squares, or stacked lockup). Zero conference logo clutter. | Shaders `s01` (espresso canvas, stacked `Fredoka` + bottom-right handles); Jewel `s01`–`s03` (coral canvas, `sparkles.png` + chartreuse cutout portrait tiles & curved arrows); NJPT `s001` (`180 px` staggered collage + black/amber geometric accents). |
| **2. Act Divider & Bold Statement / Punchline** | Full-bleed accent/divider canvas with 1–3 centered ALL-CAPS words (`98–155 px`), or bare home canvas with a single floating thesis (`68–116 px`) or giant `215–297 px` word. Optional dim-back stack (`opacity: 0.5–0.68`) as points accumulate. | Jewel `s04`/`s15`/`s37`/`s65` (`WHY`, `SHOW ME`, `WHAT NEXT`, `ALMOST DONE` on olive) & `s05`–`s08` thesis dim-stack; NJPT `s002`/`s025`/`s073` (slate dividers) & `s024` (`DO NOT WANT`); Shaders `s02`–`s04`. |
| **3. Progressive Code Walkthrough** | Either a **symmetric 2-column split** (dark code card left + live matte-framed preview or rendered UI mockup right) or a **centered solo code stage** on a language-coded canvas. Code grows incrementally across sequential slides; zero side paragraphs. | Shaders `s14`–`s23`, `s26`–`s27`, `s33`–`s44` (AGSL left + `416×416` live SkSL right) & `s24`–`s25`, `s28`–`s32` (centered Kotlin on `#50BFA0`); NJPT `s028`–`s039`, `s104`–`s107` (1–2 line Markdown + rendered card & magnifying loupe). |
| **4. Live Demo / Specimen Stage** | Full-focus centered live specimen (`16:9`, `1:1`, phone, or desktop window aspect) with optional quiet bottom attribution or bottom-only feature/release strip. Complex UIs either **peek-left (`x < 0`) + 3–4 short right-side takeaways** or assemble piece-by-piece via **spatial constellation** (earlier pieces shrink/dock and dim to `0.25` as the full window locks in). | Shaders `s05`–`s09` (live SkSL + `28 px` URL); Jewel `s16`→`s17` & `s18`→`s19` (peek-left + `✦` takeaways), `s25`–`s30` (6-step Gemini constellation), `s59`–`s64` (panoramic filmstrip); NJPT `s125` & `s128` (interactive Markdown split + dark Gemini chat). |
| **5. Diagram, Taxonomy & Comparison** | Clean rounded pills (`2–3` colors max) or nested stroked frames connected by round-cap dotted (`dash`) or solid arrows drawn progressively with `lineDraw`. Side-by-side or panoramic comparisons swap one slot while keeping the anchor pinned. | Shaders `s10`–`s11` (`GLSL` → `SkSL`/`AGSL` dotted fork); NJPT `s004`–`s008` & `s089`–`s096` (nested AST recursion boxes with dimmed outer layers); Jewel `s14` (9-beat org fist-bump → `trace` Jewel diamond) & `s63`–`s64` (legacy vs. cohesive dialog swap). |
| **6. Humor & Visual Interlude** | Bare canvas + a single typographic gag, meme with zero explanatory caption, animated emoji reaction, or literal wordplay (`SYNERGY!` slashed out, `WEEKS`→`DAYS` slot roll, `HTML & CSS**` heavy lifting, `RECURSION` + jiggling `👻`). | NJPT `s011`–`s013` (`248 px` `**`), `s057` (`👨‍🍳🤌`), `s063` (bare `xkcd`), `s090` (`👻` jiggle); Jewel `s09`, `s12`–`s13`, `s31` (confetti + `325` issue badge), `s45`–`s46`; Shaders `s16` (`???(4)`), `s40` (`Fields` vs `Functions`). |
| **7. Outro & Takeaway** | Returns cleanly to the bookend canvas (or home canvas) with crisp `THANK YOU`, 1–2 links/QR/social handles, and optionally one warm closing joke. Always consider a final blank `#000000` presenter safety slide (as in Shaders `s48`) if presenting live. | Shaders `s45`–`s47` (starfield `THANK YOU!` → QR/blog → `Enjoy losing your sanity 🥰`); Jewel `s71`–`s75` (thesis reprise → `RAISE THE BAR / QUALITY` → coral `Thank you!`); NJPT `s136` (`THANK YOU ♥️` + 2 slate handles). |

---

## 5. Pacing, Storytelling & Beat Choreography

- **One micro-delta per step (`1.94` mean beats/slide in Keynote ports):** **`78.8%` of slides (`204 / 259`)** in the ported decks have just **1 or 2 beats** (`110` 1-beat, `94` 2-beat). Only `7.7%` (`20 / 259`) have `4+` beats — reserved for rich visual choreography like Jewel `s14` (9 beats: 4 orgs → fist bumps → Jewel diamond), Shaders `s16` (7 beats: vector deconstruction punchline), or NJPT `s027` (6 beats: 4 points → dim-back).
- **Important Keynote-limitation caveat (why the ports are slide-heavy):** A significant share of the high slide counts (e.g., `136` slides in NJPT), `1–2`-beat micro-slides, and `0 ms` end-of-slide bridge beats comes from **working around Keynote's animation limits**. Keynote cannot combine Magic Move with stagger, spring-feeling curves, or relational "physics" (such as neighboring elements being pushed aside to make room, or motion rippling through semantically connected items). To get those effects in Keynote, transitions have to be emulated manually with build animations followed by a zero-delay straight cut (`none`) onto a visually identical staging slide pre-set for the next mini-transition.
  - **What to preserve in native Ciacola:** Keep the **perceptual craft** — crisp incremental deltas and expressive, purposeful, relational motion (staggered choreography, spring-like easing, neighbor push-aside, and causal ripples) rather than canned PowerPoint/Keynote transitions or bloated multi-bullet walls.
  - **What *not* to copy mechanically:** Do not multiply visually identical staging slides or shy away from native stagger/springs/relational choreography when Ciacola's features (multi-beat `change` builds, `after` + `delayMs` chains, springs, per-piece morphs, and live Compose specimens) exist specifically to eliminate Keynote's manual finagling.
- **Bridge beats (`autoAdvanceMs`) eliminate dead clicks:** Across the 3 decks, **`73 / 87`** `autoAdvanceMs` entries sit on the **final beat of a slide** (mostly `0 ms`, plus deliberate `100–1000 ms` holds like Jewel `s45`'s `1000 ms` `WEEKS` pause before rolling to `DAYS`). Use end-of-slide bridge beats when a slide must retract a callout, exit a specimen, or flow seamlessly into the next slide without forcing a dead click — and use `after` + `delayMs` within a single beat for mid-slide sequential steps.
- **Reveal order follows visual causality:** Draw the connector *then* reveal the target label (`lineDraw` → `after` text); enter the updated code *then* wipe in the updated shader preview (`code` → `after` `wipe right` specimen); reveal the whole list *then* dim everything except the bridge point to the next section (`s027`).
- **Act rhythm & narrative callbacks:** Structure longer talks into clear 3–4 act arcs separated by unmistakable divider slides, and plant callbacks that pay off later (e.g., NJPT's `"Reticulate splines"` Swing/Compose label on `s003` returning resolved on `s111`; Jewel's `Better Dev UX ➡️ Better UX` thesis opening Act 1 on `s05` and reprising on `s71`).

---

## 6. Motion & Transition Signature

### Slide Transitions: Cut by Default, Morph or Choreograph When Objects Persist
Out of **256 outgoing transitions** across all 3 decks:
- **Hard cut (`none`) — `73.4%` (`188 / 256`):** The default for rapid code stepping, punchlines, and chapter-divider shocks — *and also* heavily inflated by Keynote staging seams, where a hand-built transition cuts instantaneously (`autoAdvanceMs: 0` + `none`) to a visually identical next slide pre-rigged for the next mini-transition. In native Ciacola, avoid flashy built-in transition spam, but do not treat the raw `73.4%` hard-cut ratio as a quota against clean in-slide choreography or bespoke transitions.
- **Spatial `magicMove` — `17.6%` (`45 / 256`):** The signature narrative connector (`500–600 ms` median, `93%` `easeInOut`). Use *only* when shared elements genuinely persist and transform in space: shrinking prior thesis lines (`Jewel s05–s07`), docking Gemini cards into a constellation (`Jewel s25–s29`), zooming a headline into an eyebrow (`Jewel s38–s40`), repositioning code/diagrams (`Shaders s03, s10, s22, s26–s43`), or splitting/collapsing tokens (`NJPT s020–s022` `<wbr>`, `s060–s061` `GFM`).
- **Directional transitions — `< 7%`, strictly semantic:**
  - `dissolve` (`2.7%`, `7x`): Soft mood/state shifts (`200–700 ms`, or `2000 ms` slow outro dissolve on Shaders `s46→s47`).
  - **Paired spatial drawer (`Shaders`):** `reveal left` (`600 ms`) opens the `#50BFA0` Kotlin host layer (`s23→s24`, `s27→s28`); `slide right` (`600 ms`) closes back to `#EBEDEC` AGSL (`s25→s26`, `s32→s33`).
  - **Gallery filmstrip (`Jewel Act 3`):** `push left` (`700–750 ms`, `5x`) swipes horizontally across consecutive live UI specimens (`s50–s57`).
  - **Theatrical punctuation (`< 1%`):** `fadeThroughColor` (`#000000`, `300 ms`) entering a dark finale (`Shaders s44→s45`), `wipe` (`1.6%`, `4x`), `iris` (`1x`, `Shaders s47→s48` closing to blackout).

### Build Vocabulary, Timing & Curves
- **Four workhorse effects cover `85.9%` (`504 / 587`) of all effect builds:**
  1. `appear` (`31.5%`, `185x`) — instant, zero-fluff text/bullet/headline beats (`Jewel`, `NJPT`).
  2. `fadeMove` (`19.3%`, `113x`) — subtle directional glide (`~40–80 px` travel, never flying across the whole stage) for headlines, handles, and callouts.
  3. `dissolve` (`17.7%`, `104x`) — quiet opacity reveals for dimming scrims, diagrams, and masks.
  4. `lineDraw` (`17.4%`, `102x`) — animated connectors, arrows, underlines, and dashed spotlight boxes.
  - Secondary functional builds (`fromDarkness` `3.7%` for UI cards/specimens, `wipe` `2.9%` for shader compile-paint updates & handwriting sweeps, `moveIn` `2.0%`, `pop` `1.7%` for origin dots/badges, `keyboard` `1.0%` for Jewel's live word edits `Interactions`→`Microinteractions`, `trace` `0.7%` for the Jewel diamond) fill specific roles.
- **Snappy tempo:** Median build duration is **`400 ms`** (IQR **`300–500 ms`**; `500–700 ms` for `magicMove` and `lineDraw`). Avoid sluggish `> 800 ms` animations outside intentional finales (`Shaders s45`–`s47`).
- **Crisp easing:** Use `easeInOut` / `easeOut` for positional shifts and dissolves, and Ciacola's named Keynote presets (`"keynote.fadeMovePos"` for snappy decelerating entrances, `"keynote.fadeMoveExit"` for accelerating exits, `"keynote.moveIn"`/`"keynote.push"` when appropriate) instead of raw bezier decimals.
- **Tight `after` + stagger choreography:** `19.1%` (`141`) of builds chain via `after`, and `33.6%` (`248`) use small parallel `delayMs` offsets in **`100–300 ms` steps** so a single presenter click plays a crisp, rhythmic micro-sequence without needing extra clicks.
- **Ration theatrical candy:** `by: "character"` (`1 / 739` builds — Shaders `s01`), `sparkle` (`1x`), `shimmer` (`1x`), `jiggle` (`1x` — NJPT `s090` `👻`), and `zoom` (`6x` — Shaders finale only) stay memorable *precisely because* `99%` of the deck refuses to use them.
- **No discontinuous boolean emphasis builds on specimens:** `Boolean`, `Choice`, and `String` specimen parameters step instantaneously at midpoint without easing. Never attach a `Build.Change` flipping a boolean specimen param to toggle static labels, underlines, or color highlights — either animate native `.deck.json` nodes (`fadeMove`, `lineDraw`, `pop`, color/opacity `change`) or drive internal visual transitions with continuous `Float` (`0f..1f`) / `Color` params or dedicated specimen `track(...)` timelines.

---

## 7. Code & Technical Visuals

- **Aggressive line & column budgets:**
  - In code-heavy talks (`shaders-quickie-2025`), snippets stay at a **median of 10 lines** (hard ceiling **17 lines**) and **median 44 columns** (hard ceiling **68 columns**).
  - In conceptual/UI talks (`not-just-plain-text-2024`), code nodes are **1–2 lines** (`22/23` are 1 line, `<= 50` columns).
  - In product/UX talks (`jewel-talk-2024`), omit slide-level code blocks entirely (`0` code nodes) and show code only diegetically inside live IDE specimens.
- **Back-row monospace legibility:** Always `JetBrains Mono` at **`30–36 px`** for code blocks (`42–48 px` for inline/standalone API tokens). Never shrink code to fit more lines — split the slide or simplify the snippet instead.
- **Physical, diagrammatic spotlighting — zero IDE line-highlight stripes:** Across all **55 code nodes**, `highlightLines` is used **0 times**. Instead, draw the audience's eye physically:
  - Dim the surrounding slide (`~25%` black cutout scrim) + draw a bright accent dashed `lineDraw` ring around the exact token/expression + attach a short `38 px` callout annotation (`Shaders s14`–`s43`).
  - Slide a bright underline across tokens (`Shaders s18`, `s21`) or draw `lineDraw` arrows directly from code terms to a live rendered mockup or magnifying loupe (`NJPT s105`–`s106`).
- **Immediate visual feedback:** Whenever code mutates on screen, pair it side-by-side with the resulting live render and trigger the preview refresh (`wipe right`, `200–300 ms`) right `after` the code arrives so the audience feels cause and effect.

---

## 8. Anti-Patterns ("What Good Decks Never Do")

Use these negative constraints as a hard lint/critique checklist to prevent generic corporate or boilerplate slideware drift:

1. **Never write paragraphs or dense bullet walls.** No multi-sentence body blocks, no sub-bullets, no 50-word slides (`37` words is the single highest outlier across 259 slides), and no generic `•` bullet decks (use bare stacked lines or at most 3–4 short `3–6`-word `✦` fragments).
2. **Never add bureaucratic slide chrome.** No slide numbers, progress bars, section eyebrow breadcrumbs, running top titles, conference watermark logos, or persistent footer handles on content slides.
3. **Never trap prose in bento boxes, card grids, or decorative borders.** Do not put headings, takeaways, or 3-column feature lists inside tinted rounded cards with drop shadows. Let typography breathe directly on the open canvas.
4. **Never drop below `20 px` text — or cram 25+ lines of code onto a slide.** If code exceeds ~15–17 lines or needs `< 28 px` font size to fit, the slide is doing too much.
5. **Never decorate with gradients, drop shadows, or random accent rainbows.** Flat fills, one home canvas polarity, and 1–2 disciplined accents only. Canvas color changes must encode structure, never visual boredom.
6. **Never use glossy system emojis or stock clip-art.** Use flat tinted monochrome `Noto Emoji` at graphic scale, crisp custom vectors, or real live UI specimens.
7. **Never use static screenshots when a live specimen can run** — and never dump a complex multi-panel UI all at once when you can introduce it full-stage, peek-left with takeaways, or assemble it piece-by-piece.
8. **Never spam flashy transitions or character animations.** No 3D flips/cubes, no bounce-in bullet lists, no per-slide dissolves, and no `sparkle`/`zoom`/character-dissolve outside a single deliberate bookend or gag.
9. **Never leave awkward dead-click intermediate states.** If a beat exists only to clear a callout or shift layout before the next slide, bridge it with `autoAdvanceMs` (or clean `magicMove`) so every presenter click delivers a real story beat.
10. **Never imitate KPF/Keynote importer hacks in native Ciacola decks.** (See Section 9 below.)
11. **Never reach for custom composables by default — and never build monolithic "composite" specimens.** Custom Compose specimens are the exception, not the norm: use them only to show real live code behavior or a bespoke effect that built-in `.deck.json` nodes and effects cannot produce. When you do write one, never wrap two independent demos, a preview + telemetry bar, or static headings/dividers/underlines/badges inside one composable. Keep specimens atomic so every element on stage stays independently selectable, editable, and animatable in Studio and Timeline.

---

## 9. Quantitative Benchmarks & Importer Artifact Exclusions

### Reference Deck Metrics

| Metric | `shaders-quickie-2025` | `jewel-talk-2024` | `not-just-plain-text-2024` | Pooled / Cross-Deck |
|---|---:|---:|---:|---|
| **Slides / Total beats** *(incl. implicit Base)* | 48 / 103 | 75 / 139 | 136 / 260 | **259 / 502** (**1.94** beats/slide) |
| **1–2 beat slides** | 35 (72.9%) | 61 (81.3%) | 108 (79.4%) | **204 / 259 (78.8%)** |
| **`autoAdvanceMs` beats** *(0 ms / > 0 ms; end-of-slide)* | 30 *(28 / 2; 26 end)* | 13 *(8 / 5; 9 end)* | 44 *(37 / 7; 38 end)* | **87** *(73 at 0 ms, 14 > 0; **73 end-of-slide**)* |
| **Prose words/slide** *(med / max / `<= 10`)* | 0 / 16 / 91.7% | 5 / 30 / 78.7% | 8 / 37 / 66.2% | **med 6** (**74.5%** `<= 10` words) |
| **Median stage whitespace** *(2D foreground union)* | 70.6% *(77.7% non-spec)* | 80.2% *(86.8% non-spec)* | 90.6% *(90.7% non-spec)* | **70.6%–90.6%** open canvas |
| **Home canvas share / max run** | `#EBEDEC` 75% / 22 | `#29223A` 89%* / 21 | `#F2F2F0` 93% / 39 | **75%–93%** single home canvas |
| **Outgoing transitions** *(n = 256; final 3 omit)* | 55.3% `none`, 27.7% `magicMove` | 48.6% `none`, 35.1% `magicMove` | 93.3% `none`, 4.4% `magicMove` | **73.4% `none` + 17.6% `magicMove` = 91.0%** |
| **Builds** *(enter / change / exit / emphasis)* | 180 *(108/13/59/0)* | 177 *(121/42/14/0)* | 382 *(260/97/24/1)* | **739** *(med **400 ms**, IQR 300–500 ms)* |
| **Font floor (`< 20 px` nodes) / body median** | 28 px (`0`) / 48 px | 20 px (`0`) / 78 px | 35 px (`0`) / 48 px | **`0 / 822` below 20 px** |
| **Code nodes** *(med / max lines; size; highlights)* | 32 *(10 / 17; 30 px; 0)* | 0 *(inside IDE specimens)* | 23 *(1 / 2; 36 px; 0)* | **55 nodes** (`<= 17` lines, `0` highlights) |
| **Live specimens** *(placements / unique refs / slides)* | 36 / 14 / 31 slides | 49 / 20 / 26 slides | 2 / 2 / 2 slides | **87 placements / 36 refs / 59 slides (22.8%)** |
| **Repeating chrome** *(headers / footers / slide #)* | 0 / 0 / 0 | 0 / 0 / 0 *(Act 2 bottom strip)* | 0 / 0 / 0 | **0** repeating chrome |

*\*`jewel-talk-2024`: 65 slides on `#29223A` plus 2 slides (`s52` `#252134`, `s53` `#262138`) with minor sRGB/P3 import drift = 67/75 (89.3%).*

### Rejected KPF / Keynote-Importer Artifacts & Keynote Workarounds (Do NOT Imitate in Native Ciacola Decks)
When authoring native Ciacola `.deck.json` decks (or calibrating automated critique), discard these Keynote-specific mechanics found in the ported files:
- **Zero-delay visually-identical staging slides (`autoAdvanceMs: 0` + `none`):** Used in Keynote to manually emulate Magic Move when needing stagger, spring-like motion, or relational physics (neighbors shifting aside to make room, or motion rippling across semantically connected elements). In Ciacola, use native multi-beat `change` builds, springs, `after` chains, per-piece morphs, and live specimens instead of multiplying dummy slides.
- **Absolute sub-pixel coordinates & radii** (`62%–77%` fractional frames like `408.71`, `cornerRadius: 28.5`, `fadeMove` distances like `55.9`) and auto-slugified IDs (`rect-1`, `node-2`). Use clean grid values and `row`/`column`/`stack` layouts where helpful.
- **Separated background `shape` + `surface: { padding: 0 }` on `code` nodes** (`32/32` in Shaders; separate pill rects behind text on `97` slides total). In Ciacola, use native `surface: { fill, stroke, cornerRadius, padding }`.
- **Raw 3-decimal cubic bezier arrays** (`136` total across the 3 decks: `126` builds + `10` transitions, 100% matching Keynote presets). Use named presets (`"keynote.fadeMovePos"`, `"keynote.fadeMoveExit"`, `"easeInOut"`).
- **Opaque background-colored masking rects & `3376×3061` boolean scrim paths** (Keynote workarounds for clipping/spotlighting in Shaders `s14`–`s43`, Jewel `s02`/`s10`–`s11`/`s14`/`s45`–`s46`/`s72`, NJPT's `45` `#F2F2F0` cover rects). Use native clipping, `loupe`, or clean overlays.
- **Off-canvas Keynote template bleed scraps & ghost nodes:** Jewel's `22` off-stage `#000000` bars (`x: -62` / `y: -61`, all `0` builds), NJPT's `17` `opacity: 0` leftover nodes (`s096`), `1`-RGB color-space drift (`#C7B3F1` vs `#C6B2F0`), `+1 ms` Keynote delays (`delayMs: 1`/`701`/`2501`), implicit-type `dissolve` transitions (`7` slides omitting `"type"`), unused header theme tokens (`#F4B942`/`#C95D63`/`Inter` in Shaders; `themes.midnight`/`paper` in NJPT), vectorized SVG text (`Jewel s13`), and single-line multi-`TextRun` splits (`68` occurrences).
