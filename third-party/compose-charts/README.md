# Compose Charts (vendored)

Declarative charts for Compose, by Chris Sinco: <https://github.com/c5inco/compose-charts>.
Apache License 2.0: see [LICENSE](LICENSE) and [NOTICE](NOTICE).

Ciacola draws `chart` deck nodes with it (`deck-effects`, `DocumentChartView.kt`).

## Why it's vendored

Vendoring pins an exact upstream commit, including changes not yet released, without requiring
`mavenLocal()` or an included build in CI. The sources keep their upstream packages
(`dev.c5inco.charts.core` and `dev.c5inco.charts.compose`) and module split:

- `:third-party:compose-charts-core` (`third-party/compose-charts-core`): the renderer-neutral core,
  a Kotlin/JVM module.
- `:third-party:compose-charts` (this directory): the Compose renderer, a Kotlin Multiplatform
  module with only a `jvm` target.

## Provenance

- Upstream URL: <https://github.com/c5inco/compose-charts>
- Upstream branch: `main`
- Upstream commit: `0bbeeca5d0dbfce57440410d6c310eb5f54ef432` (2026-11-24).
- Copied: `charts-core/src/main/kotlin` into `../compose-charts-core/src/main/kotlin`, and
  `charts-compose/src/commonMain/kotlin` and `charts-compose/src/jvmMain/kotlin` into this module's
  `src/commonMain/kotlin` and `src/jvmMain/kotlin` (Kotlin sources only, packages unchanged), plus
  `LICENSE` and `NOTICE` into both module directories. Not copied: the Android and other platform
  implementations, sample apps, tests, benchmarks and documentation site.
- Upstream files are byte-identical to that commit, except for the local change below.

## Local change

`../compose-charts-core/src/main/kotlin/dev/c5inco/charts/core/Format.kt`: large numbers get a `T`
suffix, then `e15`, `e18` and so on, and a value that rounds up to 1,000 takes the next suffix
(`1B`, not `1,000M`). `update.sh` overwrites it: apply it again after an update, unless upstream has
it by then. `ChartNumberFormatTest` in `deck-effects` fails without it.

## Local addition

The files in `ciacola/kotlin/dev/c5inco/charts/compose/` are Ciacola's own code, kept outside `src/`
so updates never touch them. The main one is `ChartFrame.kt`. It is compiled into this module (as an extra `jvmMain` source directory)
because it uses the library's internal scene pipeline.

Upstream's `Chart` composable animates on its own clock (an `Animatable` that runs when the spec
changes), may compile scenes on a background dispatcher, and handles pointer focus. A deck needs every
frame to be a pure function of the deck clock, so that scrubbing, stills and video export repeat the
same pixels. `ChartFrame` compiles both scenes in place during composition, tweens them with the
public `SceneTween` at a caller-supplied progress read in the draw phase, and takes no input.
`ChartChangeStart.kt` prepares the first scene of a data change. It relies on the keys that the
library gives to bars, category labels, category grid lines and pie slices.
`ChartChangeColors.kt` gives each mark its colour during a data change, so a series that gets another
place in the palette does not jump to its new colour.
`ChartPieceStart.kt` gives the first scene of each piece in `ChartPiecesFrame`: a slice or a part of a
stack that grows apart from the others starts in its own place.

## Build integration and checks

- Both modules build with `explicitApi()` and target JVM 17, as upstream does. They compile with the
  repository's Kotlin version; upstream builds with a newer patch release and needs nothing from it.
- `ciacolaStaticCheck`'s file-size, module-graph and concurrency rules apply to `deck*` modules only,
  so they skip the vendored code. The repository has no formatter or other static analysis that
  would reformat it. The confidentiality scan still covers these files.
- Neither module is published.

## Updating

Run `./third-party/compose-charts/update.sh` from the repository root:

```bash
./third-party/compose-charts/update.sh [path-to-compose-charts] [commit-or-ref]
```

By default it reads `/Users/sebp/src/compose-charts` at `main`. It re-copies the source sets listed
above, `LICENSE` and `NOTICE`, leaves `ciacola/` alone, and updates the commit line above. Then build
with `./gradlew :deck-effects:desktopTest` and check `ChartFrame` still compiles against the
internals it uses, and update the root `NOTICE` and `OPEN_SOURCE_LICENSES.md` if upstream's notice
changed.
