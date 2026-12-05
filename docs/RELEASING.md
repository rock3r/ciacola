# Releasing Ciacola

Ciacola ships as a signed and notarized macOS app for Apple silicon (arm64). A release starts
when someone pushes a `v<semver>` tag. GitHub Actions then builds the app, signs it, sends it to
Apple for notarization, and attaches it to a draft GitHub release. A person reviews the draft and
publishes it.

## What the package contains

[Construo](https://github.com/fourlastor-alexandria/construo) builds the package, and
[Roast](https://github.com/fourlastor-alexandria/roast) is the native launcher inside it.

| Part | Where it is in `Ciacola.app/Contents` | Notes |
|---|---|---|
| Launcher | `MacOS/ciacola` | Roast. It reads `MacOS/app/ciacola.json` and starts the JVM. |
| Runtime | `MacOS/runtime` | JetBrains Runtime 25.0.3, reduced with jlink to the modules the app needs. |
| App jar | `MacOS/Ciacola-macos-arm64-<version>.jar` | The Compose uber jar for macOS arm64. |
| AOT cache | `MacOS/ciacola.aot` | The JDK AOT cache. See the next section. |
| Icon | `Resources/Ciacola.icns` | From `deck/packaging/macos/Ciacola.icns`. |

In the signed release, the runtime, jar, config and AOT cache move to `Contents/Resources`, and
symlinks with the same names stay in `Contents/MacOS`. Apple's code signing needs this layout.

The JetBrains Runtime version, build and SHA-256 checksum are pinned in `deck/build.gradle.kts`.
Change all three together.

## The AOT cache

The JDK AOT cache ([JEP 483](https://openjdk.org/jeps/483) and
[JEP 514](https://openjdk.org/jeps/514)) stores classes that are already loaded and linked. With
it, the app starts faster. The launcher passes `-XX:AOTCache=ciacola.aot` to the JVM.

The `:deck:trainAotCacheMacosArm64` task creates the cache with a real run of the app:

1. It copies the Roast payload (runtime, jar and config) to a scratch folder.
2. It starts the app with the same class path and JVM options as the launcher.
3. The app opens the `jewel-talk-2024` deck, enters Present mode, steps through every beat, and
   quits. The JVM writes the cache when the app quits.

The run opens real windows and takes about two minutes. It uses a scratch home folder
(`-Dciacola.home.dir`), so it does not change the preferences, logs or recovery files of the
machine that builds it. Use `-Pciacola.aot.deck=<deck id>` to train with a different bundled deck.

The training run fails the build if the app exits with an error, if it runs for more than ten
minutes, or if it does not write the cache. A build never ships an old cache.

A cache is valid only for the exact runtime and jar that created it. If the cache does not match
at startup, the JVM prints a warning and starts without it. The app still works, but it starts
more slowly. The `:deck:verifyMacosArm64Package` task catches this before a release: it unpacks
the zip and launches the app with `-XX:AOTMode=on`, which makes the JVM stop if it cannot use the
cache.

Measured on an Apple silicon MacBook Pro, from process start until the first frame of the deck
window (median of seven launches each, `deck/build/construo/verify` build):

| Launch | Time |
|---|---|
| Without the AOT cache (`-XX:AOTMode=off`) | 1.10 s |
| With the AOT cache | 0.70 s |

The cache adds about 130 MB to the app and about 31 MB to the zip. The whole zip is about 150 MB.

## Build the package on your Mac

```bash
./gradlew :deck:packageCiacolaMacosArm64
```

This task builds the unsigned app, trains the AOT cache, packages
`deck/build/construo/dist/Ciacola-macos-arm64.zip`, and launches the unpacked app once to check
it. The unpacked app stays in `deck/build/construo/verify/macosArm64/Ciacola.app`.

macOS blocks unsigned apps that come from the internet. A local build is not quarantined, so it
opens normally on the machine that built it.

Use `-Pciacola.version=<version>` to set the version in the app bundle. macOS bundle versions must
be plain numbers, so the build drops a pre-release suffix such as `-rc.1` from `Info.plist`.

## Release workflows

| Workflow | When it runs | What it does |
|---|---|---|
| `release.yml` | A `v<semver>` tag is pushed | Runs the checks, calls `macos-release-artifacts.yml`, and attaches the zip to a draft release. |
| `macos-release-artifacts.yml` | Called by the other two | Checks that the commit is on `main`, builds the app with the signing identity, signs it, notarizes it, staples the ticket, and launches the final app. |
| `notarize-macos.yml` | Started by hand | Runs the signing and notarization path for a ref, without a release. Use it before you tag. |
| `package-macos.yml` | Pull requests that change packaging, or by hand | Builds and launches the unsigned app. It needs no secrets. |

The release build signs the native libraries inside the jar (Skiko and JNA) before it trains the
AOT cache. The cache records the jar it was trained with, so the jar must not change after
training. `deck/packaging/macos/sign-and-notarize.sh` then signs the runtime and the app bundle
without touching the jar or the cache.

## Repository secrets

Set these secrets in the repository settings (**Settings → Secrets and variables → Actions**).
The names are the same as in Spectre.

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
   `1.0.0-rc.smoke`. Download the artifact and open the app on another Mac.
3. Create and push the tag:

   ```bash
   git tag v1.0.0
   git push origin v1.0.0
   ```

4. Wait for the **Release** workflow to finish. It creates a draft release named
   `Ciacola 1.0.0` with `Ciacola-1.0.0-macos-arm64.zip`.
5. Download the zip, open the app, and present a few slides.
6. Write the release notes and publish the draft.

A tag with a pre-release suffix, such as `v1.0.0-rc.1`, creates a draft marked as a pre-release.

## Not covered yet

- Intel Macs, Windows and Linux. Each needs its own runtime download and its own AOT training
  run on that platform. The Windows icon (`deck/packaging/windows/Ciacola.ico`) and the Linux
  icons (`deck/packaging/linux/`) are already in the repository, and the Compose
  `nativeDistributions` block uses them.
- The Icon Composer file `deck/packaging/macos/Ciacola.icon` is in the repository, but the build
  does not compile it to `Assets.car` yet. The app uses `Ciacola.icns`.
