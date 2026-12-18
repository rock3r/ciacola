---
name: ciacola-deck-authoring
description: Create, edit, lint, visually inspect, and export Ciacola presentation decks using `.deck.json` and the headless deck tools (`scripts/ciacola-cli`). Use when authoring new slides or talks, fixing visual/contrast/layout review comments, or verifying slide PNGs and MP4 exports without writing Kotlin boilerplate.
---

# Ciacola Deck Authoring

Author presentations directly as declarative `<deckId>.deck.json` files (Format v1) rather than writing Kotlin slide code. Ciacola dynamically discovers any `*.deck.json` placed in `deck/src/desktopMain/resources/decks/` (or `-Dciacola.decks.dir`), reloads edits live via `DeckFileSync`, and provides headless tools for linting, PNG rendering, and MP4 export.

## Core References

- Reference speaker style guide (opinionated defaults for Sebastiano’s talks): [docs/SEB-STYLE-GUIDE.md](../../../docs/SEB-STYLE-GUIDE.md)
- Distill another speaker’s own style guide from past decks (any format): [ciacola-distill-style](../ciacola-distill-style/SKILL.md)
- Full JSON schema, themes, builds, curves, effects, and specimen catalog: [docs/DECK-SCHEMA.md](../../../docs/DECK-SCHEMA.md)
- Quick effect & specimen cheat sheet: [references/effects-and-specimens.md](references/effects-and-specimens.md)

## Running the Headless Tools

Use `scripts/ciacola-cli` for every headless deck command. Do not call `./gradlew :deck:<task>`
for them.

- It runs the tools without Gradle. A lint takes about 1 second and about 2 CPU seconds. The same
  lint through Gradle takes about 4 seconds, and starts or wakes Gradle and Kotlin daemons that
  use several CPU cores.
- When Kotlin or build files changed since the last run, the script first runs
  `./gradlew :deck:stageCli` once, by itself. You do not need to do it. Editing `.deck.json` files,
  assets or fonts never needs it. `scripts/ciacola-cli --rebuild <command>` forces it.
- Two agents can call it at the same time. If both need a new stage, one builds it and the other
  waits.
- Commands use the tool's own flags: `lint --deck=<id> --json`. The Gradle task names with
  `-Pciacola.*` properties also work: `lintDeck -Pciacola.deck=<id>`.
- `scripts/ciacola-cli help` lists the commands.
- Chain commands with `--then` to pay for start-up once. It stops at the first failure:
  ```bash
  scripts/ciacola-cli format --then lint --deck=<deckId> --json --then capture-request /tmp/req.json
  ```
- For several frames or videos, write one capture request file and run
  `scripts/ciacola-cli capture-request <file.json>` instead of many `capture-frames` calls. The format
  is `CaptureRequest` in `deck/src/desktopMain/kotlin/dev/sebastiano/ciacola/capture/`.
- The exit code is the tool's own (for example 2 for an abstaining `verify-rewrite`, 3 for a
  `review-wait` timeout). Gradle turned every failure into 1.
- If Ciacola is open on the same deck and built from the same code, `lint`, `magic-move-pairs`
  and `insights-ignore-list` run inside the app and take about 0.3 seconds. They read the deck
  file on disk, so save in the app first if it has unsaved edits. The app refuses while it
  presents; the command then runs in its own JVM. Renders, captures, `--insights=all`,
  `--visual-critique` and `--playback-check` always run in their own JVM.
  `scripts/ciacola-cli --no-app <command>` always runs a command in its own JVM.
- `format` fails while the open app has unsaved changes to a deck in the same folder, also as a
  later step of a `--then` chain. Ask the author to save, then format again. It also fails, with
  no step run, when an open app does not answer or a step in the chain is invalid.
- A `--then` chain is checked before its first step runs, so an invalid later step runs nothing.
- If the app accepted a command and then stops answering, the script exits 1 and does not run
  the command again. Run it again with `--no-app`.
- Use `./gradlew` only for work on Kotlin code: builds, tests, `:deck:run`.

## End-to-End Agent Workflow

1. **Create or edit `<deckId>.deck.json`**
   - Place tracked decks in `deck/src/desktopMain/resources/decks/<deckId>.deck.json` with optional assets in `deck/src/desktopMain/resources/decks/<deckId>.assets/` (or open any external `.deck.json` + sibling `<stem>.assets/` directory).
   - Use logical stage coordinates `1920x1080` with `>= 28 px` safe-area margin (typically `x: 128`, `w: 1664`).
   - Give every slide a readable `title` and every node a stable unique `id` (e.g. `s01:title`, `s01:body`).
   - Prefer theme color tokens (`"background"`, `"foreground"`, `"accent"`, `"elevatedSurface"`, `"muted"`, `"border"`) and typography roles (`"title"`, `"heading"`, `"subheading"`, `"body"`, `"caption"`, `"code"`) over hardcoded colors.
   - Always set explicit `lineHeight` on custom text sizes (`>= size * 1.15`).
   - Screen recordings: use an animated WebP/GIF `image` node. It autoplays when it has no `playback` builds; with them it holds `posterMs` until `{ "kind": "playback", "beat": N, "action": "play" }`. Other actions: `pause` (optional `atMs`), `seek` (`atMs`, or the trim start), `rate` (`rate`). Clip fields: `loop` (default `false`), `playbackRate`, `startMs`/`endMs`, `posterMs`, `maxPixels` (raise it when lint reports `CLIP_OVER_BUDGET`). See "Animated images" in the schema doc.

   - Fonts: do not default to the same few families (Inter, Roboto, Montserrat and similar). When
     the author gives a vibe, an inspiration or an anchor font, find candidates and pair them from
     the offline catalog, then embed the chosen kit:
     ```bash
     # Vibe -> candidates: pick words, a role, archetypes and a register from the brief.
     scripts/ciacola-cli font-search --query=<words> --role=display --archetypes=serif,slab --register=distinct --json
     # Anchor -> kit: lock one or two roles (catalog family or .ttf/.otf path); the engine fills the rest.
     scripts/ciacola-cli font-pair --display=<family-or-path> --register=distinct --exclude=<families to avoid> --json
     # Embed the kit (downloads .ttf + license into <deckId>.assets/fonts/) and set theme roles.
     scripts/ciacola-cli font-embed --deck=<deckId-or-path> --display=<family> --body=<family> --code=<family> --apply-theme
     ```
     Offer two or three kits, with each kit's `rationale`. Re-run `font-pair` with
     `--exclude` to get fresh kits. `familiar` prefers safe popular families; `distinct`
     prefers less used ones. Then run `lint` as usual.

2. **Format canonically (when working on tracked `decks/`):**
   ```bash
   scripts/ciacola-cli format
   ```

3. **Lint schema, layout, bounds, WCAG contrast, and Insights (`DocumentDeckLintEngine`):**
   ```bash
   scripts/ciacola-cli lint --deck=<deckId-or-path>
   # Machine-readable JSON output + fail on warnings:
   scripts/ciacola-cli lint --deck=<deckId-or-path> --json --fail-on=warning
   # Control Insights tier (default: structure; off disables Insights; all adds /v1/systemone copy/notes checks):
   scripts/ciacola-cli lint --deck=<deckId-or-path> --insights=structure --json
   scripts/ciacola-cli lint --deck=<deckId-or-path> --insights=all --json
   # Headless mechanical-playback frame-budget check (flags < 60 fps transitions/loops as FRAME_BUDGET_DROP Insights):
   scripts/ciacola-cli lint --deck=<deckId-or-path> --playback-check --json
   # Override per-frame budget threshold in ms for software-rendered CI environments (default: 16.67 ms):
   scripts/ciacola-cli lint --deck=<deckId-or-path> --playback-check --frame-budget-ms=33.3 --json
   # Visual critique of rendered slide stills (needs insights=all and a vision-capable model such as Clef):
   scripts/ciacola-cli lint --deck=<deckId-or-path> --insights=all --visual-critique --json
   # Same, against a specific speaker style guide (library ID or Markdown path):
   scripts/ciacola-cli lint --deck=<deckId-or-path> --insights=all --visual-critique --style-guide=<id-or-file.md> --json
   # List, import (and pick) or pick the style guide the visual critique uses (shared with Studio's Hector picker):
   scripts/ciacola-cli style-guides [--import=<file.md> | --select=<id>] [--json]
   ```
   - Fix all `ERROR` findings (unknown keys, missing assets, out-of-bounds text, low WCAG contrast) and check warnings (`SAFE_AREA_BLEED`, `TINY_STAGE_TEXT`, `TEXT_OVERLAP`, `CODE_NATURAL_SIZE_EXCEEDS_BOX`).
   - Insights (`severity: "insight"`) flag presentation-craft issues (`TEMPLATE_REPETITION`, `CARDITIS`, `DECORATIVE_EYEBROW`, `WEAK_TYPOGRAPHIC_HIERARCHY`, `STAGE_DENSITY`, `MARGIN_JITTER`, `THEME_TOKEN_BYPASS`, `EMOJI_AS_ICON`, `ANIMATION_SPAM`, runtime playback hotspots `FRAME_BUDGET_DROP`, and under `all`: `chatbot_corporate_filler`, `formulaic_antithesis`, `stage_prose_wall`, `notes_verbatim_redundancy`) without failing normal `error`/`warning` exit gates unless `--fail-on=insight` is passed.
   - `--playback-check` runs an offscreen mechanical sweep across non-skipped transitions and continuous animations (ignoring static `0 Hz` resting beats and warmup frames), outputs the same `LintCliJsonIssue` JSON shape (`code: "FRAME_BUDGET_DROP"`, `source: "PlaybackPerformance"`), and honors `<deckId>.insights-ignores.json`.
   - `--visual-critique` (Studio: Hector → **Visual critique…**) renders each slide's final beat in the active theme (or `--theme`), checks the model against a bundled visual calibration deck, then asks image questions per slide: `visual_focal_point`, `visual_hierarchy`, `visual_back_row_readability`, `visual_pacing` (previous, current and next slide), when a deck brief exists, `visual_talk_specificity`, and `visual_style_fit` against the speaker's style guide. Findings use `source: "VisualInsight"`. The model never sees lint results; afterwards a visual finding is dropped when an overlapping mechanical issue (for example `TEMPLATE_REPETITION` for pacing, `WEAK_TYPOGRAPHIC_HIERARCHY` for hierarchy) is already on that slide. Stills and verdicts are cached, so reruns only re-ask about changed slides.
   - Full-deck lint runs with insights on (no `--slides`) save a trend snapshot under the app data folder's `insights-history/<deckId>/` (latest 30 kept, CLI and Studio histories kept apart). From the second run, `--json` output carries a `trend` object (`resolvedCount`, `newCount`, `openCount`, `changedSlideCount`, `unchangedSlideCount`, `resolvedByCategory`) and text output adds a `Trend:` line, so you can confirm a fix pass actually resolved findings.
   - `visual_style_fit` checks each slide against the picked style guide (default: the bundled `seb` preset, `docs/SEB-STYLE-GUIDE.md`; override per run with `--style-guide`). Only the guide's anti-pattern, principle and exception sections are sent. The deck brief and the slide's speaker notes override the guide, so write "deliberate: …" in the notes of a slide that breaks the guide on purpose. `--json` output names the guide in `styleGuide`. To build a guide for a new speaker, use the `ciacola-distill-style` skill, then import the Markdown file with `scripts/ciacola-cli style-guides --import=<file.md>`.
   - The optional deck brief is `<deckId>.brief.md` next to `<deckId>.deck.json`: a few lines of Markdown on audience, thesis, tone and intentional aesthetic choices (up to about 4,000 characters are sent).
   - `--insights=all` resolves `/v1/systemone` settings from `CiacolaAppPaths.configDir/insights.json` (override path with `-Dciacola.home.dir=<dir>`) and environment variables (`CIACOLA_INSIGHTS_PROVIDER` / `SYSTEMONE_PROVIDER`, `CIACOLA_INSIGHTS_ENDPOINT` / `SYSTEMONE_ENDPOINT`, `CIACOLA_INSIGHTS_MODEL` / `SYSTEMONE_MODEL`, `CIACOLA_INSIGHTS_API_KEY` / `SYSTEMONE_API_KEY` / provider env vars, `CIACOLA_INSIGHTS_SAMPLES`, `CIACOLA_INSIGHTS_TIMEOUT_MS`).

4. **Render deterministic slide PNGs & inspect visually:**
   ```bash
   scripts/ciacola-cli render-slides --deck=<deckId-or-path> --slides=1,3-5 --out=/tmp/deck-stills --size=1280x720
   ```
   - Inspect `/tmp/deck-stills/manifest.json` and open the generated PNG files directly with `read_file` to verify alignment, typography wrapping, spacing, overlap, and dark/light theme readability!
   - Pass `--theme=light` to verify the light theme as well.

5. **Live preview in Ciacola Studio:**
   ```bash
   ./gradlew :deck:run -Pciacola.deck=<deckId>
   ```
   - Edits saved to `<deckId>.deck.json` auto-reload live via `DeckFileSync` (with an actionable error banner if invalid JSON is written mid-edit).

6. **Export stage-ready MP4 video (when requested):**
   ```bash
   scripts/ciacola-cli export-video --deck=<deckId-or-path> --out=/tmp/deck-video --fps=60 --size=1920x1080
   ```
   Add `--backward` to play from the last beat back to the first, for example to
   check a backward Magic Move (`--slides=13-14` limits it to one transition).

## Authoring Atomic Specimens (Custom Composables Are the Exception, Not the Norm)

Default to declarative `.deck.json` nodes, layouts, themes, transitions, and built-in effects/presets. Custom Kotlin/Compose specimens are **the exception, not the norm** — write one only to demonstrate real live code behavior (live UI, text shaping, rendering pipelines, interactive widgets, or shaders) or to pull off a bespoke effect that Ciacola's built-ins genuinely cannot express. When a custom specimen *is* warranted:

- **Keep everything expressible in `.deck.json` native:** Headings, dividers, accent underlines, badges, stamps, rows, and staggered reveals belong in `.deck.json` (`text`, `shape`, `connector`, `builds`), never hardcoded inside a Kotlin specimen.
- **One independent widget per specimen:** Keep each specimen strictly scoped to a single dynamic unit (e.g., one streaming paragraph, one telemetry meter, one rolling counter, one live shader). Never bundle side-by-side comparisons (such as Web + divider + Android), a preview + its HUD/counter, or static sidebars into one composable — place multiple independent specimen instances alongside native `.deck.json` nodes so every element stays independently selectable, resizable, stylable, and animatable in Studio and Timeline. Only group sub-elements inside one composable when they share tightly coupled geometry or physics (e.g., damped inter-pill spring ripples or canvas glyph slicing).
- **Animate genuinely — avoid discontinuous boolean emphasis builds:** `Boolean`, `Choice`, and `String` specimen params step instantaneously at midpoint without easing. Never use a `Build.Change` flipping a boolean param to pop static headings, color swaps, underlines, or callout columns on/off — animate native `.deck.json` nodes (`fadeMove`, `lineDraw`, `pop`, color/opacity `change`), or drive internal specimen transitions with continuous `Float` (`0f..1f`) / `Color` params or per-node `track(...)` overrides (`specimen.tracks.<name>`).
- **Declare every SkSL shader a specimen draws with `sksl(source)`:** The deck check then warns when the shader names a local variable, parameter or struct field with a Metal reserved word (`thread`, `device`, `constant`, `and`, `NAN`, and others). On macOS such a shader can fail to draw and slow down every frame. The list is in `SkslMetalReservedNames` (`deck-core`).
- **Only declare `loop(...)` when the widget actually loops:** Static or tap-interactive specimens should declare zero loops; one-shot beat animations belong on `track(...)` so they appear as draggable timing bars in the Timeline instead of unnecessary ambient loops.

## Handling `Ctrl+Click` Review Comments

When a user sends or copies a `Ctrl+Click` review prompt from Ciacola:
1. Read the `Deck file` (`.deck.json`), `slideId`, `beatIndex`, `nodeId`, and `Annotated slide PNG` path from the prompt.
2. Inspect the annotated PNG via `read_file` to see the exact pin location and highlighted element.
3. Edit the target node/build/slide directly in `<deckId>.deck.json` (remembering `beats[0]` is base state and `beats[k]` changes use `builds` with `"kind": "change"`, `"enter"`, `"exit"`, `"emphasis"`, or `"playback"` for animated images).
4. If the edit rewrites technical claims, constraints, versions, or caveats (or addresses a copy-tightening comment), verify meaning preservation with `--verify-rewrite`:
   ```bash
   scripts/ciacola-cli verify-rewrite --before="<original>" --after="<rewritten>" --slide=<slideId> --json
   # Or read multi-line copy from files via @path:
   scripts/ciacola-cli verify-rewrite --before=@/tmp/before.txt --after=@/tmp/after.txt --json
   # Exit codes: 0 = pass, 1 = fail, 2 = abstain.
   ```
5. Run `scripts/ciacola-cli lint --deck=<deckId>` (optionally `--insights=all`) and `scripts/ciacola-cli render-slides --deck=<deckId> --slides=<N>` to verify the fix visually.
6. Close each comment with `scripts/ciacola-cli review-resolve <commentId> --deck=<deckId> --resolution="<what you changed>"`. This takes the queue lock and turns the live viewer's pin green. Never edit `.storyboard/.../review-comments.json` by hand: the deck writes that file too, and an unlocked write can erase a comment queued at the same moment. Pass `--review-status=queued` instead to hand a comment back if you cannot act on it.

### Suppressing Intentional Exceptions (`<deckId>.insights-ignores.json`)

Intentional design choices that trigger an Insight live in `<deckId>.insights-ignores.json` next to `<deckId>.deck.json` (never inside `.deck.json`) so suppressions travel in Git and stay aligned between Studio and headless CLI runs:

```json
{
  "format": 1,
  "ignores": [
    {
      "rule": "EMOJI_AS_ICON",
      "scope": "slide",
      "slideId": "s06",
      "note": "Demonstrates grapheme and emoji ZWJ rendering"
    }
  ]
}
```

- `scope` is `"element"` (requires `slideId` + `nodeId`), `"slide"` (requires `slideId`), or `"deck"`. `note` is optional.
- Manage suppressions atomically with the CLI tasks instead of hand-editing JSON:
  ```bash
  scripts/ciacola-cli insights-ignore-list --deck=<deckId-or-path> --json
  scripts/ciacola-cli insights-ignore-add --deck=<deckId-or-path> --rule=EMOJI_AS_ICON --scope=slide --slide=s06 --note="Demonstrates ZWJ rendering"
  scripts/ciacola-cli insights-ignore-restore --deck=<deckId-or-path> --rule=EMOJI_AS_ICON --scope=slide --slide=s06 --delete-when-empty
  ```

### Waiting for comments instead of being pushed to

`scripts/ciacola-cli review-wait --deck=<deckId> --timeout=30m` blocks until the author queues a comment, prints it and records it taken, so the notes land in the conversation that called it. It exits non-zero on timeout — run it again to keep waiting. `scripts/ciacola-cli review-export --deck=<deckId> --json` prints what is queued without taking it (add `--include-taken` to see what other agents hold).

## Minimal Starter Template

```json
{
  "format": 1,
  "id": "my-talk",
  "title": "My Talk",
  "stage": { "width": 1920, "height": 1080 },
  "defaultTheme": "dark",
  "themes": {
    "dark": {
      "preset": "stageDark",
      "colors": {
        "background": "#0B0D12",
        "foreground": "#F4F1EA",
        "muted": "#A9B0C0",
        "accent": "#FF6B5E",
        "surface": "#171B24",
        "elevatedSurface": "#202634",
        "border": "#2B3345"
      }
    }
  },
  "slides": [
    {
      "id": "s01",
      "title": "Title Slide",
      "beats": [
        { "notes": "Open with the core thesis." },
        { "notes": "Bring in the subtitle." }
      ],
      "nodes": [
        {
          "id": "s01:title",
          "match": "talk-title",
          "frame": { "x": 128, "y": 340, "w": 1664, "h": 180 },
          "text": { "value": "Declarative Presentations", "style": "title" }
        },
        {
          "id": "s01:subtitle",
          "frame": { "x": 128, "y": 540, "w": 1400, "h": 100 },
          "text": { "value": "Built with Ciacola", "style": "subheading", "color": "muted" },
          "builds": [
            { "kind": "enter", "beat": 1, "effect": "fadeMove", "direction": "up", "durationMs": 450 }
          ]
        }
      ],
      "transition": {
        "type": "magicMove",
        "durationMs": 550,
        "elements": { "s02:title": { "durationMs": 800, "curve": "easeOut" } }
      }
    },
    {
      "id": "s02",
      "title": "Agenda",
      "nodes": [
        {
          "id": "s02:title",
          "match": "talk-title",
          "frame": { "x": 128, "y": 96, "w": 1664, "h": 120 },
          "text": { "value": "Declarative Presentations", "style": "heading" }
        }
      ]
    }
  ]
}
```

Ids are unique across the deck (slide prefix), so nothing travels by accident. The title travels
from `s01` to `s02` because both nodes carry the same `match` key, and `transition.elements` gives
it its own duration and curve. See [Magic Move pairing and choreography](references/magic-move.md).
