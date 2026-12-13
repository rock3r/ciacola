# Actions, Keymap, Tooltips, Focus, and Responsive Chrome

Studio shortcuts, menus, tooltips, and focus traversal must behave like an IntelliJ Platform desktop app on macOS,
Linux, and Windows alike.

## Two-Lane Keyboard Dispatch & Action Architecture

**Do not invent a bespoke keymap engine.** Vendor the working standalone Jewel actions and keymap implementation from
[`https://specs.sebastiano.dev/actions/`](https://specs.sebastiano.dev/actions/) into `deck-core` until it lands
upstream in Jewel. It separates keyboard input into two lanes:

1. **Commands (default lane):** Declared in a central `StudioShortcut` / `JewelKeymap` registry so menus, buttons,
   tooltips, the searchable in-app shortcut cheat-sheet dialog, generated user-guide tables, and window key handlers
   share one source of truth and support platform keymaps. Guard preview key handlers
   on `event.type == KeyEventType.KeyDown` so actions never fire twice on key release.
2. **Focused claims:** Components with editor-like input (text fields, curve editor, inline stage text) claim specific
   physical strokes only while focused, overriding command lookup without starving global commands elsewhere.

## Platform-Aware Shortcuts & Info-Text Rendering

- **Never hardcode macOS modifiers or glyphs on Linux/Windows:**
  - Build every `KeyShortcut` from the registry via `KeyShortcut(key, ctrl = !isMac, meta = isMac, shift, alt)` — never
    pass `meta = true` unconditionally (binds to Super on Linux).
  - Format visible shortcut strings with one OS-aware formatter (`⌘`/`⌥`/`⇧`/`↩` on macOS; `Ctrl+`/`Alt+`/`Shift+`/
    `Enter` on Linux and Windows) used everywhere: tooltips, `PopupMenu` items (`keybinding = ...`), toasts, inline-edit
    hints, and docs.
  - Include NumPad digits alongside top-row digits for indexed deck switching (`Ctrl+Alt+1..9` / `⌘⌥1..9`).
- **Render shortcut hints as info text (IJPL style):**
  - Inside tooltips (`ShortcutTooltip(description, shortcut)`) and menu items, render the action label in primary text
    and the shortcut in muted info text (`JewelTheme.globalColors.text.info`), separated by spacing — never as primary
    text or free-form `(F7)` baked into menu labels.
  - Every icon-only button, toggle, and truncated label gets a Jewel `Tooltip` whose wording reflects current state
    (`"Play"` / `"Pause"`, `"Show Inspector"` / `"Hide Inspector"`). Disabled controls explain *why* they are disabled.
- **Menu bar parity:** Mirror primary Studio actions in `File` (Open…, Export PDF/Video), `Edit` (Undo/Redo,
  Cut/Copy/Paste/Duplicate/Delete), and `View` (Edit/Review/Present, Timeline, Inspector, Deck Theme, Issues, Overview,
  Reduced Motion, Pause Loops) using real `shortcut =` parameters, and mirror mode chords (`Ctrl/Cmd+Shift+E/R/P`) in
  in-window preview key handling.

## Focus Scoping, Timeline Transport, and `Esc` Discipline

- **Protect text entry:** Attach `Modifier.trackAuthoringTextInputFocus()` to every authoring `TextField` and `TextArea`
  across Studio, Inspector, Design System, Theme, Curve Editor, and Inline Stage Editor. Global single-key and Studio
  shortcuts must check `LocalAuthoringTextInputTracker` and yield when a text input is focused.
- **Scope arrow keys and deletion strictly to the focused surface:**
  - Require `isStageFocusedProvider()` before routing arrow nudging or `Delete`/`Backspace` to the stage element
    controller. Clicking a timeline track bar and pressing `→` must never silently nudge a stage element.
  - Handle timeline transport (`Space`/`K` play-pause, `J`/`L` build step, `↑`/`↓` track selection, `Home`/`End`,
    `+`/`-`/`0` zoom/fit, `Delete`) in `DocumentTimelineController.handleShortcut` identically whether the timeline is
    docked, detached (`F6`), or inside a loop sub-comp. In Edit mode, do not let stage navigation swallow `Space` when
    the timeline is active.
- **Clean `Esc` hierarchy (never overload `Esc`):**
  1. Cancel active drag / scrub gesture.
  2. Cancel active inline or inspector text edit (revert text, keep element selected).
  3. Close open popup, context menu, or modal sheet.
  4. Clear element selection on stage.
  - **Stop there in Edit mode.** Pressing `Esc` with nothing selected must **not** eject the user into the Overview;
    give Overview its own App Bar `IconActionButton` and dedicated chord (e.g., `Ctrl/Cmd+Shift+O`).
  - **In Present mode:** `Esc` returns to Edit mode (matching its tooltip), not Overview with mode stuck on Present.
- **Accessibility & WCAG 2.2 (product usage & custom surfaces):**
  - **Do not fork stock Jewel components for WCAG contrast.** Stock Jewel controls own their Int UI theme tokens,
    hover/pressed/disabled states, roles, and focus outlines. WCAG 2.2 applies to how Studio *uses* controls and builds
    its own custom surfaces — never to wrapping or recoloring Jewel built-ins (such as `DefaultButton`). Prefer stock
    Jewel components (and Jewel `TextField` with custom decorators over custom `BasicTextField`s) so focus and semantics
    come natively.
  - **Keyboard-only operation & focus order:** Every interactive control must be reachable and activatable by keyboard.
    Keep `Tab` / `Shift+Tab` exclusively for focus traversal matching visual layout order with no focus traps; dialogs
    and popups must support `Tab` / `Shift+Tab`, `Enter`, and `Esc` (returning focus cleanly on dismiss); lists, trees,
    tables, and composite controls (segmented controls, origin grid, toolbars) must use a single Tab stop with arrow-key
    navigation / roving.
  - **Tab stops — one per composite widget, arrows inside:** A list, tree, band, grid, toolbar of items or
    segmented control is **one** Tab stop, however many items it holds. Tab and Shift+Tab move between widgets;
    the arrow keys move between items inside one widget. The number of Tab presses from the stage to the
    inspector must never grow with the deck (#510).
    - Build it with `Modifier.rovingFocusGroup` on the container and `Modifier.rovingFocusItem` on each item
      (`deck-core/.../ui/RovingFocus.desktop.kt`). Layers, the origin grid, the timeline header band and the
      track list are the reference uses. The item modifier sets `canFocus = false` and draws the ring, so put
      it before the item's `clickable` in the chain. A nested focusable (an icon button inside a row) needs
      its own `focusProperties { canFocus = false }` and another keyboard path (a menu entry or an inspector
      button).
    - `Enter` and `Space` call the same function as a click (`onActivate`). Factor the click body into one
      function and call it from both, so the two never drift.
    - When the widget's keys already mean something else (the track list: `Space` plays, `Up` / `Down`
      select a track), pass `leavesKey` so those keys reach their keymap bindings, and keep
      `RovingFocusState.current` in step with the selection.
    - The highlighted item keeps a visible ring (`rememberAccessibleFocusRingColor()`), and the group's state
      description names it with its position ("Build 1 of Intro, 2 of 9"). Scroll the highlighted item into
      view while the arrows move it. Pass `itemKeys` when items can change while the group is focused (rows
      that follow the playhead, steps added or deleted): the highlight stays on the same item, or is clamped.
      Never index the item list directly in `onActivate` or `itemLabel`; use `getOrNull`.
    - Test it: a Compose UI test that counts Tab presses from the stage to the inspector for a short and a
      long deck (the count must be equal), and a test that the arrows move inside and `Enter` activates.
  - **Focus visibility & target sizes:** Only interactive controls are focusable. Leave `>= 2.dp` outer inset around
    stock Jewel controls (such as `SegmentedControl`) so parent bounds never clip Jewel's native focus halos. Apply
    `Modifier.accessibleFocusRing` strictly to custom domain canvases/controls that lack a built-in Jewel focus outline,
    keeping focus visually distinct from active/selected states. Keep custom interactive click targets `>= 24.dp × 24.dp`
    (WCAG 2.2 Target Size Minimum — no `6.dp` reset dots or `16.px` bare glyphs).
  - **Accessible names, roles, and states (`contentDescription` & semantics):**
    - Never pass `contentDescription = ""`. Use `contentDescription = null` only when an icon/image is purely decorative
      or duplicates adjacent visible text; otherwise pass a concise action/target description reflecting current state
      (e.g., `"Expand details"` / `"Collapse details"`).
    - Do not bake role words (`"button"`, `"icon"`) or state text (`"(selected)"`) into labels — rely on Compose roles
      and selection/toggle/group semantics (`Role.Button`, `Role.RadioButton`, `selectableGroup()`, `stateDescription`).
    - Pair every icon-only control with **both** a meaningful `contentDescription` (assistive tech) and a Jewel `Tooltip`
      (sighted hover affordance).
  - **Color is not the only signal; contrast on app-chosen pairings:** Pair status, selection, and validation colors with
    an icon, label, border/outline, or shape — never color alone. Verify readable contrast (`>= 4.5:1` for text,
    `>= 3:1` for graphical indicators/focus outlines) on **app-chosen** color pairings (custom domain canvases, stage
    authoring overlays over arbitrary slide backgrounds, custom status palettes, and `.deck.json` themes) in both
    `StageDark` and `KeynoteLight`, and keep UI usable across DPI/font scaling and `reducedMotion`.

## Responsive App Bar & Chrome

- **One noun and control per feature:** Unify overlapping deck-inspection surfaces (Check / Hector / Issues) into a
  single App Bar control and noun (`Issues`) rather than splitting two or three buttons with slightly different actions.
- **Measure before overflowing:** Do not rely solely on fixed width breakpoints (`840dp` / `1320dp`) to hide App Bar
  controls. Measure available width (via a custom `Layout` or `SubcomposeLayout`) and move lower-priority actions into
  the `⋯` overflow menu before anything clips.
- **Keep critical controls reachable at every width:** Always keep `⋯` pinned, keep a dedicated Inspector
  `ToggleableIconActionButton` reachable whenever the inspector auto-hides (`< 900dp`), and keep >= `12.dp` breathing
  room between the breadcrumb (`ActionButton` opening Quick Jump, dropping build segment first when tight) and the mode
  `SegmentedControl`.
