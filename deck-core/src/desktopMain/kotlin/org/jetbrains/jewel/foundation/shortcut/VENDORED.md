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
| Commit | `ced94a18b7e31a7e8d017335bc85445ce1f2cca3` ("[JEWEL-1365] Add Jewel shortcut dispatch engine, keymaps, and IntelliJ bridge") |
| Upstream pull request | <https://github.com/JetBrains/intellij-community/pull/3781> (IJPL-212347) |
| Specification | <https://specs.sebastiano.dev/actions/> |
| Upstream paths | `platform/jewel/foundation/src/main/kotlin/org/jetbrains/jewel/foundation/shortcut/*.kt` (13 files), `platform/jewel/foundation/src/test/kotlin/org/jetbrains/jewel/foundation/shortcut/*.kt` (8 files), `platform/jewel/docs/shortcuts.md` (copied here as [shortcuts.md](shortcuts.md)) |
| License | Apache License 2.0, Copyright 2000-2026 JetBrains s.r.o. and contributors (file headers kept unchanged) |

The first commit that added this directory is a byte-for-byte copy; every later change is an
adaptation listed below and marked in the source with a `// Ciacola vendoring:` comment.

## Adaptations

1. **`JewelFlags.strictMode`.** Jewel 0.42 has no `strictMode` flag on
   `org.jetbrains.jewel.foundation.JewelFlags`. `JewelFlags.kt` (new, this package) is an internal
   stand-in that reads `-Djewel.strictMode`; `JewelShortcutHost.kt` and `ShortcutUiTest.kt` drop
   their `org.jetbrains.jewel.foundation.JewelFlags` import so the unqualified name resolves to it.
2. **Test dependency.** `deck-core` adds `compose.desktop.uiTestJUnit4` to `desktopTest` because the
   vendored UI tests use the JUnit4 `createComposeRule()`.
3. **Key labels.** `JewelKeyStroke.displayText()` printed `Key.toString()`, which reads AWT's key
   text. Before the AWT toolkit loads that is `Slash`, `Open Bracket` or `Enter`; after it loads on
   macOS it is `/`, `[` or `⏎`, so the Windows/Linux notation rendered on a Mac showed Mac glyphs.
   `JewelKeyStroke.kt` now labels punctuation with its symbol and the named keys (Enter, Escape,
   Space, arrows, paging keys) with fixed English names in `shortcutKeyLabel`, adds the macOS
   glyphs for Page Up/Down and Home/End, and adds an internal `displayText(isMac)` overload so
   `JewelKeyStrokePunctuationTest.kt` (new) covers both notations on one host.
4. **AltGr aliasing is Windows-only.** `JewelKeyStroke.fromKeyDownOrNull` treated every Ctrl+Alt
   key-down that carries a printable character as AltGr typing and dropped Ctrl and Alt. Only
   Windows reports AltGr as Ctrl+Alt; Linux reports AltGraph, and its Ctrl+Alt+1 key-down carries
   the character `1`, so Ciacola's Ctrl+Alt+1..9 deck switching never matched. The rule now
   applies on Windows only. The bridge path (`toComposeKeyEvent`) is unchanged.
5. **Nearest binding wins across actions.** When several actions share one stroke,
   `ShortcutDispatchEngine` picked the first action in keymap order that had any focused enabled
   binding, however far from focus. So a window-level action registered first beat an editor's own
   action on the same keys. The engine now walks the focused bindings from the focused node outward
   and runs the first enabled one of any action on the stroke (`resolveInnermostBinding`). Each
   action keeps its own fall-through: a disabled binding passes outward, and a blocking one hides
   only the outer bindings of its own action. `ShortcutDispatchEngineTest.kt` covers this.

Nothing else needed changing: `com.intellij.platform.icons.IconDescriptor` comes from
`com.jetbrains.intellij.platform:icons-api` (already on the classpath through Jewel 0.42 and the
IntelliJ Platform icons), and `org.jetbrains.jewel.foundation.util.myLogger`,
`ExperimentalJewelApi` and `InternalJewelApi` exist in Jewel 0.42.

## Left out

- **The IntelliJ Platform bridge** (`JewelActionMappings`, `KeyboardAwareContainer` integration and
  the bridge action). Ciacola is a standalone Jewel app.
- **Jewel UI component patches.** Upstream also changes Jewel's own `Menu`, `Popup` and
  `ContextMenu` so focusable popups attach the resolver root and open menus register a
  `MenuShortcutScope`. Those modify Jewel components and are not vendored, so **Jewel menus and
  popups in Ciacola do not participate in shortcut dispatch through `MenuShortcutScope`**, and a
  focusable Jewel popup does not install `resolverRootModifier` on its own.
- **The showcase samples.**
