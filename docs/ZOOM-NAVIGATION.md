# Zoom navigation design note

Status: option B is implemented for [#72](https://github.com/rock3r/ciacola/issues/72), part of the
Keynote and PowerPoint parity epic [#60](https://github.com/rock3r/ciacola/issues/60). The schema
reference is [`DECK-SCHEMA.md`](DECK-SCHEMA.md#zoom-navigation); [As built](#as-built) lists where
the implementation differs from this proposal.

## What PowerPoint does

Source: Microsoft's "Use Zoom for PowerPoint to bring your presentation to life" support page
(`[P-ZOOM]` in [`ANIMATION-LANDSCAPE.md`](ANIMATION-LANDSCAPE.md)), read on 2026-11-30.

- **Three kinds.** A Summary Zoom is a landing slide that shows the parts of a presentation at once
  and is inserted before the first slide it includes. A Section Zoom links to one section. A Slide
  Zoom links to selected slides.
- **Return to Zoom.** When it is on, the show goes back to the zoom slide after the linked section
  or slide. When it is off, the show continues to the next slide. It is on by default for Summary
  and Section zooms and off by default for Slide zooms.
- **Zoom transition.** Zooms use a zoom transition by default. It can be turned off, and its
  duration can be changed.
- **Zoom background.** The thumbnail can take the home slide's background so that it blends in.
- **Order.** The presenter clicks a thumbnail and can visit the parts in any order. The page does
  not say what happens after the last slide of a section beyond the Return to Zoom setting.

## Constraints in Ciacola

- Navigation is scripted only. There is no click-to-trigger, so the visiting order is fixed by the
  author, and forward and back must always land on the same states.
- The play order today is "document slides minus skipped ones". `RenderSession`, `DeckClock`,
  `DocumentStoryboardHost`, the Presenter, the Overview, export and many lints derive it
  independently (about 60 non-test call sites read `skipped`). Each slide id appears once in that order.
- Everything must be deterministic, hold 60 fps, and fall back cleanly under reduced motion.

## Options

### A. Expand a play order at runtime

The hub slide lists its targets and the runtime builds an expanded order: hub, section 1, hub,
section 2, hub, then the rest of the deck. This matches PowerPoint closely and needs no extra
slides in the file.

It also means a slide can occur more than once in the play order. Every place that turns a scene
index into a slide (clocks, cross-slide geometry, Presenter, Overview, export, lints and Studio's
selection) would have to move to a shared play-order model keyed by occurrence instead of slide
id. That is a wide refactor of navigation and is easy to get subtly wrong.

### B. Reprise slides plus a zoom transition (recommended)

Keep the play order linear and make the return explicit in the document:

- A **`zoom` node** on the hub slide draws a live thumbnail of a target slide.
- A **`zoom` transition** flies from a hub slide into one of its zoom nodes, or back out of it.
- A **reprise slide** (`"reprise": "<hubSlideId>"`) is a slide that renders another slide's content
  under its own id. It is how the show returns to the hub without the author copying the hub.

Forward and back, Overview, Presenter, export and lints keep working on a linear list, and every
existing guarantee about predictable navigation still holds. PowerPoint's Return to Zoom becomes
"put a reprise of the hub after the section", which Studio can do for the author.

The rest of this note describes option B.

## Proposed model

### `zoom` node

```json
{ "id": "toBasics", "frame": { "x": 160, "y": 320, "w": 480, "h": 270 },
  "zoom": { "target": "basics-1", "beat": "last", "background": "hub", "border": { "color": "border", "width": 2 } } }
```

- `target`: the slide id the thumbnail shows. A section is a run of slides, and its first slide is
  the target.
- `beat`: `"first"` (default) or `"last"`, which settled beat of the target to show.
- `background`: `"target"` (default) or `"hub"`. `"hub"` is PowerPoint's Zoom Background.
- `border`: an optional `StrokeSpec`. `cornerRadius` follows the node's surface.
- The thumbnail is a still render of the target at its canonical still time (the same frame
  stills and PDF use), cached per target and beat. It is not live-animated, so it costs one cached
  layer draw per frame.

### `zoom` transition

```json
"transition": { "type": "zoom", "via": "toBasics", "durationMs": 700 }
```

- On a hub slide (or a reprise of it), `via` names a zoom node on that slide. The transition into
  the next slide scales and translates the hub so that the zoom node's frame grows to fill the
  stage, while the next slide starts inside that frame and fades up over the thumbnail.
- On the last slide of a section, `"direction": "out"` with `via` naming the zoom node on the
  next slide (a hub reprise) plays the same move in reverse, so the section shrinks back into
  its thumbnail.
- Deleting the zoom node in Studio also removes the `via` that names it, so the zoom flies through the
  middle of the stage. Pasting the cut node back on its slide brings the `via` back.
- Going back does not play the zoom. Like every backward step, it rests on the previous beat at
  once, the way Keynote steps back. Only the video export with `-Pciacola.direction=backward`
  plays the zoom in reverse.
- Lint:
  - `ZOOM_VIA_UNKNOWN`: `via` doesn't name a zoom node on the hub side.
  - `ZOOM_TARGET_MISMATCH`: the zoom-in's next slide is not the node's `target`.
  - `ZOOM_TARGET_UNKNOWN`: the target slide doesn't exist or is skipped.
  - `ZOOM_RETURN_MISSING`: a hub whose sections don't return to it. A skipped return slide doesn't count.
- Reduced motion uses the existing short dissolve.

### Reprise slides

```json
{ "id": "hub-2", "reprise": "hub", "transition": { "type": "zoom", "via": "toAdvanced" } }
```

- A reprise has its own id, notes and transition. It takes its nodes, background and palette from
  the hub. It has a single settled beat, the hub's last.
- A reprise may override zoom nodes by id to mark visited sections, for example dimming a
  thumbnail or adding a tick, using the existing `change`-style property sets.
- Lint:
  - `REPRISE_UNKNOWN`: the reprised slide doesn't exist.
  - `REPRISE_CHAIN`: a reprise of a reprise.
  - `REPRISE_HAS_NODES`: a reprise that also declares its own nodes.

### Return semantics

| PowerPoint | Ciacola |
|---|---|
| Return to Zoom on (Summary and Section default) | A hub reprise follows the section, and the section's last slide uses a zoom-out transition into it. |
| Return to Zoom off (Slide default) | No reprise. The section's last slide has an ordinary transition into whatever follows. |
| Presenter clicks a thumbnail | Not supported. The order of sections in the document is the visiting order. |

Studio offers "Return to hub after this section", which inserts the reprise and sets both
transitions. It does the reverse when the option is turned off.

## Overview, Presenter and export

- **Overview** shows every slide in play order, reprises included. A reprise card is badged
  "Return to <hub title>". Jumping to any card works as today.
- **Presenter** next-slide preview is unchanged. For zoom transitions, the notes header shows
  "Zooms into <next slide title>" or "Returns to <hub title>". It names the slide that plays next, also
  when the zoom node's target is skipped or plays later.
- **Stills, PDF and video export** follow the linear order. PDF pages for reprises are rendered
  like any other slide.
- **Keynote importer:** Keynote has no zoom equivalent (its closest feature is slide links), so
  there is no importer mapping.

## Determinism and performance

- The transition is a pure function of progress and the zoom node's frame on the hub slide, so
  scrubbing, jumping and export repeat the same frames. Nothing is random.
- Each frame draws the hub layer under a transform and the incoming slide clipped to the growing
  frame. That is the same cost as the existing scale transition from #67. The thumbnail is a
  cached image.
- A new case in the slide-transition frame-budget benchmark covers a zoom in and out over a hub
  with four zoom nodes.

## Implementation order

1. Model, codec, lint and schema docs for `zoom` nodes, the `zoom` transition and reprise slides.
2. Reprise resolution in the render path, so reprises show their hub's nodes under their own id.
3. The `zoom` node thumbnail renderer and its cache.
4. The zoom transition (in, out and reversed) plus the frame-budget benchmark case.
5. Studio: the zoom node inspector, transition `via` picker and the "Return to hub" toggle.
6. A fixture deck: a hub with three sections, one without return.

## As built

- **Overrides** are JSON merge patches keyed by node id (`"overrides": { "toBasics": { "opacity":
  0.4 } }`), the same shape as a `change` build's `set`. An override for a node the hub doesn't have
  warns `REPRISE_OVERRIDE_UNKNOWN`. An override that gives an invalid node is ignored, with the lint
  error `REPRISE_OVERRIDE_INVALID`.
- **Reprises** render exactly like the hub resting on its last beat. Enter, exit, emphasis and
  change builds are settled into the nodes (so nodes that exited stay gone); beat-dependent state
  the nodes don't carry themselves (specimen tracks, clip playback and particle simulations) is
  evaluated as resting on the hub's last beat, through a transient `settledFromBeat` on the
  resolved slide, and a reprise is never treated as not yet entered, so it arrives settled. A
  test renders a hub at its last beat and its reprise and compares them pixel for pixel.
- **`via`** must name a top-level zoom node with an explicit frame, because the transition reads
  the frame without laying the hub out. The flight follows the node as the hub is shown (its last
  beat zooming in, its first zooming out), with its offset and scale applied; a rotated or mirrored
  node can't be followed by a rectangle, so that zoom dissolves (`ZOOM_VIA_ROTATED`), as does one that
  isn't on screen at that beat (`ZOOM_VIA_HIDDEN`). Unequal X/Y scales are followed axis by axis. A `via` that misses falls back to a dissolve and warns
  `ZOOM_VIA_UNKNOWN`. `ZOOM_TARGET_MISMATCH` and `ZOOM_RETURN_MISSING` are warnings too: an
  appendix that never returns is legitimate.
- **The thumbnail** is the target laid out at stage size and scaled into the frame inside its own
  graphics layer, so after the first frame it is one cached layer draw. It is not rasterised to an
  image. The border is square; it doesn't follow a surface corner radius.
- **The transition** maps the thumbnail rect to the stage. On the way in, the hub scales about the
  top-left corner so the thumbnail fills the stage, and the incoming slide fills the growing rect
  while it fades in over the first 40 % of the move. On the way out, the roles swap and the section
  stacks above the hub. Frame-budget benchmark (four thumbnails, Radeon 780M, OpenGL): zoom in p95
  0.83 ms and zoom out p95 0.84 ms, against 0.92 ms for the edge wipe.
- **Overview and Presenter:** a reprise card is badged "Return to <hub title>" (under the caption
  in Grid, after the slide number in Strip). The Presenter notes header shows "Zooms into <next
  slide title>" or "Returns to <hub title>" on every beat of a slide that leaves by a zoom transition.
  Titles fall back to slide ids.
