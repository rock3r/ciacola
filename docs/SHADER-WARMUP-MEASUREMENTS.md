# Shader warm-up measurements (issue #430, step 1)

Issue #430 asks whether a disk-backed Skia shader cache (`GrContextOptions::fPersistentCache`,
which Skiko does not expose) would make cold starts faster. This document answers that question
for macOS with measurements. It does not change Skiko, Skia, Compose or Jewel.

## Conclusion

**On macOS (Metal), a persistent Skia cache is not worth an upstream Skiko change.**

- The expensive part of a first use is the Metal compiler: 20–140 ms per effect. macOS already
  caches its output on disk, per app. On a second launch the same first draw costs about 1–2 ms.
- After the OS cache is warm, the most that a Skia cache could still save is the difference
  between a first draw and a warm draw: about 1 ms per effect, and about 6 ms for all six of the
  app's runtime effects together. No frame in the second-launch app runs comes close to a missed
  frame for this reason.
- Some first-transition stalls stay on a second launch (up to 116 ms in `text-effects`). The OS
  cache is warm by then, so a shader cache cannot be their cause; they need their own profiling.
- On Metal, Skia's persistent cache stores shader *source*, not GPU binaries. In the one case where
  the OS cache is empty (first launch, or after a macOS update), Skia's cache would not help either,
  because the Metal compiler still has to run.

**For Windows (Direct3D) and Linux (OpenGL), this is not measured.** Those back ends are where a
Skia cache could store compiled binaries, so the gain may be larger. Run the same benchmark there
before deciding (see [How to repeat](#how-to-repeat)). Until those numbers exist, do not propose
the Skiko change.

**The existing presentation warm-up is the right fix for the cold case.** It already draws every
slide through the window's real GPU context before a talk, so the Metal compiler runs before the
audience sees anything.

## What was measured, and how

### Machine

| Item | Value |
|---|---|
| Computer | Apple M1 Max |
| OS | macOS, Darwin 27.3 (updated from 27.2 between the first and the final runs) |
| GPU back end | Metal, through Skiko 0.157.0 (Ganesh) |
| JVM | JetBrains Runtime 25.0.3 (the toolchain that `:deck:run` uses) |

### Effects

The app has six Skia runtime effects (SkSL) in `deck-effects`. The benchmark measures all six, plus
Skia's built-in Gaussian blur as a reference for a built-in effect.

| Effect | Used for |
|---|---|
| `trace` | Content build effect |
| `sparkle` | Content build effect |
| `shimmer/sheen` | Content build effect and the `sheen` emphasis |
| `GlassLens` | Glass loupe element |
| `LiquidDistortion` | `liquid` text motion |
| `TextGlyphAurora` | `auroraFill` glyph paint |
| blur (Skia built-in) | Blur and focus effects |

### Benchmark

`ShaderWarmUpBenchmark` (in `deck-effects/src/desktopTest`) starts each run in a fresh JVM. In
each run it measures, per effect:

| Column | What it times | Can a persistent cache help? |
|---|---|---|
| parse | `RuntimeEffect.makeForShader` on the source. Skia keeps no cache for it. | No. It is in memory only. |
| salted | First draw of a copy of the effect with salt constants added, so its GPU code is new to the machine. | No. Nothing can be cached. This is the cost of the Metal compiler. |
| first A | First draw of the real effect in a fresh GPU context. | Yes, this is the target. |
| first B | First draw in a second fresh context in the same process. | This is the floor without a Skia cache. |
| warm | Median of 10 later draws, with the pipeline cached. | This is the floor with any cache. |

Each run draws a random 64-bit salt, and the benchmark never gives the same salt to two runs of one
invocation. The salt becomes constants in branches that never run, so the salted copy draws the
same pixels as the real effect.

The numbers below came from an earlier version of the salt. It used only 4,000 variants (the salt
modulo 4,000), so two runs could in theory have shared a variant, and the second one would then
have hit the OS cache. I believe this did not happen. There were 7 measured runs, so the chance of
any repeat was about 0.5%. Every salted draw in every run was also cold (19 ms or more, against
about 1 ms for a cached first draw), and a repeat would show a cached time. I did not measure
again.

Each draw goes to a 512x512 Metal render target and waits for the GPU (`flushAndSubmit` with
`syncCpu = true`). The effects draw as a paint shader over a GPU image, which is not exactly the
image-filter path that the app uses. So the benchmark's first draw and the app's first draw are
different pipelines, and they are cached separately.

To get a truly empty OS cache without deleting anything, I measured with a copy of the JBR whose
launcher has a new bundle identifier. macOS keeps one Metal cache per bundle identifier
(`$(getconf DARWIN_USER_CACHE_DIR)/<bundle id>/com.apple.metal`), so a new identifier starts with
an empty cache. The copy is an APFS clone with only the identifier string patched and the launcher
re-signed ad hoc. The helper scripts for this live outside the repository; the method is
described in [How to repeat](#how-to-repeat).

### Benchmark results

All times are in milliseconds. "Empty OS cache" is run 1 with a new bundle identifier. "Second
launch" is the median of runs 2–4 with the stock JBR, whose OS cache had been filled by run 1.

| Effect | Parse | Salted (Metal compiler) | First draw, empty OS cache | First draw, second launch | Warm draw | Most a Skia cache could save |
|---|---:|---:|---:|---:|---:|---:|
| `trace` | 0.26 | 97.1 | 114.8 | 1.43 | 0.39 | 1.0 |
| `sparkle` | 0.26 | 52.8 | 71.0 | 1.61 | 0.45 | 1.2 |
| `shimmer/sheen` | 0.18 | 41.7 | 89.2 | 1.46 | 0.37 | 1.1 |
| `GlassLens` | 0.17 | 44.7 | 58.2 | 1.38 | 0.34 | 1.0 |
| `LiquidDistortion` | 0.04 | 32.5 | 38.9 | 1.10 | 0.40 | 0.7 |
| `TextGlyphAurora` | 0.06 | 19.9 | 25.9 | 0.96 | 0.31 | 0.7 |
| **All six effects** | **0.97** | **289** | **398** | **7.9** | **2.3** | **5.7** |
| blur (Skia built-in) | – | – | 239.3 | 4.62 | 0.53 | 4.1 |

Notes on the numbers:

- **Parsing does not matter.** All six effects parse in under 1 ms together. Moving the parse off
  the UI thread, suggested in an earlier comment on #430, would save less than 1 ms.
- **The Metal compiler is the whole cold cost.** The salted draws (20–100 ms) and the empty-cache
  first draws (26–115 ms) are the same order. With a warm OS cache the first draw drops by 30–80
  times.
- **The OS cache already survives process restarts.** In the stock JBR runs, run 1 was slow and
  runs 2–4 were fast. The same is true in the new-identifier runs (run 1: 26–115 ms per effect;
  runs 2–3: 1.3–6 ms).
- **A macOS update emptied the OS cache.** The day before, the stock JBR had a warm cache for
  these pipelines. After the update to Darwin 27.3 its run 1 was cold again (7–57 ms per effect,
  blur 150 ms). This is the realistic cold case for a speaker: the first launch after an OS update.
- **The blur first draw is large** (150–239 ms when cold) because Skia's blur uses several
  built-in pipelines. A Skia cache would not help it on Metal either.
- The new-identifier runs were noisier than the stock runs (warm draws of 0.6–3.7 ms instead of
  0.3–0.5 ms). I believe the machine was busier then; it does not change the conclusion.

### Effect on the app

I ran the real app with the frame-time recorder (`-Dciacola.debug.frameTimes`, automatic run at
1.5 s per beat, CSV of every frame interval). The presentation warm-up was off
(`-Dciacola.debug.warmUp=off`), so the first transitions pay the first-use cost. Each deck ran
twice in a JBR copy with a new bundle identifier: launch 1 with an empty Metal cache, launch 2
with the cache that launch 1 filled. The display runs at 120 Hz, so a normal frame is 8.3 ms.

Frame intervals over all forward transitions, in milliseconds:

| Deck | Launch | Frames | p50 | p95 | Max | Frames over 25 ms |
|---|---|---:|---:|---:|---:|---:|
| `glass-loupe` | 1 (empty cache) | 772 | 8.3 | 9.3 | 124.0 | 8 |
| `glass-loupe` | 2 (second launch) | 813 | 8.3 | 9.3 | 18.0 | 0 |
| `text-effects` | 1 (empty cache) | 1489 | 8.3 | 9.2 | 112.3 | 8 |
| `text-effects` | 2 (second launch) | 1503 | 8.3 | 9.2 | 116.3 | 7 |
| `text-emphasis` | 1 (empty cache) | 979 | 8.3 | 9.3 | 172.4 | 16 |
| `text-emphasis` | 2 (second launch) | 1055 | 8.3 | 9.1 | 79.5 | 4 |

The cold cost lands on the first frames of the first transitions that use a new pipeline. In
`glass-loupe` the four slowest transitions on launch 1 had maximum frames of 124, 66, 33 and 27 ms.
On launch 2 the same transitions had maximum frames of 18, 11, 11 and 10 ms. The p50 and p95 do
not move, because the cost is a few long frames, not a slower average.

`aot-coverage`, the deck that uses every effect, has too many beats to finish within the 7-minute
limit I gave each run at 1.5 s per beat, so it has no result.

In `text-emphasis` (which uses `sheen`) launch 1 had 16 frames over 25 ms and a worst frame of
172 ms; launch 2 had 4 and 79 ms. So the OS cache removed most of the stalls there too.

Not every first-transition stall is a shader compile. `text-effects` (which uses `auroraFill`) has
the same long frames on both launches (112 and 116 ms on its first transition), and
`text-emphasis` keeps a 79 ms frame on launch 2. With a warm OS cache the benchmark puts the whole
remaining pipeline cost at about 1 ms per effect and 4 ms for the blur, so I infer that these
second-launch stalls come from other first-use work (for example text layout or glyph paths), not
from shader compiles. I did not profile them; that is a separate question from #430.

This confirms the benchmark: on Metal, the OS cache already removes the shader-compile stalls on a
second launch. What a Skia cache could remove after that is about 1 ms per pipeline.

## What is measured and what is inferred

| Claim | Status |
|---|---|
| Parse, compile and draw times in the tables | Measured on this machine, as described above. |
| macOS keeps a Metal cache per bundle identifier, on disk, across launches | Measured: a new identifier is cold on run 1 and warm on run 2. The cache folders were read with `ls`. |
| A macOS update empties that cache | Observed once (Darwin 27.2 to 27.3). Not tested on purpose. |
| On Metal, Skia's persistent cache stores generated shader source, not binaries | Read in Skia's design (`GrMtlPipelineStateBuilder`), as quoted in #430. Not tested, because Skiko has no hook to turn the cache on. |
| On Direct3D and OpenGL a Skia cache could save more | Believed, not measured. Skia caches program binaries there, and the shader compile runs in the app process on Direct3D. GPU drivers on Windows and Linux often keep their own caches too. |

## Recommendation

1. **Do not propose the Skiko `PersistentCache` change for macOS.** The measured gain is at most
   about 1 ms per effect on a second launch, and it gives nothing on the first launch or after an
   OS update.
2. **Measure on Windows and Linux before deciding there.** Run the benchmark on a machine with a
   real GPU (CI runners usually have none; the benchmark refuses software OpenGL). If the
   second-launch first draws there stay close to the empty-cache first draws, a Skiko change
   would pay off on that platform.
3. **Keep the presentation warm-up on.** It is what removes the cold-start stalls that a speaker
   would see after a new install or an OS update.

## How to repeat

```bash
# Three fresh processes with the build's JVM (run 1 shows a cold process, runs 2+ a warm OS cache)
./gradlew :deck-effects:shaderWarmUpBenchmark

# More runs, a CSV of every number, or a specific java launcher for the measured processes
./gradlew :deck-effects:shaderWarmUpBenchmark -PshaderWarmUp.runs=5 \
    -PshaderWarmUp.csv=/tmp/warmup.csv -PshaderWarmUp.java=/path/to/bin/java
```

The benchmark is not part of `check`: it starts several JVMs and its numbers depend on the machine
and on the OS cache. A small test, `ShaderWarmUpBenchmarkSaltTest`, runs in `check` and keeps the
salted variants valid.

For an empty Metal cache on macOS without deleting the user's caches, clone the JBR with
`cp -cR`, replace the 22-character bundle identifier `com.jetbrains.jbr.java` in
`Contents/Home/bin/java` with another 22-character string, re-sign it with `codesign -f -s -`, and
pass that launcher with `-PshaderWarmUp.java`. Each new identifier creates a cache folder under
`$(getconf DARWIN_USER_CACHE_DIR)`; remove it afterwards.

For the app runs, start the deck with `-Dciacola.debug.autoAdvanceMs=1500`,
`-Dciacola.debug.exitAfterAutoAdvance=true`, `-Dciacola.debug.frameTimesCsv=<file>` and
`-Dciacola.debug.warmUp=off`, and a separate `-Dciacola.home.dir` so the runs do not touch the
normal app settings. The CSV holds slide ids and frame intervals only.
