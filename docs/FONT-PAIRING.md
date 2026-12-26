# Font pairing

Ciacola suggests a three-role slide kit: a **Display** font for titles, a **Body** font for
running text, and a **Code** font for code samples. The author locks one or two roles, and the
engine fills in the others. Every score is computed from measured font metrics, with no network
and no randomness except a seed that the caller controls.

The code is in `:deck-core`, package `dev.sebastiano.ciacola.core.fonts.pairing`.

## Entry point

Callers such as the Studio sheets (#39) and the command-line tasks (#40) use `FontPairing`.

```kotlin
val pairing = FontPairing() // the bundled Google Fonts catalog
val locks = mapOf(FontRole.Display to FontAnchor.GoogleFont("Fraunces"))

val kits = pairing.suggest(locks, PairingOptions(PairingRegister.Distinct), limit = 3)

val session = pairing.session(locks, PairingOptions(seed = 7L), history = storedHistory)
val round = session.next()          // round.kit is null when a role has no new companion left
storedHistory = session.history     // keep it, so the next run does not repeat these kits
```

| Type | Purpose |
|---|---|
| `FontAnchor` | A locked font: `GoogleFont(name or folder)`, `LocalFile(file)`, or a ready `Candidate`. |
| `PairingOptions` | The register, `allowSpecialists`, and the shuffle seed. |
| `PairingKit` | One choice per role, with a score, short rationales, and legibility warnings for locked fonts. |
| `FontPairingSession` | A shuffle that never shows the same companion twice for a role. `reset()` starts over. |
| `PairingHistory` | The companions a session has shown. `encode()` and `decode()` store it as plain text. |
| `UnknownFontException` | Thrown when a family is not in the catalog or a file is not a readable font. |

`FontPairingEngine` is the lower-level engine. It takes any list of `PairingCandidate`s, so a
caller can pair from the bundled fonts or a test set instead of the catalog.

## Where the metrics come from

Every candidate carries the metrics of its upright face closest to weight 400:

| Metric | Meaning |
|---|---|
| `xHeightRatio` | x-height divided by cap height. Higher means a more open lowercase. |
| `capWidthRatio` | Mean advance width of `A` to `Z` divided by cap height. Lower means a condensed face. |
| `contrastRatio` | Stroke contrast of `o`, from 0 (all strokes equal) to 1. |
| `serifScore` | How much the stems of `H` and `n` widen at the baseline, from 0 to 1. |
| `subStyle` | Sans, Serif, Slab, Mono, Script, Decorative, or Symbol. |

For catalog families, the catalog generator measured these values once with `FontMetricsExtractor`
and stored them in `google-fonts-catalog.tsv`. For a local file, `FontMetricsExtractor` measures
the file when the author locks it.

## Legibility gates

A gate is a hard rule. A family that fails a gate for a role is never suggested for that role. A
font that the author locks is always used, and the kit lists the gates it fails as warnings.

| Role | Gates |
|---|---|
| All | Basic Latin coverage. Not a symbol or emoji font. |
| Body | Two or more weights. Italics. x-height at least 66% of cap height. Not monospaced. |
| Code | Monospaced. Two or more weights. |
| Body and Code | Only `General` families, unless `allowSpecialists` is set. |

The category of a family decides the last gate:

| Category | Which families |
|---|---|
| `Novelty` | Script, handwriting, and decorative faces, and decorative cuts named Outline, Inline, Shadow, Stencil, Underline, Sketch, Pixel, or 3D. |
| `DisplayOnly` | Families that Google Fonts files under Display first, and small-caps families (names that end in "SC"). |
| `Utility` | Symbol, icon, and emoji faces. |
| `Regional` | Faces without basic Latin coverage. |
| `General` | Everything else. |

`DisplayOnly` families are good titles, so they are suggested for Display with no penalty.
`Novelty` families lose 0.35 when suggested for Display, unless `allowSpecialists` is set.

## How a kit is scored

The score of a kit is the sum of three pair scores (Display–Body, Display–Code, Body–Code) and a
solo score for each suggested font. A locked font has no solo score. The kits are sorted by score,
best first, and equal scores are ordered by family name.

### Pair score

A pair score is symmetric: swapping the two fonts and their roles gives the same value. So the
result does not depend on which role is locked.

- **Display and Body:** `harmony × H + styleDistance × C`.
- **Any pair with Code:** `0.6 × harmony × H + 0.3 × echo × H`.
- **Same family in two roles:** add the register's same-family value.

The parts are:

- `harmony` is 1 when the two x-height ratios match and falls to 0 at a difference of 0.12. Close
  x-heights let a title and its text sit well together at different sizes.
- `styleDistance` is 1 when the sub-styles differ, for example a serif title over sans text.
  Otherwise it is `2 × Δcontrast + 1.5 × ΔcapWidth + ΔserifScore`, capped at 1.
- `echo` is `1 − shapeDistance`, with the same contrast, width, and serif formula. A code face
  that echoes the text faces fits the kit. It also stops one code font from winning every kit.

`H` and `C` come from the register (see below).

### Solo score

The solo score rates a font for its role, alone:

| Role | Points |
|---|---|
| Display | +0.1 with a weight of 700 or more. −0.35 for a `Novelty` family. −0.1 for a monospaced face. |
| Body | Up to +0.15 for an open x-height, up to +0.1 for low stroke contrast, up to +0.05 for many weights. Up to −0.4 when the capitals are narrower than 0.8 of the cap height: condensed text is hard to read on a slide. |
| Code | Up to +0.1 for an open x-height, +0.05 for italics, up to +0.05 for many weights. |

Every role then adds:

- the register's variable-font bonus, when the family is variable;
- the register's overuse weight multiplied by the family's overuse (see below);
- in later shuffle rounds only, a jitter from 0 to 0.08 derived from the seed.

### Registers

The register sets the weights. **Balanced** is the default.

| Register | Harmony `H` | Contrast `C` | Same family | Overuse | Variable bonus |
|---|---|---|---|---|---|
| Familiar | 0.6 | 0.1 | +0.1 | +0.35 | 0.08 |
| Balanced | 0.5 | 0.3 | −0.1 | −0.25 | 0.10 |
| Distinct | 0.35 | 0.5 | −0.3 | −0.5 | 0.12 |

Familiar rewards popular families. Balanced and Distinct push them down and reward stronger
contrast between title and text.

**Overuse** runs from 0 (fresh) to 1 (seen everywhere). For a catalog family, it comes from its
rank on fonts.google.com: 1 for rank 1, falling along a square curve to 0 at rank 300. A short
built-in list of well-known defaults sets a floor, so Roboto, Inter, and similar families stay
overused even without a rank. Families below rank 300 all have an overuse of 0.

## Search

With one open role, the engine scores every eligible family. With two open roles, it keeps the
best 24 families for each role (by solo score plus the pair scores with the locked fonts) and
scores every combination of the two lists. On the full catalog of 2,049 families, one request took
about 3 to 10 ms in a test run on a desktop machine.

## Shuffle and history

`FontPairingSession.next()` returns the best kit whose open roles hold companions that no earlier
round has shown. The first round has no jitter, so it is the plain best kit. Later rounds add the
seeded jitter, so kits of nearly equal quality come out in a different order for each seed. The
same seed and the same history always give the same rounds.

A new session with an empty history starts again from the best kit. To avoid offering the same
kits every time Studio opens the sheet or a command runs, keep `session.history` and pass it to
the next session. The new session skips every companion in the history and continues the round
count, so its first kit is also jittered. When a role runs out of companions, `next()` returns a
round with no kit and lists the exhausted roles. `reset()` clears the history.

## Studio sheets

Studio has two sheets that use this engine and the Google Fonts catalog. Both open from the Font
picker in Deck Theme → Type and in Design → Text.

- **Pair Fonts** locks the picker's role (Display for the `title` role) to the font that the picker
  shows. The author can lock one or two roles. The sheet shows four kits as sample slides with a title,
  body text and code. The live audition shows the current slide when it has text in all three roles.
  Otherwise it shows the sample slide. A locked font keeps the name that the deck declares. Shuffle adds the shown companions to the history, so the next four are new. A change to a
  lock or to the style range starts a new history. `Use pairing` sets the theme's Display, Body and
  Code roles (see `GoogleFontDeckEdit.ROLE_STYLES`) in one undo step. It does not set a locked role
  whose font nobody changed in the sheet, so a style of that role with its own font keeps it. A font
  that the author picks for a role goes to every style of the role. `codeCompact` gets no font of its
  own and uses the font of `code`, unless a text in the deck has the `codeCompact` style.
  After a change to a lock, the style range or Shuffle, `Use pairing` waits for the new suggestions.
- **Browse Google Fonts** searches the offline catalog by text, category, variable fonts and
  multi-axis fonts. `Add` embeds a family and, from a picker, sets the picker to it in one undo
  step. `Pair…` opens Pair Fonts with that family locked. Tab reaches both actions of the active row.

The deck can declare a family without files that load. It can be a system font, or a font file can be
missing or broken. For such a family, Browse Google Fonts shows `Add files`, and `Use pairing` adds the
files of the families that it sets. The new files replace the old declaration in the same undo step. A
face that still loads stays when the new files have no face for its weight and slant.

The previews use the deck renderer. A candidate family loads from the app's font cache through
`DocumentRenderConfig.extraFontDirs`, so nothing is written to the deck until the author applies
a choice. The sheet state (`PairFontsState`, `BrowseFontsFilter`) is in
`dev.sebastiano.ciacola.core.fonts.sheets` and has no UI in it.

## Known limits

- The catalog has no stroke contrast or serif score for 13 of its 1,148 Latin text families, and
  for more display and handwriting faces (counted when the catalog was generated). The engine reads a missing value as 0, so these families
  can look closer to a sans face than they are. Filling the gaps needs extractor work and a new
  run of the catalog generator.
- Fonts with CFF outlines (`.otf` files without a `glyf` table) get no contrast or serif score.
- `subStyle` has 7 values, not the 12 archetypes that #35 describes.
