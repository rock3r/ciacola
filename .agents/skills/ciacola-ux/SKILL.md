---
name: ciacola-ux
description: Design, implement, refactor, or review Ciacola Studio desktop UI in Compose and standalone JetBrains Jewel (inspector, timeline, app bar, stage overlays, popups, shortcuts, and theming). Use when changing Studio chrome, fixing interaction or scrubbing bugs, replacing hand-rolled controls with Jewel, or reviewing Studio UX PRs — not when authoring `.deck.json` slide content.
license: Apache-2.0
---

# Ciacola Studio UX

Build and review Ciacola Studio desktop UI as one coherent standalone JetBrains Jewel application (`jewel 0.42.0`,
`swingCompatMode = false`, JetBrains Runtime 25). Every rule below prevents regressions seen in Studio's inspector,
timeline, app bar, popups, and keyboard flows.

## Architecture & Module Boundaries

- **Compositions render; controllers and stores decide.** Keep composables focused on rendering immutable state and
  emitting events; ephemeral visual state (hover, focus, drag delta, expansion) may stay local. Structural deck edits
  belong in `DeckStructureEdits` (`deck-core`) routed through undoable controller mutations.
- **Share cross-module chrome in `deck-core`.** Both `deck-inspector` and `deck-timeline` (plus `deck`, `deck-review`,
  and `deck-presenter`) depend on `api(project(":deck-core"))`. Shared Studio controls, tokens, and popup wrappers live
  in `deck-core/.../ciacola/ui/` — never copy-paste a control between `deck-inspector` and `deck-timeline`.
- **Native desktop popups are enabled.** Set `JewelFlags.useCustomPopupRenderer = true` **once** at application startup
  in `main()` and open Studio windows via `CiacolaJewelWindow`, rendering `PopupMenu`, `Dropdown`, and `Tooltip` in
  native `JDialog` surfaces so popups do not clip to the parent canvas.

## Non-Negotiable Studio Invariants

1. **Use Jewel and `deck-core` built-ins first — never fork core Jewel controls for contrast.** Use `GroupHeader`,
   `TabStrip`, `SegmentedControl`, `ListComboBox`, `DefaultButton`, `OutlinedButton`, `DefaultSplitButton` /
   `OutlinedSplitButton`, `SearchTextField`, `InlineInformationBanner`, `IconActionButton`,
   `SelectableIconActionButton`, `ToggleableIconActionButton`, `Tooltip`, `Divider`, and `AllIconsKeys` / `IconKey`
   instead of hand-rolling pills, `"..."` text buttons, chevrons, dropdowns, custom `BasicTextField`s (use Jewel
   `TextField` with custom decorators), or Material widgets. Avoid web-style rounded pills altogether (use plain icon +
   text, or Jewel badge components sparingly when strictly warranted).
   - **WCAG 2.2 scope — app usage, never forking core Jewel controls:** Follow WCAG 2.2 and IntelliJ Platform
     accessibility expectations across keyboard-only operation, predictable focus order without traps, accessible names /
     roles / states (`contentDescription = null` for decorative or duplicate icons, never `""`), color-never-alone,
     `>= 24.dp` targets on custom clickables, and contrast (`>= 4.5:1` text / `>= 3:1` graphical) on **app-chosen**
     color pairings (custom canvases, stage overlays, deck themes). Do **not** wrap, fork, or recolor stock Jewel
     controls (such as `DefaultButton`) to override their contrast ratios — WCAG applies to how the app uses controls,
     not to overriding Jewel's built-in component themes.
   - **Never use stock `ContextMenuArea` in Studio.** Stock `ContextMenuArea` opens on secondary-button *press*, which
     causes native `JDialog` popups to dismiss on the *release* of the same right-click. Always use
     `CiacolaContextMenuArea`.
   - **Earned custom-component exception:** High-density surfaces like Layers may keep a custom lazy list instead of
     Jewel `LazyTree` when full-row selection or vertical density conflicts with the design, provided arrow-key
     navigation, stage-selection parity, speed search, and `CiacolaContextMenuArea` work cleanly.
2. **Theme everything; never hardcode literals or cache by `JewelTheme.name`.** Resolve colors, borders, outlines, and
   typography through `JewelTheme` (`globalColors`, `colorPalette`, `typography`) with matching semantic roles (never
   paint a background with `borders.*`). Key theme-derived `remember` caches by concrete values or
   `JewelTheme.instanceUuid` — never by `JewelTheme.name`. Support both `StageDark` and `KeynoteLight`.
3. **One inspector language across Design and Animate.** Both tabs share the same `GroupHeader` collapsible section,
   fixed-label-column row grid (so every text/numeric field aligns vertically regardless of label length), sticky
   header, `ListComboBox` pickers, and one scrubbable numeric `TextField`
   (`JewelTheme.defaultTextStyle.copy(fontFeatureSettings = "tnum")`, select-all on focus, Esc reverts and blurs,
   horizontal drag-to-scrub on the label only (a drag inside the field selects text) with Shift ×10 / Alt ×0.1, `↑`/`↓` stepping, inline
   `Outline.Error` + `JewelTheme.globalColors.text.error` instead of silent clamping, one undo per drag). Keep text
   editing live (no `Apply` button) and omit raw internal IDs or Kotlin snippet copy buttons from authoring panes.
4. **Actionable empty states and truthful selection.** Never leave a dead-end sentence ("no builds yet") without the
   primary creation control right next to it. Keep selection synchronized across Stage, Layers, Design, and Animate:
   switching nodes clears both stale `Track` and stale `Loop` selections, and a node's Animate tab never presents a
   slide Magic Move transition track as that element's own build.
5. **One vocabulary across Studio.** Use **"Build Step"** for click steps on a slide and **"Animation"** for per-element
   effects across tooltips, menus, semantics, and docs. Never use "build" and "beat" interchangeably in user-facing UI.
6. **OS-aware shortcuts, info-text hints, and focus-scoped dispatch.** Build accelerators and labels from one registry
   (`ctrl = !isMac, meta = isMac`; never hardcode `⌘ ⌥ ⇧ ↩` or `meta = true` on Linux/Windows) and vendor the two-lane
   standalone Jewel dispatch from `https://specs.sebastiano.dev/actions/` into `deck-core` until merged upstream. Render
   shortcut hints inside tooltips and menus in muted info text (`JewelTheme.globalColors.text.info`), never primary
   text. Wrap every icon-only control in a Jewel `Tooltip` carrying action name + shortcut. Every composite
   widget (list, tree, band, grid, segmented control) is **one Tab stop with arrow keys inside**
   (`rovingFocusGroup` / `rovingFocusItem`; see the focus reference), so Tab presses never grow with the deck. Attach
   `Modifier.trackAuthoringTextInputFocus()` to every authoring `TextField`/`TextArea`, gate stage nudging/deletion on
   stage focus, and follow the one Esc, Tab and focus rule below (Overview uses its own button and chord).
7. **Preserve timeline scrub, scroll, and zoom invariants.** Never bypass `StudioTimelineAnimaticSync`'s conflated scrub
   worker, `Animatic.presentedLocation()`, `restedAtBoundaryBySeek`, `suppressAutoFrameFromScrub`, or
   `Modifier.timelineScrollAndZoom` (`PointerEventPass.Initial` + axis locking).
8. **Measure toolbar overflow instead of clipping.** App Bar and toolbars must collapse lower-priority controls into `⋯`
   before clipping essential actions (`⋯`, Inspector toggle, Presenter) across narrow widths (820–1000dp).

## Panel Toggles and Mode Switches (decided in #514)

- **Panel toggles stay instant.** Opening or closing the inspector, the timeline tracks or the Issues tab
  changes the layout in one frame, with no animation. The stage moves or resizes at once. This is
  normal for a desktop tool: do not add a slide or fade to these panels.
- **The mode switch stays a cut.** Edit, Review and Present change in one frame. Do not add a transition between modes.
- **Because there is no animation, the first frame must be cheap.** Keep the frame that opens a panel or switches a
  mode short. `PanelAndModeFirstFrameSpectreTest` (`:deck:spectreTest`) measures it. Rules that keep it short:
  - Never move the stage to a different place in the composition when a panel opens. Keep one stage box for every
    dock layout, and move the stage with `movableContentOf` when its parent must change (docked and undocked).
  - Do not build costly derived data in composition each time a panel opens. Cache values that never change (such
    as the lexed code preview) and warm them off the UI thread after startup.
  - Read text styles through `JewelTheme.typography`: `CiacolaJewelTheme` caches them per theme. Do not call
    Jewel's `createDefaultTextStyle` in a composable, because it reads the font file each time.
- **A change the user did not make in place gets a change cue.** `StudioChangeCue` (`deck-core`,
  `ui/StudioChangeCue.desktop.kt`) is a soft fill in the Jewel focus colour that fades in, holds and fades out. It
  only draws: no layout change, nothing moves under the pointer. Studio uses it in two places:
  - A timeline click that swaps the inspector from Design to Animate cues the Animate tab. A click with Animate
    already open, a tab chosen directly, and a click outside Edit show no cue.
  - Add Build Step, Undo and Redo cue the build steps they re-plan in the timeline header band
    (`DocumentTimelineController.cueReplanSince`). A slide that only moved in time is not cued. Edits made in the
    timeline itself show no cue.
  Do not use the cue for changes the user makes in place, and do not animate the panels instead.

## Mode-Owned Windows and Overlays

Every Studio window or overlay that is not the stage declares the modes it belongs to in `StudioSurface`
(`deck`, `studio/StudioModeSurfaces.desktop.kt`). `StudioModeSurfaces` runs on every mode change, from the
workspace's `mode` setter, so every path into a mode goes through it. It closes each open surface that does
not belong to the new mode. A surface with `restoresOnReturn` that was open in its own mode opens again when
Studio comes back to that mode (the Review panel in Review, the Issues dock in Edit and Review).

- Present opens only the surfaces that belong to it (`StudioModeSurfaces.mayOpen`). Only the Deck Theme
  and Issues side windows do. They are the Present form of the Deck Theme dialog and the Issues dock. A
  toggle for any other surface is refused in Present, and its menu item is disabled. Tools that need Edit
  (`F6`, Insights settings, Show Issues) switch Studio to Edit first.
- Every time Studio sets the mode to Present, Clean Show Mode closes every surface, the side windows too
  (`StudioModeSurfaces.cleanShow`). This also runs when Studio is already in Present, for example from the
  Presenter view's Close Tools button.
- Add a new window, dock or floating overlay to `StudioSurface`, and bind its open state in
  `bindModeSurfaces`. Do not close it by hand in `switchMode` or in Clean Show Mode. Route its toggle
  through `mayOpen` if it can be reached while Studio is in Present.
- In Edit and Review, a surface the user opens on purpose stays open until the next mode change.
- The Presenter window is in `StudioSurface` too. It belongs to every mode, and Clean Show Mode keeps it.
- **A surface that needs a deck follows the deck.** Each `StudioSurface` names the command that opens it
  (`command`). While the deck has nothing to show, a surface whose command `StudioNoUsableDeck.allows`
  refuses closes, and `mayOpen` refuses it (`StudioModeSurfaces.closeWhatNeedsADeck`, run by
  `followDeckUsability` from the Studio root). It does not open again by itself on a usable deck. An empty
  deck keeps Deck Theme and its font sheets. A new surface names its command.
- **Side-window menu items use the same rule.** A side window's `Menu()` items sit in Studio's menu bar.
  Each item reads `LocalStudioCommandAvailability` (`deck-core`) with its command, and `StudioMenus`
  provides it from `StudioNoUsableDeck.allows`. A side window never learns about decks.
- The presentation warm-up notice has a close button and closes on Esc while it has focus (Esc step 2).
  Closing it stops the warm-up until the preference is turned off and on, or Studio restarts. A paused
  notice leaves out its empty preview. On a stage smaller than 560 × 400 dp the notice is narrower, with a
  small preview beside its title, so it stays on the stage and off the timeline and the Issues dock.

## Jewel-First Build Check

`./gradlew :deck-core:jewelFirstCheck` (part of `check`) fails when Studio UI code uses a raw Compose API that has a
Jewel equivalent. It needs no display and runs in seconds.

- **Banned:** raw `Popup`, `BasicTextField`, `BasicText`, foundation scrollbars and `rememberScrollbarAdapter`,
  `TooltipArea`, stock `ContextMenuArea`, raw `Window` / `singleWindowApplication`, and every `androidx.compose.material*`
  package. The failure message names the Jewel replacement for each. `PopupProperties` and `PopupPositionProvider`
  stay allowed because Jewel popups take them as parameters.
- **Hex colour literals:** `Color(0x…)` fails too. Read the colour from `JewelTheme`, or add a named role to
  `deck-core/.../ui/StudioColors.desktop.kt` (hover fill, track and inset fills, divider colour, secondary, error
  and link text, status inks). The timeline's data palette (track kinds, phases, playhead, transitions) lives in
  `deck-timeline/.../TimelinePalette.desktop.kt`. These two files and `CiacolaJewelTheme.desktop.kt` may write hex
  literals. A colour drawn over slide content (a stage overlay) takes a `// jewel-exception:` marker.
- **Scope:** main sources of `deck`, `deck-core` (`ui/` only), `deck-inspector`, `deck-timeline`, `deck-review` and
  `deck-presenter`. Slide content is out of scope: `deck/.../replications/**` and `deck/.../decks/*Specimens.desktop.kt`,
  plus `deck-effects`, the `storyboard-*` modules, `examples/` and all tests. The list lives in
  `deck-core/src/desktopTest/kotlin/dev/sebastiano/ciacola/jewelfirst/JewelFirstRules.kt`.
- **Exceptions:** when the raw API is really needed, put `// jewel-exception: <reason>` on the same line or the line
  above. The reason needs at least 20 characters. A marker that covers nothing also fails.
- **Baseline:** `config/jewel-first-baseline.txt` lists old violations as `path:API`. It may only shrink: an entry with
  no matching violation fails the check, so delete the line when you migrate the file. Never add entries for new code.
- **Disabled filter clip:** a disabled Jewel icon button, `ActionButton`, split button or `Dropdown` greys itself
  with an SkSL filter that Skia runs over the whole clip. Without a clip around the control that is the whole window,
  every frame, which is very slow with software rendering. Every Studio call of these controls must put
  `.clipDisabledFilter()` (deck-core `ui/`) in its `modifier` argument; `DisabledFilterClipCheckTest` enforces it.

## Esc, Tab and Focus Rule (decided in #513)

Studio has one rule for these keys. `StudioEscapeChain` (`deck`) holds it in code: add a step there, not a new
per-surface Esc handler.

**Esc** takes the first step that has something to do, and only that step. A held Esc takes one step per press:
bind Esc with `ShortcutRepeatPolicy.OnceUntilRelease`, or, in a hand-written Esc handler, use `EscapeHoldLatch`. A
handler that closes the window or popup that has the keys closes it on the key-up, so no repeat reaches the window
below.

1. A focused text field or editor keeps Esc. It reverts, cancels or leaves the field (Speaker Notes saves and
   gives the keyboard to the stage).
2. Esc closes the newest temporary surface, one per press, in the order they opened: a popup, a dialog (Deck
   Theme and Insights Settings are dialogs), or the Issues dock. A dialog closes on its own Esc; when a field inside
   it reverts and gives up focus, focus returns to the dialog, so the next Esc closes it. The Issues dock closes
   while it has focus (its header, tab strip and Collapse button included); without focus it stays open.
   The presentation warm-up notice follows the same rule. In a dialog or picker with a filter, the first Esc clears the filter. The
   surface below, if one is still open, gets the keyboard back; otherwise the stage does.
3. Esc cancels a gesture: a drag on the stage, in the timeline or in the inspector. The mouse button is still
   down, so the rest of that drag must change nothing and its release must commit nothing. A pointer loop
   checks that its gesture is still open. A slider, curve handle, phase bar or picker that writes through an
   edit gesture takes an `EditDrag` from `EditDrags.begin()` (deck-core `ui/`), skips every write once it is
   `cancelled`, and calls `EditDrags.end()` on release. The controllers cancel it when they roll back a gesture.
4. Esc clears the whole selection in one press: every selected element and timeline row.
5. Esc leaves Present or Review for Edit, or closes the Overview. In Edit, Esc stops after step 4.

**Tab** moves focus everywhere, including out of multi-line fields (Speaker Notes, the Ask Agent composer). Shift+Tab
moves back. `StudioActions.InsertTabCharacter` (`⌥Tab`, `Ctrl+Tab` on Linux and Windows) types a tab character.
Use `Modifier.multiLineTextFieldTabKeys` on every multi-line `TextArea`. In a popup, Tab and Shift+Tab cycle through
the popup's controls and never reach the window under it, as in an IntelliJ popup. A native popup gets
`LocalFocusManager` from the window under it, so a multi-line field there must pass `next` (the control or focus
group that Tab goes to).

**Focus** follows the panels. A panel opened with its key takes focus, past its divider. The Deck Theme dialog takes
focus however it opens, and its Undo and Redo follow only the text fields inside the dialog. A toggle that closes a panel gives the keyboard to the stage. Esc gives it to the surface
below, if one is still open, or else to the stage.

**Single keys.** `Space` and `K` play and pause in Edit mode whether the timeline tracks are open or collapsed. A
focused text field takes them as typing. `⌘Return` (`Ctrl+Enter`) is Start Presenting everywhere, unless the focused
editor has its own save action: the inline text editor, the review composer and the Presenter notes editor.

Shortcut hints for all of these come from the `StudioKeymap` registry. Never hardcode them.

## Motion (decided in #507)

Studio chrome uses only the values in `StudioMotion` (`deck-core`, `ui/StudioMotion.desktop.kt`). Slide content
keeps its own motion in the deck theme.

| Value | Spec | Use |
|---|---|---|
| `Instant` | `snap()` | Selection, tabs, panels, menus, tooltips, popups and the theme switch |
| `Quick` | `tween(125, LinearEasing)` | Opacity only: the Present reveal bar, a soft hover |
| `Layout` | `tween(200, FastOutSlowInEasing)` | Timeline and list scrolls that Studio starts, not the user |
| `Affordance` | `spring(0.56f, 420f)` | A small control that grows under the pointer. Never a panel |
| `HoverIntentMs` | 150 ms | How long the pointer rests before a hover starts a stage preview |
| `ChangeCueHoldMs` | 600 ms | How long a change cue stays at full strength between its `Quick` fades |

**Read the values from `LocalStudioMotion.current`, never from `StudioMotion` directly.** Each window root
(`CiacolaJewelWindow`, `CiacolaDialogWindow`) calls `ProvideStudioMotion`. With Reduce motion on, it provides
`StudioMotion.Reduced`, where every spec is `snap()`, so a call site never checks Reduce motion itself. A change
cue then shows still for `ChangeCueHoldMs`, with no fade. Motion that is
not a spec reads `isReduced`: the reload border sweep shows a still border instead. `HoverIntentMs` is a delay, not
a motion, so it stays the same. For a program-started scroll of a lazy list, use `LazyListState.studioScrollToItem`.
For a program-started timeline zoom, Fit or horizontal scroll, wrap the viewport call in
`TimelineViewportState.animated(surface) { ... }` (#506). A direct change (wheel, pinch, drag, scrub, playback follow)
stays instant and stops a running move. Tests read the end with `targetDpPerMs` / `targetScrollDp`, and Spectre's
`settle()` waits for the move to finish.

Reduce motion is the macOS setting, or the app's own Reduce Motion choice (`LocalStudioReducedMotion`, provided at
the application root). The JVM gets no notification when the macOS setting changes, so each window reads it again
when it gains focus.

Panels, tabs, menus, tooltips and the theme switch stay instant, as in IntelliJ. Do not add a new spec: add a value
here first.

**Effect previews are content, not chrome.** The user asked to see the effect, so a stage preview from the effect or
transition picker plays in full even with Reduce motion on (`StagePreviewOverlay` passes `reducedMotion = false`).
This is open for Seb to revisit.

## Verification Loop

Before finishing any Studio UI change, run targeted checks, inspect visuals, fix regressions, and re-run:

1. **Module unit and Compose UI tests:**
   ```bash
   ./gradlew :deck-core:desktopTest :deck-inspector:desktopTest :deck-timeline:desktopTest :deck:desktopTest
   ```
   - Touched timeline scrubbing, scroll, zoom, or `Animatic` sync → also run `TimelineScrollZoomAndScrubTest`,
     `TimelineAnimaticSyncPipelineTest`, `AnimaticScrubThenAdvanceTest`, and `NjptTimelineScrubbingSpectreTest`.
   - Touched popups or context menus → run `CiacolaContextMenuAreaTest` and `JewelNativePopupsTest`.
2. **Visual & interaction pass:** Exercise the changed flow in both `StageDark` and `KeynoteLight`, verify narrow
   window widths (`820dp`, `880dp`, `1280dp`), and walk focus with `Tab`/`Shift+Tab`, arrows, `Enter`, and `Esc`.
3. **Full non-browser gate before handoff:**
   ```bash
   ./gradlew check --no-parallel -Pkotlin.daemon.jvmargs=-Xmx4g -x wasmJsBrowserTest
   ```

## References

Load only the reference needed for the task at hand:

- Choosing Jewel 0.42.0 components, native popups, icons, labels, or theme tokens →
  [references/jewel-controls-and-theming.md](references/jewel-controls-and-theming.md)
- Building or unifying Design / Animate inspector sections, numeric scrubbing fields, live text editing, or stage
  authoring → [references/inspector-and-controls.md](references/inspector-and-controls.md)
- Touching timeline scrubbing, horizontal scroll, Alt-scroll zoom, `Animatic` sync, loop rows, or timeline toolbar →
  [references/timeline-and-scrubbing.md](references/timeline-and-scrubbing.md)
- Adding or refactoring keyboard shortcuts, actions, tooltips, menu bars, focus traversal, `Esc` handling, or App Bar
  overflow → [references/actions-keymap-and-focus.md](references/actions-keymap-and-focus.md)
