# Inspector, Numeric Controls, and Stage Authoring

Design (`deck-inspector`) and Animate (`deck-timeline`) are two tabs of one inspector (`StudioInspectorPane`). They must
share one visual grammar, one numeric-input contract, and one synchronized selection model.

## Shared Inspector Chrome

Place shared inspector primitives in `deck-core/.../ciacola/ui/` so `deck-inspector` and `deck-timeline` consume the
exact same implementation:

- **Sticky entity header:** Both Design and Animate open with a sticky title/subtitle header over a `1.dp` `Divider`
  (never let Animate's header scroll away while Design's stays pinned).
- **Section header (`InspectorSection`):** Built on Jewel `GroupHeader` with a leading chevron `IconActionButton`
  (`AllIconsKeys.General.ChevronDown` / `ChevronRight`) and an optional trailing action slot (for example `Add` or
  overflow `MoreVertical` icon button, never a `"…"` text button).
- **Row grid (`InspectorRow`):** One fixed label column width (e.g., `72.dp` in standard inspector width) and a
  `weight(1f)` control slot so every text and numeric field lines up in one crisp vertical grid regardless of whether a
  row's label is short or long — never stagger fields horizontally by label width.
- **No developer/debug chrome in authoring panes:** Do not display raw internal node/slide IDs (e.g., `RawIdCopyRow`),
  internal track keys, or Kotlin-code copy buttons in the user-facing Design or Animate inspector. Tooltips describe
  elements in plain language — never print raw IDs.

## Unified Numeric Input Contract

Replace ad-hoc numeric fields (`NumericPropertyField`, `ScrubbableMsField`, `BezierCoordInput`, and Spring `±` buttons)
with one shared Jewel-backed `InspectorNumberField` in `deck-core`:

- **Visual consistency & sizing:** Standard Jewel `TextField` fill/outline matching the current theme,
  `textStyle = JewelTheme.defaultTextStyle.copy(fontFeatureSettings = "tnum")` (never bare `TextStyle(...)`, which
  drops theme font and color), inline unit suffix (`ms`, `px`, `%`, `°`), flexible width (`weight(1f)` with sensible
  minimum — never a fixed `64.dp` box that clips 5-digit values like `20000 ms`). For 2×2 coordinate grids (Bezier
  `x1/y1/x2/y2`), use a fixed label column width (e.g., `18.dp`) so every input box aligns vertically. For Spring
  parameters, pair a Jewel `Slider` with the shared field rather than `±` buttons.
- **Focus and keyboard editing:**
  - Gaining focus selects the entire numeric value (`TextFieldState.edit { selectAll() }`) so typing replaces the value
    instead of concatenating digits into an accidental clamp.
  - `Enter` commits; `Esc` reverts to the pre-edit value, clears focus, and does **not** deselect the stage element.
  - `↑` / `↓` step the value (`Shift` ×10, `Alt` ×0.1).
  - Register `Modifier.trackAuthoringTextInputFocus()` so global shortcuts yield while editing.
- **Horizontal drag-to-scrub:** Only the label scrubs (`E_RESIZE` cursor; commit/blur on drag start). A drag inside
  the field body always selects text and never changes the value. Rows that draw their own label link it to the field
  with `rememberNumberScrubLink()` + `Modifier.numberScrubLabel(link)`. Read the latest value via `rememberUpdatedState` instead of re-keying `pointerInput` on every value tick. Support
  `Shift` ×10 and `Alt` ×0.1 everywhere (Design, Animate timing, Loop Period/Pause, Stagger, Bezier, Spring). Wrap each
  drag in a single undoable gesture transaction.
- **Validation, not silent clamping:** Support both `Int` and signed/decimal `Float`/`Double` inputs (e.g., rotation
  `-45°`, Bezier `0.42`). On invalid or out-of-range input, keep focus and show Jewel `Outline.Error` plus an inline
  error message directly below the field colored with `JewelTheme.globalColors.text.error` (never grey `InfoText` alone
  and never a noisy hover `Tooltip` on valid fields) instead of silently clamping and mutating the document.

## Live Text Editing & Stage Authoring

- **Inspector text area:** Edit text live inside a gesture transaction (begin on first keystroke, commit on blur or
  `Ctrl/Cmd+Enter`, revert on `Esc` while keeping the element selected). Remove redundant `Apply` buttons; place "Edit
  on stage" as a trailing `IconActionButton` on the Text `GroupHeader`.
- **Stage direct text editing & bounds truthfulness:** Prefer editing in place at the node's stage bounds in the slide's
  scaled `TextStyle` rather than a detached form popover with separate Commit/Cancel chrome. Auto-grow auto-sized text
  frames or display an explicit overflow indicator so wrapped lines never silently draw outside the selection box.
- **Accurate stage overlays:** Lint/issue highlight rectangles on the stage must match the flagged element's true stage
  bounds (never a shifted or squashed strip across text) with tags anchored outside the box.
- **Hex color fields:** Commit on both `Enter` and blur, accept `#RRGGBB` and 8-digit ARGB (`#AARRGGBB`, automatically
  setting the alpha channel when provided), normalise casing and `#`, and flag invalid input with `Outline.Error`.
- **Complete stage manipulation:** Support `Delete`/`Backspace`, `Ctrl/Cmd+D` (duplicate), `Ctrl/Cmd+C`/`X`/`V`, and
  arrange operations (`DeckStructureEdits`) on stage focus, mirrored in `CiacolaContextMenuArea` on both stage elements
  and Layers rows, plus an Insert menu for adding elements/slides.

## Animate Flow & Selection Truthfulness

- **Always-present Animations list:** Head the Animate tab with `GroupHeader("Animations")` + trailing
  `IconActionButton(AllIconsKeys.General.Add)` opening a `PopupMenu` grouped by `Enter`, `Emphasis`, `Exit`, and
  `Change` (built from `EffectDeclarations`). List all animations on the selected element (`SingleSelectionLazyColumn` +
  `SimpleListItem`) so multi-build elements (for example Enter@0 + Exit@1) are all discoverable, reorderable,
  duplicable, and removable via `DeckStructureEdits`.
- **Actionable empty state:** When a selected element has zero animations, keep the same `Animations` header, one short
  `InfoText` line, and a Jewel `DefaultButton` (`"Add Animation…"`). Never instruct the user to hunt for a timeline button.
- **Editable animation properties:** Expose Effect (grouped `ListComboBox`), Direction (`SegmentedControl` when
  declared), generated `ParamSpec` rows, Deliver by, Build Step, and Start trigger (`On click` / `With previous` /
  `After previous`) above Timing and Curve — never render the effect as a read-only caption.
- **Separate element animations from slide transitions:** `trackIdsForNode` and `selectTracksForNode` must resolve only
  the element's own build/specimen tracks for the Animate editor. Show Magic Move transition participation as a separate
  read-only link row (`"Also moves in Slide N → M · Magic Move"`) that navigates to the transition when clicked.
- **Clear choreography phases:** In beat/Magic Move phase editors (`Exit`, `Move`, `Enter`), include a brief `InfoText`
  subtitle explaining what phases govern, hide or dim phases with zero participating elements, provide an explicit
  enable/disable toggle per phase, and align all delay/duration fields in one vertical grid.
- **Clear stale `Loop` selections on node change:** When `DocumentTimelineController.selectTracksForNode` switches to a
  node with no primary track, clear **both** `Track` and `Loop` selections so the Animate pane and dashed loop overlay
  never stay bound to a previously selected element.

## Node-Type Inspector Coverage

`DocumentElementInspectorUi` already provides dedicated sections for `Specimen` (`DocumentSpecimenParamsSection`),
`Loupe` (`DocumentLoupeSection`), `Particles` (`DocumentParticlesSection`), and `Text` (`DocumentTextSection`), plus
shared Layout and Surface sections. When adding a new node type — or updating `Image`, `Code`, `Connector`, and `Shape`
— either provide its dedicated inspector section using the shared row primitives or render an explicit
`InlineInformationBanner` stating which properties are not editable in Studio yet (never silently show Layout-only as
if selection broke). When a `DeckTheme` color control is exposed, reuse the existing HSV color picker
(`ColorTokenRow` / `InlineHsvColorEditor`) instead of inert swatches or unvalidated hex fields.
