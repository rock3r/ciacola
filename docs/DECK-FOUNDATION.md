# Deck foundation

This repository starts from Storyboard and adds the document-driven `:deck` presentation studio and
runtime. Foundation scene copy is deliberately labelled **PROVISIONAL**: it exercises every core
primitive alongside the three full Keynote talk replications.

## Architecture

### Module DAG

`:deck` is organized as an acyclic 7-module Gradle DAG (enforced by `:ciacolaStaticCheck`, wired into `check`):

| Module | Role | Direct `:deck*` dependencies |
|---|---|---|
| `:deck-core` | `DeckDocument` schema & validation, `CanonicalJson`, `DeckDocumentStore` (explicit `EditTransaction` + unified undo/redo), crash-safe `DeckFileSync` (atomic file exchange + journal + quarantine), `StudioSessionStore`, pure analytical `SegmentPlanner` & `CrossSlideGeometry`, `DeckClock` & `RenderSession`, `DeckSpecimenRegistry`, `FontTableInspector` & `DeckFontResolver`, `DeckTheme`, `StageInspectionRegistry`, `SpeakerNotes`, review runtime contracts, `InsightsIgnoreStore`, `/v1/systemone` decision-model client (`SystemOneClient`, `SystemOneInsightsEvaluator`, `InsightsConfigStore`, `InsightsCredentialResolver`, `InsightsVerdictCache`), Jewel theme/button helpers | — |
| `:deck-effects` | `DocumentStoryboardHost`, `DocumentNodeRenderer`, `DocumentMotionEvaluator`, `MagicText v2` (`dev.sebastiano.ciacola.text.v2`) bound behind `DeckTextRenderer`, 3-tier `BuildEffects` (`Layer`, `Path`, `Content` SkSL) + 15 Apple `KeynoteCurves` + all 9 slide transitions (`SlideTransitions.kt`), `WarpCodeAdapter` & `DeckWarpCodeCard`, `DeckSkslShader`, `ElementConnector`, `AnimatedMeshBackdrop`, `MagnifierLoupeStage`, Skia `trimMultiContourPath` | `:deck-core` |
| `:deck-presenter` | `PresenterWindow`, `PresenterController`, dashboard, top bar, stage curtains & quick jump | `:deck-core` |
| `:deck-review` | `SlideReviewWindow`, `ReviewStageCoordinator`, `ReviewCommentStore`, anchored popups & feed cards | `:deck-core` |
| `:deck-timeline` | `DocumentTimelineWindow`, `DocumentTimelineStudioPanel`, `DocumentTimelineController`, `DocumentTimelinePlannerCache`, `scrubStepPolicy`, virtualized analytical track rows, stagger & fragment phase sculpting | `:deck-core` |
| `:deck-inspector` | `DocumentElementInspectorUi`, `DocumentStageDirectEditOverlay` (drag/snap + inline text range provenance), `DocumentThemeInspectorUi`, `DocumentSyncBannerUi` (conflict/recovery/close-hold), and time-sliced `DocumentDeckLintController` (`F8`) | `:deck-core`, `:deck-effects` |
| `:deck` | Composition root (`Main.kt`, `DeckCatalog.kt`, `AllDocumentDecks`, `DeckSource`, `StudioWorkspace.desktop.kt`), 39 live `@Composable` / SkSL specimens across 4 tracked `<deckId>.deck.json` decks, `:deck:formatDecks` & `:deck:verifyDecksCanonical`, and Spectre E2E suites | all `:deck-*` modules |

### Document-first model (`<deckId>.deck.json` + `deckSpecimens`)

Every deck is authored as a canonical tracked `<deckId>.deck.json` file paired with a static
`DeckSpecimenRegistry` (`deckSpecimens { ... }`) for live `@Composable` and SkSL specimens. There are
no sidecar override JSON files for authored slide content, no bake/snippet generators, and no Kotlin
slide DSL: `<deckId>.deck.json` is the single source of truth for slides, beats, speaker notes,
themes, palettes, fonts, node trees, builds, transitions, and loop periods. Intentional Insights
design suppressions travel beside the deck in `<deckId>.insights-ignores.json` (`InsightsIgnoreStore`
in `:deck-core`). `<dataDir>/reviews/` holds only the review queue of each deck (`deck-review`): comments,
claims, captures and the agent heartbeat.

Each deck file has its own review folder. `reviewDirForDeckFile` (`DeckReviewFolder.desktop.kt`) is
the only function that chooses it. Studio and the review commands both use it, so they agree from every
launch folder. `<reviews>` is `<dataDir>/reviews`, or the folder that a command gets with `--storyboard-dir`:

| Folder | Deck file |
|---|---|
| `<reviews>/decks/<deckId>/` (`<reviews>/` for `foundation`) | The file that owns the folder of the id. Also a built-in deck that Studio reads from the app itself. |
| `<reviews>/decks/<deckId>@<hash>/` | Every other file with the same id, for example a copy made in Finder, or the same deck in another worktree. The hash comes from the path at the first use. |

`review-owner.json` in each folder names the deck file. It also has the number of the file on its disk
(the inode), which stays the same when the file is moved. The path is absolute in `<dataDir>/reviews`. In a
folder from `--storyboard-dir`, a path inside the parent of that folder is stored relative to that parent.
The rules are:

- The first file that opens a folder without an owner gets it. If the folder has comments from an older
  release, it goes to the deck file that the comments name, while that file exists. If the comments
  name no such file, it goes to the deck in the decks folder.
- When the owner no longer exists, a moved or renamed file gets the folder. Studio looks for the same
  file number first, and then for the same file name. If neither matches, the folder of the id goes to
  the first new file with that id.
- In `<dataDir>/reviews`, `review-owner.json` also names the Git checkout of the deck file. When a checkout
  is deleted, the same deck in another checkout does not get its comments. Only a file with the same file
  number, or a file in the same checkout, can get them.
- When the disk of the owner is not connected, or the owner is damaged, the folder keeps its owner.
- When the id in the deck file changes while Studio has the deck open, the deck keeps its folder. Studio adds
  `deckIds` to `review-owner.json`: every id that the deck had, the current one first. The folder name keeps the
  old id. The owner finds the folder under each of these ids. A moved file finds it only under the current id,
  and a copy never takes it.
- When the id changes while no Studio has the deck open, Studio cannot tell the deck from a new one at the same
  path. The comments stay in the old folder, and the deck starts without comments.
- For a `.ciacola` document, the document owns the folder, never the unpacked deck file.
- Studio never deletes, moves or changes comments for this. It only writes `review-owner.json`.

Earlier releases kept all of this in `.storyboard/`, in the workspace root or in the launch folder. When a
deck opens, or when a review command runs for it, Ciacola looks for the old folder of that deck file there
and copies it (`OldReviewFolders.desktop.kt`):

- It adds the old comments to the new folder, with their claims, captures and review settings. A comment that
  is in both places keeps its new state.
- `<dataDir>/reviews/review-copied-folders.json` lists the old folders that were copied. Each one is copied
  once, so a comment that you delete later does not come back.
- It works under a lock, so two Studios can start at the same time. It never changes the old files.
- An old file that cannot be read is not copied and not listed. The log has a warning, the deck opens, and the
  next start tries again.

Studio cannot always tell a renamed copy from a new copy. If you delete a copy that had comments and then
make a new copy, the new one can show the comments of the deleted one.

App-wide state lives outside the workspace in OS-native directories resolved by `CiacolaAppPaths`
(`:deck-core`, IntelliJ-style layout). Directories are resolved, not created, until first write:

| OS | `configDir` | `cacheDir` | `logDir` | `dataDir` |
|---|---|---|---|---|
| macOS | `~/Library/Application Support/Ciacola` | `~/Library/Caches/Ciacola` | `~/Library/Logs/Ciacola` | `~/Library/Application Support/Ciacola` |
| Linux (XDG) | `$XDG_CONFIG_HOME/ciacola` (`~/.config/ciacola`) | `$XDG_CACHE_HOME/ciacola` (`~/.cache/ciacola`) | `$XDG_STATE_HOME/ciacola/logs` (`~/.local/state/ciacola/logs`) | `$XDG_DATA_HOME/ciacola` (`~/.local/share/ciacola`) |
| Windows | `%APPDATA%\Ciacola` | `%LOCALAPPDATA%\Ciacola\cache` | `%LOCALAPPDATA%\Ciacola\logs` | `%LOCALAPPDATA%\Ciacola\data` |

`recoveryDir` is `<dataDir>/recovery` and holds `DeckFileSync` recovery copies, in one folder for
each deck file: `<file name>-<path hash>/`. The hash of the full path keeps two decks with the same
file name apart. Earlier releases used `<file name>/` for both decks. Studio still lists the copies in
that folder, marked as possibly from another deck, and no longer writes there. Studio also lists the
copies in the folders of other paths when they have the id of the open deck. `.deck-path` in each
folder has the path of its deck file, and `.seen-copies` names the copies that Studio no longer offers
by itself. For a save that a crash stopped, Studio reads the time from the file's modification time: the
time in a quarantine file name is the time when the deck was opened again.

Ciacola never keeps state in the folder that it was launched from, also not in a checkout. This is where
Studio keeps the rest of its state:

| State | Place |
|---|---|
| Session and layout preferences (`StudioSessionStore`) | `<configDir>/session.json` |
| Recent decks, one list for the app (`RecentDecksStore`) | `<configDir>/recent-decks.json` |
| Place and size of each window (`rememberWindowState`) | `<configDir>/windows/<window>.json` |
| Review settings of each review folder (`ReviewCommentStore`) | `<configDir>/storyboards/<folder>-<hash>/review-config.json` |
| Comments, claims, captures, agent heartbeat | `<dataDir>/reviews/` |
| Unpacked files of each `.ciacola` document (`CiacolaWorkingCopy`) | `<dataDir>/documents/<name>-<path hash>/` |

A folder that a command gets with `--storyboard-dir` has its own session, in
`<configDir>/storyboards/<folder>-<hash>/session.json`. Earlier releases had such a session for each
workspace, and before that they kept these files in `.storyboard/`. Studio copies an old file when the new
file does not exist yet. For the session, it takes the one of the workspace around the launch folder, or else
the one that was saved last. It logs the two paths at INFO, never writes to the old file, and never
deletes it. `StudioStateDirs.desktop.kt` has these rules. `:storyboard-easel` does not know the app
folders: Studio gives it the window folder through `LocalStoryboardDir`.

Insights stores provider/model settings in `<configDir>/insights.json`, disk-backed calibrated verdict cache entries
in `<cacheDir>/insights-verdicts/`, and calibration/abstain logs in `<logDir>/insights.log`
(credentials are resolved via loopback keyless mode, `op://`, key file paths, `!command`, or
environment variables and never written to decks or logs). Overrides, highest
precedence first: per-directory `-Dciacola.config.dir`, `-Dciacola.cache.dir`, `-Dciacola.log.dir`,
`-Dciacola.data.dir`, and `-Dciacola.recovery.dir`; then `-Dciacola.home.dir=<root>`, which places
every directory under `<root>/{config,cache,logs,data}`; then the OS default. Tests and custom
launches should set `-Dciacola.home.dir` so they never touch host user directories. Recovery copies
written by earlier releases to the former lowercase `ciacola/recovery` location (directly under
`%LOCALAPPDATA%` on Windows) stay in use until the new recovery directory exists.

Four canonical document decks ship in `DeckCatalog` (`264` slides, `516` beats, `90` specimen elements):

| Deck ID | Slides | Beats | Specimens | Summary |
|---|---:|---:|---:|---|
| `foundation` | 5 | 14 | 3 | Executable spike: `Beats` (`MagicText v2` word morphs), `SharedMove` (cross-slide `magicMove`), `AmbientLoop` (`foundation.ambientMesh`), `Highlighted Code` (`WarpCodeAdapter`), and `KeynoteEffectsLab` (builds, `lineDraw`, `loupe`) |
| `shaders-quickie-2025` | 48 | 103 | 36 | Full replication of *Shaders Quickie* with live interactive SkSL teaching shaders, step graphs, UV visualizers, and `zoom` fly-past-camera transitions |
| `jewel-talk-2024` | 75 | 139 | 49 | Full replication of *Jewel Talk* with live interactive Jewel Swing vs Compose theme showcases, Swing Bridge demos, and custom component specimens |
| `not-just-plain-text-2024` | 136 | 260 | 2 | Full replication of *Not Just Plain Text* with `MagicText v2` character/word/line morphs, `keyboard` builds, `trace`/`sparkle`/`shimmer` SkSL content effects, and live rich-text/Markdown specimens |

### One-file deck (`.ciacola`)

A `.ciacola` document is one file that holds a whole deck. Use it to move or share a deck. Keep the
separate files (`<deckId>.deck.json` and `<deckId>.assets/`) for Git. The commands `pack` and `unpack`
change one form into the other. Studio opens and edits both forms, and **New Deck** creates a document.

The document is a zip file with another extension:

| Entry | Content |
|---|---|
| `mimetype` | `application/vnd.ciacola.deck+zip`. It is first and not compressed, so other tools can recognise the file |
| `manifest.json` | `container` (the version of this layout), `deck` (the entry with the deck JSON) and `writtenBy` (the app version, when it is known) |
| `deck.json` | The deck JSON, with the same bytes as `<deckId>.deck.json` |
| `assets/…` | The files of `<deckId>.assets/`, without `fonts/` |
| `fonts/…` | The files of `<deckId>.assets/fonts/` |
| `insights-ignores.json` | `<deckId>.insights-ignores.json`, when there is one |
| `brief.md` | `<deckId>.brief.md`, when there is one. In the unpacked files of a document, a brief with an older deck id counts too |

- **Local state stays out.** Review comments, sync files, recovery copies and hidden files are never in
  the document. Only a hidden image or font in the assets folder that the deck uses is stored. Style guides belong to the app and not to a deck, so they are not in it either.
- **Versions.** `container` is not the `format` number of the deck JSON. This app reads version 1. It does
  not open a document with a newer version, and it never writes to one. Raise the version only when an
  older app would read the new layout wrongly. A new entry or a new manifest field needs no new version.
- **Unknown content is kept.** `CiacolaDocumentWriter.update` keeps the entries and the manifest fields that
  it does not know. `unpack` puts them in `<deckId>.extras/`, and `pack` reads them from there.
- **Safety.** The reader refuses names that could leave the folder, links, and two names that could be one
  file on disk. It reads at most 10,000 entries and 4,000,000,000 unpacked bytes. It counts the bytes while
  it reads and compares each checksum.
- **Writing.** The writer makes a temporary file in the same folder and then replaces the document in one
  step. The same content and the same app version give the same bytes. Images, video, sound and `.woff`
  fonts are stored without compression, because they are already compressed.

#### How Studio edits a document

Studio unpacks the document into its own folder and edits the unpacked `.deck.json` with `DeckFileSync`, like
any other deck file. `CiacolaDocumentSync` writes the document back. The folder is
`<dataDir>/documents/<name>-<path hash>/`, always the same one for one document path. It is not in the cache
folder, because it can hold the only copy of an edit.

| In the folder | Content |
|---|---|
| `deck/` | The unpacked files |
| `working-copy.json` | The path of the document, its SHA-256 when Studio last read or wrote it, and whether the unpacked files have changes that the document does not have |
| `lock` | Locked while a Studio has the document open |

- **Write back.** Studio compares the names, sizes and times of the unpacked files every 500 ms. The first
  change sets the flag `notWrittenBack`. Studio writes the document when the files stay the same for 2 seconds
  (under 5 MB), 10 seconds (under 50 MB), 30 seconds (under 500 MB) or 60 seconds. It also writes before a deck
  switch, Close Deck and quit. A failed write holds these, and Studio tries again after 30 seconds or after the
  next change.
- **Check before the replace.** The writer compares the SHA-256 of the document just before it replaces it. When
  the document is not the expected one, nothing is replaced, and the change is a conflict.
- **Crash.** When the flag is set at the next open, the unpacked files are newer. With the same document, Studio
  continues with them and writes them back. With another document, it is a conflict. `writingSha256` in the state
  file shows that Studio itself had just replaced the document, which is not a conflict.
- **Outside change.** Studio compares the size and time of the document, and then the SHA-256. Without local
  edits, it unpacks the new document. With local edits, the user keeps one version. The other one goes to the
  recovery folder of the document as a complete `.ciacola` file.
- **Second Studio.** It cannot get the lock, so it unpacks the document into a temporary folder and shows it
  read-only. Studio deletes that folder when the document closes, or when an export that still reads it ends.
- **The same file again.** On Windows and Linux, each opened file starts a new process. Before it shows anything,
  that process looks for a running Studio that has the file open, asks it to bring its window to the front, and
  ends (`showInRunningApp`). If no Studio answers within two seconds, it opens the file itself, as a second Studio.
- **Paths.** `ActiveDeckSession.source.place` is the path for the user: the document, or the loose deck file. Use
  it for the recent decks, messages and stored state. `source.file` is the file to edit. Only the code that edits
  the deck and the prompts for coding agents may use it. `documentOfWorkingFile` goes from an unpacked file back
  to its document.
- **New Deck.** When an older document with the same path left edits here, New Deck first puts them into the
  recovery folder as a complete `.ciacola` file. Then the new document opens without a conflict.
- **Images and fonts.** In `deck/`, Studio uses the assets folder that is named after the deck file, not after
  the deck id. So a changed id moves nothing. When Studio opens the document, it moves the files from any other
  `*.assets` folder there into this one. A write back looks in all of them.
- **Limits.** Studio does not delete the folder of a document that is gone. When a document is renamed after a
  crash, Studio does not find the edits in the folder of the old name.

The code is in `CiacolaDocument*.desktop.kt` and `CiacolaWorkingCopy.desktop.kt` in `:deck-core`, and in
`CiacolaDocumentSession.desktop.kt` in `:deck`.

#### Files that the system opens

`OpenFileRequests` (`:deck`, `welcome/OpenFileRequests.desktop.kt`) holds the files that the system asks the
app to open. A request waits there until the welcome window or Studio takes it.

- **Sources.** On macOS, `java.awt.Desktop.setOpenFileHandler` gives the files. Java keeps the events that come
  before the first handler, so the event that starts the app is not lost. `main` sets the handler once and never
  removes it. On every system, `main` also takes a file path as the only argument. `DeckCli.isCommand` is checked
  first.
- **Welcome window.** The deck opens directly.
- **Studio.** The deck opens as with **Open…**, so the open deck is saved first.
- **Show.** While the stage is in front of an audience (`isStageShownToAudience`), the request waits. After the
  show, Studio shows a message and does not open the file.
- **Several files.** The first one opens, and Studio shows a message about the others.
- **File types.** `deck/packaging/macos/Info-additions.xml` declares the type `dev.sebastiano.ciacola.document`,
  and `deck/packaging/linux/ciacola-mime.xml` declares `application/vnd.ciacola.deck+zip`. Neither says that the
  file is a zip, because file managers would then offer to unpack it. `.deck.json` is not declared: macOS sees
  only the last extension, so Ciacola would claim every `.json` file. The Windows package has no installer, so
  nothing registers the type there.
- **Second process.** On Windows and Linux, each double click starts a new process. The app command server does
  not pass files to the running app. It only reads, it runs only while Studio shows a deck, and it refuses
  everything during a show.

### Source resolution, file sync, and isolated `RenderSession`s

- **`DeckSource.File` vs `DeckSource.Resource`:** When `-Dciacola.decks.dir` points to a writable
  directory containing `<deckId>.deck.json` (`:deck:run` configures
  `-Dciacola.decks.dir=${project.file("src/desktopMain/resources/decks").absolutePath}` by default),
  `Main.kt` opens the file via `DeckFileSync` (advisory lock, native atomic file exchange
  `renamex_np(RENAME_SWAP)` / `renameat2(RENAME_EXCHANGE)`, `ReplaceFileW` on Windows,
  write-ahead journal, 10-minute dual-clock quarantine retention, external-edit hot reload, conflict banner, and close-hold guard). It tries a
  failed save again by itself, but never creates a deck file that was moved or deleted. Otherwise it
  opens `DeckSource.Resource` from the classpath in read-only mode.
- **Saving on Windows.** Windows cannot swap two files in one step. `WindowsAtomicFileOps` calls
  `ReplaceFileW` with a third name that ends in `.displaced`, and then moves that file to the place of the
  temporary file. A crash between these steps can leave the deck file or the `.ciacola` document missing,
  with the last saved version under the `.displaced` name. The next open puts it back before it
  looks for the file. It does this only while it holds the lock, so it never touches a save that runs in
  another Studio on the same computer. When another program has the file open, each step is tried again for
  about 0.6 s. After that the save fails, and Studio tries it again later. All of this is tested on every
  system with fake Windows calls. `WindowsSaveTest` uses the real calls and runs only on Windows.
- **Canonical formatting gates:** `:deck:formatDecks` formats tracked `*.deck.json` files through
  `CanonicalJson.print` (80-column inline packing, 2-space indent, trailing LF); `:deck:verifyDecksCanonical`
  (wired into `:deck:check`) verifies byte-for-byte canonical formatting and zero validation errors.
- **Six isolated `RenderSession`s:** `Main.kt` mounts independent `RenderSession` instances so clocks,
  retained specimen state, and `sceneZIndex` never cross-contaminate:
  1. **Live Stage** (`RenderSession.forPresent` — driven by `freeClockMs` in Show Mode or
     `timelineController.playheadMs` while Studio is open)
  2. **Presenter Current & Next Previews** (`RenderSession.forStill`)
  3. **Overview Grid (`Esc`)** (`RenderSession.forStill`)
  4. **Issues panel (`F8`)** (dedicated offscreen `RenderSession.forStill` inside `DocumentDeckLintEngine`)
  5. **PDF Export** (fresh `RenderSession.forStill` per export)
  6. **Video Export** (fresh `RenderSession.forVideo(fps = 60)` per export, wired with
     `holdDurationForState` for `autoAdvanceMs` holds)

Run the desktop deck or verification gates on JetBrains Runtime 25 with:

```shell
./gradlew :deck:run
./gradlew :deck:run -Pciacola.deck=shaders-quickie-2025
./gradlew :deck:formatDecks
./gradlew :deck:verifyDecksCanonical
./gradlew :deck:spectreTest --offline -Dapple.awt.UIElement=true
```

### Shortcuts

| Key | Action |
|---|---|
| `→` `↓` `PgDn` `Space` `Enter` | Next Build Step (respecting `"interactive": "keyboard"` specimen capture) |
| `←` `↑` `PgUp` `Backspace` | Previous Build Step (rests on it at once, with no reverse animation) |
| `B` / `W` | Toggle blackout / whiteout curtain in Show Mode (`Esc`, `B`/`W`, click, or advancing clears it) |
| `⌘G` | Jump to slide (`1..N`) |
| `⌘⌥1`..`⌘⌥4` | Switch active catalog deck (`foundation`, `shaders-quickie-2025`, `jewel-talk-2024`, `not-just-plain-text-2024`) |
| `Esc` | Exit interactive specimen capture, cancel active gesture transaction, dismiss popup/curtain, close docked Studio, or toggle Overview |
| `⌥⌘P` | Toggle fullscreen |
| `F2` | Presenter window (`T` start/pause timer, `R` reset, `⌘-` / `⌘=` zoom speaker notes) |
| `F3` / hold `Ctrl` | `F3` toggles Review mode; hold `Ctrl` to inspect in Edit, where `Ctrl+Click` / `Ctrl+Drag` captures a comment |
| `F4` | Review window |
| `F5` / `Shift+F5` | Start presenting, or stop when already presenting (what clickers send) |
| `F9` | Timeline tracks docked in the Story window |
| `F6` | Studio in a detached window |
| `F7` | Focus `Theme` tab in Studio (or toggle Theme sidecar window) |
| `F8` | Show or hide the Issues panel (or its side window) |
| `⌘Z` / `⇧⌘Z` | Unified Undo / Redo on `DeckDocumentStore` across Motion, Element, and Theme (yields to focused text inputs) |
| `⇧⌘C` / `⇧⌘V` | Animation Painter: copy the inspected element's enter/exit/emphasis builds and paste them onto another element (one undoable step) |

## Rendering, MagicText v2, motion planning, and Studio authoring

- **Pure analytical `SegmentPlanner` & `DeckClock` (`:deck-core`):** Every intra-slide beat and
  cross-slide transition is planned purely from `DeckDocument` + `DeckSpecimenRegistry` without
  offscreen frame-stepping (`DocumentTimelinePlannerCache` invalidates only the edited slide and its
  adjacent transitions, planning 300-slide decks in single-digit milliseconds). `rememberDocIntraCarrier`
  and `rememberDocCrossCarrier` drive exact `segmentMs` durations across forward play, backward
  mirroring, mid-flight reversals, and random-access scrubbing.
- **`MagicText v2` (`dev.sebastiano.ciacola.text.v2` behind `DeckTextRenderer`):** Single-`DrawScope`
  text engine with zero per-token composables or layout nodes, backed by pure `MagicTextDiff` in
  `:storyboard-text`. Enforces Two-Condition Admission (load-time OpenType `cmap`/`GSUB`/`fvar`
  inspection + opacity-normalized `<= 2/255` pixel equivalence with 1 px outer-ring ink guard and
  3-round region coarsening), Skia `BlendMode.PLUS` additive cross-fades, `TrueAscent` Direct
  Handover size morphs over a power-of-8 3-level mipmap pyramid, seeded `keyboard` typewriter builds,
  monochrome `NotoEmoji` `SpanStyle` routing, and a single merged semantics node (`text` +
  `getTextLayoutResult`) for selectable PDF export and linting. See
  [MAGIC-TEXT-V2-SEAM.md](MAGIC-TEXT-V2-SEAM.md) for the full design and empirical measurements.
- **3-tier `BuildEffects` & 9 Slide Transitions (`dev.sebastiano.ciacola.effects.v2`):** Supports 52
  Keynote build effects across `Layer` (`appear`, `dissolve`, `fadeMove`, `moveIn`, `wipe`, `iris`,
  `zoom`, `pop`, `blur`, `fromDarkness`, `jiggle`), `Path` (`lineDraw` multi-contour trimming with
  tangent arrowheads), and `Content` (SkSL `trace`, `sparkle`, `shimmer`), 15 Apple `KeynoteCurves`
  presets, and 9 slide transitions (`none`, `dissolve`, `push`, `slide`, `reveal`, `wipe`, `iris`,
  `fadeThroughColor`, and cross-slide `magicMove` rendered in the Root Transition Overlay inside
  `Easel`'s fixed-stage and freeze boundary, including single-instance `movableContentOf` specimen
  continuity).
- **Unified Studio (`Motion | Element | Theme | Lint`):**
  - **Motion (`DocumentTimelineStudioPanel`):** Master time ruler scrubbing, slide minimap, Build Step &
    transition stagger/phase sculpting, intra-text fragment ticks, draggable/resizable track bars,
    `+ Build Step` / `- Build Step`, and loop period sliders — all transactional on `DeckDocumentStore`.
  - **Element (`DocumentElementInspectorUi` + `DocumentStageDirectEditOverlay`):** Stage picking
    (yielding cleanly to interactive specimens while supporting `Alt+Click` container selection),
    placement-only drag preview snapping to `0.5` stage units on release, Build-Step-aware RFC 7386 merge
    patches (base `beat` 0 vs `change` animations on `beat` k > 0; a Build Step is stored as `beat`), inline text editing with UTF-16
    edit-range fragment provenance (`FragmentProvenance`), and declared specimen parameter controls.
  - **Theme (`DocumentThemeInspectorUi`):** Live theme color tokens, typography role editors, motion
    defaults, slide palettes, and cross-deck theme copying.
  - **Lint (`DocumentDeckLintController`):** Time-sliced cancellable single-slide and full-deck
    audits checking schema/asset/font issues, text clipping/overflow, out-of-bounds/safe-area bleed,
    charts, tables, images and shapes that are completely off the slide (`OFF_SLIDE`),
    WCAG contrast, tiny stage text, and overlapping text across dark and light themes. They also play
    each step and each transition without drawing them (`auditDocumentMotion`), and list the elements that
    jump, show or go away all at once, or shake (`MOTION_BREAK`).

## Source orientation and attribution

- Storyboard, `499cda890a7591c8fc56044726531f6f38a82e35` (Apache-2.0; `LICENSE.txt` and `NOTICE`
  preserved at repository root). Upstream `MagicText.kt`, `SharedText.kt`, and `Words.kt` in
  `:storyboard-text`, `StoryboardPdfExporter` and `StoryboardVideoExporter` in `:storyboard-easel`,
  and `:storyboard-warp` remain intact; additive hooks support `sceneZIndex` and per-state video hold
  durations (`holdDurationForState`).
- Brian Norman's Magic Move deck (`dcnyc25`, `f153f7cb0f4142c3d11bf282e1589a94b04eb523`) and
  ChromaDecks (`e1758512bf0591532bbfab74f4f276455120b8e6`) served as orientation references only;
  no source or assets were copied (`AnimatedMeshBackdrop.kt` is an original indexed-vertex-grid
  implementation).
- Bundled open-source fonts under `deck/src/desktopMain/resources/fonts/` (`Inter`, `JetBrains Mono`,
  `Hanken Grotesk`, `Plus Jakarta Sans`, `Roboto`, `Montserrat`, `Fredoka`, `Assistant`,
  `Nanum Pen Script`, `Noto Emoji`) carry their full OFL-1.1 / Apache-2.0 license texts under
  `licenses/fonts/` and attribution in `NOTICE`.

## Verification record

- `check --no-parallel -Pkotlin.daemon.jvmargs=-Xmx4g -x wasmJsBrowserTest`: passes `:ciacolaStaticCheck`,
  `:deck:verifyDecksCanonical` across all 4 canonical `.deck.json` decks, all `:storyboard*` JVM/Wasm
  checks, and all `:deck*` desktop test suites (including `FoundationDocumentMigrationTest`
  and `LegacyAuthoringRemovalTest`).
- `:deck:spectreTest`: passes all real-window Spectre E2E suites on JetBrains Runtime 25 (`QaStudio`,
  `CiacolaStudioSpectreTest`, `EditorOverhaulSpectreTest`, `HumanRealisticInteractionSpectreTest`,
  `InlineEditorSpaceKeySpectreTest`, `ShowModeNavigationFocusSpectreTest`,
  `StageFocusRestoreSpectreTest`, `CloseStudioCleanupSpectreTest`, `QaHarnessSmokeSpectreTest`, and
  `QaDeckFixesSpectreTest`).
- `python3 -m unittest discover -s tools -p 'test_*.py'`: passes all KPF converter unit and fixture
  tests.
