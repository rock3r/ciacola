---
name: ciacola-deck-authoring
description: Create, edit, lint, visually inspect, and export Ciacola presentation decks using `.deck.json` and the headless `:deck:*` Gradle CLI tools. Use when authoring new slides or talks, fixing visual/contrast/layout review comments, or verifying slide PNGs and MP4 exports without writing Kotlin boilerplate.
---

# Ciacola Deck Authoring

Author presentations directly as declarative `<deckId>.deck.json` files (Format v1) rather than writing Kotlin slide code. Ciacola dynamically discovers any `*.deck.json` placed in `deck/src/desktopMain/resources/decks/` (or `-Dciacola.decks.dir`), reloads edits live via `DeckFileSync`, and provides dedicated headless CLI tasks for linting, PNG rendering, and MP4 export.

## Core References

- Reference speaker style guide (opinionated defaults for Sebastiano’s talks): [docs/SEB-STYLE-GUIDE.md](../../../docs/SEB-STYLE-GUIDE.md)
- Distill another speaker’s own style guide from past decks (any format): [ciacola-distill-style](../ciacola-distill-style/SKILL.md)
- Full JSON schema, themes, builds, curves, effects, and specimen catalog: [docs/DECK-SCHEMA.md](../../../docs/DECK-SCHEMA.md)
- Quick effect & specimen cheat sheet: [references/effects-and-specimens.md](references/effects-and-specimens.md)

## End-to-End Agent Workflow

1. **Create or edit `<deckId>.deck.json`**
   - Place tracked decks in `deck/src/desktopMain/resources/decks/<deckId>.deck.json` with optional assets in `deck/src/desktopMain/resources/decks/<deckId>.assets/` (or open any external `.deck.json` + sibling `<stem>.assets/` directory).
   - Use logical stage coordinates `1920x1080` with `>= 28 px` safe-area margin (typically `x: 128`, `w: 1664`).
   - Give every slide a readable `title` and every node a stable unique `id` (e.g. `s01:title`, `s01:body`).
   - Prefer theme color tokens (`"background"`, `"foreground"`, `"accent"`, `"elevatedSurface"`, `"muted"`, `"border"`) and typography roles (`"title"`, `"heading"`, `"subheading"`, `"body"`, `"caption"`, `"code"`) over hardcoded colors.
   - Always set explicit `lineHeight` on custom text sizes (`>= size * 1.15`).
   - Screen recordings: use an animated WebP/GIF `image` node. It autoplays when it has no `playback` builds; with them it holds `posterMs` until `{ "kind": "playback", "beat": N, "action": "play" }`. Other actions: `pause` (optional `atMs`), `seek` (`atMs`, or the trim start), `rate` (`rate`). Clip fields: `loop` (default `false`), `playbackRate`, `startMs`/`endMs`, `posterMs`, `maxPixels` (raise it when lint reports `CLIP_OVER_BUDGET`). See "Animated images" in the schema doc.

2. **Format canonically (when working on tracked `decks/`):**
   ```bash
   ./gradlew :deck:formatDecks
   ```

3. **Lint schema, layout, bounds, WCAG contrast, and Insights (`DocumentDeckLintEngine`):**
   ```bash
   ./gradlew :deck:lintDeck -Pciacola.deck=<deckId-or-path>
   # Machine-readable JSON output + fail on warnings (-q suppresses Gradle task headers from stdout):
   ./gradlew -q :deck:lintDeck -Pciacola.deck=<deckId-or-path> -Pciacola.json=true -Pciacola.failOn=warning
   # Control Insights tier (default: structure; off disables Insights; all adds /v1/systemone copy/notes checks):
   ./gradlew -q :deck:lintDeck -Pciacola.deck=<deckId-or-path> -Pciacola.insights=structure -Pciacola.json=true
   ./gradlew -q :deck:lintDeck -Pciacola.deck=<deckId-or-path> -Pciacola.insights=all -Pciacola.json=true
   # Headless mechanical-playback frame-budget check (flags < 60 fps transitions/loops as FRAME_BUDGET_DROP Insights):
   ./gradlew -q :deck:lintDeck -Pciacola.deck=<deckId-or-path> -Pciacola.playbackCheck=true -Pciacola.json=true
   # Override per-frame budget threshold in ms for software-rendered CI environments (default: 16.67 ms):
   ./gradlew -q :deck:lintDeck -Pciacola.deck=<deckId-or-path> -Pciacola.playbackCheck=true -Pciacola.frameBudgetMs=33.3 -Pciacola.json=true
   # Visual critique of rendered slide stills (needs insights=all and a vision-capable model such as Clef):
   ./gradlew -q :deck:lintDeck -Pciacola.deck=<deckId-or-path> -Pciacola.insights=all -Pciacola.visualCritique=true -Pciacola.json=true
   # Same, against a specific speaker style guide (library ID or Markdown path):
   ./gradlew -q :deck:lintDeck -Pciacola.deck=<deckId-or-path> -Pciacola.insights=all -Pciacola.visualCritique=true -Pciacola.styleGuide=<id-or-file.md> -Pciacola.json=true
   # List, import (and pick) or pick the style guide the visual critique uses (shared with Studio's Hector picker):
   ./gradlew -q :deck:styleGuides [-Pciacola.import=<file.md> | -Pciacola.select=<id>] [-Pciacola.json=true]
   ```
   - Fix all `ERROR` findings (unknown keys, missing assets, out-of-bounds text, low WCAG contrast) and check warnings (`SAFE_AREA_BLEED`, `TINY_STAGE_TEXT`, `TEXT_OVERLAP`, `CODE_NATURAL_SIZE_EXCEEDS_BOX`).
   - Insights (`severity: "insight"`) flag presentation-craft issues (`TEMPLATE_REPETITION`, `CARDITIS`, `DECORATIVE_EYEBROW`, `WEAK_TYPOGRAPHIC_HIERARCHY`, `STAGE_DENSITY`, `MARGIN_JITTER`, `THEME_TOKEN_BYPASS`, `EMOJI_AS_ICON`, `ANIMATION_SPAM`, runtime playback hotspots `FRAME_BUDGET_DROP`, and under `all`: `chatbot_corporate_filler`, `formulaic_antithesis`, `stage_prose_wall`, `notes_verbatim_redundancy`) without failing normal `error`/`warning` exit gates unless `-Pciacola.failOn=insight` is passed.
   - `-Pciacola.playbackCheck=true` runs an offscreen mechanical sweep across non-skipped transitions and continuous animations (ignoring static `0 Hz` resting beats and warmup frames), outputs the same `LintCliJsonIssue` JSON shape (`code: "FRAME_BUDGET_DROP"`, `source: "PlaybackPerformance"`), and honors `<deckId>.insights-ignores.json`.
   - `-Pciacola.visualCritique=true` (CLI `--visual-critique`, Studio: Hector → **Visual critique…**) renders each slide's final beat in the active theme (or `-Pciacola.theme`), checks the model against a bundled visual calibration deck, then asks image questions per slide: `visual_focal_point`, `visual_hierarchy`, `visual_back_row_readability`, `visual_pacing` (previous, current and next slide), when a deck brief exists, `visual_talk_specificity`, and `visual_style_fit` against the speaker's style guide. Findings use `source: "VisualInsight"`. The model never sees lint results; afterwards a visual finding is dropped when an overlapping mechanical issue (for example `TEMPLATE_REPETITION` for pacing, `WEAK_TYPOGRAPHIC_HIERARCHY` for hierarchy) is already on that slide. Stills and verdicts are cached, so reruns only re-ask about changed slides.
   - Full-deck lint runs with insights on (no `-Pciacola.slides`) save a trend snapshot under the app data folder's `insights-history/<deckId>/` (latest 30 kept, CLI and Studio histories kept apart). From the second run, `--json` output carries a `trend` object (`resolvedCount`, `newCount`, `openCount`, `changedSlideCount`, `unchangedSlideCount`, `resolvedByCategory`) and text output adds a `Trend:` line, so you can confirm a fix pass actually resolved findings.
   - `visual_style_fit` checks each slide against the picked style guide (default: the bundled `seb` preset, `docs/SEB-STYLE-GUIDE.md`; override per run with `-Pciacola.styleGuide`). Only the guide's anti-pattern, principle and exception sections are sent. The deck brief and the slide's speaker notes override the guide, so write "deliberate: …" in the notes of a slide that breaks the guide on purpose. `--json` output names the guide in `styleGuide`. To build a guide for a new speaker, use the `ciacola-distill-style` skill, then import the Markdown file with `:deck:styleGuides -Pciacola.import=<file.md>`.
   - The optional deck brief is `<deckId>.brief.md` next to `<deckId>.deck.json`: a few lines of Markdown on audience, thesis, tone and intentional aesthetic choices (up to about 4,000 characters are sent).
   - `-Pciacola.insights=all` resolves `/v1/systemone` settings from `CiacolaAppPaths.configDir/insights.json` (override path with `-Pciacola.home.dir=<dir>`) and environment variables (`CIACOLA_INSIGHTS_PROVIDER` / `SYSTEMONE_PROVIDER`, `CIACOLA_INSIGHTS_ENDPOINT` / `SYSTEMONE_ENDPOINT`, `CIACOLA_INSIGHTS_MODEL` / `SYSTEMONE_MODEL`, `CIACOLA_INSIGHTS_API_KEY` / `SYSTEMONE_API_KEY` / provider env vars, `CIACOLA_INSIGHTS_SAMPLES`, `CIACOLA_INSIGHTS_TIMEOUT_MS`).

4. **Render deterministic slide PNGs & inspect visually:**
   ```bash
   ./gradlew :deck:renderSlides -Pciacola.deck=<deckId-or-path> -Pciacola.slides=1,3-5 -Pciacola.out=/tmp/deck-stills -Pciacola.size=1280x720
   ```
   - Inspect `/tmp/deck-stills/manifest.json` and open the generated PNG files directly with `read_file` to verify alignment, typography wrapping, spacing, overlap, and dark/light theme readability!
   - Pass `-Pciacola.theme=light` to verify the light theme as well.

5. **Live preview in Ciacola Studio:**
   ```bash
   ./gradlew :deck:run -Pciacola.deck=<deckId>
   ```
   - Edits saved to `<deckId>.deck.json` auto-reload live via `DeckFileSync` (with an actionable error banner if invalid JSON is written mid-edit).

6. **Export stage-ready MP4 video (when requested):**
   ```bash
   ./gradlew :deck:exportVideo -Pciacola.deck=<deckId-or-path> -Pciacola.out=/tmp/deck-video -Pciacola.fps=60 -Pciacola.size=1920x1080
   ```
   Add `-Pciacola.direction=backward` to play from the last beat back to the first, for example to
   check a backward Magic Move (`-Pciacola.slides=13-14` limits it to one transition).

## Authoring Atomic Specimens (Custom Composables Are the Exception, Not the Norm)

Default to declarative `.deck.json` nodes, layouts, themes, transitions, and built-in effects/presets. Custom Kotlin/Compose specimens are **the exception, not the norm** — write one only to demonstrate real live code behavior (live UI, text shaping, rendering pipelines, interactive widgets, or shaders) or to pull off a bespoke effect that Ciacola's built-ins genuinely cannot express. When a custom specimen *is* warranted:

- **Keep everything expressible in `.deck.json` native:** Headings, dividers, accent underlines, badges, stamps, rows, and staggered reveals belong in `.deck.json` (`text`, `shape`, `connector`, `builds`), never hardcoded inside a Kotlin specimen.
- **One independent widget per specimen:** Keep each specimen strictly scoped to a single dynamic unit (e.g., one streaming paragraph, one telemetry meter, one rolling counter, one live shader). Never bundle side-by-side comparisons (such as Web + divider + Android), a preview + its HUD/counter, or static sidebars into one composable — place multiple independent specimen instances alongside native `.deck.json` nodes so every element stays independently selectable, resizable, stylable, and animatable in Studio and Timeline. Only group sub-elements inside one composable when they share tightly coupled geometry or physics (e.g., damped inter-pill spring ripples or canvas glyph slicing).
- **Animate genuinely — avoid discontinuous boolean emphasis builds:** `Boolean`, `Choice`, and `String` specimen params step instantaneously at midpoint without easing. Never use a `Build.Change` flipping a boolean param to pop static headings, color swaps, underlines, or callout columns on/off — animate native `.deck.json` nodes (`fadeMove`, `lineDraw`, `pop`, color/opacity `change`), or drive internal specimen transitions with continuous `Float` (`0f..1f`) / `Color` params or per-node `track(...)` overrides (`specimen.tracks.<name>`).
- **Only declare `loop(...)` when the widget actually loops:** Static or tap-interactive specimens should declare zero loops; one-shot beat animations belong on `track(...)` so they appear as draggable timing bars in the Timeline instead of unnecessary ambient loops.

## Handling `Ctrl+Click` Review Comments

When a user sends or copies a `Ctrl+Click` review prompt from Ciacola:
1. Read the `Deck file` (`.deck.json`), `slideId`, `beatIndex`, `nodeId`, and `Annotated slide PNG` path from the prompt.
2. Inspect the annotated PNG via `read_file` to see the exact pin location and highlighted element.
3. Edit the target node/build/slide directly in `<deckId>.deck.json` (remembering `beats[0]` is base state and `beats[k]` changes use `builds` with `"kind": "change"`, `"enter"`, `"exit"`, `"emphasis"`, or `"playback"` for animated images).
4. If the edit rewrites technical claims, constraints, versions, or caveats (or addresses a copy-tightening comment), verify meaning preservation with `--verify-rewrite`:
   ```bash
   ./gradlew -q :deck:verifyRewrite -Pciacola.before="<original>" -Pciacola.after="<rewritten>" -Pciacola.slide=<slideId> -Pciacola.json=true
   # Or read multi-line copy from files via @path:
   ./gradlew -q :deck:verifyRewrite -Pciacola.before=@/tmp/before.txt -Pciacola.after=@/tmp/after.txt -Pciacola.json=true
   # Direct CLI invocation preserves distinct numeric exit codes (0 = pass, 1 = fail, 2 = abstain):
   # DeckAgentCli --verify-rewrite --before=... --after=... [--slide=<slideId>] [--json]
   ```
5. Run `./gradlew :deck:lintDeck -Pciacola.deck=<deckId>` (optionally `-Pciacola.insights=all`) and `./gradlew :deck:renderSlides -Pciacola.deck=<deckId> -Pciacola.slides=<N>` to verify the fix visually.
6. Close each comment with `./gradlew :deck:reviewResolve -Pciacola.deck=<deckId> -Pciacola.comment=<commentId> -Pciacola.resolution="<what you changed>"`. This takes the queue lock and turns the live viewer's pin green. Never edit `.storyboard/.../review-comments.json` by hand: the deck writes that file too, and an unlocked write can erase a comment queued at the same moment. Pass `-Pciacola.reviewStatus=queued` instead to hand a comment back if you cannot act on it.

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
  ./gradlew -q :deck:insightsIgnoreList -Pciacola.deck=<deckId-or-path> -Pciacola.json=true
  ./gradlew -q :deck:insightsIgnoreAdd -Pciacola.deck=<deckId-or-path> -Pciacola.rule=EMOJI_AS_ICON -Pciacola.scope=slide -Pciacola.slide=s06 -Pciacola.note="Demonstrates ZWJ rendering"
  ./gradlew -q :deck:insightsIgnoreRestore -Pciacola.deck=<deckId-or-path> -Pciacola.rule=EMOJI_AS_ICON -Pciacola.scope=slide -Pciacola.slide=s06 -Pciacola.deleteWhenEmpty=true
  ```

### Waiting for comments instead of being pushed to

`./gradlew :deck:reviewWait -Pciacola.deck=<deckId> -Pciacola.timeout=30m` blocks until the author queues a comment, prints it and records it taken, so the notes land in the conversation that called it. It exits non-zero on timeout — run it again to keep waiting. `./gradlew :deck:reviewExport -Pciacola.deck=<deckId> -Pciacola.json=true` prints what is queued without taking it (add `-Pciacola.includeTaken=true` to see what other agents hold).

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
