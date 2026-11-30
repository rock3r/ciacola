# Jewel 0.42: Esc never reaches a key handler on a focusable PopupContainer's content

## Versions and platform

- Jewel `0.42.0-263.7307.200` (`jewel-int-ui-standalone`), Compose Multiplatform `1.13.0-rc01`, Kotlin `2.4.10`
- JetBrains Runtime `25.0.4.1+1-b623.69` (JBRSDK with JCEF), macOS 27.2 on Apple silicon
- Native popups on: `JewelFlags.useCustomPopupRenderer = true` inside Jewel's standalone `Window`, so
  `LocalPopupRenderer` is `JDialogRenderer` and each popup is its own `javax.swing.JDialog`.

## Repro (no Ciacola code)

This folder is a standalone Gradle project, `src/main/kotlin/Main.kt`. It opens two popups with
`PopupProperties(focusable = true, dismissOnBackPress = false)` and the same Esc handler:

- A: handler as `Modifier.onPreviewKeyEvent` on the `PopupContainer`'s content (via `modifier`)
- B: handler as `PopupContainer(onPreviewKeyEvent = ...)`

The window shows a log of what happens, also printed to stdout:

- `Esc pressed (received by the popup window)` or `... by the main window)`: every Esc KEY_PRESSED the
  app receives, logged by an app-wide AWT listener that the app registers before any popup opens,
  so it runs before the popup's own handling. It shows that the key arrived and which window had
  the keyboard.
- `A closed by Esc` / `B closed by Esc`: the popup's Esc handler ran.
- `A dismissed by onDismissRequest` / `B dismissed ...`: the popup closed some other way, for
  example a click outside it.

Manual: `./gradlew run`. Open A, click inside it, press Esc: an `Esc pressed` line appears and A stays
open. Click outside to close it. Open B, click inside it, press Esc: an `Esc pressed` line appears,
then `B closed by Esc`. The `Esc pressed` line names the window that had the keyboard; with physical
key presses this hasn't been checked yet, only with the automatic run below.

Automatic: `./gradlew run --args=--auto` opens each popup, posts a `KEY_PRESSED` `VK_ESCAPE` AWT event
for the popup's `JDialog` to the system event queue and logs the result, then exits. The focus
manager hands a posted key event to the focused window, which in this run is the main window, so it
covers Esc pressed while the main window still has the keyboard and a focusable popup is open. The
case where the popup's own window has the keyboard needs physical key presses (manual mode). Output
on the Mac with Jewel 0.42.0-263.7307.200:

```
A: popup window is javax.swing.JDialog; sending Esc
Esc pressed (received by the main window)
A: STILL OPEN after Esc
B: popup window is javax.swing.JDialog; sending Esc
Esc pressed (received by the main window)
B closed by Esc
B: closed after Esc
```

The same Main.kt built against Jewel from intellij-community master `bd751447e9` (2026-11-30) closes
both: `A closed by Esc`, `B closed by Esc`.

## Where Esc is swallowed

Not in `PopupContainer`: it is in `JDialogRenderer` (`jewel-int-ui-standalone`,
`org/jetbrains/jewel/intui/standalone/popup/JDialogRenderer.kt`), the native renderer that
`PopupContainer` delegates to. Read from the 0.42 bytecode (`javap -c -l`; no sources jar is
published), so line numbers are from the class's LineNumberTable:

- `JPopupImpl` registers an app-wide AWT listener in a `DisposableEffect`:
  `Toolkit.addAWTEventListener(...)` (the `JPopupImpl$lambda$21$0` effect, listener body
  `JPopupImpl$lambda$21$0$1`, lines ~403-453).
- For each `KeyEvent` (lines ~422-426) it works out `ownsEvent`: the event's window is the popup's
  `JDialog`, or the popup is `focusable` and the event's window is the owner window. It returns early
  if the event is already consumed, the dialog is hidden, or it doesn't own the event.
- It converts the event (`toComposeKeyEvent`) and calls the popup's own callbacks, i.e. the
  `onPreviewKeyEvent` then `onKeyEvent` given to `PopupContainer` (lines ~428-433):
  `consumed = onPreviewKeyEvent(e) || onKeyEvent(e)`.
- `dismissed` (lines ~436-443): not consumed, `isDismissRequest` (KeyDown + `Key.Escape`, line 604),
  `dismissOnBackPress`, and an `onDismissRequest` exists; then it calls `onDismissRequest`.
- `claimsDismissRequest` (line ~447): `isDismissRequest && properties.focusable`.
- Line ~448-449: `if (consumed || dismissed || claimsDismissRequest) awtEvent.consume()`.

So for a focusable popup an Esc KeyDown is always consumed by this listener, which runs before the
popup's Compose panel processes the event. The content's `onPreviewKeyEvent` / `onKeyEvent` modifiers
never see it. With `dismissOnBackPress = true` the popup does close, but only through
`onDismissRequest`, so the content can't tell Esc apart from a click outside. Only the Esc KeyDown is
claimed; KeyUp and other keys reach the content.

The same check also owns events whose window is the popup's *owner* window when the popup is
focusable, so Esc pressed while the main window still has the keyboard is swallowed there too.

## Running against Jewel master

Jewel's Gradle build in intellij-community no longer has publish tasks, so the master check used a
composite build. In a sparse clone of intellij-community, check out `platform/jewel`,
`platform/bazel-runfiles`, `platform/icons-api`, `platform/icons-impl`,
`platform/platform-resources/src/themes` and
`platform/build-scripts/bazel/src/main/kotlin/org/jetbrains/jewel`. Then, in a copy of this project:

- add to `settings.gradle.kts`:

  ```kotlin
  includeBuild("<clone>/platform/jewel") {
      dependencySubstitution {
          substitute(module("org.jetbrains.jewel:jewel-int-ui-standalone")).using(project(":int-ui:int-ui-standalone"))
      }
  }
  ```

- in `build.gradle.kts`, use Kotlin `2.3.20`, Compose `1.13.0-beta01` and Jewel version `1.0.0-SNAPSHOT`
- use Jewel's Gradle version (`9.1.0`, from `platform/jewel/gradle/wrapper`): its build logic uses a
  Gradle internal that newer Gradle versions removed.
