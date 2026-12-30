![Ciacola mascot presenting the project name on stage](artwork/ciacola-banner.jpg)

**Ciacola** is an experimental, document-driven Compose Desktop presentation app and authoring studio built on [Storyboard](https://github.com/bnorm/storyboard). Its name comes from Venetian *ciàcola* — a chat or conversation — and is pronounced roughly “CHAH-koh-lah”.

Decks live in human-readable [`.deck.json`](docs/DECK-SCHEMA.md) files paired with optional live `@Composable` and SkSL shader specimens, so you can edit slides directly in the visual Studio or in JSON without recompiling, while keeping hardware-accelerated animations, Keynote-style transitions, and crisp code morphs.

---

## Quick start

Launch the desktop app from the repository root (Gradle automatically provisions JetBrains Runtime 25):

```shell
./gradlew :deck:run
```

The app starts with a welcome window, where you create a deck, open a deck file or a recent deck, or open an example. It remembers the recent decks, the window geometry and the slide position in the app config folder. Four example decks are included:

- `foundation` — 5-slide sandbox exercising core typography, shaders, code morphs, and transitions
- `shaders-quickie-2025` — 48 slides with live interactive SkSL teaching shaders
- `jewel-talk-2024` — 75 slides with live JetBrains Jewel UI & Swing Bridge specimens
- `not-just-plain-text-2024` — 136 slides exploring typography morphs, text effects, and Markdown

To go straight to a deck, pass `-Pciacola.deck=<id>` (for example `./gradlew :deck:run -Pciacola.deck=shaders-quickie-2025`). In Studio, use the App Bar switcher or press `⌘⌥1`..`⌘⌥4` to switch decks.

For live Kotlin specimen editing without restarting the app:

```shell
./gradlew :deck:hotRunDesktopAsync   # launches in the background
./gradlew :deck:reload               # applies current source changes
```

### Faster start and smooth first transitions

A JDK AOT cache ([JEP 483](https://openjdk.org/jeps/483) and [JEP 514](https://openjdk.org/jeps/514))
holds classes that are already loaded and linked. With it, Studio starts faster. Without it, the
first time a run plays a kind of transition or specimen, the JVM also loads and links that code
inside one frame, and the motion stutters.

The app packages ship with an AOT cache. The build trains it on the AOT coverage deck
([`docs/decks/aot-coverage.deck.json`](docs/decks/aot-coverage.deck.json)), which plays every kind
of node, build, transition and specimen. So the cache also helps decks it never saw, and you do
not need to train anything before you present from a packaged app. It makes the first transitions
much smoother, but not perfectly smooth: see [Releasing](docs/RELEASING.md) for the measurements.

`:deck:run` keeps its own cache in `deck/build/aot/run`, and you do not need to do anything:

- When no cache matches the current build, the run starts without one and records one. The JVM
  writes it when you quit the app, which takes a few seconds more.
- The next run with the same build uses the cache.
- A change to any jar on the class path, to the JVM options or to the runtime makes the cache stale.
  The next run then records a new one.

Gradle checks that the cache matches before it starts the app. JetBrains Runtime 25.0.4.1 also checks
it, but 25.0.3 does not: it runs the old classes from a stale cache. A missing or stale cache never
stops the app and never prints an error. Add `-Pciacola.aot.run=false` to run without the cache.

Gradle toolchains cannot ask for a patch version, so Gradle can pick an older JetBrains Runtime 25.
`:deck:run`, `:deck:trainRunAotCache` and the package tasks therefore stop with an error when the
runtime is older than 25.0.4.1. The error names the runtime that was found and how to fix it.
`:deck:run -Pciacola.aot.run=false` uses no cache, so it has no such check.

In the opt-in `ColdStartSpectreTest` (see below), the cache made Studio usable after a median of
3.7 s instead of 5.2 s.

To also cover the first transitions of every deck, record the cache with the coverage deck instead:

```shell
./gradlew :deck:trainRunAotCache            # steps through the coverage deck, then quits
./gradlew :deck:run -Pciacola.deck=<id>      # uses the cache in deck/build/aot/run
```

The training run takes a few minutes and opens a window. To train on one deck instead, add
`-Pciacola.aot.deck=<id>`, and for a deck outside the repository also `-Pciacola.decks.dir=<folder>`.
The training run works on a copy of the decks folder, and it fails if it cannot find or load the deck.

### App log

Studio writes an app log, `ciacola.log`, to the OS log directory (`~/Library/Logs/Ciacola` on
macOS; see [docs/DECK-FOUNDATION.md](docs/DECK-FOUNDATION.md) for Linux and Windows). Use
**Help → Show Log File** to show it in Finder or the file manager.

The log records crashes with their stack traces, and one line for each of these events: deck
loads, saves and reloads after an external change; entering and leaving Present mode, with the
screens and window bounds; the presenter view opening and closing; frame-budget misses while
presenting; PDF, MP4 and image exports; stills and clips captured for the command line; review
requests and agent status changes; and Insights calibrations and warnings (the full Insights detail
stays in `insights.log`). It never records slide text, speaker notes, comment text or API keys.
As a last check, Studio masks credentials in every log line before it writes it, for example a
`Bearer` token or an `api_key=` value inside an exception message.

The default level is `INFO`. To raise it without rebuilding, set the `ciacola.log.level` system
property or the `CIACOLA_LOG_LEVEL` environment variable to `TRACE`, `DEBUG`, `INFO`, `WARN` or
`ERROR`. The system property wins when both are set. At `DEBUG`, the log also records each slide
and beat change while presenting, and the cold start phases (`Startup: <phase> at <n> ms after the
JVM start`).

```shell
./gradlew :deck:run -Pciacola.log.level=DEBUG
CIACOLA_LOG_LEVEL=DEBUG ./gradlew :deck:run
```

---

## Highlights

- **Present like Keynote:** Clean audience Show Mode, companion **Presenter View** (`F2`) with speaker notes, timer, Quick Jump, display routing, **Blackout / Whiteout** stage curtains (`B` / `W`), and an **Overview** grid (`Esc`, filterable via `⌘K` / `Ctrl+K`).
- **Visual Studio authoring:** Centered **`Edit` | `Review` | `Present`** modes with direct stage drag/snap/nudge, inline text editing, **`Design | Animate`** inspector tabs, after-effects-style **Timeline** (`F9` / `F6`), live **Deck Theme** editor (`F7`), full-deck **Issues** linter (`F8`), and unified Undo/Redo (`⌘Z` / `⇧⌘Z`) synced atomically to `.deck.json`.
- **Single-canvas text & code motion:** Paragraph-measured **`MagicText v2`** behind the application-level `DeckTextRenderer` boundary (emoji/grapheme-safe morphs and animations, zero per-token composables) alongside animated Heckel-diff code morphs built on Rahul Ravikumar's **[Warp](https://github.com/tikurahul/warp)** (`storyboard-warp`) and **`:syntax-highlight`** (pure-KMP ANTLR4 lexers across 32 languages with zero extra runtime dependencies).
- **Shaders & Keynote effects:** 3-tier animation effects (Layer, multi-contour SVG Path trimming, SkSL Content shaders), 9 slide transitions including cross-slide Magic Move, interactive SkSL specimens, and reduced-motion / paused-loop modes.
- **Export & CLI workflows:** Interactive and headless export to **selectable-text PDF** and **60 fps H.264 MP4 video** (via `ffmpeg`), headless deck linting/still rendering, and a zero-dependency Python 3 Apple Keynote (`.kpf`) converter (`tools/kpf_to_deck_json.py`).

## Screenshots

| Studio — Dark theme, Timeline & Animate inspector | Studio — Light theme & Design inspector |
|---|---|
| ![Ciacola Studio in dark theme showing Timeline tracks and the Animate inspector](https://static.sebastiano.dev/public/2c7712cc-3f29-4c99-bf71-6fff0ad27eb1.png) | ![Ciacola Studio in light theme showing the stage canvas and Design inspector](https://static.sebastiano.dev/public/51217aa0-4e64-401c-aeb4-ab9d1c4234d3.png) |

| Presenter View (`F2`) | Slide Overview & Quick Jump (`Esc`, `⌘K` / `Ctrl+K`) |
|---|---|
| ![Ciacola Presenter View showing current and next slide previews, speaker notes, timer, and stage controls](https://static.sebastiano.dev/public/6abbf902-3ec9-4d8a-b3aa-d78b0be19041.png) | ![Ciacola Overview strip view with jump-to-slide search bar](https://static.sebastiano.dev/public/76410e1d-6069-4cf7-8436-c62c5945e3ac.png) |

---

## Documentation

| Guide | Audience & Contents |
|---|---|
| [User Guide](docs/USER-GUIDE.md) | Presenting, Studio controls, keyboard shortcuts, review workflow, PDF/MP4 export, CLI tasks, and Keynote `.kpf` import |
| [Deck Schema Reference](docs/DECK-SCHEMA.md) | Authoritative `<deckId>.deck.json` v1 schema, animations (`builds`), transitions, curves, and specimen payloads |
| [Architecture & Foundation Notes](docs/DECK-FOUNDATION.md) | Module DAG, `DeckDocumentStore` & atomic sync, isolated `RenderSession`s, source attribution, and verification record |
| [Font Pairing](docs/FONT-PAIRING.md) | The Display, Body and Code pairing engine: API, legibility gates, scores, registers, and shuffle history |
| [MagicText v2 Seam](docs/MAGIC-TEXT-V2-SEAM.md) | `DeckTextRenderer` contract, `MagicTextDiff`, and Two-Condition Admission character-safety design |
| [Agent Plugin](agent-plugin/README.md) | A plugin with one skill, so that a coding agent can work on decks with the installed app |
| [Releasing](docs/RELEASING.md) | Building the app packages for macOS, Windows and Linux, their AOT caches, and the release (signed and notarized on macOS) |

---

## Repository structure

| Module / Path | Role |
|---|---|
| [`syntax-highlight/`](syntax-highlight/) | Standalone zero-extra-dependency KMP ANTLR4 lexers (`commonMain`: JVM, JS, WasmJs) covering 32 languages, including 1-level sub-highlighting for Diff and Markdown |
| [`deck/`](deck/) | Desktop application root (`Main.kt`, `DeckCatalog`, `AllDocumentDecks`), 4 tracked `.deck.json` talks + live `@Composable`/SkSL specimens, headless CLI (`lintDeck`, `verifyRewrite`, `insightsIgnore*`, `renderSlides`, `exportVideo`, `captureFrames`, `captureVideo`), and Spectre E2E tests |
| [`deck-core/`](deck-core/) | `.deck.json` schema & validation, `CanonicalJson`, `DeckDocumentStore`, atomic file sync, analytical `SegmentPlanner`, `DeckClock`, `DeckTheme`, `DeckFontResolver` |
| [`deck-effects/`](deck-effects/) | `MagicText v2` behind `DeckTextRenderer`, 3-tier animation effects & transitions, SkSL shaders, animated mesh backdrop, `WarpCodeAdapter`, Skia path trimming |
| [`deck-presenter/`](deck-presenter/) | Jewel Presenter View window, speaker notes, timer, display routing, Quick Jump, and stage curtains |
| [`deck-review/`](deck-review/) | `Ctrl+Click` slide review overlay, comment store, and `agentapi` dispatch |
| [`deck-timeline/`](deck-timeline/) | Docked/detached Timeline Studio, analytical track planner cache, stagger and phase sculpting |
| [`deck-inspector/`](deck-inspector/) | Unified Studio inspector (`Design | Animate`), direct stage overlay, Deck Theme dialog, and Issues panel |
| [`storyboard-text/`](storyboard-text/), [`storyboard-warp/`](storyboard-warp/), [`storyboard-easel/`](storyboard-easel/), [`storyboard/`](storyboard/), [`storyboard-layout/`](storyboard-layout/) | Storyboard core modules with `MagicTextDiff`, [Warp](https://github.com/tikurahul/warp)-derived code-morph diffing wired to 32 `:syntax-highlight` languages, and deterministic PDF/video export hooks |
| [`third-party/compose-charts/`](third-party/compose-charts/), [`third-party/compose-charts-core/`](third-party/compose-charts-core/) | Vendored [Compose Charts](https://github.com/c5inco/compose-charts) (Apache-2.0, pinned upstream commit) that draws `chart` nodes, plus Ciacola's deterministic `ChartFrame` |
| [`tools/`](tools/) | Apple Keynote `.kpf` -> `.deck.json` Python 3 converter (`kpf_to_deck_json.py`) |
| [`agent-plugin/`](agent-plugin/) | Coding agent plugin with the `ciacola-basics` skill, for people who use the installed app |
| [`tools/google-fonts-catalog/`](tools/google-fonts-catalog/) | Maintainer generator for deck-core's offline Google Fonts catalog (`generateGoogleFontsCatalog`; needs the network, never runs in a normal build) |

The [`examples/`](examples/) modules are retained from upstream Storyboard.

---

## Verification (for contributors)

```shell
# Full non-browser verification gate (module DAG static check, canonical JSON check, JVM/desktop/Wasm compile & unit tests)
./gradlew check --no-parallel -Pkotlin.daemon.jvmargs=-Xmx4g -x wasmJsBrowserTest

# Frame-budget benchmarks with their p95 budgets enforced (CI always enforces them; local runs
# only report overruns, because the timings depend on the machine)
./gradlew :deck-effects:desktopTest --tests '*FrameBudget*' --tests '*MagicTextV2EffectsAndRenderingTest' -Pciacola.enforceFrameBudgets=true

# Record per-OS overrides for text-rendering checks that a platform's rasteriser misses for an
# understood reason (see RenderingGoldens in :deck-effects); review the diff before committing
./gradlew :deck-effects:desktopTest --tests '*MagicTextV2EffectsAndRenderingTest' --tests '*FlowCrossSlideMagicMoveProofTest' --rerun -Pciacola.recordRenderingGoldens=true

# Real-window end-to-end Spectre suite (runs headless-friendly as an accessory app on macOS)
./gradlew :deck:spectreTest

# KMP syntax-highlighter browser tests (requires ChromeHeadless)
./gradlew :syntax-highlight:wasmJsBrowserTest
```

See [Architecture & Foundation Notes](docs/DECK-FOUNDATION.md#verification-record) for module-level gates.

---

## Upstream and licence

Ciacola is derived from Brian Norman's [Storyboard](https://github.com/bnorm/storyboard) (revision `499cda890a7591c8fc56044726531f6f38a82e35`, which incorporates Rahul Ravikumar's [Warp](https://github.com/tikurahul/warp) for animated code snippet transitions in `:storyboard-warp`). This repository retains Storyboard's Git history and is distributed under the [Apache License 2.0](LICENSE.txt). See [NOTICE](NOTICE) for attribution.

### Open-source licences and bundled fonts

All third-party libraries, adapted grammars (`KotlinLexer.g4`, `XMLLexer.g4`), Unicode Character Database identifier tables, build tooling, and bundled open-source fonts (SIL Open Font License 1.1 in `deck/src/desktopMain/resources/fonts/` and `examples/shared/src/commonMain/composeResources/font/`) are documented with their copyright notices, Reserved Font Names, upstream URLs, and full verbatim licence texts in [`OPEN_SOURCE_LICENSES.md`](OPEN_SOURCE_LICENSES.md).

The vertex-mesh technique was studied in [Sinasamaki's ChromaDecks](https://github.com/sinasamaki/ChromaDecks), and the shared-text approach was compared with [Brian Norman's Magic Move deck](https://github.com/bnorm/deck.bnorm.dev/tree/dcnyc25/dcnyc25/story). Neither reference repository exposed a licence file at the revisions studied, so no source or assets were copied from them. Exact revisions and source locations are recorded in [`docs/DECK-FOUNDATION.md`](docs/DECK-FOUNDATION.md).
