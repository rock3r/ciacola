# Keynote and PowerPoint animation landscape

Research note: what Apple Keynote and Microsoft PowerPoint offer for slide transitions and
object/text animation, what Ciacola already covers, and which gaps are worth closing. No
implementation is implied. Visible talk copy stays provisional.

**Confidence.** Vendor docs describe the features but not the full effect lists (those only appear
in the apps), so many effect names below come from knowledge of the apps, not from a fetched page.
Names marked *(verify)* are the least certain and version dependent. Re-check them in the apps
before anything is committed to a spec. Keynote Magic Move and PowerPoint Morph behaviour was
checked against the vendor support pages.

## 1. Catalog

### 1.1 Slide transitions

| App | Family | Effects |
|---|---|---|
| Keynote | Fades | Dissolve, Fade Through Color |
| Keynote | Slides/wipes | Push, Move In, Reveal, Wipe, Iris, Scale |
| Keynote | 3D | Cube, Flip, Flop, Swing, Doorway, Revolving Door, Clothesline *(verify)* |
| Keynote | Tiles/particles | Mosaic, Droplet, Twirl, Sparkle, Shimmer, Confetti *(verify)* |
| Keynote | Object-aware | Object Cube, Object Pop, Object Push, Object Revolve, Object Zoom *(verify)* |
| Keynote | Matching | **Magic Move** (duplicate-slide morph), Anagram (text letters rearrange) *(verify)* |
| PowerPoint | Subtle | Fade, Push, Wipe, Split, Reveal, Random Bars, Shape, Uncover, Cover, Flash |
| PowerPoint | Exciting | Dissolve, Checkerboard, Blinds, Clock, Ripple, Honeycomb, Glitter, Vortex, Shred, Switch, Flip, Gallery, Cube, Doors, Box, Zoom, Random, Fall Over, Drape, Curtains, Wind, Prestige, Fracture, Crush, Peel Off, Page Curl, Airplane, Origami *(verify which remain)* |
| PowerPoint | Dynamic content | Pan, Ferris Wheel, Conveyor, Rotate, Window, Orbit, Fly Through |
| PowerPoint | Matching | **Morph** (Objects / Words / Characters) |

**Magic Move (Keynote).** Duplicate a slide, edit either copy. Objects that exist on both are
paired and animate position, size and rotation; unpaired objects fade (optional "Fade Unmatched
Objects"). Text match options: By Object, By Word, By Character. Duration, acceleration, start on
click or automatically with delay.

**Morph (PowerPoint).** Pairs same-type objects on consecutive slides, by `!!` name prefix when
present, otherwise by similarity. Handles shapes, images, tables, SmartArt, text (Words,
Characters). Charts cross-fade instead of morphing. Entrance/exit by adding, deleting or moving
objects off slide.

### 1.2 Object builds

| Kind | Keynote | PowerPoint |
|---|---|---|
| Build in / entrance | Appear, Dissolve, Move In, Fade and Move, Scale, Pop, Bounce, Flip, Drop, Blinds, Wipe, Iris, Spin, Swing, Orbital, Pivot, Skid, Sparkle, Shimmer, Confetti, Fireworks, Typewriter (text), Letter/Word effects (text) *(verify)* | Appear, Fade, Fly In, Float In, Split, Wipe, Shape, Wheel, Random Bars, Grow & Turn, Zoom, Swivel, Bounce, plus ~40 more (Basic, Subtle, Moderate, Exciting groups) |
| Build out / exit | Mirror of build in | Mirror of entrance |
| Emphasis / action | Pulse, Bounce, Flip, Jiggle, Shake, Spin, Opacity, Scale, Move, Blink *(verify)* | Pulse, Color Pulse, Teeter, Spin, Grow/Shrink, Desaturate, Darken, Lighten, Transparency, Object/Fill/Line/Font Color, Underline, Bold Flash, Bold Reveal, Wave, Blink, Flicker, Shimmer |
| Motion path | Action > Move, editable path on canvas | Lines, Arcs, Turns, Shapes, Loops, Custom path, Edit Points |
| Data-bound | Chart builds (by series, category, element), table builds, Smart Builds | Chart by series/category/element, SmartArt by branch/level |
| 3D models | Build in/out and actions on 3D objects | Turntable, Jump & Turn, Arrive, Leave, Swing, Pause *(verify)* |

### 1.3 Text delivery and timing

| Feature | Keynote | PowerPoint |
|---|---|---|
| Delivery units | By Object, By Bullet, By Bullet Group, By Word, By Character | As One Object, All at Once, By Paragraph, By Word, By Letter |
| Inter-unit delay | Yes (delay between units) | Yes (percent delay between words/letters) |
| Direction / reverse | Direction option; reverse order *(verify)* | Reverse Order checkbox |
| Triggers | On Click, With/After Build N; click-object trigger *(verify)* | On Click, With Previous, After Previous; click-object and bookmark triggers |
| Timing controls | Duration, delay, acceleration (None, Ease In, Ease Out, Both) | Duration, delay, repeat (N, until next click, until end), rewind, auto-reverse, smooth start/end, bounce end |
| Authoring surface | Build Order panel | Animation Pane with timeline, Animation Painter |
| Other | Smart Builds | Insert > Zoom (summary, section, slide zoom) |

## 2. What Ciacola has today

From `docs/DECK-SCHEMA.md` and the effect registry:

- **Slide transitions (9):** none, dissolve, magicMove, push, slide, reveal, wipe, iris,
  fadeThroughColor. Direction, color, center, phases, stagger and text morph options. Cross-slide
  Magic Move including animated images.
- **Layer builds:** appear, dissolve, fadeMove (8-way), moveIn (with bounce), wipe, iris, zoom, pop,
  blur, fromDarkness. **Text:** keyboard. **Path:** lineDraw. **Content shaders:** trace, sparkle,
  shimmer. **Emphasis:** jiggle.
- **Typographic motion presets:** rise, focusPull, wave, trackingBreathe, axisWave, axisRise, built
  on per-piece channels (opacity, offset, scale, rotation, blur, tracking, `axis.<tag>`) with
  tween, keyframe and wave sources, stagger distributions and falloff curves. A second batch
  (scramble, fontCycle, drum, flip, liquid) is in progress.
- **Delivery:** `by` whole, child, paragraph, word, character; stagger with order, distribution,
  curve, totalMs. Text morph by word, character, line, paragraph.
- **Change builds:** JSON merge patch with optional motion `path`, variable axis interpolation.
- **Curves:** presets, 15 Keynote curves, beziers, springs. Reduced-motion fallbacks.
- **Playback builds** for animated WebP/GIF.
- **Import:** `tools/kpf_to_deck_json.py` maps Keynote builds and transitions to Ciacola effects
  (dissolve, move in, fade and move, wipe, zoom, pop, blur, keyboard, shimmer, sparkle, trace,
  line draw, jiggle, motion path, opacity/scale/rotation actions).

## 3. Recommendation

Principle: Ciacola is a typography-first, code-and-diagram talk tool, not a general presentation
suite. Prefer effects that are expressible as channels or compositions of existing primitives,
deterministic for video export, and respect reduced motion. Skip things that read as dated
PowerPoint 2003 chrome.

### Must (longer-term core)

| Feature | Source | Why / how |
|---|---|---|
| Text delivery units and delay (word, character, paragraph, reverse) | Both | Already present. Add an explicit `reverse` and keep stagger parity. |
| Core entrance/exit set: fade, move/fly, wipe, zoom/scale, pop, blur | Both | Present. Make sure every one supports every `by` unit. |
| Emphasis as channel presets: pulse, spin, shake, grow/shrink, color change, blink | Both | Mostly channel recipes. Add `pulse`, `spin`, `shake`, `colorPulse` presets for authors who expect them. Keeps Keynote import lossless. |
| Motion path (editable, with rotate-along-path and auto-orient) | Both | Path builds exist. Add path-follow orientation and an inspector handle. |
| Magic Move / Morph with text by object, word, character | Both | Present. Remaining work: object matching hints (explicit pairing id, like PowerPoint's `!!`) and fade-unmatched control. |
| Trigger model: with/after previous, on click | Both | Beats cover on-click. Add with/after-previous inside a beat only if authors ask, since stagger and `after` partly cover it. |
| Easing parity (Keynote ease set, springs, bounce) | Both | Present. |
| Repeat and auto-reverse for emphasis and loops | PowerPoint | Needed for looping typography (breathe, wave). Make `repeat`, `autoReverse`, `loop` first-class on emphasis builds. |

### Should (clear value, medium effort)

| Feature | Source | Why / how |
|---|---|---|
| Push, cover/uncover, split, blinds-style wipes with shape variants | Both | Cheap compositor variants. Add split and cover/uncover only. |
| Scale/zoom slide transition | Keynote | Pairs well with Magic Move for diagram zoom-ins. |
| Object-aware transitions (Object Push, Object Zoom) | Keynote | Reuses Magic Move machinery: unmatched objects exit/enter with a build effect instead of a plain fade. Worth building as a `magicMove` option, not separate transitions. |
| Chart/table builds (by series, category, row) | Both | Valuable once data nodes exist. Defer until charts are first-class. |
| Click-to-trigger on a specific object | Both | Good for interactive demos. Beat model needs a trigger id. |
| Animation Painter style copy | PowerPoint | Studio UX: copy builds from one node to another. |
| Typewriter variants (random typing, letter pop/hop/spin) | Keynote | Mostly covered by the second preset batch (scramble, drum, flip). |
| Zoom to slide/section (non-linear navigation) | PowerPoint | Navigation feature, high demo value. Own design needed. |
| 3D flip/cube transitions | Both | Compose supports camera distance and rotation on layers. Pick Flip and Cube only. |

### Skip (or only via import fallback)

| Feature | Reason |
|---|---|
| Particle/novelty transitions: Confetti, Fireworks, Droplet, Shred, Honeycomb, Glitter, Vortex, Origami, Page Curl, Ripple, Peel Off | Visually dated, high render cost, hard to keep deterministic in video export. Import maps them to dissolve. |
| Dozens of PowerPoint entrance duplicates (Peek In, Plus, Diamond, Wheel, Random Bars, Checkerboard, Credits, Whip, Boomerang) | Same motion as existing channels with different masks. Offer mask shapes on `wipe` instead. |
| Sound effects on transitions | Out of scope for a talk deck. |
| Timed auto-advance for every slide | Conflicts with live presenting. Keep as an optional per-slide setting only if requested. |
| SmartArt branch/level builds | No SmartArt equivalent. |
| 3D model animation (turntable, jump and turn) | Needs 3D model nodes first. |
| Color emphasis family (desaturate, darken, lighten, brush color) | Channels can express them if needed. Not worth named presets beyond `colorPulse`. |

### Tier summary by gap

1. **Quick wins from existing channels:** `pulse`, `spin`, `shake`, `colorPulse`, `reverse`,
   `repeat`/`autoReverse` on emphasis, wipe mask shapes.
2. **Magic Move upgrades:** pairing ids, fade-unmatched toggle, per-object build for unmatched
   objects (Object Push/Zoom equivalent).
3. **Compositor additions:** split, cover/uncover, scale, flip, cube.
4. **Authoring:** path orientation, copy-builds, click-object triggers.
5. **Later, needs new node types:** chart builds, zoom navigation.

### Open questions for Seb

- Should the Keynote importer keep mapping skipped effects to the closest supported one (current
  behaviour), or warn and drop? A lint warning with a fallback seems best.
- Is click-object triggering worth adding to the beat model, or does it fight the linear
  forward/backward navigation?
