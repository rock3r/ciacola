# Product

This file and `DESIGN.md` describe the Ciacola website at the root of
https://ciacola.sebastiano.dev. The Gradle `site` task excludes Markdown files, so they are
not published.

## Platform

web

## Stack

Static HTML, CSS and JavaScript in `site/`, with no build step. The root Gradle `site` task
(a `Sync` into `build/_site`) copies `site/` to the root of the GitHub Pages site, next to
`examples/{basic,diagram,interactive}/` (Kotlin/Wasm apps) and `docs/api/latest/` (Dokka).
No binaries in Git: visuals are drawn in SVG, CSS or canvas. Any raster or video must be
hosted at static.sebastiano.dev.

## Users

Kotlin and Compose developers who might build their own decks with Ciacola. They know
Compose, Gradle and Git. They arrive from the talk (about 2026-12-10), social posts or the
GitHub repository, and decide in a minute whether the project is worth cloning.

## Product Purpose

Ciacola is an experimental, document-driven Compose Desktop presentation app and authoring
Studio built on Brian Norman's Storyboard. A talk lives in a human-readable `.deck.json`
file plus optional live `@Composable` and SkSL specimens. The page must show what Ciacola
does and send developers to the GitHub repository (`rock3r/ciacola`).

## Positioning

Keynote-quality motion (Magic Move, text and code morphs, builds) in a deck that is a plain
JSON document, rendered by Compose, with live Compose UI and shaders on stage, and the same
frames available headlessly for video export. Every Build Step is an explicit state that
plays on one transition model that Studio scrubs both ways.

The owner wants the page to say plainly why Ciacola beats Keynote, PowerPoint, and JavaScript
slide frameworks (2026-12-04). The verified reasons:

- **WYSIWYG staples:** the Studio has direct stage drag and snap, inline text editing, a
  Design | Animate inspector, a Timeline, a Deck Theme editor, an Issues linter, unified
  undo/redo, a Presenter View, and export.
- **Agent-first:** the deck is a canonical, diffable `.deck.json`. Headless Gradle tasks lint
  (with `-Pciacola.json=true` for machine-readable output), render PNGs and export video, so
  an agent can check its own work. Review comments (Ctrl+Click on the stage) can be
  dispatched to coding agents through `agentapi` and resolved from the CLI. The repository
  ships a deck-authoring skill for agents.
- **Motion-graphics-grade motion:** a timeline with per-element tracks, bezier, Keynote and
  spring curves, staggers, per-phase timing, path trimming, SkSL shader effects, and
  variable-font axis animation. Studio scrubs it both ways, on the
  exact frames the deck presents. Think After Effects or Cavalry, not slide
  transitions.
- **Live Compose on stage:** slides can embed arbitrary `@Composable` and SkSL specimens, and
  Compose Hot Reload (`:deck:hotRunDesktopAsync`, `:deck:reload`) applies code changes
  without restarting.

Do not make claims about competitors beyond what is common knowledge, and do not name
specific JavaScript frameworks.

## Capabilities and Constraints

Verified in source (see `docs/` and the modules named):

- `.deck.json` is the single source of truth: slides, Build Steps (stored as `beats`),
  speaker notes, themes, nodes, builds, transitions.
- Magic Move: nodes pair by `id` or an explicit `match` key; frame, colour, shape, corner
  radius, rotation, scale and text properties morph; unmatched nodes fade (or use a build
  effect). Code travels too, and changes token by token. Connectors do not travel.
- Text morphs (MagicText v2): word, character, line or paragraph granularity; kept pieces
  move, others enter or exit; one canvas, no per-token composables.
- Code morphs (Warp, Heckel diff): removed tokens fade out, kept tokens slide, added tokens
  fade in. 32 syntax-highlighting languages.
- Builds: `enter`, `exit`, `emphasis`, `change` kinds; 31 effects; curves include Keynote
  presets, bezier and spring. Stepping back rests on the previous Build Step at once, like Keynote; Studio scrubs both ways.
- 13 slide transitions besides `none`.
- Studio: `Edit | Review | Present` modes, `Design | Animate` inspector, Timeline (`F9`
  docked, `F6` detached) with scrubbing, Deck Theme (`F7`), Issues (`F8`), unified undo.
- Presenter View (`F2`): current and next previews, speaker notes, clock / elapsed / target
  timer, Jump to Slide, Blackout (`B`) and Whiteout (`W`).
- Headless Gradle tasks: `:deck:lintDeck`, `:deck:renderSlides` (PNG), `:deck:exportVideo`
  (60 fps H.264 MP4, needs ffmpeg). PDF export is interactive only (menu), with selectable
  text.
- Keynote `.kpf` to `.deck.json` converter in Python 3.

Do not claim: a headless PDF task, "9 transitions", "52 effects", or the stale slide counts
in older docs. "Animatic" is an internal class name, not a feature name.

## Brand Commitments

- Name: Ciacola, from Venetian *ciàcola* (a chat), pronounced roughly "CHAH-koh-lah".
- Must keep the Storyboard attribution: derived from bnorm/storyboard, Apache License 2.0.
  Code morphs build on Rahul Ravikumar's Warp.
- Mascot: `artwork/ciacola.png`, a cartoon Venetian *galano* (fried carnival pastry dusted
  with sugar) with white gloves, sneakers and a red laser pointer. The owner first said no
  raster art, then asked (2026-12-04) for generated variants of the mascot "peppered
  around the site as needed". Variants are hosted at static.sebastiano.dev, never committed.

## Evidence on Hand

- Real deck excerpts in `deck/src/desktopMain/resources/decks/foundation.deck.json`.
- Four bundled decks: `foundation`, `shaders-quickie-2025`, `jewel-talk-2024`,
  `not-just-plain-text-2024`.
- No users, testimonials, benchmarks or download counts exist. Do not invent any.

## Product Principles

1. Show the mechanism working, not adjectives about it.
2. Every claim traces to code in the repository.
3. The project is experimental; say so plainly.
4. The primary action is the GitHub repository.

## Accessibility & Inclusion

WCAG 2.2 AA contrast, keyboard access, visible focus, semantic HTML, and a real
`prefers-reduced-motion` path. Light and dark themes.
