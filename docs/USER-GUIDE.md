# Ciacola User Guide

This guide covers presenting, authoring, reviewing, and exporting decks in Ciacola. For the `.deck.json` file format see [DECK-SCHEMA.md](DECK-SCHEMA.md), and for internal architecture see [DECK-FOUNDATION.md](DECK-FOUNDATION.md).

**Shortcut notation:** shortcuts are written macOS-first. On Linux and Windows, read `⌘` as `Ctrl`, `⌥` as `Alt`, `⇧` as `Shift` and `↩` as `Enter` (for example `⇧⌘Z` is `Ctrl+Shift+Z`). Ciacola's own tooltips, menus and hints always show the form for your OS.

---

## 1. Running Ciacola and Choosing a Deck

Launch the desktop app from the repository root (Gradle auto-provisions JetBrains Runtime 25 on first run):

```shell
./gradlew :deck:run
```

By default, Ciacola opens the **Ciacola Foundation** deck (`foundation`) in a 1280×720 window (remembering window size, open tools, and slide position in `.storyboard/session.json`).

Four canonical decks are included out of the box:

| Deck ID | Slides | Summary |
|---|---|---|
| `foundation` | 5 | Provisional showcase covering MagicText v2, Magic Move, shaders, syntax-highlighted code morphs, and Keynote effects |
| `shaders-quickie-2025` | 45 | *Shaders Quickie* talk with interactive SkSL teaching shaders |
| `jewel-talk-2024` | 73 | *Project Sparkles* talk with live Jewel Swing/Compose component specimens |
| `not-just-plain-text-2024` | 141 | *Not Just Plain Text* talk with typography morphs, SkSL text effects, and Markdown specimens |

Switch decks at any time using any of these:
- **Launch flag:** `./gradlew :deck:run -Pciacola.deck=<deck-id>` (e.g. `shaders-quickie-2025`)
- **App Bar switcher:** click the leftmost deck selector in the Studio top bar (`Open .deck.json…` loads any external deck file)
- **Menu bar / shortcuts:** **Deck** menu or `⌥⌘1`..`⌥⌘4` / `Ctrl+Alt+1`..`Ctrl+Alt+4` (up to `9` when additional `.deck.json` files are discovered in `-Dciacola.decks.dir=<path>`)

### Compose Hot Reload

While iterating on Kotlin code or specimens, keep the app running and apply edits in place:

```shell
./gradlew :deck:hotRunDesktopAsync   # starts the app in the background
./gradlew :deck:reload               # hot-reloads current source changes
```

---

## 2. Presenting and Presenter View

Switch to clean audience presentation via the centered **`Present`** mode segment in the App Bar (or **`⇧⌘P`** / **`Ctrl+Shift+P`**).

- **Overview Grid / Quick Jump (`Esc`):** toggles the overview of all non-skipped slides. On larger decks, press **`⌘K`** (`Ctrl+K` on Linux/Windows) inside Overview to filter and jump by slide title or number.
- **Presenter View (`F2`):** opens the companion window with current/next slide previews, speaker notes, talk timer, and stage controls:
  - **`T`**: start or pause the talk timer (`R` resets it)
  - **`⌘-` / `⌘=`** (`Ctrl+-` / `Ctrl+=`): zoom speaker notes text size
  - **`⌘G`** / `Ctrl+G` (or `G` outside text fields): quick-jump to slide `1..N`
  - **Present on Display** menu / toolbar: route the audience stage to a secondary display
- **Stage curtains (`B` / `W`):** toggle a solid blackout or whiteout screen over the audience stage (`Esc`, repeating `B`/`W`, clicking the stage, or advancing clears the curtain).

---

## 3. Authoring in Studio

The Studio shell organizes deck editing around three modes in the centered App Bar selector (**`Edit` | `Review` | `Present`**) plus standalone/overlay tools:

### Direct Stage & Selection Inspector (`Design | Animate`)
- Click elements on the stage to select them (container-first selection; double-click enters a container or opens inline text editing on text elements; `Enter` / `⌘Enter` (`Ctrl+Enter`) saves inline edits, `Esc` cancels or pops selection).
- Drag elements on the stage with viewport-scaled alignment guides (`0.5` stage-unit snapping on release), or nudge with `Arrow` (`1 dp`) / `Shift+Arrow` (`10 dp`). Delete selected elements with `⌘⌫`.
- **`Design` tab:** edit placement, alignment, styling, text payload properties, code language/fit, and custom parameters for live specimens.
- **`Animate` tab:** inspect and sculpt enter, exit, emphasis, and `change` builds, curves, stagger, and intra-text morph settings.
- **Particles:** selecting a `particles` element shows `Design ▸ Particles`: seed (with `Reseed`), particle budget, lifespan, gravity, drag, pre-roll and the still point, then one emitter and one field at a time (pick them from the dropdowns) and the physics ground, solver iterations and particle collisions. These settings belong to the whole slide, so they edit the base element even on a later beat; drive a beat with `sim` builds instead. The stage re-simulates from the start after each edit, deterministically for the seed.
- **Variable font axes:** when a text element's font is variable, `Design ▸ Text` shows one slider per axis the face declares (`Weight`, `Width`, `Optical size`, `Grade`, or the font's own name for custom axes; hover for the raw tag and range). At a build beat the sliders author that beat's `change` patch. In `Animate`, a `change` build on that element shows `Axis targets`, and `axisWave` / `axisRise` builds show the driven axis and its axis-unit range. Static fonts show no axis controls, and axes the font marks as hidden are left out.

### Timeline & Issues Dock (`F5` / `F6` / `F8`) & Insights
- **`Timeline` (`F5`):** opens the bottom Timeline track editor (switch between **`Timeline`** and **`Issues`** tabs in the bottom header). Detach the Timeline into its own window with **`F6`**.
- **`Issues` (`F8`):** runs live and full-deck checks for schema/asset/font issues, text clipping or overflow, safe-area violations, overlapping text, WCAG contrast across dark and light themes, and enabled Insights. Filter by **`All`**, **`Errors`**, **`Warnings`**, or **`Insights`**; toggle **`Suppressed`** to view or restore muted findings. Clicking a row jumps to the slide, beat, and element, while hovering/selecting a row reveals **`Fix`** (when available) and **`⋯`** (also via right-click) with **`Send to Review`** (click to queue directly with a slide screenshot, or `Alt`/`Option`-click to pre-fill the anchored composer) and **`Suppress…`** (saves element, slide, or whole-deck suppressions to `<deckId>.insights-ignores.json`; also restorable in Insights settings).
- **Stage callouts:** visible when the Issues dock is open; errors (`E#`), warnings (`W#`), and insights (`I#`) outline affected element bounds with compact corner tags whose tooltips carry the full message without blocking direct-edit clicks inside bounds.
- **Insights (Hector icon beside `Issues`):** click the Hector control in the App Bar to switch inspection scope between **`Off`**, **`Structure`** (layout, hierarchy, repetition, and token checks), and **`All`** (adds copy and speaker-notes checks via a `/v1/systemone` endpoint). Use **`Check deck`** / **`Check this slide`**, **`Show in Issues`**, or **`Configure…`** to set provider, endpoint, model, API key reference, samples, verdict cache, suppressed rules, and logs under `CiacolaAppPaths.configDir/insights.json`.
- **Visual critique (Hector → `Visual critique…`, at `All`):** renders each slide in the active theme and asks the configured vision model about focal point, reading order, back-row readability, slide-to-slide pacing and, when `<deckId>.brief.md` sits next to the deck, whether a slide is specific to this talk. The model is first checked against a bundled calibration deck, and the critique never sees the mechanical findings; visual findings that repeat an existing Issue on the same slide are dropped. Progress and **`Cancel`** show under the action, it pauses silently while presenting, and results appear in **`Issues` → `Insights`** with the usual **`Send to Review`** and **`Suppress…`** actions.
- **Style guide (Hector → `Style guide`, at `All`):** the visual critique also asks whether each slide breaks a rule in your personal style guide. The picker lists every bundled preset (Sebastiano's style guide is the default) and the guides you imported. **`Import style guide…`** takes a Markdown file shaped like `docs/SEB-STYLE-GUIDE.md` and picks it; **`Create style guide…`** copies a prompt for your coding agent, which builds a guide from your past talks with the `ciacola-distill-style` skill. The critique sends the guide's anti-pattern, principle and exception sections (up to about 6,000 characters). Deck-specific context wins: when the deck brief or a slide's speaker notes call a choice deliberate, such as a parody slide or a running gag, it is not flagged. Imported guides and the pick live under the app config folder's `style-guides/`, shared with the `:deck:styleGuides` command.
- **Trend since last check:** every full-deck **`Check deck`** at `Structure` or `All` that finishes cleanly saves a small snapshot (per-slide content hashes and the open findings, not the slide text) under the app data folder's `insights-history/<deckId>/`, keeping the latest 30. From the second check on, the Insights popup shows a quiet line under **`Check deck`** such as `3 resolved · 1 new since last check`. Visual critique and playback performance findings are left out of the snapshots, and cancelled, paused or failed checks (including `All` checks without a usable model) record nothing.

### Deck Theme & Motion (`F7`)
- **`Deck Theme` (`F7`):** opens the right-aligned Theme sheet to switch themes (e.g. Dark / Light), edit semantic theme colors and typography roles (including per-role variable font axes), configure theme motion defaults, manage slide palettes, or copy themes from another `.deck.json`.
- **Theme ▸ Motion menu:** choose **`System`**, **`Full Motion`**, **`Reduced Motion`**, or **`Pause Ambient Loops`** (also controllable on launch via `CIACOLA_REDUCE_MOTION=true|false`).

### Copying builds between elements
- **Animation Painter:** in the `Animate` inspector, **`Copy builds`** (`⇧⌘C` / `Ctrl+Shift+C`) takes the inspected element's enter, exit and emphasis builds, with their effects, args, channels, delivery, stagger, timing and repeats. Select another element and **`Paste builds`** (`⇧⌘V` / `Ctrl+Shift+V`) to replace its enter, exit and emphasis builds with them, as one undoable step; its `change`, playback and particle builds stay.
- Pasted builds keep their beats (clamped to the slide's beats) and drop their ids, `after` links and manual stagger offsets. On an element of a different kind, text delivery falls back to the whole element and effects that cannot play there (such as `keyboard` on a shape) are left out; the inspector reports what was skipped. `change` builds are never copied, because they describe the source element's own content.

### Undo / Redo & Live File Sync
- **`⌘Z` / `⇧⌘Z`** (`Ctrl+Z` / `Ctrl+Y`): unified undo/redo across stage edits, Timeline changes, and Deck Theme changes (yields automatically while typing in a text input).
- When running against a writable `-Dciacola.decks.dir` folder (the default for `:deck:run`), edits save safely back to `<deckId>.deck.json` and external edits hot-reload cleanly. External format versions or classpath-only resources open read-only.

---

## 4. Reviewing Slides

- Enter review inspect mode with **`F3`** or by holding **`Ctrl`**, then **`Ctrl+Click`** (or **`Ctrl+Drag`**) anywhere on the stage to pin a comment to that slide and position.
- Open the companion Review feed window with **`F4`** to triage comments, copy structured prompts, or dispatch them via `agentapi`.

---

## 5. Keyboard Shortcuts

| Shortcut | Context | Action |
|---|---|---|
| `→` `↓` `PgDn` `Space` `Enter` | Navigation | Next beat / slide (yields to interactive keyboard specimens & text fields) |
| `←` `↑` `PgUp` `Backspace` | Navigation | Previous beat / slide |
| `Esc` | Global | Dismiss popup/curtain, exit inline edit/selection/Review Inspect, close Studio panels, or toggle Overview |
| `B` / `W` | Show / Presenter | Toggle Blackout / Whiteout stage curtain |
| `⌘K` / `Ctrl+K` | Overview | Quick-jump filter across slides |
| `⌘G` / `Ctrl+G` | Presenter | Jump to slide `1..N` |
| `T` / `R` | Presenter | Start/pause talk timer / reset timer |
| `R` | Show | Restart the animated images on the current slide (same beat) |
| `P` | Show | Pause / resume the animated images on the current slide |
| `P` / `⇧R` | Presenter | Pause / resume / restart the animated images on the current slide (`R` there still resets the timer) |
| `⌘-` / `⌘=` (`Ctrl+-` / `Ctrl+=`) | Presenter | Decrease / increase speaker notes font size |
| `⌥⌘P` / `Ctrl+Alt+P` | Window | Toggle Easel fullscreen |
| `⌥⌘1`..`⌥⌘9` / `Ctrl+Alt+1`..`Ctrl+Alt+9` | Global | Switch catalog deck |
| `⇧⌘E` / `⇧⌘R` / `⇧⌘P` (`Ctrl+Shift+E` / `R` / `P`) | Studio | Switch to `Edit` / `Review` / `Present` mode |
| `F2` | Global | Toggle Presenter window |
| `F3` / hold `Ctrl` | Global | Toggle / hold Review Inspect mode |
| `F4` | Global | Toggle Review window |
| `F5` / `F6` | Studio | Toggle docked Timeline / detached Timeline window |
| `F7` / `F8` | Studio | Toggle Deck Theme sheet / Issues dock |
| `Arrow` / `Shift+Arrow` | Stage Edit | Nudge selected element (`1 dp` / `10 dp`) |
| `⌘⌫` | Stage Edit | Delete selected element |
| `⌘Z` / `⇧⌘Z` | Studio | Unified Undo / Redo (`Ctrl+Z` / `Ctrl+Y` outside macOS) |
| `⇧⌘C` / `⇧⌘V` | Timeline | Copy the inspected element's builds / paste them onto the inspected element (`Ctrl+Shift+C` / `Ctrl+Shift+V` outside macOS) |

---

## 6. Exporting (UI & Headless CLI)

### From the Menu Bar
- **Export ▸ PDF…:** exports one high-resolution page per beat with an invisible selectable Unicode text layer.
- **Export ▸ Video (MP4)…:** exports deterministic 60 fps H.264 video via `ffmpeg` (press `Esc` to cancel an active export).

### From the Command Line

```shell
# Lint a deck (optional --slides / -Pciacola.theme / -Pciacola.json=true / -Pciacola.insights=off|structure|all)
./gradlew :deck:lintDeck -Pciacola.deck=foundation

# Verify that rewritten slide copy preserves technical rules and caveats
./gradlew :deck:verifyRewrite -Pciacola.before=@before.txt -Pciacola.after=@after.txt -Pciacola.json=true

# Manage <deckId>.insights-ignores.json suppressions headlessly
./gradlew :deck:insightsIgnoreList -Pciacola.deck=foundation -Pciacola.json=true
./gradlew :deck:insightsIgnoreAdd -Pciacola.deck=foundation -Pciacola.rule=EMOJI_AS_ICON -Pciacola.scope=slide -Pciacola.slide=s06

# Render PNG stills + manifest.json headlessly
./gradlew :deck:renderSlides -Pciacola.deck=foundation -Pciacola.out=build/stills

# Export CFR H.264 MP4 headlessly
./gradlew :deck:exportVideo -Pciacola.deck=foundation -Pciacola.out=build/out.mp4

# Canonicalize or verify tracked *.deck.json files
./gradlew :deck:formatDecks
./gradlew :deck:verifyDecksCanonical
```

---

## 7. Importing from Apple Keynote (`.kpf`)

`tools/kpf_to_deck_json.py` is a zero-dependency Python 3 tool that converts Apple Keynote HTML (`KPF`) exports (plus optional `.key` archives) into canonical `<deckId>.deck.json` documents and `<deckId>.assets/` directories.

```shell
python3 tools/kpf_to_deck_json.py --help
python3 -m unittest discover -s tools -p 'test_*.py'
```
