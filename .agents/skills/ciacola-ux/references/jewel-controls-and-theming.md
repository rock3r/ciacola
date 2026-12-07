# Jewel Controls, Popups, Icons, and Theming

Ciacola runs standalone JetBrains Jewel (`0.42.0`, `IntUiTheme` with `swingCompatMode = false`, JetBrains Runtime 25).
Authoritative upstream references:

- [Jewel documentation](https://jewel-ui.dev/docs/)
- [JetBrains IntelliJ Platform UI Guidelines](https://plugins.jetbrains.com/docs/intellij/ui-guidelines-welcome.html)
- [Jewel sources and samples](https://github.com/JetBrains/intellij-community/tree/master/platform/jewel)
  (`JetBrains/intellij-community`)

## Component Selection & Legacy Replacements

Pick the component that matches the interaction shape instead of styling generic boxes or chips:

| Interaction shape | Use in Ciacola | Retire / avoid |
| --- | --- | --- |
| Peer views (`Design \| Animate`, `Timeline \| Issues`, Theme tabs) | Jewel `TabStrip` (`TabData.Default` + `SimpleTabContent`, `closable = false`) | Hand-rolled tab pills (`StudioInspectorTabPill`, `BottomDockTabChip`); never hide dock tabs on collapse |
| 2–4 exclusive options (Mode, Hector level, Scope, Curve shape, Order, Repeat) | Jewel `SegmentedControl` (`SegmentedControlButtonData`) or `RadioButtonRow` | Hand-rolled chip rows (`StudioModeSegmentedControl`, `InspectorSegmented`, `CompactToggleChip`, `CurveQuickButton`) |
| 5+ options, long labels, or value pickers | Jewel `ListComboBox` / `Dropdown` (one consistent outlined style) | Mixing borderless text dropdowns beside outlined combo boxes in the same pane |
| Primary CTA | Jewel `DefaultButton` | Forking or wrapping `DefaultButton` to override Jewel's colors/contrast (retire `CiacolaPrimaryButton`); never place two primary buttons side by side |
| Secondary / alternative action | Jewel `OutlinedButton` | Unbordered or chip-styled command buttons indistinguishable from toggles |
| Action + option menu | Jewel `DefaultSplitButton` (primary CTA) or `OutlinedSplitButton` (secondary, as in Hector) | Custom two-box split buttons |
| Persistent filter / search bar | Jewel `SearchTextField` (`SearchTextFieldState`) | Plain `BasicTextField` without search icon / clear action |
| Icon-only action or toggle | `IconActionButton` / `SelectableIconActionButton` / `ToggleableIconActionButton` wrapped in `Tooltip` | Unlabeled clickable `Box`es, `"..."` text buttons, bespoke toolbar chips, or icon buttons without a `Tooltip` |
| Collapsible inspector group (4+ controls) | Shared `InspectorSection` on Jewel `GroupHeader` + `AllIconsKeys.General.ChevronDown/ChevronRight` | `TimelineFlatSection` (`▾`/`▸` text glyphs) or bespoke section headers; skip headers for <= 3 controls |
| Right-click context menu | `CiacolaContextMenuArea` (`deck-core`) | Stock Compose `ContextMenuArea` (breaks under native `JDialog` popups) |
| Surface-level info / warning / error | Jewel `InlineInformationBanner` / `InlineWarningBanner` / `InlineErrorBanner` | Bare muted paragraphs for actionable states or banners for single-field validation |
| Scrollable selection list | `SingleSelectionLazyColumn` / `MultiSelectionLazyColumn` + `SimpleListItem` (+ `SpeedSearchArea`) | `Column`/`LazyColumn` with manual `selected` + `.clickable` |

### Earned Exceptions (Do Not Churn Without Reason)

- **`CiacolaContextMenuArea`:** Required over stock `ContextMenuArea` because `main()` enables
  `JewelFlags.useCustomPopupRenderer = true` for native `JDialog` popups. Native `JDialog` popups dismiss on any mouse
  release in the owner window outside the dialog; opening on release keeps the menu open.
- **Never fork core Jewel components for contrast:** WCAG applies to how the app uses controls (labels, semantics,
  keyboard/focus traversal, and custom domain canvases/overlays), **not** to wrapping or recoloring Jewel's built-in
  components (for example, do not introduce or keep `CiacolaPrimaryButton` — use stock Jewel `DefaultButton` directly).
  Similarly, prefer Jewel `TextField` with custom decorators over hand-rolled `BasicTextField`s.
- **Layers compact lazy list:** Jewel `LazyTree` can be too airy and imposes full-row selection behavior that does not
  match the inspector's compact layer list. Keeping a custom lazy component is justified **only** if it preserves arrow
  navigation, expand/collapse, type-to-find or filter, `CiacolaContextMenuArea`, and exact sync with stage selection —
  never swallow arrow keys or leave clicked rows unfocused.
- **Stage/timeline canvases:** Custom `Canvas`/pointer surfaces for the slide stage, timeline ruler/lanes, Bezier curve
  plot, and HSV color wheel are inherently domain-specific; their surrounding chrome still uses Jewel controls.

## Int UI Visual & Label Rules

- **Flat visual language — no web-style pills:** Never use Material `shadowElevation`, `graphicsLayer` drop shadows,
  ripples, FABs, or decorative web-style rounded status pills in Studio chrome. Express hierarchy with 1dp `Divider`s,
  borders, background-fill deltas, selection, and plain icon + text (at most Jewel badge components, used sparingly).
- **Default SE-of-cursor tooltip placement:** With native `JDialog` popups (`CiacolaJewelWindow`), let Jewel's default
  `TooltipMetrics.defaults()` placement (`FixedCursorPoint(DpOffset(4.dp, 24.dp))`, SE of the mouse cursor) position
  tooltips instead of `ComponentRect` overrides that cover adjacent tabs or controls.
- **No additive spacing stacks:** Own sibling gaps in one place (parent `Arrangement.spacedBy`), not parent spacing plus
  child outer padding. Keep content rhythm tokens separate from layout margin tokens.
- **Mixed-style text alignment:** When UI text and monospace/shortcut text share a row, use `AnnotatedString` or
  `Modifier.alignByBaseline()`, not `Alignment.CenterVertically`.
- **Label capitalization & copy (IntelliJ UI Guidelines):**
  - Buttons (`DefaultButton`, `OutlinedButton`, `DefaultSplitButton`, `OutlinedSplitButton`): **Title Case** (`"Add Animation…"`,
    `"Save Changes"`), imperative verb, <= 5 words, never append `"Now"`.
  - Everything else (checkboxes, radios, links, group headers, tooltips, helper text): **Sentence case**, no trailing
    period (exception: radio/checkbox group labels end with `:`).
  - Placeholders are examples, never labels — pair every `TextField` with a visible label.
  - Never disable a tab; render an explanation inside the tab body instead.
  - Links name the destination (never `"Click here"`); append an external-link arrow only when leaving the app.
  - Inline banners stay <= 2 sentences and <= 2 `Link` actions, placed at the top of the affected component.
- **Inline field validation:** Show per-field validation errors directly below the offending control with Jewel
  `Outline.Error` on the field and `Text`/`InfoText` colored with `JewelTheme.globalColors.text.error` (never grey
  `InfoText` alone, never `InlineErrorBanner` or a toast for a single field, and never an always-on hover `Tooltip` over
  a valid text field). Clear the error as soon as the user corrects the input.

## Icons & Theming

- **Icons via `IconKey` only:** Use `AllIconsKeys` or `PathIconKey` / `IntelliJIconKey` with Jewel `Icon(key = ...,
  contentDescription = ...)`. Never load icons via raw `painterResource` or substitute text glyphs (`▾`, `▸`, `…`, `×`)
  where an `AllIconsKeys` icon exists.
- **Avoid over-tinting:** Use `PainterHint.Stroke(color)` (or `IconActionButton`'s built-in tinting) for monochrome
  stroke SVGs. Never apply `ColorFilter.tint()` to filled or multi-color icons, and never combine `Stroke` with
  `ColorFilter.tint()`.
- **Semantic theme roles:** Read colors from `JewelTheme.globalColors` and `JewelTheme.colorPalette` (with both light
  and dark handling via `JewelTheme.isDark`). Never paint backgrounds with `globalColors.borders.*` or embed raw hex
  literals in chrome composables (exception: contrast-checked fallbacks centralized in `deck-core/.../ui/`).
- **Theme-derived caches & text styles:** Key `remember` blocks that read theme colors/metrics by the concrete values or
  by `JewelTheme.instanceUuid` (see `rememberReviewStatusPalette` and `rememberAccessibleFocusRingColor` in
  `CiacolaJewelTheme.desktop.kt`). Never key on `JewelTheme.name`. Always derive custom `TextStyle`s from
  `JewelTheme.defaultTextStyle.copy(...)` — never pass a bare `TextStyle(...)`, which drops font family, size, and theme
  text color.
- **Distinct focus vs. selection:** Stock Jewel controls already provide their own focus outlines — leave >= 2dp outer
  inset around Jewel controls (such as `SegmentedControl`) so parent clipping does not cut off focus halos. Reserve
  `Modifier.accessibleFocusRing` strictly for genuinely custom domain surfaces/canvases that have no Jewel built-in
  equivalent, ensuring focus is visibly distinct from active/selected states.
