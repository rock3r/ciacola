---
name: Ciacola
description: A storyboard pad on paper that frames a dark slide stage and a working motion timeline.
colors:
  paper: "#F7F7F6"
  page-tint: "#FFFFFF"
  ink: "#14151A"
  ink-soft: "#3A3D46"
  graphite: "#6E7180"
  rule: "#D9DBE1"
  chip: "#EFEFEE"
  coral-tint: "#F8B7B5"
  pencil-red: "#E2403A"
  cta-edge: "#B8302C"
  cta-hatch: "#E5676A"
  cta-hover: "#F6A3A1"
  json-string: "#A8322C"
  json-number: "#23756A"
  paper-dark: "#17181C"
  page-tint-dark: "#1B1C21"
  ink-dark: "#E9E7E1"
  ink-soft-dark: "#B9BCC6"
  graphite-dark: "#8C91A1"
  rule-dark: "#2C2F38"
  chip-dark: "#24262D"
  coral-tint-dark: "#F3A7A5"
  pencil-red-dark: "#FF6B5E"
  json-string-dark: "#FF8A7E"
  json-number-dark: "#71D7C5"
  stage-bg: "#0B0D12"
  stage-fg: "#F4F1EA"
  stage-muted: "#A9B0C0"
  stage-subtle: "#6E7687"
  stage-accent: "#FF6B5E"
  stage-secondary: "#71D7C5"
  bar-default: "#7B93DB"
  bar-move: "#66C285"
  bar-text: "#4FB3D9"
  bar-code: "#D59BF6"
  bar-loop: "#F5A623"
typography:
  wordmark:
    fontFamily: "Alumni Sans, Arial Narrow, sans-serif"
    fontSize: "calc(62 * var(--u))"
    fontWeight: 800
    lineHeight: 1
    letterSpacing: "0.012em"
  display:
    fontFamily: "Alumni Sans, Arial Narrow, sans-serif"
    fontSize: "calc(85 * var(--u))"
    fontWeight: 700
    lineHeight: 0.78
    letterSpacing: "-0.022em"
  headline:
    fontFamily: "Alumni Sans, Arial Narrow, sans-serif"
    fontSize: "clamp(46px, 5.4vw, 86px)"
    fontWeight: 700
    lineHeight: 0.84
    letterSpacing: "-0.015em"
  title:
    fontFamily: "Alumni Sans, Arial Narrow, sans-serif"
    fontSize: "calc(32 * var(--u))"
    fontWeight: 700
    lineHeight: 1
    letterSpacing: "0.005em"
  label:
    fontFamily: "Alumni Sans, Arial Narrow, sans-serif"
    fontSize: "calc(21 * var(--u))"
    fontWeight: 700
    lineHeight: 1
    letterSpacing: "0.03em"
  body-lede:
    fontFamily: "Hanken Grotesk, system-ui, sans-serif"
    fontSize: "clamp(19px, 1.45vw, 22px)"
    fontWeight: 400
    lineHeight: 1.45
  body:
    fontFamily: "Hanken Grotesk, system-ui, sans-serif"
    fontSize: "18px"
    fontWeight: 400
    lineHeight: 1.55
  slide-title:
    fontFamily: "Inter, system-ui, sans-serif"
    fontSize: "calc(78 * var(--u))"
    fontWeight: 400
    lineHeight: 1
    letterSpacing: "-0.035em"
    fontVariation: "\"opsz\" 32"
  mono:
    fontFamily: "JetBrains Mono, ui-monospace, monospace"
    fontSize: "14.5px"
    fontWeight: 500
    lineHeight: 1.7
rounded:
  stage: "2px"
  bar: "4px"
  kbd: "6px"
  frame: "8px"
  segmented: "9px"
  button: "11px"
  key: "12px"
  cta: "14px"
spacing:
  frame-top: "46px"
  frame-inset: "18px"
  split-gap: "clamp(32px, 4vw, 72px)"
  page-gutter: "clamp(20px, 4vw, 48px)"
  section-gap: "clamp(96px, 11vw, 176px)"
  page-max: "1440px"
components:
  frame:
    rounded: "{rounded.frame}"
    padding: "46px 18px 18px"
  tab-chip:
    backgroundColor: "{colors.chip}"
    textColor: "{colors.ink}"
    typography: "{typography.label}"
    height: "calc(28 * var(--u))"
  cta:
    backgroundColor: "{colors.coral-tint}"
    textColor: "{colors.ink}"
    rounded: "{rounded.cta}"
    height: "calc(80 * var(--u))"
  cta-hover:
    backgroundColor: "{colors.cta-hover}"
  button-pill:
    backgroundColor: "{colors.paper}"
    textColor: "{colors.ink}"
    rounded: "{rounded.button}"
    padding: "11px 18px 9px"
  segmented:
    backgroundColor: "{colors.paper}"
    textColor: "{colors.ink}"
    rounded: "{rounded.segmented}"
    padding: "8px 12px"
  segmented-selected:
    backgroundColor: "{colors.ink}"
    textColor: "{colors.paper}"
  step-key:
    backgroundColor: "{colors.paper}"
    rounded: "{rounded.key}"
    width: "calc(82 * var(--u))"
    height: "calc(56 * var(--u))"
  kbd:
    backgroundColor: "{colors.paper}"
    textColor: "{colors.ink}"
    rounded: "{rounded.kbd}"
    padding: "1px 6px 0"
  stage:
    backgroundColor: "{colors.stage-bg}"
    textColor: "{colors.stage-fg}"
    rounded: "{rounded.stage}"
  terminal:
    backgroundColor: "{colors.stage-bg}"
    textColor: "{colors.stage-fg}"
    rounded: "{rounded.stage}"
    padding: "16px 18px"
---

# Design System: Ciacola

## Overview

**Creative North Star: "The Storyboard Pad"**

The page is a sketch pad on a desk. Off-white paper carries ink frames drawn with a slightly shaky
pencil line. Each frame has a tab chip in its top corner that names what it holds. Inside the
largest frame sits a dark slide stage, the same "stageDark" theme that the Ciacola app uses. The
pad around it is the paper world. The stage is the screen world. The two never mix.

The first viewport is one fixed composition: a stage frame, a notes column with the headline and
the main action, and a timeline frame along the bottom. The timeline is real. A visitor can play,
pause, drag the playhead and step through Build Steps, and the stage shows the same frame at the
same time, forward or backward. Below the first viewport, "sheets" repeat the frame-and-tab idea in
a looser two-column layout, with small working demos of Magic Move and text and code morphs.

Density is moderate. Type is condensed and uppercase for names and headings, and calm and readable
for running text. Colour on paper is almost all ink and graphite. One pencil red marks motion,
position and focus. Graphite hatching gives texture where a flat fill would look empty.

**Key Characteristics:**

- Paper background with a raster paper texture, multiplied over a page tint.
- Ink frames (2px) with an SVG turbulence filter that makes the line look hand-drawn.
- Tab chips with one slanted corner, on every frame.
- A dark slide stage that keeps its dark theme in both page themes.
- One pencil red for motion and focus, never for decoration.
- Hatched fills (thin diagonal lines) on the main action, the step keys and timeline transitions.
- A light theme and a dark graphite theme, chosen by `prefers-color-scheme`.

Raster plates (paper, hatch band, graphite band) and the mascot images are not in the repository.
They are hosted externally at static.sebastiano.dev. Everything else is drawn in HTML, CSS, SVG or
canvas.

## Colors

The palette is ink on paper, plus one pencil red, plus a separate dark palette for the slide stage.

### Primary

- **Pencil Red** (`pencil-red`, dark theme `pencil-red-dark`): the colour of motion and attention.
  It draws the nav hover underline, the timeline playhead and handle, the focus ring, the short
  slanted bullet marks in fact lists, and the underline of the attribution link. On light paper it
  measures 3.9:1, so it is for lines and marks, not for text.
- **Coral Tint** (`coral-tint`): the soft fill behind the main action, text selection, the hover
  fill of buttons (mixed 45% into paper), and the "Ciacola" column of the comparison table (30% in
  light, 12% in dark).

### Secondary

- **CTA Edge, Hatch and Hover** (`cta-edge`, `cta-hatch`, `cta-hover`): fixed colours that belong
  only to the "View on GitHub" action. They do not change with the theme, so the action is a light
  coral object with dark text in both themes.

### Neutral

- **Paper** (`paper` / `paper-dark`): the base surface. Buttons and keys fill with paper so they
  read as cut-outs of the page.
- **Page Tint** (`page-tint` / `page-tint-dark`): the colour under the paper texture. The texture
  multiplies over it.
- **Ink** (`ink` / `ink-dark`): text, frame lines, dividers, the selected segment fill.
- **Ink Soft** (`ink-soft` / `ink-soft-dark`): secondary running text, table cells, key legends.
- **Graphite** (`graphite` / `graphite-dark`): minor ticks, seconds labels, dashed lane rules,
  hatching. At 4.5:1 on paper it is the lightest colour allowed for small text.
- **Rule** (`rule` / `rule-dark`): notebook lines in the notes frame and table row lines.
- **Chip** (`chip` / `chip-dark`): the fill inside a tab chip.

### Stage palette

The stage uses the app's own "stageDark" theme. These colours appear only on dark slide surfaces:
the hero stage, the mini stages, terminals and the product mocks.

- **Stage Black** (`stage-bg`): every slide and terminal background.
- **Stage Ivory** (`stage-fg`): slide text and code identifiers.
- **Stage Muted** (`stage-muted`): subtitles and punctuation in code.
- **Stage Subtle** (`stage-subtle`): the dimmest stage tone. It measures 4.26:1 on stage black, so
  use it for large text and for marks, not for small text.
- **Stage Coral** (`stage-accent`) and **Stage Teal** (`stage-secondary`): code keywords, strings
  and types, terminal prompts, and accent tiles.

### Timeline bar colours

The bar colours copy the Studio timeline: `bar-default` for general builds, `bar-move` for Magic
Move, `bar-text` for text morphs, `bar-code` for code morphs, and `bar-loop` for loops. Bar labels
are always Stage Black on the bar colour.

### Named Rules

**The One Pencil Rule.** Pencil red means "this is moving, or this is where you are". Use it for
the playhead, focus, hover underlines and list marks. Do not use it as a fill, a background or a
text colour on paper.

**The Two Worlds Rule.** Paper tokens stay outside the stage. Stage tokens stay inside it. The
stage is dark in both page themes, because it shows what the app shows.

## Typography

**Display Font:** Alumni Sans (fallback Arial Narrow), weights 600 to 800
**Body Font:** Hanken Grotesk (fallback system-ui), weights 400 to 600
**Slide Font:** Inter with the optical size axis (fallback system-ui), only on the stage
**Mono Font:** JetBrains Mono (fallback ui-monospace), weights 400 to 600

**Character:** Alumni Sans is tall and condensed. Set in uppercase, it looks like hand-lettered
labels on a storyboard. Hanken Grotesk is a quiet, open sans for reading. Inter belongs to the
slides, so slide text looks like the app's output and not like the page.

### Hierarchy

| Role | Font | Weight | Size | Line height | Tracking | Use |
|---|---|---|---|---|---|---|
| Wordmark | Alumni Sans | 800 | 62 units | 1 | 0.012em | "Ciacola" in the header, uppercase |
| Display | Alumni Sans | 700 | 85 units | 0.78 | -0.022em | Hero headline, uppercase |
| Headline | Alumni Sans | 700 | clamp(46px, 5.4vw, 86px) | 0.84 | -0.015em | Section headings, uppercase, max 15ch, balanced wrap |
| Title | Alumni Sans | 700 | 32 units | 1 | 0.005em | Nav links, uppercase |
| Label | Alumni Sans | 600 to 700 | 21 units | 1 | 0.03em | Tab chips and captions, table headers, button text, uppercase |
| Body lede | Hanken Grotesk | 400 | clamp(19px, 1.45vw, 22px) | 1.45 | normal | First paragraph of a section, max 46ch |
| Body | Hanken Grotesk | 400 | 18px | 1.55 | normal | Supporting text in Ink Soft, max 50ch |
| Slide title | Inter | variable | 78 units | 1 | -0.035em | Slide text on the stage |
| Mono | JetBrains Mono | 500 to 600 | 13.5px to 15.5px | 1.6 to 1.7 | normal | JSON, terminals, timeline readouts, segmented buttons |

"Units" are comp pixels (see Layout). Below 1100px they become plain CSS pixels, and the hero
sizes change to fixed or clamped values.

### Named Rules

**The Uppercase Label Rule.** Every name on the pad (wordmark, nav, tabs, headings, buttons,
table headers) is Alumni Sans in uppercase. Running text is never uppercase.

**The Slide Font Stays on Stage Rule.** Inter appears only inside a stage. The page itself never
uses it.

**The Tabular Numbers Rule.** Every live number (timecode, Build Step count, seconds, timers) uses
`font-variant-numeric: tabular-nums`, so the digits do not jump while they change.

## Layout

The hero is one composition, laid out in comp pixels on a 1536 x 1024 grid. One unit
(`--u`) equals `min(100cqw / 1536, 100svh / 1024)`. The whole first viewport therefore scales as one
picture and always fits the window. The header is 72 units tall and overlaps the top of the pad.

| Frame | Position (units) | Size (units) | Holds |
|---|---|---|---|
| Stage frame | 12, 92 | 1135 x 650 | The 16:9 stage, a scene tab, a ratio tab |
| Notes frame | 1164, 92 | 362 x 650 | Headline, lede, main action, attribution, on notebook lines every 32 units |
| Timeline frame | 12, 762 | 1514 x 248 | The timeline and the two step keys |

Below the hero, each section is a "sheet": max width 1440px, side padding `page-gutter`, and a
top margin of `section-gap`. Most sheets use a split grid of 5fr text to 7fr demo, with a gap of
`split-gap`. Sheets alternate: every second sheet flips to 7fr demo and 5fr text. Frames below the
hero have 46px of top padding to clear the tab, and 18px on the other sides.

**Responsive behaviour.**

- **1100px and wider:** the hero is the fixed composition above.
- **Below 1100px:** the unit becomes 1px. The header wraps, with a 2px ink bottom border. The pad
  becomes a stacked column: stage, then notes, then timeline. The stage scales to the column width.
  The timeline drops its lane labels and tracks, and keeps the ruler, slide row and playhead. Split
  sheets become one column. The comparison table becomes stacked cards, with a column label above
  each cell.
- **Below 560px:** tab captions hide. Demo controls stack. The Studio mock drops its slide list.
  The peeking mascot hides.

### Named Rules

**The Comp Pixel Rule.** Every hero size is a multiple of `--u`. Do not use raw pixels in the hero
above 1100px.

## Elevation & Depth

The system is flat. There are no blurred drop shadows. Depth comes from line weight, hatching and
keycap edges.

- **Keycap edge:** pressable keys have a thicker bottom border (5px on step keys, 4px on pill
  buttons, 3px on `kbd`). On press, the border thins to 2px and the key moves down by the same
  amount, so it looks pushed in.
- **Hairline inset:** stage tiles and timeline bars carry a 1px inset line
  (`inset 0 0 0 1px`) so that touching shapes stay separate.
- **Plates:** in the dark theme, raster plates drop to 55% opacity so they sit back on the graphite
  page.

### Named Rules

**The Pressed Key Rule.** A thick bottom edge means "this is a key you can press". Use it only on
buttons and keyboard keys, and always pair it with the press movement.

## Shapes

Corners are small and practical. Frames use 8px (8 units in the hero). Buttons use 9px to 12px.
Small parts (bars, fields, swatches) use 2px to 4px. The stage, terminals and mocks use 2px, so
they read as screens set into the frame.

- **Pencil line:** frames, the header rule, and the dividers inside the hero use the `#pencil` SVG
  filter (fractal noise, displacement scale 2.4). The table rules and the footer rule stay crisp.
- **Tab chip:** a filled ink shape with one slanted side (16 units) and a 7-unit top corner radius.
  The fill inset shows a 2px ink outline. Left tabs slant on the right. Right tabs mirror it.
- **Hatching:** repeating diagonal lines, 1px wide, at 118°, 124° or 32°. The main action uses two
  layers of hatch over coral. Step keys use graphite hatch at 30%. Timeline transitions use graphite
  hatch at 60%.
- **Timeline marks:** Build Step markers are diamonds (squares turned 45°). The playhead handle is
  a pentagon that points down.

## Components

### Frame with tab

The signature container. A frame is a 2px ink outline with the pencil filter and an 8px radius. A
tab chip sits in the top-left corner (at 6px, 2px) and names the content: "Notes", "Timeline",
"Compare", "Terminal", a file name. An optional tab caption next to the chip gives real facts about
the content, such as "magicMove · 900 ms". Captions hide below 560px.

### Main action ("View on GitHub")

- **Shape:** 342 x 80 units, 14-unit radius, 2.5px edge in `cta-edge`.
- **Fill:** Coral Tint with two layers of hatch in `cta-hatch`.
- **Content:** the GitHub mark, a 2px vertical rule, then the label in Alumni Sans 700 at 44 units.
- **Hover:** the fill changes to `cta-hover`. **Press:** scales to 0.97 over 160ms.
- It appears twice: in the hero notes and in the footer.

### Pill button

- **Shape:** 11px radius, 2px ink border, 4px bottom edge.
- **Text:** Alumni Sans 700, 21px, uppercase.
- **Hover:** Coral Tint mixed 45% into paper. **Press:** moves down 2px, edge thins to 2px.

### Segmented control

- **Shape:** 9px radius, 2px ink border, 1.5px ink lines between segments.
- **Text:** JetBrains Mono 600, 13px, because the options are real code values (`fromCenter`,
  `linear`).
- **Selected:** ink fill, paper text. **Hover (not selected):** Coral Tint mixed 45% into paper.
- It is a radio group (`role="radio"` with `aria-checked`).

### Step keys

Two large keys at the right of the timeline frame: "Step back" and "Step forward". Each key is
82 x 56 units with a 12-unit radius, graphite hatching, and a 5px keycap edge. The word sits under
the key in Alumni Sans 700. The keys mirror the `J` and `L` shortcuts.

### Keyboard key (`kbd`)

Inline key caps in running text: 1.5px ink border, 3px bottom edge, 6px radius, paper fill,
JetBrains Mono 600 at 0.8em.

### Motion timeline (signature)

A working copy of the Studio timeline.

- **Ruler:** 1.5px ink baseline. Minor ticks in graphite, major ticks in ink. Seconds in mono.
- **Slide row:** one outlined box per slide, with hatched transition blocks between slides.
- **Lanes:** one lane per element, with dashed graphite separators. Bars use the timeline bar
  colours, a 4-unit radius, Alumni Sans labels, a small curve icon, and tick marks for stagger
  offsets. Loop bars repeat a darker stripe at the loop period.
- **Playhead:** a 2px pencil-red line with a pentagon handle.
- **Input:** drag anywhere on the body to scrub. Keyboard: arrows move 100ms (1s with Shift),
  Home and End jump to the ends, `J` and `L` step, Space or `K` play and pause. The body is a
  `role="slider"` with a text value in seconds.
- **Isolation:** pointing at a lane or its label dims the other bars to 35% and the other stage
  elements to 22%.

### Stage and mini stage

A 16:9 Stage Black surface with a 2px radius. The hero stage runs three slides on one 11-second
clock, with a cube transition and a push transition between them, and seven Build Steps. Mini
stages in the sections run one demo each: a twelve-tile Magic Move with a spring and a stagger, and
a text or code morph by word or by character.

### Product mocks

The Studio and Presenter View mocks are drawn in HTML and CSS. They use the app's own dark IDE
colours, which are scoped to the mock. They are pictures, so they are hidden from assistive
technology.

### Mascots

Mascot images sit beside section text. They are decorative (empty `alt`), lazy-loaded, sized with
`clamp()`, and turned by 4° to 6°. Side mascots tilt left or right to match the side of the split.

### Motion

| Token | Value | Use |
|---|---|---|
| Ease out | cubic-bezier(0.23, 1, 0.32, 1) | All interface transitions, 120ms to 220ms |
| Ease in-out | cubic-bezier(0.77, 0, 0.175, 1) | Slide transitions |
| Standard | cubic-bezier(0.4, 0, 0.2, 1) | Moves inside text and code morphs |
| Spring | 1 - e^(-6.5x) cos(11x) | Letter rise, tile pop-in |
| Soft spring | 1 - e^(-7x) cos(8x) | Magic Move travel |

One clock drives every element, so play, drag and step all show the same frame. With
`prefers-reduced-motion: reduce`, CSS transitions stop, the hero opens paused on a settled Build
Step, steps jump straight to their end state, and the section demos show the end state at once.

## Do's and Don'ts

### Do:

- **Do** put new content in a frame with a tab chip that names the content.
- **Do** size hero parts in comp units (`calc(n * var(--u))`) on the 1536 x 1024 grid.
- **Do** use Pencil Red only for the playhead, focus, hover underlines and list marks.
- **Do** keep slides, terminals and mocks on Stage Black in both page themes.
- **Do** set every label and heading in Alumni Sans uppercase, and running text in Hanken Grotesk.
- **Do** give every pressable key a keycap edge and a press movement.
- **Do** use tabular numbers for any number that changes while you watch.
- **Do** give every animation a reduced-motion path that shows the end state.

### Don't:

- **Don't** use Pencil Red as text on paper. It measures 3.9:1.
- **Don't** use Graphite for small text on anything lighter than paper, or Stage Subtle for small
  text on Stage Black.
- **Don't** put paper colours inside the stage, or stage colours on the paper.
- **Don't** add blurred drop shadows. Depth comes from lines, hatching and keycap edges.
- **Don't** use Inter outside the stage.
- **Don't** commit raster images. Plates and mascots are hosted at static.sebastiano.dev.
