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
| Commit | `f8a745e573ca334c70dd71158acd2ab1990112f0` |
| Upstream pull request | <https://github.com/JetBrains/intellij-community/pull/3781> (IJPL-212347) |
| Specification | <https://specs.sebastiano.dev/actions/> |
| Upstream paths | `platform/jewel/foundation/src/main/kotlin/org/jetbrains/jewel/foundation/shortcut/*.kt` (13 files), `platform/jewel/foundation/src/test/kotlin/org/jetbrains/jewel/foundation/shortcut/*.kt` (10 files), `platform/jewel/docs/shortcuts.md` (copied here as [shortcuts.md](shortcuts.md)) |
| License | Apache License 2.0, Copyright 2000-2026 JetBrains s.r.o. and contributors (file headers kept unchanged) |

The commit "Copy the Jewel shortcut engine from upstream f8a745e5" in this repository is a byte-for-byte
copy of those files. Every later change is an adaptation listed below and marked in the source with a
`// Ciacola vendoring:` comment. Two files exist only in Ciacola: `JewelFlags.kt` and
`JewelKeyStrokePunctuationTest.kt`.

An earlier copy came from upstream commit `ced94a18b7e31a7e8d017335bc85445ce1f2cca3`. Two of its
adaptations are no longer needed, because upstream now does the same thing:

- **AltGr aliasing.** Upstream now decides AltGr per OS. Windows treats Ctrl+Alt with a printable
  character as AltGr typing. Linux treats only an explicit AltGraph key-down as AltGr, so Ctrl+Alt+1..9
  still match Ciacola's deck switching. macOS never treats a key-down as AltGr.
  `JewelKeyStrokeAltGrTest.kt` covers all three.
- **Nearest binding wins across actions.** Upstream `ShortcutDispatchEngine.resolveInnermostBinding`
  walks the focused bindings from the focused node outward and runs the first enabled binding of any
  action on the stroke. A blocking disabled binding hides only the outer bindings of its own action.
  `ShortcutDispatchEngineTest.kt` covers this.

## Adaptations

1. **`JewelFlags.strictMode`.** Jewel 0.42 has no `strictMode` flag on
   `org.jetbrains.jewel.foundation.JewelFlags`. `JewelFlags.kt` (new, this package) is an internal
   stand-in that reads `-Djewel.strictMode`. `JewelShortcutHost.kt` and `ShortcutUiTest.kt` drop
   their `org.jetbrains.jewel.foundation.JewelFlags` import, so the unqualified name resolves to it.
2. **Test dependency.** `deck-core` adds `compose.desktop.uiTestJUnit4` to `desktopTest`, because the
   vendored UI tests use the JUnit4 `createComposeRule()`.
3. **Key labels.** Upstream `JewelKeyStroke.displayText()` still prints `Key.toString()`, which reads
   AWT's key text. Before the AWT toolkit loads, that text is `Slash`, `Open Bracket` or `Enter`. After
   it loads on macOS, it is `/`, `[` or `⏎`, so the Windows/Linux notation rendered on a Mac showed Mac
   glyphs. `JewelKeyStroke.kt` now labels punctuation with its symbol and the named keys (Enter,
   Escape, Space, arrows, paging keys) with fixed English names in `shortcutKeyLabel`. It also adds the
   macOS glyphs for Page Up/Down and Home/End, and an internal `displayText(isMac)` overload, so
   `JewelKeyStrokePunctuationTest.kt` (new) covers both notations on one host. The labels apply to the
   canonical key, so `NumPadEnter` prints as `Enter`, like upstream.

Nothing else needed changing. `com.intellij.platform.icons.IconDescriptor` comes from
`com.jetbrains.intellij.platform:icons-api`, which is already on the classpath through Jewel 0.42 and
the IntelliJ Platform icons. `org.jetbrains.jewel.foundation.util.myLogger`, `ExperimentalJewelApi`,
`InternalJewelApi` and `GenerateDataFunctions` exist in Jewel 0.42. All 10 upstream test files run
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
- **The showcase samples.**
