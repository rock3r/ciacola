# Vendored: Jewel shortcut and keymap engine

This directory (and its tests in
`deck-core/src/desktopTest/kotlin/org/jetbrains/jewel/foundation/shortcut/`) is a copy of Jewel's
standalone action, keymap and shortcut-dispatch engine, which has not shipped in a Jewel release
yet. It keeps the original package, `org.jetbrains.jewel.foundation.shortcut`, so Ciacola code that
uses it does not change when the real Jewel package arrives.

**Delete this directory (and the vendored tests) when Ciacola moves to a Jewel release that ships
`org.jetbrains.jewel.foundation.shortcut`.**

## Source

| | |
|---|---|
| Upstream repository | <https://github.com/rock3r/intellij-community> |
| Commit | `a8e151a36e488721f1ac00580c8511188e677994` (branch `ijpl-212347-2b-display-text`, stacked on the engine commit `409a8c56443e`) |
| Upstream pull requests | <https://github.com/JetBrains/intellij-community/pull/3781> (IJPL-212347, the engine) and <https://github.com/JetBrains/intellij-community/pull/3793> (JEWEL-1517, key labels), stacked on it |
| Specification | <https://specs.sebastiano.dev/actions/> |
| Upstream paths | `platform/jewel/foundation/src/main/kotlin/org/jetbrains/jewel/foundation/shortcut/*.kt` (13 files), `platform/jewel/foundation/src/test/kotlin/org/jetbrains/jewel/foundation/shortcut/*.kt` (13 files), `platform/jewel/docs/shortcuts.md` (copied here as [shortcuts.md](shortcuts.md)) |
| License | Apache License 2.0, Copyright 2000-2026 JetBrains s.r.o. and contributors (file headers kept unchanged) |

The commit "Copy the Jewel shortcut engine from upstream 5adb3b70" in this repository is a
byte-for-byte copy of those files. The later commit "Copy the Jewel shortcut host from upstream
800564d9" replaces `JewelShortcutHost.kt` and adds `ShortcutHostFocusMoveLatchUiTest.kt` the same
way. The commit "Copy the Jewel shortcut engine from upstream 911537d2" replaces
`JewelShortcutHost.kt`, `ShortcutDispatchEngine.kt`, `shortcuts.md` and four test files, and adds
`ShortcutRepeatLatchTest.kt`. The commit "Copy the Jewel shortcut engine from upstream a8e151a3"
replaces `ShortcutDispatchEngine.kt`, `ShortcutRepeatLatchTest.kt` and `shortcuts.md`. No other file
changed upstream between those commits. Every later
change is an adaptation listed below and marked in the source with a `// Ciacola vendoring:`
comment. One file exists only in Ciacola: `JewelFlags.kt`.

Earlier copies came from upstream commits `ced94a18b7e31a7e8d017335bc85445ce1f2cca3`,
`f8a745e573ca334c70dd71158acd2ab1990112f0` and `978380318d6c4d1360555efe21fd7be051b0a48e`. Their other adaptations are no longer needed, because
upstream now does the same thing:

- **AltGr aliasing.** Upstream decides AltGr per OS, so Ctrl+Alt+1..9 still match Ciacola's deck
  switching on Linux. `JewelKeyStrokeAltGrTest.kt` covers this.
- **Nearest binding wins across actions.** Upstream `ShortcutDispatchEngine.resolveInnermostBinding`
  runs the first enabled binding of any action on the stroke, walking out from the focused node.
  `ShortcutDispatchEngineTest.kt` covers this.
- **Key labels.** Upstream `JewelKeyStroke.displayText()` now uses fixed, IJPL-aligned labels instead
  of AWT key text (`JewelKeyStrokeDisplayTextTest.kt`). They follow the IDE: `⏎` for Enter on macOS,
  and named keys such as `Ctrl+Minus` on Windows and Linux.
- **A held key's repeat latch survives a focus move inside the root.** A focus-loss reset requested
  while a key is being dispatched now waits until the dispatch returns and runs only if no root still
  has focus (`ShortcutHostBehaviorUiTest.kt`).
- **A focus move outside key dispatch keeps the repeat latch too.** When a handler opens a node
  that requests focus later, from a `LaunchedEffect`, the root briefly reports no focus. Upstream
  now waits for that focus change to settle, then resets only if no root has focus
  (`ShortcutHostFocusMoveLatchUiTest.kt`).
- **Releasing the modifier first keeps the held key from repeating.** After `⌘⏎` runs, releasing `⌘`
  while `Enter` is still held used to let the bare `Enter` auto-repeat dispatch as a new press.
  Upstream now keeps a key-only latch until that key's own key-up, another key-down, a reset, or
  the end of the auto-repeat window (`ShortcutRepeatLatchTest.kt`).
- **A dropped key-up no longer swallows the next press.** On macOS, a key that moves the window into
  or out of a full screen Space can lose its key-up, which left the key latched. Upstream now lets a
  plain stroke's latch expire when no auto-repeat arrives within the repeat window, so the next real
  press runs (`ShortcutRepeatLatchTest.kt`).

## Adaptations

1. **`JewelFlags.strictMode`.** Jewel 0.42 has no `strictMode` flag on
   `org.jetbrains.jewel.foundation.JewelFlags`. `JewelFlags.kt` (new, this package) is an internal
   stand-in that reads `-Djewel.strictMode`. `JewelShortcutHost.kt` and `ShortcutUiTest.kt` drop
   their `org.jetbrains.jewel.foundation.JewelFlags` import, so the unqualified name resolves to it.
2. **Depth computed once per sort.** `ShortcutResolverRootNode.sortedSnapshot` used
   `sortedBy(ShortcutRegistrarNode::nestingDepth)`, which walks all ancestors of a node on every
   comparison. A Studio panel that attaches many focused shortcut nodes in one frame re-sorts on each
   attach, and this sort took about 14% of the UI thread in those frames (#514). The copy computes
   each depth once and sorts by it. The order is the same, and the sort is still stable.
3. **Test dependency.** `deck-core` adds `compose.desktop.uiTestJUnit4` to `desktopTest`, because the
   vendored UI tests use the JUnit4 `createComposeRule()`.

Nothing else needed changing. `com.intellij.platform.icons.IconDescriptor` comes from
`com.jetbrains.intellij.platform:icons-api`, which is already on the classpath through Jewel 0.42 and
the IntelliJ Platform icons. `org.jetbrains.jewel.foundation.util.myLogger`, `ExperimentalJewelApi`,
`InternalJewelApi` and `GenerateDataFunctions` exist in Jewel 0.42. All 12 upstream test files run
here unchanged, apart from the import in adaptation 1.

## Left out

- **The IntelliJ Platform bridge** (`JewelActionMappings`, `KeyboardAwareContainer` integration, the
  bridge action and `JewelActionPromoter`). Ciacola is a standalone Jewel app. The parts of
  [shortcuts.md](shortcuts.md) about the IDE bridge do not apply here.
- **Jewel UI component patches.** Upstream also changes Jewel's own `Menu`, `Popup` and
  `ContextMenu`, so focusable popups attach the resolver root and open menus register a
  `MenuShortcutScope`. Those patches change Jewel components and are not vendored. As a result,
  **Jewel menus and popups in Ciacola do not take part in shortcut dispatch through
  `MenuShortcutScope`**, and a focusable Jewel popup does not install `resolverRootModifier` by itself.
  The same applies to the two-phase popup dispatch. The engine has
  `JewelShortcutHostState.onPopupPreviewKeyEvent` and `onPopupUnhandledKeyEvent`, but only upstream's
  patched `Popup` calls the unhandled-key pass. A Ciacola popup that wants keys it does not handle to
  reach the outer window has to call `onPopupUnhandledKeyEvent` from its own `onKeyEvent`.
- **The showcase samples.**
