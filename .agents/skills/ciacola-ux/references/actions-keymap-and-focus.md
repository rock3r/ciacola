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
- **Keyboard traversal & accessibility (WCAG 2.2):**
  - Keep `Tab` / `Shift+Tab` exclusively for focus traversal matching visual layout order; never trap focus inside a
    toolbar, list, or popup.
  - Only interactive controls are focusable; every focus stop shows an unclipped `accessibleFocusRing` distinct from
    selected/active state.
  - Provide concise, role-free `contentDescription` on icon controls (never duplicate role words or overwrite semantic
    labels with `"(selected)"` — use compose selection/toggle semantics).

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
