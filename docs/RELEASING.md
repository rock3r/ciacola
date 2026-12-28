# Releasing Ciacola

Ciacola ships as a zip for five platforms:

| Platform | Target | Zip | Signed |
|---|---|---|---|
| macOS, Apple silicon | `macosArm64` | `Ciacola-<version>-macos-arm64.zip` | Developer ID, notarized |
| macOS, Intel | `macosX64` | `Ciacola-<version>-macos-x64.zip` | Developer ID, notarized |
| Windows, x64 | `windowsX64` | `Ciacola-<version>-windows-x64.zip` | No |
| Linux, x64 | `linuxX64` | `Ciacola-<version>-linux-x64.zip` | No |
| Linux, arm64 | `linuxArm64` | `Ciacola-<version>-linux-arm64.zip` | No |

A release starts when someone pushes a `v<semver>` tag. GitHub Actions then builds every package on
a runner of the same platform, signs and notarizes the macOS apps, and attaches all zips to a draft
GitHub release. A person reviews the draft and publishes it. There are no Windows or Linux signing
certificates, so those packages are unsigned.

## What the packages contain

[Construo](https://github.com/fourlastor-alexandria/construo) builds the packages, and
[Roast](https://github.com/fourlastor-alexandria/roast) is the native launcher inside them. Every
package has the same parts. Only their places differ:

| Part | macOS (`Ciacola.app/Contents`) | Windows and Linux (zip root) | Notes |
|---|---|---|---|
| Launcher | `MacOS/ciacola` | `ciacola.exe` or `ciacola` | Roast. It reads `app/ciacola.json` and starts the JVM. |
| Runtime | `MacOS/runtime` | `runtime` | JetBrains Runtime 25.0.5.1, reduced with jlink to the modules the app needs. |
| App jar | `MacOS/Ciacola-<os>-<arch>-<version>.jar` | `Ciacola-<os>-<arch>-<version>.jar` | The Compose uber jar for that platform. |
| AOT cache | `MacOS/ciacola.aot` | `ciacola.aot` | The JDK AOT cache. See the next section. |
| Icon | `Resources/Assets.car` and `Resources/Ciacola.icns` | See below | |

In the signed macOS release, the runtime, jar, config and AOT cache move to `Contents/Resources`,
and symlinks with the same names stay in `Contents/MacOS`. Apple's code signing needs this layout.

The JetBrains Runtime version, build and the SHA-256 checksum of each platform's archive are
pinned in `deck/build.gradle.kts`. Change all of them together. The checksums are of the archives
that JetBrains publishes. JetBrains publishes SHA-512 checksums (`<archive>.checksum`), so check
each download against that file before you take its SHA-256.

### Icons

| Platform | Source | How it gets into the package |
|---|---|---|
| macOS 26 and later | `deck/packaging/macos/Ciacola.icon` | `:deck:compileMacosAppIcon` compiles it to `Assets.car` with `actool`, and `Info.plist` names it in `CFBundleIconName`. This keeps the light, dark, tinted and clear variants. It needs Xcode 26 or later. The build fails without it. |
| macOS before 26 | `deck/packaging/macos/Ciacola.icns` | Construo copies it to `Resources`, and `Info.plist` names it in `CFBundleIconFile`. |
| Windows | `deck/packaging/windows/Ciacola.ico` | rcedit v2.0.0 (downloaded by `:deck:downloadRcedit` and checked against a pinned SHA-256) writes every frame of the `.ico` into `ciacola.exe`. This keeps the hand-made 16 to 32 px frames. Construo's own icon option is not used, because it decodes only the largest image (256 px) and scales it down. |
| Linux | `deck/packaging/linux/` | Construo has no Linux icon option, so the zip carries the hicolor PNGs (`icons/hicolor/<size>/apps/ciacola.png`), a `ciacola.desktop` entry and `install-desktop-entry.sh`. The entry sets `StartupWMClass=dev-sebastiano-ciacola-MainKt`, the AWT window class, so the desktop can match the running window to the entry. Run `sh install-desktop-entry.sh` in the unpacked folder to add Ciacola to the application menu of the current user. |

### File type of `.ciacola` documents

| Platform | How the system learns that Ciacola opens `.ciacola` files |
|---|---|
| macOS | `deck/packaging/macos/Info-additions.xml` declares the type. Construo adds the entries of this file to `Info.plist` and drops its comments. |
| Linux | `install-desktop-entry.sh` installs `ciacola-mime.xml`, and `ciacola.desktop` names the type in `MimeType`. |
| Windows | Nothing. The package is a zip without an installer, so there is no step that can write to the registry. |

The launch checks of the macOS and Linux packages fail when these entries are missing.

The Windows and Linux icons are those of the launcher and the menu entry. The icon of the app
window is set by the app itself, not by the package.

## The AOT cache

The JDK AOT cache ([JEP 483](https://openjdk.org/jeps/483) and
[JEP 514](https://openjdk.org/jeps/514)) stores classes that are already loaded and linked. With
it, the app starts faster. The launcher passes `-XX:AOTCache=ciacola.aot` to the JVM.

A cache is valid only for the OS, CPU architecture, runtime build and jar that created it. So each
target trains its own cache, on a machine of that platform. The `:deck:trainAotCache<Target>` task
creates the cache with a real run of the app:

1. It copies the Roast payload (runtime, jar and config) to a scratch folder.
2. It starts the app with the same class path and JVM options as the launcher.
3. The app opens the AOT coverage deck, enters Present mode, steps through every beat, and quits.
   The JVM writes the cache when the app quits.

The packaged app opens any deck, also decks the training never saw, so the training does not use a
talk deck. The AOT coverage deck, [`docs/decks/aot-coverage.deck.json`](decks/aot-coverage.deck.json),
plays every node kind, every build effect, every transition and every registered specimen. The
`:deck:stageAotCoverageDeck` task copies it and its assets to `deck/build/aot/coverage-deck`, and
the training run opens a scratch copy of that folder. `AotCoverageDeckTest` fails when a new node
kind, build effect, transition or specimen is missing from the deck. Clip playback (animated GIF or
WebP images) is not covered, because the repository holds no binary assets.

macOS and Linux use `deck/packaging/train-aot-cache.sh`. Windows uses
`deck/packaging/windows/train-aot-cache.ps1`, which does the same steps in PowerShell.

The run opens real windows and takes a few minutes. On Linux it needs a display; the workflows run
it under `xvfb-run`. Linux also needs the EGL and OpenGL libraries that Skiko loads (`libegl1`,
`libgl1` and `libgl1-mesa-dri` on Ubuntu). GitHub's arm64 Ubuntu image does not include
`libEGL.so.1`, so the workflows install these packages. The same libraries must be present on a
Linux machine that runs the packaged app. It uses a scratch home folder (`-Dciacola.home.dir`), so it does not change
the preferences, logs or recovery files of the machine that builds it.

The training run fails the build if the app exits with an error, if it runs for more than ten
minutes, if it does not load the coverage deck, or if it does not write the cache. A build never
ships an old cache.

If the cache does not match at startup, the JVM prints a warning and starts without it. The app
still works, but it starts more slowly. The `:deck:verify<Target>Package` task catches this before
a release: it unpacks the zip and launches the app with `-XX:AOTMode=on` (through
`JAVA_TOOL_OPTIONS`), which makes the JVM stop if it cannot use the cache. The task unpacks with
the tool a user would use: `ditto` on macOS, `unzip` on Linux, and the `tar.exe` that ships with
Windows. On macOS it unpacks the zip twice, in UTC and in the America/New_York time zone, and
launches the New York copy too.

The cache records the size and modification time of the app jar, and the JVM rejects the cache when
either one changes. On Windows the JVM compares the time to 100 ns. So the build keeps the jar's time
exact from training to the user's disk:

- Before training, and again right before zipping, it sets every jar's time to one fixed value,
  2024-01-01T00:00:00Z (`JarTimes` in `deck/build.gradle.kts`). Gradle compares only file contents,
  so it can reuse a trained cache after the Roast step wrote the same jar with a new time. A fixed
  time keeps that reused cache valid. It is an even second, because a zip keeps a DOS time with
  2-second steps.
- On macOS, Construo copies the jar into `Ciacola.app` with a new time. The package task checks
  that the bundle's jar has the trained jar's bytes, then sets the same fixed time.
- A DOS time has no time zone, and `ditto` and Archive Utility read only that time, unless the entry
  has the Info-ZIP 0x5855 field. The package task adds that field, with the UTC time, to every entry
  of every zip (`buildSrc`, `ZipUnixTimes`). `unzip` and `bsdtar` read the UTC time from the 0x5455
  field that Construo writes.

Measured on an Apple silicon MacBook Pro, from process start until the first frame of the deck
window (median of seven launches each, `deck/build/construo/verify` build):

| Launch | Time |
|---|---|
| Without the AOT cache (`-XX:AOTMode=off`) | 1.10 s |
| With the AOT cache | 0.70 s |

The other platforms were not measured. On macOS the cache trained on the coverage deck is 143 MB
(137 MiB). The whole zip is about 157 MB.

### Windows: the first start after unpacking can be slow

Windows Explorer and PowerShell `Expand-Archive` read only the DOS time and treat it as local time.
They ignore the 0x5455, 0x5855 and NTFS (0x000a) fields. So outside UTC the unpacked jar's time is off
by whole hours, and the JVM starts without the cache. This was measured on Windows 11 in the
W. Europe time zone (UTC+1), with the zip that CI built:

| Unpacked with | Jar time offset | Start with `-XX:AOTMode=on` |
|---|---|---|
| `Expand-Archive` (Windows PowerShell 5.1 and PowerShell 7) | −3600 s | Fails: "timestamp has changed" |
| Explorer (Shell `CopyHere`) | −3600 s | Fails: "timestamp has changed" |
| `tar.exe` (bsdtar) | 0 | Passes |

No zip field fixes this, because these tools read no field that has a time zone. The app repairs the
time itself instead (`ShippedJarTimeRepair`). On Windows, at start, a low-priority background
thread compares the jar with three system properties that the package build passes in
`app/ciacola.json`: the fixed time, the jar's size and its SHA-256. The build takes the size and the
hash from the jar that Roast copies, and the package task checks them against the trained jar. If
only the time differs and the SHA-256 matches, the app sets the time back. The next start then uses
the cache. If the size or the hash differs, or the folder is not writable, the app leaves the jar
alone and logs one line.

So the first start after unpacking with Explorer or `Expand-Archive` outside UTC is slower; later
starts are not. Say this in the release notes, and suggest unpacking with the `tar` that ships with
Windows, which keeps the right time:

```powershell
mkdir Ciacola
tar -xf Ciacola-<version>-windows-x64.zip -C Ciacola
```

### First transitions with the coverage cache

The cache matters most for the first time a deck plays a kind of transition: without it, the JVM
loads, links and interprets that code inside one frame. This was measured with a deck that the
coverage deck does not contain, the bundled `foundation` deck. Each run is a fresh launch of the
packaged app (`deck/build/construo/verify/macosArm64`, Apple silicon, 120 Hz display) that steps
through the deck in Present mode with `-Dciacola.debug.autoAdvanceMs=1500`. The frame times come
from the app's frame-time log. Startup is the time from process start until the first stage frame.

| Launch | Startup | Slowest frame, first transition | Transitions with a frame over 33 ms (of 13) | Dropped frames, all transitions |
|---|---|---|---|---|
| Without the cache (`-XX:AOTMode=off`), run 1 | 2.44 s | 91.6 ms | 5 | 18 |
| Without the cache, run 2 | 1.53 s | 120.6 ms | 6 | 29 |
| Without the cache, run 3 | 1.41 s | 74.0 ms | 4 | 11 |
| With the cache (`-XX:AOTMode=on`), run 1 | 1.08 s | 80.3 ms | 4 | 19 |
| With the cache, run 2 | 1.84 s | 38.7 ms | 1 | 6 |
| With the cache, run 3 | 1.01 s | 39.7 ms | 1 | 3 |

In every run the slowest frame was in the first transition. The medians drop from 1.53 s to 1.08 s
for startup and from 91.6 ms to 39.7 ms for the slowest frame. The cache does not remove the first
stutter completely: the first transition still has one frame of about 40 ms, and one run with the
cache was as slow as a run without it.

## Build a package on your machine

```bash
./gradlew :deck:packageCiacolaMacosArm64
```

Use the target of your machine: `MacosArm64`, `MacosX64`, `WindowsX64`, `LinuxX64` or `LinuxArm64`.
A target builds only on a machine with the same OS and CPU architecture, because the uber jar
holds the native libraries of the machine that builds it, and the AOT cache must be trained there.
The `:deck:checkPackagingHost<Target>` task stops the build early on any other machine.

The task builds the unsigned app, trains the AOT cache, packages
`deck/build/construo/dist/Ciacola-<platform>.zip`, and launches the unpacked app once to check it.
The unpacked app stays in `deck/build/construo/verify/<target>/` (on macOS, in its `utc` and
`new-york` folders).

The macOS targets need Xcode 26 or later to compile the app icon. On Linux without a display, run
the task under `xvfb-run -a`.

macOS blocks unsigned apps that come from the internet. A local build is not quarantined, so it
opens normally on the machine that built it. Windows SmartScreen warns about the unsigned
`ciacola.exe` the first time it runs.

Use `-Pciacola.version=<version>` to set the version. It changes the jar name, and on macOS the
version in the app bundle. macOS bundle versions must be plain numbers, so the build drops a
pre-release suffix such as `-rc.1` from `Info.plist`.

## Release workflows

| Workflow | When it runs | What it does |
|---|---|---|
| `release.yml` | A `v<semver>` tag is pushed | Runs the checks, calls `macos-release-artifacts.yml`, builds the Windows and Linux packages, and attaches all five zips to a draft release. |
| `macos-release-artifacts.yml` | Called by the other two | Checks that the commit is on `main`. Then, on an Apple silicon runner and on an Intel runner, it builds the app with the signing identity, signs it, notarizes it, staples the ticket, and launches the final app. |
| `notarize-macos.yml` | Started by hand | Runs the macOS signing and notarization path for a ref, without a release. Use it before you tag. |
| `package.yml` | Pull requests that change packaging, or by hand | Builds and launches the unsigned app on all five platforms, and uploads each zip as an artifact named `ciacola-<platform>-unsigned`. It needs no secrets. |

| Target | GitHub runner |
|---|---|
| `macosArm64` | `macos-latest` |
| `macosX64` | `macos-15-intel` |
| `windowsX64` | `windows-latest` |
| `linuxX64` | `ubuntu-latest` |
| `linuxArm64` | `ubuntu-24.04-arm` |

The macOS jobs run `.github/scripts/select-xcode.sh`, which selects Xcode 26 or later when the
runner's default Xcode is older.

The macOS release build signs the native libraries inside the jar (Skiko and JNA) before it trains
the AOT cache. The cache records the jar it was trained with, so the jar must not change after
training. `deck/packaging/macos/sign-and-notarize.sh` then signs the runtime and the app bundle
without touching the jar or the cache. The bundle signature seals everything in
`Contents/Resources`, including `Assets.car`.

## Repository secrets

Set these secrets in the repository settings (**Settings → Secrets and variables → Actions**).
The names are the same as in Spectre. Both macOS targets use them. Windows and Linux need none.

| Secret | Value |
|---|---|
| `APPLE_DEVELOPER_ID_P12` | The Developer ID Application certificate and private key, exported as `.p12` and encoded with base64. |
| `APPLE_DEVELOPER_ID_P12_PASSWORD` | The password of the `.p12` file. |
| `APPLE_SIGNING_KEYCHAIN_PASSWORD` | Any strong random password. The workflow uses it for a temporary keychain. |
| `APPLE_DEVELOPER_IDENTITY` | The signing identity name, for example `Developer ID Application: Name (TEAMID)`. |
| `APPLE_NOTARY_API_KEY` | The App Store Connect API key (`AuthKey_<id>.p8`), encoded with base64. |
| `APPLE_NOTARY_API_KEY_ID` | The ID of that API key. |
| `APPLE_NOTARY_API_ISSUER` | The issuer ID of that API key. |

To encode a file with base64 on macOS, run `base64 -i <file> | pbcopy`.

## Make a release

1. Merge everything for the release into `main`. Check that the `Project Build` workflow passed.
2. Optional: run the **Notarize macOS app** workflow on `main` with a version such as
   `1.0.0-rc.smoke`. Download the artifacts and open the apps on an Apple silicon Mac and on an
   Intel Mac.
3. Create and push the tag:

   ```bash
   git tag v1.0.0
   git push origin v1.0.0
   ```

4. Wait for the **Release** workflow to finish. It creates a draft release named
   `Ciacola 1.0.0` with the five zips.
5. Download each zip, open the app, and present a few slides.
6. Write the release notes and publish the draft.

A tag with a pre-release suffix, such as `v1.0.0-rc.1`, creates a draft marked as a pre-release.
