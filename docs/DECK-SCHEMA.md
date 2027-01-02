# Ciacola `.deck.json` Schema Reference (Format v1)

This document is the authoritative schema reference for `<deckId>.deck.json` files (`CURRENT_DECK_FORMAT_VERSION = 1`), derived from `DeckDocumentModels.kt`, `EffectDeclarations.kt`, `CurveEvaluator.kt`, and `AllDocumentDecks.desktop.kt`.

---

## 1. Root `DeckDocument`

```json
{
  "format": 1,
  "id": "my-talk",
  "title": "My Talk Title",
  "stage": { "width": 1920, "height": 1080 },
  "themes": { "dark": { ... }, "light": { ... } },
  "defaultTheme": "dark",
  "fonts": [ ... ],
  "palettes": { "highlight": { ... } },
  "loopPeriodsMs": { "shaders.trippyKaleidoscope/time": 12000 },
  "slides": [ ... ]
}
```

| Field | Type | Default | Notes |
|---|---|---|---|
| `format` | `Int` | required | Must be `1`. A deck without it does not open. Newer format versions open read-only. |
| `id` | `String` | required | Deck identifier; matches `<deckId>.deck.json` and `<deckId>.assets/`. A renamed deck file keeps its id. Images and fonts then use `<file name>.assets/` when it exists, and `<deckId>.assets/` when it does not. |
| `title` | `String` | `""` | Human-readable deck title shown in Studio App Bar & Presenter View. |
| `stage` | `StageSize` | `{"width":1920,"height":1080}` | Logical stage coordinate space in pixels. |
| `themes` | `Map<String, DeckThemeSpec>` | `{}` | Named themes (typically `"dark"` and `"light"`). |
| `defaultTheme` | `String?` | `null` | Key in `themes` used by default when opening/rendering. Without it, the first theme is the default. |
| `fonts` | `List<DeckFontDeclaration>` | `[]` | Bundled or system font declarations with fallback families. |
| `palettes` | `Map<String, SlidePaletteSpec>` | `{}` | Optional per-slide palette presets referenced by `slide.palette`. |
| `loopPeriodsMs` | `Map<String, Long>` | `{}` | Loop clock periods in ms (`"<specimenRef>/time"` or `"<slideId>/<nodeId>/<name>"`). |
| `loopConfigs` | `Map<String, LoopConfigSpec>` | `{}` | Optional per-loop `{ pauseMs, iterations, start }` overrides (`0 <= pauseMs < periodMs`). `iterations` is the number of passes: `1` or more, or `0` to play without end. Without it, the loop plays as often as its specimen says. `start` is `{ after, beat, delayMs }`: the loop starts `delayMs` after its anchor. `delayMs` must be between 0 and 600000 (10 minutes). `after` is `"slide"` (default: when the slide starts to appear, the original timing), `"transition"` (when the incoming transition ends), or `"beat"` (when beat `beat` is reached, at its click; `beat` is 0-based, so Studio shows it as Build Step `beat + 1`). Before its start the loop holds its first frame. Stills (image export, PDF, thumbnails) do too, but they have no clock and ignore `delayMs`: from the anchor on they show the loop a quarter of the way through its period. A shared loop carried over from the previous slide keeps running. |
| `motionBlur` | `Double?` | `null` | Blurs what moves fast, along its way. The value says how long the shutter is open, as a part of 1/60 second: more than 0 and at most 1. `0.5` is a good start. Without it, everything is sharp. See [Motion blur in the show](USER-GUIDE.md#motion-blur-in-the-show). Lint: `MOTION_BLUR_INVALID` (an error; a value out of range, and the deck has no motion blur). |
| `slides` | `List<SlideSpec>` | `[]` | Ordered list of slides in the deck. |

### `DeckThemeSpec` & `SlidePaletteSpec`

- `DeckThemeSpec`:
  - `preset`: `"stageDark"` (default), `"stageLight"`, or `"keynoteLight"`. The two light presets are the same.
  - `codeScheme`: optional `String?` bundled syntax color scheme id (e.g. `"intellij-islands-dark"`, `"intellij-light"`, `"github-dark"`, `"github-light"`; `null` = preset default)
  - `customCodeScheme`: optional embedded `CodeSchemeSpec?` representing an object-form syntax scheme (`id`, `name`, `appearance`, `background`, `foreground`, optional `selectionBackground`/`lineHighlightBackground`/`lineNumberForeground`/`diffInserted`/`diffDeleted`/`diffChanged`, `tokens` map of object-form `CodeTokenStyleSpec` entries `{ fg, bg, bold, italic, underline, strikethrough }` including optional `"functionDeclaration"`, and optional `source` metadata — without `format`/`version` wrapper fields or string-shorthand token values). Uses CSS `#RRGGBB` / `#RRGGBBAA` hex channel order (matching `*.scheme.json` v1), whereas `DeckThemeSpec.colors` uses Compose `#RRGGBB` / `#AARRGGBB`.
  - Code scheme resolution precedence: `customCodeScheme` > `codeScheme` > preset default (`"intellij-islands-dark"` for dark presets, `"intellij-light"` for light presets), with explicit `colors` overrides (`codeBackground`/`code.background`, `codeForeground`/`code.foreground`, `code.keyword`, `code.string`, `code.comment`, `code.number`, `code.constant`, `code.type`, `code.functionDeclaration`, `code.functionCall`/`code.function`, `code.property`, `code.annotation`, `code.attribute`, `code.tag`, `code.operator`, `code.preprocessor`, `code.punctuation`, `code.invalid`) layered on top.
  - Validation lint codes on `DeckThemeSpec`: `UNKNOWN_CODE_SCHEME` (unrecognized `codeScheme` when `customCodeScheme` is absent), `INVALID_CUSTOM_CODE_SCHEME` (blank `id`/`name`, unknown `appearance`, or invalid CSS hex color), and `UNKNOWN_CODE_SCHEME_TOKEN` (warning for unrecognized key in `customCodeScheme.tokens`).
  - The deck check (Check Deck in Studio, and `lint`) also warns about names that the renderer replaces: `UNKNOWN_THEME_PRESET` (the theme is dark), `UNKNOWN_COLOR` (the element is not drawn, or in a default color), `UNKNOWN_TEXT_STYLE` (the text is drawn as body text) and `UNKNOWN_CODE_LANGUAGE` (the code is highlighted as Kotlin). It does not check the parameters of specimens or the `overrides` of a reprise.
  - `colors`: `Map<String, String>` (Compose hex `#RRGGBB` or `#AARRGGBB`, e.g. `accent`, `background`, `border`, `chipBackground`, `codeBackground`, `codeForeground`, `danger`, `elevatedSurface`, `foreground`, `muted`, `onAccent`, `positive`, `secondary`, `subtle`, `surface`, `warning`). Any other name defines a new token, which the elements of the deck can use, e.g. `"stampFill": "#FF4D2E"`. The names `transparent`, `black` and `white` work without a definition.
  - `typography`: `Map<String, TextStyleOverride>` (`font`, `size`, `weight`, `italic`, `color`, `lineHeight`, `tracking`, `align`, `axes`)
  - `motion`: `ThemeMotionDefaults?` (`durationMs`, `curve`, `transition`). `durationMs` and `curve` are the defaults of `change` builds and of slide transitions. Enter, exit and emphasis builds use the defaults of their effect instead. `transition` is the transition of slides that set none.
- `SlidePaletteSpec`:
  - `canvas`, `ink`, `mutedInk`, `accent`, `surface`, `border` (all optional `String?` hex or theme token)

### Bundled Fonts (`BundledFontCatalog`)

Text without a `font` uses `Inter`, and code uses `JetBrains Mono`. A deck does not have to declare them for that.

Bundled families available in `deck/src/desktopMain/resources/fonts/`:
- `Inter` (weights 100..900)
- `JetBrains Mono` (weights 100..800, normal & italic)
- `Hanken Grotesk` (variable `wght`, normal & italic)
- `Google Sans` (variable `GRAD`, `opsz`, `wght`, normal & italic)
- `Plus Jakarta Sans` (variable `wght`, normal & italic)
- `Montserrat` (variable `wght`, normal & italic)
- `Fredoka` (variable `wdth`, `wght`)
- `Assistant` (variable `wght`)
- `Roboto` (variable `wdth`, `wght`)
- `Nanum Pen Script` (weight 400)
- `Noto Emoji` (variable `wght`, emoji role)

### Deck-embedded fonts

A deck can carry its own font files. Put them in the deck's assets folder, next to the deck file,
and declare each face in `fonts`:

```text
talk.deck.json
talk.assets/fonts/Display-Regular.ttf
```

```json
{ "family": "Display", "src": "fonts/Display-Regular.ttf", "weight": 400 }
```

Studio and the CLI (`render-slides`, PDF and video export, and the lint backdrop renderer) look up
`src` in this order: `<file name>.assets/`, `<deckId>.assets/`, the deck folder, the last two
places under `-Dciacola.decks.dir`, and then the app's bundled fonts. The file name is the deck file's
name without `.deck.json`. It differs from the deck `id` only after a rename. A `src` that
contains `..` is rejected, so a deck cannot read a file outside these folders. If no file is found,
text falls back to the default family, and lint reports a `FONT_FILE_NOT_FOUND` warning that names
the `src` and the deck folder.

A character that the font of a text does not have is drawn in a font of the computer. If the computer has
no font for it either, the slide shows an empty box, and lint reports a `NO_FONT_FOR_CHARACTERS`
warning. The result can differ between computers. To be sure, embed a font that has the characters in the deck.

A declaration has these fields: `family` (required), `src`, `weight` (1..1000), `italic`, `variable`
and `system` (all three default to `false`), `fallback`, and `role` (only `"emoji"`). Every font
needs a `src`, except a font of the computer. That one has `system: true`, no `src`, and a `fallback`
to a declared family with a `src`, for computers that do not have the font:

```json
{ "family": "Oscine", "system": true, "fallback": "Inter" }
```

Google Fonts families are embedded the same way, one folder per family. The embedder in deck-core
(`GoogleFontEmbedder`) copies the unmodified `.ttf` files and the family's license file
(`OFL.txt`, or `LICENSE.txt` for Apache families) into `<deckId>.assets/fonts/<slug>/`, where
`<slug>` is the family's folder name in the `google/fonts` repository:

```text
talk.assets/fonts/bitter/Bitter[wght].ttf
talk.assets/fonts/bitter/Bitter-Italic[wght].ttf
talk.assets/fonts/bitter/OFL.txt
```

```json
{ "family": "Bitter", "src": "fonts/bitter/Bitter[wght].ttf", "variable": true },
{ "family": "Bitter", "src": "fonts/bitter/Bitter-Italic[wght].ttf", "italic": true, "variable": true }
```

To embed families from a script, use `scripts/ciacola-cli font-embed --deck=<id|path>
--display=<family> --apply-theme` (Gradle: `:deck:fontEmbed`). It writes the deck in canonical
form. `font-search` and `font-pair` find and pair families first. See "Fonts from the command line"
in [USER-GUIDE.md](USER-GUIDE.md).

Keep the license file with the fonts when you share the deck. The embedder downloads with no API
key, from jsDelivr first and `raw.githubusercontent.com` second, at the commit that the offline
catalog was generated from. It keeps a checked copy in the app cache folder (`fonts/<slug>/`), so
the next deck that uses the family needs no download.

The embedder never overwrites a folder that is already in the deck. If `fonts/<slug>/` holds
different files, it uses `fonts/<slug>-<revision>/`, where `<revision>` is the first eight
characters of the catalog commit. An embedded family replaces every declaration that names the
same family with different case or spacing, such as `JetBrainsMono` for `JetBrains Mono`. The same
edit renames every reference to the old spelling, so theme roles, text, fallbacks and Font cycles
keep working.

Validation reports `UNKNOWN_FONT` for a family the deck does not declare. A deck with an empty
`fonts` list gets no such error. The check covers theme roles,
text, inline runs, glyph particles (`particles.look.font`), and those same node fields when a
`change` build sets them. Studio does not let you remove a font family that one of these still
uses. The same applies to a `fontCycle` effect's `fonts`, a system font's `fallback`, and a face
with `role: "emoji"` while the deck draws any text. Charts, tables, code, connectors and specimens
have no font field: they use theme typography roles.

Charts and tables use the `body` role. They take its `font` and its `axes`, and keep their own text
sizes, weights and colours. Table rows stay regular and table headers stay bold, so a `wght` axis on
the role does not change them. Chart axis labels set no weight, so they follow `wght`. When
the theme sets no `body` font, tables use the built-in Inter and charts use the default font of the
computer.

---

## 2. `SlideSpec` & `BeatSpec`

```json
{
  "id": "s01",
  "title": "Opening Hook",
  "skipped": false,
  "palette": null,
  "background": "#0B0D12",
  "beats": [
    { "notes": "Welcome everyone.", "autoAdvanceMs": null },
    { "notes": "Reveal the key insight.", "stagger": { "ms": 60, "order": "readingOrder" } }
  ],
  "nodes": [ ... ],
  "transition": { "type": "magicMove", "durationMs": 550 }
}
```

| Field | Type | Default | Notes |
|---|---|---|---|
| `id` | `String` | required | Unique slide ID across the document. |
| `title` | `String?` | `null` | Plain slide title used in Overview, Timeline, Studio, and Presenter View. |
| `skipped` | `Boolean` | `false` | Skipped slides are omitted from Show Mode, Overview, and video export. |
| `palette` | `String?` | `null` | Optional key in root `palettes`. |
| `background` | `Fill?` | `null` | Overrides theme `background` for this slide. |
| `beats` | `List<BeatSpec>` | `[{}]` | Beats count from 0 in the file. Studio counts from 1: beat 0 is Build Step 1. |
| `nodes` | `List<NodeSpec>` | `[]` | Top-level scene graph nodes (painted in order). |
| `transition` | `TransitionSpec?` | `null` | Outgoing transition from this slide to the next non-skipped slide. Without it, the theme's `motion.transition` plays, or else a `dissolve`. Lint warning `TRANSITION_ON_LAST_SLIDE`: the last slide has no next slide. |
| `reprise` | `String?` | `null` | Id of a hub slide this slide shows again (see [Zoom navigation](#zoom-navigation)). |
| `overrides` | `Map<String, Object>` | `{}` | Reprise only: JSON merge patches applied to the hub's nodes by id, e.g. `{ "toBasics": { "opacity": 0.4 } }` to dim a visited thumbnail. For a particle system, an override also wins over what the system reads from the hub (see **Across slides** under Particle systems). |

`BeatSpec` fields: `notes: String?`, `phases: Phases?` (`exit`, `move`, `enter` each `Timing?`), `stagger: Stagger?`, `autoAdvanceMs: Int?`.

### Zoom navigation

PowerPoint's Summary and Section Zoom, with a scripted visiting order (design note: [`ZOOM-NAVIGATION.md`](ZOOM-NAVIGATION.md); example: [`docs/decks/zoom-navigation.deck.json`](decks/zoom-navigation.deck.json)):

1. A **hub** slide holds `zoom` nodes, one per section (see the `zoom` payload below).
2. The hub's transition is `{ "type": "zoom", "via": "toBasics" }`: the hub scales and moves so the zoom node's thumbnail grows to fill the stage while the section's first slide fades up inside it.
3. The section's last slide returns with `{ "type": "zoom", "direction": "out", "via": "toBasics" }`: the slide shrinks back into the same thumbnail on the next slide.
4. That next slide is a **reprise**: `{ "id": "hub-2", "reprise": "hub", "overrides": { ... }, "transition": { "type": "zoom", "via": "toAdvanced" } }`. It shows the hub exactly as it rests on the hub's last beat, with `overrides` merged on by node id, under its own id, title, notes and transition: enter, exit, emphasis and change builds are settled into the nodes (exited nodes stay gone), while specimen tracks, clip playback and particle simulations carry on as they stand at that beat. A particle system shows the moment it has reached on the hub's last beat, with the texts and nodes it follows there. The reprise arrives already settled, has a single beat, and takes its background and palette from the hub unless it sets its own.

A section without a return simply has an ordinary transition into whatever follows. Going back rests on the previous beat at once, like every backward step; only a backward video export plays the zoom in reverse. Reduced motion turns the zoom into the short dissolve, as does a `via` node without an explicit frame. Lint errors: `REPRISE_UNKNOWN`, `REPRISE_CHAIN` (a reprise of a reprise), `REPRISE_HAS_NODES`, `REPRISE_OVERRIDE_INVALID` (an override that gives an invalid node, so it is ignored) and `ZOOM_TARGET_UNKNOWN` (missing or skipped target). Warnings: `REPRISE_OVERRIDE_UNKNOWN` (an override for a node the hub doesn't have), `ZOOM_VIA_UNKNOWN` (`via` isn't a top-level zoom node with an explicit, non-empty frame on the hub side), `ZOOM_VIA_ROTATED` (the `via` node is rotated or mirrored where the zoom flies through it, which a rectangle can't follow), `ZOOM_VIA_HIDDEN` (the `via` node isn't on screen at the beat the hub is shown, including a node with an enter build on an ordinary hub that a zoom out arrives at before its entrance), `ZOOM_TARGET_MISMATCH` (the zoom-in's next slide isn't the node's target), `ZOOM_RETURN_MISSING` (an entered section never comes back to its hub; expected for a last section like an appendix) and `TRANSITION_UNKNOWN_DIRECTION` (only `in`, the default, and `out`).

In Studio, the inspector's Zoom section edits a zoom node's Target, Shows (first or last beat) and Background. The Animate tab's zoom transition picks the node to fly **Through** and, on a zoom in, toggles **Return to hub after this section**, which inserts a `<hub>-return` reprise after the section and sets the section's last slide to zoom out through the same node (turning it off removes both). Both are undoable. Overview badges reprise cards "Return to <hub title>", and the Presenter notes header shows "Zooms into <next slide title>" or "Returns to <hub title>" for a slide that leaves by a zoom.

---

## 3. `NodeSpec` & Payloads

Every `NodeSpec` has `id: String` (unique within the slide, also among the children of containers) and **exactly one** payload object (`text`, `code`, `shape`, `image`, `connector`, `specimen`, `stack`, `row`, `column`, `loupe`, `particles`, `zoom`, `chart`, `mark`, or `table`).

A node may also carry `name: String?`, the author's name for the element (`"name": "Key line"`). Studio shows it in the Layers tree, and wherever else it names the element, instead of the name it makes from the content. A blank or missing `name` falls back to that content name. Studio writes it with the Layers tree's **Rename** (`Shift+F6`). It is not an id: it need not be unique, and nothing refers to a node by its name.

Common layout/transform properties on `NodeSpec`:
- `frame`: `{ "x": 128, "y": 240, "w": 1664, "h": 420 }` (any field nullable for flow sizing inside `row`/`column`/`stack`)
- `align`: the place inside a parent `stack`, or on the slide for a top-level node. The default is `"topStart"`, or the `alignItems` of the `stack`. A `frame.x` or `frame.y` wins over it. It does nothing on a child of a `row` or `column`: use `alignItems` of the container. Lint warning: `ALIGN_IN_ROW_OR_COLUMN`. (`"topStart"`, `"topCenter"`, `"topEnd"`, `"centerStart"`, `"center"`, `"centerEnd"`, `"bottomStart"`, `"bottomCenter"`, `"bottomEnd"`)
- `weight`: `Double?` (flex weight inside `row` or `column`). It sets the child's share of the width in a `row`, or of the height in a `column`. A `frame.w` or `frame.h` on that axis does not change the share: the child draws at its own size, centred in it.
- `offset`: `{ "x": 0, "y": 0 }`
- `opacity`: `Double` from 0 to 1 (default `1.0`). Any other value is a load error.
- `rotation`: `Double` (degrees, default `0.0`)
- `scale`: `Double` (uniform) or `{ "x": 1.0, "y": 1.0 }`
- `origin`: `{ "x": 0.5, "y": 0.5 }` (normalized pivot for `scale` and `rotation`, default center; it also holds while a `change` build animates them, so `{ "x": 0, "y": 0.5 }` shrinks left-aligned text towards its left edge, see [Recipes](#recipes-moving-off-stage-and-scaling-from-an-edge))
- `interactive`: `"pointer"` or `"keyboard"` (the specimen captures the keyboard). Only a `specimen` takes it. Anything else is a load error.
- `repeat`: draws copies of the node behind it, in a line or a grid (see [Repeater copies](#repeater-copies-repeat))
- `builds`: `List<Build>` (mutations/animations at a beat of the slide, from 0). A beat that the slide does not have is a load error. A `change` on beat 0 does not animate (lint warning `BEAT_ZERO_BUILD_SNAPS`). An `enter` on beat 0 of the first slide does not animate either (`FIRST_SLIDE_BEAT0_ENTER`).

### Shared Styling Types

- **Color strings**: `#RRGGBB`, `#AARRGGBB`, or a theme/palette token name (e.g. `"accent"`, `"foreground"`, `"elevatedSurface"`). `"@ink"`, `"palette.ink"` and `"@palette.ink"` all mean `"ink"`. Themes, palettes, fills, strokes and text also read `#RGB`, `#ARGB`, `rgb(...)` and `rgba(...)`. The colour `args` of effects and the `colors` of a `repeat` do not.
- **`Fill`**:
  - Solid string: `"#171B24"` or `"surface"`
  - Gradient: `{ "gradient": { "type": "linear"|"radial", "angle": 45, "center": {"x":0.5,"y":0.5}, "radius": 0.8, "stops": [{"at":0.0,"color":"#..."},{"at":1.0,"color":"#..."}] } }`
    - `angle` (`linear` only) is in degrees: `0` goes from bottom to top, `90` from left to right, and `180` (default) from top to bottom.
    - `center` and `radius` (`radial` only): the default center is the middle. `radius` is a part of the longer side. Without it, the radius is half the diagonal.
    - An `at` below 0 is drawn at `0`, and one above 1 at `1`. Lint does not report it.
  - Image: `{ "image": { "src": "backdrop.png", "fit": "cover", "tint": "#..." } }`. `fit` takes the same names as an `image` node. The default is `"cover"`, and `"fill"` for a `shape`. Any other name is drawn as `"contain"`, not as the default (lint warning `UNKNOWN_LAYOUT_NAME`). The `lensFill` of a loupe does not draw an image.
- **`PaddingSpec`**: uniform number `24` or `{ "left": 24, "top": 16, "right": 24, "bottom": 16 }` (also accepts `"horizontal"` / `"vertical"` on decode). A negative side is drawn as `0`. Lint error: `NEGATIVE_PADDING`.
- **`StrokeSpec`**: `{ "color": "border", "width": 2.0, "dash": [8, 6], "cap": "round", "join": "round" }`. `width` defaults to `1`. `cap` is `"round"` (default), `"butt"` or `"square"`. `join` is `"round"` (default), `"miter"` or `"bevel"`. `dash` lists dash and gap lengths in turn. A list with an odd number of lengths is used twice, as in SVG.
- **`SurfaceSpec`**: `{ "fill": ..., "stroke": ..., "cornerRadius": 16, "padding": 24 }`. A `cornerRadius` below 0 is drawn as `0`. Lint error: `NEGATIVE_CORNER_RADIUS`.
- **Layout names**: `align` (also of a text), `alignItems`, `justify` and an image `fit` are case-insensitive. The `fit` of `code` is case-sensitive. Any other name, such as `"space-between"` or `"flex-end"` from CSS, is replaced by another one. Lint warning: `UNKNOWN_LAYOUT_NAME`. The warning says what is drawn. It also reads the values that a `change` build or an override of a reprise sets.

### Payload Reference

1. **`text` (`TextPayload`)**:
   - `value`: `"Plain text"` or array of `TextRun` objects (`{ "text": "...", "font": ..., "size": ..., "weight": 700, "italic": true, "color": "accent", "tracking": ..., "underline": true, "strike": true, "baselineShift": ..., "background": "#...", "axes": { "wdth": 85 } }`)
   - `style`: theme typography role (e.g. `"hero"`, `"title"`, `"heading"`, `"subheading"`, `"body"`, `"bodyEmphasis"`, `"callout"`, `"caption"`, `"eyebrow"`, `"cardTitle"`, `"cardBody"`, `"stamp"`, `"headline"`, `"code"`, `"codeEmphasis"`, `"codeCompact"`), or any other name that the theme's `typography` defines. `"subtitle"` means `"heading"`, and `"label"` means `"caption"`. A text without `style` is drawn with the body style of the preset, and the theme's own `body` values do not apply to it.
   - `font`, `size`, `weight`, `italic`, `color`, `lineHeight`, `tracking`, `align` (`"start"|"center"|"end"|"justify"`), `surface`, `axes`, `morph` (`{ "by": "word"|"character"|"line"|"paragraph", "pruneStopwords": true, "phases": ..., "stagger": ..., "digits": "odometer" }`)
   - `layout`: how the frame relates to the text, as in Keynote. `"area"` (the default when the key is absent) is a fixed box: the text sits inside `frame.w` × `frame.h`. `"box"` is a text box: its height always follows the text, so `frame.h` is ignored. Its `frame.w` is the wrap width; without `frame.w` the text box is one line as wide as its text. Lint: `INVALID_TEXT_LAYOUT` for other values.
   - `verticalAlign`: where the text sits vertically inside a text area: `"top"` (the default), `"middle"` or `"bottom"`. A text box ignores it, because its height follows the text. A `change` build or a `magicMove` that changes it moves the text evenly to its new place. Lint: `INVALID_TEXT_VERTICAL_ALIGN` for other values.
   - `autofit`: `true` turns on "Shrink text to fit" for a text area. The text renders smaller until it fits the frame height. It never grows above its authored size, and the stored size does not change. The text also fits while it animates: a build uses the frame of the text, and a text morph fits each side to its own frame. Absent means off. A text box ignores it.
   - Note: Multi-line text should explicitly set `lineHeight >= size * 1.15` to avoid collapsed lines. A `lineHeight` below 0 is ignored. Lint errors, also for theme `typography` roles: `NEGATIVE_LINE_HEIGHT`, and `INVALID_TEXT_SIZE` for a `size` of 0 or less.
   - `axes`: static variable font axis coordinates keyed by 4-character OpenType tag, e.g. `{ "wdth": 85, "GRAD": -25, "opsz": 24 }`. Also accepted on theme `typography` roles and on `TextRun`s. Coordinates merge per tag from role to node to run, so a node can override one axis and inherit the rest. Values outside the face's `fvar` range clamp to `[min, max]` and tags the face lacks are ignored. For the weight, the closest level wins. A level that sets `weight` and no `wght` does not inherit `wght` from the levels above it. It is drawn at its `weight`, so a bold word stays bold when the role or the node sets `wght`. A level that sets both is drawn at `axes.wght`. Text with no `weight` of its own follows the inherited `wght`. Lint codes: `INVALID_FONT_AXIS_TAG` (error, malformed tag), `UNSUPPORTED_FONT_AXIS`, `FONT_AXIS_OUT_OF_RANGE`, and `FONT_AXES_IGNORED` (warnings from the font-aware deck linter). The linter also checks the text after each `change` that sets it, and reports a problem once, on the step where it starts. A run in a font with no weight axis takes over the weight that the text around it is drawn at, so an inherited `wght` gives no warning there. Because `GRAD` does not change advances, per-theme `GRAD` on typography roles tunes dark and light themes without reflowing text.
2. **`code` (`CodePayload`)**:
   - `value`: source string
   - `language`: e.g. `"kotlin"`, `"glsl"`, `"sksl"`, `"json"`. A `change` can set it, with or without a new `value`; each step has the colours of its own language.
   - `highlightLines`: `List<Int>` (0-based line indices). The other lines are dimmed. Numbers with no line in the code do not count (lint `CODE_HIGHLIGHT_LINE_MISSING`).
   - Changes of `value`, `language` and `highlightLines` on one beat play together, with the timing of the first, so put them in one `change`. Lint: `CODE_CHANGES_PLAY_TOGETHER`; two `value` changes on a beat are an error (`CODE_MULTIPLE_VALUE_CHANGES_ON_BEAT`).
   - `fit`: how the card and the code use `frame.w`. Names are case-sensitive. An unknown name gives the lint warning `UNKNOWN_LAYOUT_NAME`:
     - no `fit`, or any other name: the card is as wide as the code.
     - `"fillWidth"`: the card fills the width.
     - `"compact"`: the card fills the width, and the code uses the `codeCompact` text style.
     - `"shrinkToWidth"`: the code is drawn smaller until its longest line, on any beat, fits the width. It never goes below 60 % of its size, so a very long line can still be too wide.
   - A node that changes `value` needs a `frame.w` and a `frame.h` above 0. Without them the deck does not open (`CODE_CHANGING_REQUIRES_EXPLICIT_SIZE`).
   - `surface`: `SurfaceSpec?`
   - The card fills the frame height when `frame.h` is set, with the code top-aligned, so the card matches the frame that Studio outlines. The card width follows `fit`: `"fillWidth"` and `"compact"` fill `frame.w`, or the width a `weight` gives the code in a `row`, and other values keep the card as wide as the code.
3. **`shape` (`ShapePayload`)**:
   - `geometry`: `"rect"`, `"ellipse"`, `"line"`, or `{ "path": "M 0 0 L 100 0 ..." }` (SVG path data)
   - `fill`, `stroke`, `cornerRadius`, `heads` (`{ "start": "none"|"open"|"filled", "end": "none"|"open"|"filled" }`)
   - A `"line"` without a `stroke` is drawn in the `accent` colour, 4 px wide, and its `fill` is not drawn. In a flat frame the line is horizontal, and in a narrow frame it is vertical. Flat and narrow mean at most twice the stroke width, or 4 px if that is more. In any other frame the line goes from the top left corner to the bottom right corner.
   - Only a line or a path draws `heads`. An image `fill` without a `fit` stretches to the frame.
4. **`image` (`ImagePayload`)**:
   - `src`: relative asset path resolved inside `<deckId>.assets/` (supports PNG, JPG, WebP, SVG, and animated WebP/GIF)
   - `fit`: `"contain"` (default), `"cover"`, `"fill"`, `"fitWidth"`, `"fitHeight"`, `"none"`
   - `tint`: optional color token or hex
   - Lint: `MISSING_ASSET` when the file is not there, and `UNREADABLE_IMAGE` when the file is there but is not an image that the deck can show, such as a HEIC photo with a `.jpg` name. `SVG_PARTS_NOT_SHOWN` when an SVG file has text or images inside, because slides cannot show them: convert the text to paths, or save the picture as PNG. All three also check image fills, image backgrounds and the images that a `change` build sets.
   - Animated WebP/GIF only (see [Animated images](#animated-images)):
     - `loop`: `Boolean` (default `false`: stop on the last frame of the trim)
     - `playbackRate`: `Double` (default `1.0`, must be `> 0`)
     - `startMs`, `endMs`: trim window in source milliseconds (defaults: `0` and the clip's duration)
     - `posterMs`: frame shown before the first `play`/`seek` and in stills, PDF and video export (default: `startMs`, so `0` when untrimmed)
     - `maxPixels`: decode budget as total full-canvas pixels, `width × height × frames` (default `25165824`, 24 × 1024 × 1024; larger clips show only their first frame)
5. **`connector` (`ConnectorPayload`)**:
   - `from`, `to`: target node IDs on the same slide
   - `fromAnchor`, `toAnchor`: optional side, `"auto"` (default: the facing edges), `"top"`, `"bottom"`, `"left"`, `"right"` or `"center"`. Also read: `"start"` / `"end"` for left / right, and the older `"topCenter"`, `"bottomCenter"`, `"leftCenter"`, `"rightCenter"`.
   - While its elements move, in a step or a Magic Move, an `"auto"` side is the one the line has at rest before and after the movement. When these differ, the line glides from one to the other. So the line can cross an element that moves around the other one: name the side to avoid that. In a step, `"auto"` still follows the elements, and can jump, for an element that moves in a `row` or `column` or by its `align`, for a text without `h` that also changes size, and when the step changes the connector's own `from`, `to`, sides or `gap`.
   - `style`: optional route, `"arrow"` (default), `"line"`, `"curvedArrow"`, `"orthogonal"` or `"treeEdge"`. Also read: the older `"straight"` (line), `"elbow"` (orthogonal) and `"curved"` (curvedArrow). An orthogonal line between two equal sides, such as `"top"` and `"top"`, bends outside both elements.
   - Names are case-insensitive. Any other side or style is drawn as its default, and the deck lint reports it (`CONNECTOR_UNKNOWN_NAME`).
   - The line stays when an element at one of its ends leaves. Lint warning `CONNECTOR_END_LEFT`, once for each end: on a beat that shows the connector, that element, or a `stack`, `row` or `column` around it, has left the slide. An element that has yet to enter gives no warning, so a line can be drawn before its target.
   - Lint warning `CONNECTOR_JOINS_ITSELF`, once for each connector: on a beat that shows it, `from` and `to` are the same element and both sides are `"auto"`, so the line crosses that element.
   - `stroke` (default: the `accent` colour, 4 px), `heads`, `gap` (space between each end and its element, default `0`)
6. **`specimen` (`SpecimenPayload`)**:
   - `ref`: registered specimen ID (see [Specimen Catalog](#6-registered-specimens-alldocumentdecks))
   - `params`: `Map<String, JsonElement>` typed parameters declared by that specimen
   - `tracks`: `Map<String, SpecimenTrackOverride>` (`beat`, `delayMs`, `durationMs`, `curve`)
7. **Containers — `stack`, `row`, `column` (`ContainerPayload`)**:
   - `children`: `List<NodeSpec>`
   - `gap`: `Double?` (spacing between children in `row`/`column`, default `0`; a `change` build blends it). It has no effect when `justify` is `"spaceBetween"`, `"spaceAround"` or `"spaceEvenly"`. A `stack` ignores it.
   - `padding`: `PaddingSpec?`
   - `alignItems`: cross-axis alignment in a `row` or `column` (`"start"|"center"|"end"`, default `"start"`). `"stretch"` is also read, but it is drawn as `"start"`: the children do not grow, so give them a size. In a `stack` it takes the nine places of `align`, for the children that set no `align`.
   - `justify`: main-axis distribution (`"start"|"center"|"end"|"spaceBetween"|"spaceAround"|"spaceEvenly"`, default `"start"`). A `stack` ignores it.
   - `surface`: `SurfaceSpec?`
   - `clip`: `Boolean` (default `false`)
8. **`loupe` (`LoupePayload`)**:
   - `children`: `List<NodeSpec>`, `target`: ID of the node to magnify, which must be inside the loupe (if not, the deck does not open), `zoom`: `Double?` (above 0, default `2.0`; on a glass loupe with `lift`, the lift decides it), `lensFill`: `Fill?`
   - `mode`: `"callout"` (default) or `"glass"`.
     - **`callout`**: a circular lens off to the side (`align`, default `"centerEnd"`; `diameter`, default `520`), joined to a pill around the target by dotted leaders.
     - **`glass`**: an in-place lens centred over `anchor` (slide coordinates; default: the target's centre). The lens re-renders the slide at `zoom` around the anchor instead of upscaling pixels, so text and vectors stay sharp at every zoom and the anchor never moves. Behind the loupe's children the lens shows the slide's own background, also magnified, or `lensFill` when it is set to a solid color. Glass-only fields:
       - `shape`: `"circle"` (default) or `"roundedRect"`, with `cornerRadius` (default `56`) and `aspectRatio` (width / height, default `1.6`);
       - `size`: lens width in slide units (the diameter of a circle; default `260`, or `baseSize` grown by `lift`);
       - `maxZoom`: zoom ceiling (default `8`); `zoom` above it renders at `maxZoom`;
       - `lift` (0..1) and `baseSize` (default `260`): how far the lens is lifted off the slide. Lift drives zoom and size like a real magnifier raised towards the eye: zoom = 1 / (1 − lift · (1 − 1/`maxZoom`)), so `lift: 0` is 1× and `lift: 1` reaches `maxZoom`, and size = `baseSize` · (1 + 0.5 · `lift`). Lift also drops and spreads the contact shadow. An explicit `zoom` or `size` overrides the lift for that property only; a `change` build that sets it to `null` hands it back to the lift, and the handover interpolates without a jump. Animate lift with `change` builds (`"set": { "loupe": { "lift": 1 } }`).
       - Builds: `emerge` (enter) raises the lens out of the slide: it starts as a small flat droplet, swells with a little overshoot while the glass thickens and the zoom ramps in. `melt` (exit) sinks it back: it spreads a few percent while the glass thins into a wide liquid rim and the zoom eases to 1×. Both start or end on exactly the plain slide. With reduced motion the lens keeps its resting shape and dissolves in or out instead. They only apply to glass loupes. On a step where the loupe is a callout, the lens dissolves instead. Lint then gives `LOUPE_GLASS_ONLY_BUILD`: an error when the loupe starts as a callout, a warning when a `change` build makes it one. A `change` of `mode` shows when its beat has ended, so an `emerge` on the same beat still plays in the old mode.
       - A worked example (emerge over code and a screenshot, two lift beats, a beat that pins `zoom` on its own, melt, and a `"nearest"` lens) lives in [`docs/decks/glass-loupe.deck.json`](decks/glass-loupe.deck.json). In Studio, the Loupe section of the inspector edits all of these per beat, previews the lift curves (a dashed curve is pinned and no longer follows lift, with a **Follow Lift** button to hand it back), and a selected glass loupe shows a draggable anchor handle on the stage.
       - Emerging, melting, lift, move, resize and zoom are all applied at draw time without recomposing; `GlassLoupeFrameBudgetBenchmarkTest` checks the frame budget for a lens up to a quarter of a 1080p slide.
       - `thickness` (0..1, default `1`), `ior` (>= 1, default `1.5`) and `dispersion` (slide units, default `2.5`): the glass optics. The lens adds a slight barrel pull and a red/blue split only in a band along its rim (the outer 18% of its radius), plus a rim highlight and a soft contact shadow; away from the rim it shows the magnified slide untouched. `thickness: 0` is flat, invisible glass. Defaults come from the theme's `LoupeStyle`.
       - Animating: `change` builds and magic moves interpolate `diameter`, `size`, `cornerRadius`, `aspectRatio`, `maxZoom` and `zoom`, starting from the default when a side omits one. They move the lens smoothly from one `anchor` to another. Without an `anchor` the lens is at the target's centre, so it also moves smoothly between the target and an `anchor` that only one side sets.
       - `bitmapSampling`: `"smooth"` (default, interpolated) or `"nearest"` (hard pixel blocks), for bitmaps inside the lens only. With `"nearest"` the lens redraws each `image` node over its magnified view, so keep content that must sit on top of a bitmap outside such a lens. A background image of the slide stays smooth. The redraw keeps the clipping and the opacity and build visibility of the bitmap's containers; translucent bitmap pixels composite over their smooth copy, so `"nearest"` suits opaque bitmaps such as screenshots and pixel art.
     - In a magic move, a loupe whose `mode` differs between the two slides cross-fades. The lens of the outgoing slide fades out while the lens of the next slide fades in, and each keeps the settings of its own slide. The slide does not show through where both lenses are solid. A loupe whose `target` differs moves its lens from the old target to the new one, with the settings of both slides interpolated. When the two targets are different kinds of element, for example a `shape` and a `stack`, the lenses cross-fade instead. A glass loupe with an `anchor` on both slides stays on its anchor, whatever its `target` is. Inside one slide, a `change` of `mode` still shows when its beat has ended.
   - Builds: enter, exit and emphasis builds of a loupe, in both modes, move only the lens. The content that the loupe wraps stays on the slide and does not move. The lens uses only the opacity of an effect: an effect that fades keeps its own fade, `appear` shows or hides the lens at once, and every other enter or exit (such as `wipe`, `iris`, `moveIn` or `trace`) dissolves the lens with the curve, the delay and the duration of the build. The emphasis that shows on a loupe is `blurFocus`, which dims the lens without blurring it. `by: "child"` plays as `whole`. Studio offers a loupe `dissolve` and `blurFocus`, and on a glass loupe also `emerge` and `melt`.
   - Lint: `INVALID_LOUPE_MODE` / `INVALID_LOUPE_SHAPE` / `INVALID_LOUPE_BITMAP_SAMPLING` for unknown values, `INVALID_LOUPE_ZOOM` for a `zoom` of 0 or less, `INVALID_LOUPE_GEOMETRY` for non-positive `size`, `baseSize`, `aspectRatio` or `maxZoom` or a negative `cornerRadius`, `INVALID_LOUPE_OPTICS` for `thickness` outside 0..1, `ior` below 1 or negative `dispersion`, `LOUPE_FIELD_WRONG_MODE` for a field the loupe's mode or shape ignores (for example `align` on a glass loupe or `anchor` on a callout) and that no `change` build puts to use, `LOUPE_ZOOM_ABOVE_MAX` when a glass loupe's `zoom` is above its `maxZoom` (`8` when not set), at first or after a `change` build, `INVALID_LOUPE_LIFT` for `lift` outside 0..1 (every `INVALID_LOUPE_…` check also reads the values that a `change` build sets), `LOUPE_GLASS_ONLY_BUILD`, `LOUPE_LIFT_WITHOUT_MAX_ZOOM` when lift animates with the default ceiling, and `LOUPE_LIFT_NO_EFFECT` when `zoom` and `size` are both pinned for the whole slide. `LOUPE_TARGET_NOT_ON_SLIDE` warns once for each loupe, on the first beat that shows the lens while its `target`, or a `stack`, `row` or `column` around the target, is not on the slide. A glass loupe with an `anchor` does not get it, because the anchor gives the lens its place. `lintDeck` also warns `LOUPE_BITMAP_UPSCALED` when a glass loupe's `maxZoom` (or, without one, the highest `zoom` it reaches directly or through `lift` in `change` builds) would show an `image` beyond its native resolution at the 1920×1080 reference output, naming the zoom at which it starts to soften. A zoom that the lens has while its `bitmapSampling` is `"nearest"` does not count. An image that a `change` build swaps or resizes is checked in each state, against the zooms of the beats that show it. When a `change` build sets `bitmapSampling`, the new value starts at the end of that beat's builds.
9. **`particles` (`ParticlesPayload`)**: a particle system, drawn in one batch (see [Particle systems](#particle-systems)). Coordinates are node-local slide units (origin at the frame's top left), angles are degrees with `0` pointing right and `90` down, times are milliseconds. Without `frame.w`/`frame.h` the system fills its parent.
   - System: `seed` (default `1`), `maxParticles` (default `2000`; new particles are dropped while the cap is reached), `lifespanMs` (default `2000`) and `lifespanVariance` (0..1, a ± fraction), `gravity` (`{ "strength": 600, "direction": 90 }`, units/s²), `drag` (per-second velocity decay, divided by `mass`), `mass` (default `1`; heavier particles respond more slowly to drag and fields, gravity is unaffected), `preRollMs` (pre-warm: simulation already run when the node appears, so a system appears warm; default `0`, at most `10000`, longer values are clamped), `beatMs` and `stillMs` (canonical beat length and still sample point, defaults `2000` and `1000`), `clip` (clip to the node frame).
   - `emitters`: list of `{ "id": "embers", "shape": ..., ... }` (`id` unique within the node):
     - `shape`: `"point"` (at `at`, default the frame centre), `"line"` (from `at` to `to`), `"rect"` / `"ellipse"` (centred on `at`, `w` × `h`; inside, or on the outline with `"edge": true`), or `"path"` (along SVG `path` data in node units).
     - `rate` (particles per second, default `0`: only a `burst` makes particles), `active` (default `true`; whether it emits when the slide appears), `speed` (default `100`) and `speedVariance`, `direction` (default `-90`, up) and `spread` (full cone width, 0..360), `radial` (emit away from the shape's centre instead), `lifespanMs` (overrides the system's), `size` (default `6`) and `sizeVariance`, `colors` (tokens or hex; each particle picks one; default the accent), `rotation` / `rotationVariance` (degrees), `spin` / `spinVariance` (degrees per second).
   - `look`: how particles are drawn:
     - `kind`: `"dot"` (default; the dot's diameter is the particle size), `"square"`, `"glyph"` (characters of `glyphs`, one picked per particle, in the deck font `font` when given), or `"shape"` (SVG `path`, scaled to fit the particle size).
     - `blend`: `"normal"` or `"add"` (additive glow); `alignToVelocity` turns each particle to face where it travels.
     - Over life (`0` = born, `1` = dies): `opacity` and `scale` multiply, `rotation` adds degrees. Each is a motion channel (`{ "keyframes": [{ "at": 0, "value": 0 }, { "at": 0.1, "value": 1 }, { "at": 1, "value": 0 }] }`, see §5.1). `color` is a gradient stop list (`[{ "at": 0, "color": "#FFE08A" }, { "at": 1, "color": "#FF4D2E" }]`) that replaces the emitter colours.
   - `fields`: stacked fields applied in order after gravity every step (Cavalry's particle modifiers and Forge fields). Each is `{ "id": "swirl", "kind": ..., "strength": 1 }` plus its kind's attributes. Fields push with forces, so `mass` divides them. Common to all kinds:
     - `strength`: multiplier the field starts at (default `1`, `0` is off); `sim` `strength` builds animate it.
     - `affects`: emitter ids the field acts on (default: all).
     - `falloff`: `{ "radius": 300, "at": { "x": 400, "y": 300 }, "curve": "easeIn" }`: full strength at `at` (default: the field's `at`, else the frame centre), none at `radius`, fading along `curve` (default linear).
     - Kinds (defaults in brackets):
       - `"direction"`: a constant push, `force` units/s² [100] toward `direction` degrees [90, down], plus `rotationalForce` degrees/s² of spin [0].
       - `"drag"`: extra drag, velocity decays by `drag` per second [1].
       - `"speed"`: keeps speed within `minSpeed` [0] and `maxSpeed` [no limit] units/s; `strength` blends toward the clamped speed.
       - `"turbulence"`: seeded swirling noise (curl noise, so particles eddy without bunching): `scale` eddy size in units [120], `force` units/s² [200], `evolution` how fast the pattern changes [0.5]. The pattern comes from the system `seed`.
       - `"attractor"`: pulls toward `at` [frame centre] with `force` per unit of distance [2], so the pull grows with distance like Cavalry's Attractor; a negative `force` repels.
       - `"vortex"`: swirls around `at` within `radius` [400]: `spiral` units/s² along the orbit [200], `centripetal` toward the centre [0, negative pushes out], `angular` degrees/s² of spin on each particle's own axis [0], `clockwise` [true]. Fades linearly to the radius unless `falloff` is set.
       - `"path"`: follows the SVG `path` (node units): farther than `captureMargin` [0] it pulls particles onto the path with `capture` units/s² [200]; within `flowMargin` [40] it pushes them along the path's direction with `flow` [200], varied per particle by ± `flowVariance` [0], and `damping` [0] per second bleeds off their sideways speed so they stay in the stream.
       - `"goal"`: steers each particle to its own target point, a spring of `force` per unit of distance [40] with `damping` per second [12]. Targets are `points` (node units), or the letters of the `text` node `target` on the same slide, sampled on a grid `spacing` units apart [6]. Particles are dealt targets in a seeded shuffled order, so the word fills evenly; aim for about as many particles as points. The target text node needs an explicit `frame` `x`/`y` (it is usually left at `"opacity": 0` so the particles draw the word). The text and the system may sit in different containers: their positions are added up through their containers' frame `x`/`y`, but a position that `align`, a `row` or a `column` lays out is not followed, so give both nodes (and any `stack` around them) explicit positions. Tween its strength up to assemble the word and down (with a repelling attractor or turbulence) to scatter it.
   - `physics`: 2D rigid bodies that share the system's gravity, seed and clock (Cavalry's Forge Dynamics). `{ "ground": "bottom", "bodies": [...], "constraints": [...] }`:
     - World: `ground` (`"off"` [default], `"bottom"` a floor along the frame's bottom edge, `"edges"` floor, walls and ceiling), `groundFriction` [0.6], `groundBounce` (0..1) [0.1], `iterations` (solver passes, 1..50) [8]; `particlesCollide` [false] makes particles bounce off bodies and the ground with `particleBounce` [0.3] and `particleFriction` [0.1].
     - Bodies: `{ "id": "crate", "shape": "box", "at": { "x": 400, "y": 100 }, "w": 80, "h": 60 }`. `shape` is `"box"` (`w`, `h`), `"circle"` (`radius`), `"polygon"` (convex `points`, relative to `at`), `"path"` (an SVG `path` in node units, always static: a ramp, floor or bowl made of segments) or `"text"` (the `text` node `text` on the same slide, split `by` `"character"` [default], `"word"` or `"line"` into one box body per piece, each drawn with its glyphs; `crop` (`{ "x", "y", "w", "h" }` in the text node's units, origin at its frame's top left; a side with neither a position nor a size is unbounded, and `w` or `h` without `x` or `y` starts at 0) keeps only the part of each piece inside the rectangle, cut straight along its edges, and drops pieces left empty, so a body can be the overhang a selection rect slices off a letter) or `"node"` (a static box collider over the frame of the slide node `node`, which needs an explicit `x`, `y`, `w` and `h` (positions add up through containers as for goal targets); the node draws itself). `at` is the body's centre (default: the frame centre); text pieces start exactly where the text node lays them out.
     - Body attributes: `angle` (degrees), `dynamic` [true] (false is a fixed obstacle), `held` [false] (waits in place, without colliding, until a `release` build), `density` [1], `friction` [0.4], `bounce` (0..1) [0.1], `linearDamping` and `angularDamping` (per second) [0], `maxSpeed` (units/s), `velocity` (units/s) and `spin` (degrees/s) given on release (or at once when not held), `velocityVariance` (a fraction of 200 units/s) and `spinVariance` (± degrees/s) varied per piece from the seed, `group` (1..31) [1] and `collidesWith` (groups, default all), `fill` (colour; a non-text body without one is an invisible collider, a text body defaults to its text colour), `attachTo` (another body's id: this body is fixed to it at its starting offset and drawn with it, like a label glued onto a sign; it has no mass and never collides, and a constraint on it holds the body it is fixed to. Attach only to a body that is not attached itself).
     - Collision events (Cavalry's Color, Visibility and Impulse Collision Events): `"onCollision": { "color": "accent", "fadeMs": 400 }` on a body changes it when it starts touching another body or the ground. `collisions` picks which of its collisions trigger (0 = the first, default all); `color`, or `colors` used in turn by collision number, changes its colour; `opacity` (0..1) changes its opacity; with `fadeMs` the change fades back (to `thenColor` instead of the body's own colour when set), without it the change stays; `impulse` (units/s, y down), `bounceFactor` (extra velocity along the bounce, as a multiple of the velocity after it) and `spin` (degrees/s) kick the body. A contact counts once until the bodies separate. Events come from the simulation, so they replay identically.
     - Constraints: `{ "kind": "pin", "body": "sign", "anchor": { "x": 0, "y": -40 } }` holds the body's anchor (relative to its centre) where it starts, so it swings; `{ "kind": "distance", "body": "a", "to": "b", "anchor": ..., "toAnchor": ... }` keeps two anchors at their starting distance, or links to the fixed node point `toAnchor` without `to`. Give a constraint an `id` and a `release` sim build targeting it breaks it for good, like a nail giving way (two pins at a slate's top corners, release one and it swings from the other, release that and it falls).
     - The text node a `text` body splits is drawn by the physics system, so give it `"opacity": 0` and an explicit `frame` `x`/`y`. Fields move particles only, not bodies. Bodies never sleep: keep worlds to a few hundred bodies.
   - Lint: load errors `PARTICLES_BAD_RANGE` (a value outside its range), `PARTICLES_DUPLICATE_EMITTER`, `PARTICLES_MISSING_EMITTER_SOURCE` (`line` without `to`, `rect`/`ellipse` without `w`/`h`, `path` without `path`), `PARTICLES_BAD_PATH`, `PARTICLES_UNKNOWN_EMITTER_SHAPE`, `PARTICLES_UNKNOWN_LOOK`, `PARTICLES_MISSING_GLYPHS`, `PARTICLES_UNKNOWN_BLEND`, `PARTICLES_BAD_COLOR`, `PARTICLES_DUPLICATE_FIELD`, `PARTICLES_UNKNOWN_FIELD`, `PARTICLES_UNKNOWN_EMITTER` (in `affects`), `PARTICLES_MISSING_FIELD_SOURCE` (`path` without `path`, `goal` without `target` or `points`), `PARTICLES_UNKNOWN_GOAL` (a goal `target` that is not a text node on the slide), `PHYSICS_UNKNOWN_GROUND`, `PHYSICS_BAD_RANGE`, `PHYSICS_DUPLICATE_BODY`, `PHYSICS_UNKNOWN_SHAPE`, `PHYSICS_MISSING_SHAPE`, `PHYSICS_CONCAVE_POLYGON`, `PHYSICS_UNKNOWN_TEXT`, `PHYSICS_UNKNOWN_CONSTRAINT`, `PHYSICS_UNKNOWN_BODY`, `PHYSICS_MISSING_ANCHOR`; warnings `PARTICLES_GOAL_UNPLACED`, `PHYSICS_PATH_STATIC`, `PHYSICS_TEXT_UNPLACED`, `PHYSICS_TEXT_VISIBLE`, `PHYSICS_TEXT_TWICE`, `PHYSICS_HELD_STATIC`, `PHYSICS_CONSTRAINT_ON_TEXT` (constraints hold only a text body's first piece), `PHYSICS_THEN_COLOR_IGNORED`, `PHYSICS_ATTACH_IGNORED` (an `attachTo` on itself or onto an attached body), `PHYSICS_CROP_IGNORED` (`crop` on a body that is not `text`), `PARTICLES_FIELD_ATTRIBUTE_IGNORED` (an attribute the field's kind does not read), `PARTICLES_NO_EMITTERS` (no emitters and no physics bodies) and `PARTICLES_CAP_EXCEEDED` (`maxParticles` over the 10,000 particle budget, or a burst larger than `maxParticles`), `PARTICLES_PRE_ROLL_CLAMPED` (`preRollMs` over the 10,000 ms pre-warm limit).

10. **`zoom` (`ZoomPayload`)**: a thumbnail of another slide, for [zoom navigation](#zoom-navigation). `{ "target": "basics-1", "beat": "last", "background": "hub", "border": { "color": "border", "width": 2 } }`
    - `target` (required): the slide id to show. `beat`: `"first"` (default) or `"last"`, the target's settled beat. `background`: `"target"` (default, the target's own background) or `"hub"` (no background, so the thumbnail blends into the slide it sits on, like PowerPoint's Zoom Background). `border`: an optional `StrokeSpec` drawn around the frame.
    - The target is laid out at stage size and scaled into the node's frame, keeping the stage's aspect and centred. It is a still: it never animates, registers no inspector hooks or review targets, and a zoom node inside a thumbnail draws only its frame. A zoom node used as a transition's `via` must be top level with an explicit `frame` (`x`, `y`, `w`, `h`).

11. **`chart` (`ChartPayload`)**: a data chart, drawn with the vendored [Compose Charts](../third-party/compose-charts/README.md) library. `{ "type": "bar", "categories": ["Q1", "Q2"], "series": [{ "name": "2026", "values": [14, 21] }] }`
    - `type`: `"bar"` (default, grouped), `"stackedBar"`, `"line"`, `"area"` or `"pie"`. `categories` label the x axis (or the pie's slices); each of `series` is `{ "name": ..., "values": [...] }`, one value per category. A pie draws its first series, one slice per category.
    - `colors`: series colours (tokens or hex) in order; the default palette is the theme's `accent`, `secondary`, `positive`, `warning`, `danger` and `muted`. Text and guides use the theme `foreground`. A slide palette replaces these defaults. `labelSize`: axis label size in slide units, above 0 (default `24`, also used for zero or a negative number).
    - Animating: an `enter` build grows the axes in and then the marks, staggered left to right, with the build's progress, alongside its `effect`. A `change` build that sets `chart` tweens from the data before it to the data after it: values that keep their series and category move, new ones grow in and removed ones fade out, and the axis re-scales with them. A chart left with no series or no categories fades out whole, and one that gets its first data fades in as it grows. A bar keeps its category when others are added, removed or sorted. The points of a line or an area pair by position instead. With a chart `by` unit (§5.0) an `enter` or `exit` delivers the axes and then series, categories or values one after another, optionally one per beat. Both follow the deck clock, so scrubbing, stills, PDF and video export show the same frames; there is no hover or pointer focus. `set` is a merge patch, so a `change` replaces whole lists (`series`, `categories`): give the complete new list.
    - Lint warnings: `CHART_EMPTY` (no series, or no categories for a bar, line or area chart), `CHART_SERIES_LENGTH` (a series with more or fewer values than categories), `CHART_PIE_SERIES` (a pie with more than one series), `CHART_PIE_NEGATIVE` (negative pie values draw as empty slices), `CHART_VALUE_NOT_FINITE` (a value too large to represent, such as `1e999`, draws as a gap) and `CHART_LABEL_SIZE` (a `labelSize` of zero or less, which draws at the default size), on the chart as authored and as each `change` build leaves it.
    - Studio edits the categories, the series and the values in its **Chart Data** window. See [Charts](CHARTS.md).
    - A worked example (a bar chart that grows in and then updates, a line chart and a pie) lives in [`docs/decks/charts.deck.json`](decks/charts.deck.json).
12. **`mark` (`MarkPayload`)**: a highlighter, underline, strike or box drawn on a range of characters of a `text` node on the same slide. `{ "anchor": "body", "start": 26, "end": 65 }`
    - A mark is its own node with its own builds, so each mark can draw in and out on its own beat. It has no `frame`: it draws over the lines of its anchored text, one band per wrapped line, from the renderer's glyph bounds. It follows the text when the text moves, scales or takes part in a Magic Move. When the text itself changes during a build or a Magic Move (its words, size or style morph), the mark hides until the text rests, then draws on the new glyphs. Deleting the text deletes its marks, unless a `change` build moves the mark to another text. Duplicating, copying or renaming the text keeps each mark on its own text.
    - Node order sets the layering. Put a highlighter before its text to draw it under the glyphs; put an underline, strike or box after the text to draw it over them. When the text or a container around it has a `surface` fill, or a filled element lies behind the text in the same `stack`, that fill covers a highlighter that comes before it, so put the highlighter after the top-level element. It then tints the glyphs.
    - Fields, all optional except `anchor`:

      | Field | Default | Meaning |
      |---|---|---|
      | `anchor` | — | Id of the `text` node on the same slide |
      | `start`, `end` | `0`, `null` | The range `[start, end)` as UTF-16 indices into the text's plain text. `end: null` marks up to the end of the text |
      | `style` | `"highlighter"` | `"highlighter"`, `"underline"`, `"strike"` or `"box"` |
      | `color` | `#FFD43B` for a highlighter, `foreground` for a strike, `accent` otherwise | Theme token or hex |
      | `opacity` | `0.4` for a highlighter, `1` otherwise | Opacity of the ink, `0..1` |
      | `shape` | `"marker"` | Highlighter only. `"marker"` draws an uneven felt-tip band; `"rect"` draws a plain rectangle |
      | `seed` | `1` | Highlighter `marker` only. The same seed always draws the same band |
      | `extent` | `0.78` | Highlighter only. Band height, as a fraction of the line height |
      | `padding` | `0.08` | Extra width on each side of the range, as a fraction of the line height |
      | `thickness` | `0.07` | Underline, strike and box. Stroke width, as a fraction of the line height |
      | `offset` | `0.1` | Underline only. Distance below the baseline, as a fraction of the line height |

    - Animating: `change` builds and magic moves blend the colour of a mark, and also its `opacity`, `extent`, `padding`, `thickness` and `offset` when the `style` stays the same. The `draw` enter effect and the `erase` exit effect move a pen along the reading direction (§5). Any layer effect also works on a mark: `dissolve` fades it out, and `moveIn` or `zoom` move or scale its ink, which comes to rest on the text. The mark's own `offset`, `rotation` and `scale` do not move it off its text.
    - Editing text: when the Studio edits an anchored text, it moves each mark's range with the edit. Text typed at either end of a range stays outside it; text that replaces part of a range stays inside it. The range is an index into the text shown on each step. When the text is different on a later step, an edit on that step moves the mark only from that step on, with a `change` build on the mark. Steps whose text the edit does not change keep their range.
    - Lint warnings. A broken mark draws nothing and never stops the deck. `MARK_UNKNOWN_ANCHOR`: no node with the `anchor` id is on the slide. `MARK_ANCHOR_NOT_TEXT`: the anchor is not a `text` node. `MARK_RANGE_INVALID`: the range is empty, inverted or starts past the text; a range whose `end` only runs past the text is clamped and still draws. `MARK_UNKNOWN_STYLE` and `MARK_UNKNOWN_SHAPE`: a value this version does not know. `MARK_IN_FLOW_CONTAINER`: the mark sits in a `row` or `column`, where it would take a slot; keep marks at the top level of the slide.
    - Studio: select a text and use **Add Highlight** or **Add Underline** (Stage menu, context menu or keyboard). While you edit the text inline, the same commands mark the selected characters. Otherwise they mark the whole text, and the inspector's From and To fields set the range. When From is not less than To, the mark draws nothing and the inspector says so. When a later step changes the text, a mark on selected characters gets a `change` build there that keeps it on the same words. On a later step with **All steps**, From and To move the range on every step by the same number of characters, within the text of that step.
    - A worked example (a highlighter that wraps across lines and two underlines, each on its own beat) lives in [`docs/decks/text-marks.deck.json`](decks/text-marks.deck.json).
13. **`table` (`TablePayload`)**: a grid of text cells. `{ "rows": [["Build", "Time"], ["Gradle", "41 s"]] }`
    - `rows` holds the cells row by row. A row with fewer cells than the widest row has empty cells at its end.
    - `headerRows` (default `1`) and `headerColumns` (default `0`) mark header cells, drawn in bold on `headerFill`. `columnWidths` sets relative column widths (equal when empty). `columnAlign` sets `"start"` (default), `"center"` or `"end"` per column. `textSize` is the cell text size in slide units (default `28`). `banded: true` fills every second body row with `bandFill`.
    - Colours are theme tokens or hex. Each one defaults to a theme role, so a table reads in light and dark themes: `textColor` is `foreground`, `headerFill` is `surface`, `bandFill` is `surface` at half opacity and `lineColor` (the rules between rows) is `border`.
    - Every row has the same height, the frame height divided by the number of rows. Text is centred vertically, wraps, and ends with an ellipsis when it does not fit. Cell text is drawn as text, so PDF export keeps it selectable.
    - A `change` build that sets `table` moves the table from the old cells to the new ones with the time and the curve of the build: text size, columns, rows and colours change smoothly, and new and changed cells fade in. [Tables](TABLES.md#changes) says which rows belong together. `set` is a merge patch, so give the complete new `rows` list.
    - Lint warnings, on the table as authored and as each `change` leaves it: `TABLE_EMPTY`, `TABLE_RAGGED`, `TABLE_COLUMNS_LENGTH`, `TABLE_BAD_WIDTH`, `TABLE_HEADER_RANGE`, `TABLE_BAD_TEXT_SIZE`, `TABLE_BAD_COLOR` and `TABLE_ROWS_TOO_TIGHT` (the frame gives a row less height than one line of text). The design, colours and lint rules are in [Tables](TABLES.md).
    - A worked example (a build-time table that fades in) is the last slide of [`docs/decks/charts.deck.json`](decks/charts.deck.json).

---

## 4. Builds, Timing, Curves & Transitions

### `Build` (`builds` array on `NodeSpec`)

Discriminated by `"kind"`. Every build can have an `id`, unique within its node, which `after` can name:
- `"enter"`: reveals the node at `beat` using `effect`, optional `direction`, `args`, `channels` (motion presets, see §5.1), `by` (`"whole"|"child"|"paragraph"|"word"|"character"`, for charts `"series"|"set"|"elementInSeries"|"elementInSet"`, or for tables `"row"|"column"|"cell"`, see §5.0), `stagger`, `perBeat` (charts and tables: one piece per beat), `after`, `delayMs`, `durationMs`, `curve`, `fps`.
  - `after` names what a build waits for on its beat: `"node"` (that node's last build on the beat) or `"node#buildId"`. Without `after`, a build starts with its beat, unless an earlier build of its node plays there. Two builds that wait for the same build start together, each after its own `delayMs`. **With previous** in Studio writes this: the build gets the wait of the build before it. **After previous** names the build before it.
  - `fps` (`enter`, `exit`, `emphasis` and `change`) makes the build move in steps, like stop motion. It is a whole number from 1 to 60: `"fps": 12` shows 12 drawings per second and holds each one. Without it, the motion is smooth.
    - The steps are on the time, before the curve. The same time always shows the same picture, also in backward play, scrubbing and export. The build starts and ends exactly, and the end is on time, so the last step can be shorter.
    - A build has one grid of steps, which starts when the build starts. All its pieces, repeats and loop passes use it, so everything in the build changes at the same moments. A short piece can show only a few drawings.
    - A new `value`, `language` or `highlightLines` of a `code` node always plays smoothly (lint warning `BUILD_FPS_NO_EFFECT`). The frames of a clip and the particles of a system keep their own speed. Slide transitions and specimen tracks have no `fps`.
    - Reduced motion ignores `fps`.
    - Lint: `BUILD_FPS_INVALID` (an error; below 1 or above 60, and the build plays smoothly), and the warning `BUILD_FPS_TOO_LOW` (one step is as long as the whole build, so only its start and end show). A number that is not whole fails to load.
- `"exit"`: hides/exits the node at `beat` (same timing/effect fields as `"enter"`). A node's builds on one beat run in list order, each after the one before it, so an `exit` followed by an `enter` on the same beat hides the node and brings it back (and an `enter` followed by an `exit` leaves it hidden).
- `"emphasis"`: in-place emphasis at `beat` (e.g. `"jiggle"`), with the same fields as `"enter"` plus:
  - `repeat`: a whole number of iterations (default `1`), or `"loop"` to keep playing while the beat is held. With `by` delivery each piece repeats on its own after its stagger offset, so the track lasts its stagger span plus every iteration. Lint: `BUILD_REPEAT_INVALID` (below 1); any other value fails to load.
  - `autoReverse` (default `false`): each iteration plays forward, then the same pass mirrored back, so an iteration lasts twice `durationMs` and the build ends where it started.
  - A loop counts as one iteration for the beat's length, navigation, the Timeline and video export length, so it never holds up a step. While the beat is held live (Show mode, and the hold in video export) it keeps playing as a pure function of the time held, the same frames on every export; stills, PDF, Presenter previews, Timeline scrubbing and paused ambient loops show it at rest. A loop on the last beat goes on while the slide leaves, from the time it had when the hold ended. A transition with no hold before it shows the loop at rest, and so does a step back from the next slide. In a `magicMove`, an element that travels to the next slide moves from its resting look, and an element that only leaves keeps its loop. The next beat of the same slide stops the loop. It plays for up to an hour of holding, then rests. Reduced motion plays every repeat and loop as a single pass. A preset's own `cycles` stay inside each iteration. Lint warning `BUILD_LOOP_NOT_LAST`: a later build on the same node and beat (other than `playback` and `sim`, which wait for no build) starts after the loop's first iteration while the loop keeps playing.
  - Enter and exit builds do not take `repeat` or `autoReverse` (they fail to load).
- `"change"`: RFC 7396 JSON Merge Patch applied at `beat` via `"set": { ... }` (plus optional `path` for motion path, `morph` for `TextMorphSpec`, `after`, `delayMs`, `durationMs`, `curve`, `fps`). Without a `durationMs` or `curve`, here or in the step's `phases`, it takes the theme's `motion` values, or else 500 ms and `easeInOut`.
  - `set` takes `frame`, `align`, `weight`, `offset`, `opacity`, `rotation`, `scale`, `origin`, `interactive`, `repeat` and the payload that the node already has. Any other key is a load error, such as `id`, `name`, `builds`, a container's `children` or another payload. An unknown key inside the payload, `frame`, `offset` or `origin` is a load error too. `SET_UNKNOWN_KEY` names the key.
  - A text morph plays its phases in sequence, like Keynote's Magic Move by word. Leaving words fade out first. Kept words start to move when the exit is half done. New words start to fade in when the move is two thirds done. An unset phase duration is a share of the build's `durationMs` (exit 40 %, move 60 %, enter 40 % when all three phases have pieces), so the morph still lasts `durationMs`. A phase with no pieces adds no wait, and the other phases take its time. Any `delayMs` or `durationMs` set in `morph.phases`, the step's `phases` or the transition's `phases` replaces the default for that field. A Magic Move text morph uses the same sequence over the transition's move duration. Text inside a container that both slides have uses it too, but its kept words move for the whole move of the container, and its own `phases` and `stagger` do not apply. The morph starts when the step's or transition's `move` phase starts, so that phase's `delayMs` moves the whole text. The `exit` and `enter` delays count from the start of the step or transition, but never start before the move. A morph that waits for another animation starts right after it, and all the delays count from there.
  - `"morph": { "digits": "odometer" }` makes the numbers of a text roll when the text changes. Each digit turns on its own wheel, as in the distance counter of a car. Without `digits`, numbers change like the words around them. A Magic Move can use it too, from the `morph` of the text or from `transition.text`.
    - Example: `{ "kind": "change", "beat": 1, "durationMs": 1200, "set": { "text": { "value": "$1,000" } }, "morph": { "digits": "odometer" } }` on a text with the value `"$99"`.
    - The roll starts and ends on the text at rest, in the same font and in the same place. It lasts for the whole change and follows the curve of the change. `phases.exit`, `phases.enter` and `stagger` do not change it.
    - A wheel turns only when the wheel to its right goes from 9 to 0, or back. A number can count up or down, and it can get more or fewer digits. It can have group separators (`1,000`), decimals (`9.5`) and a sign (`-3`). A separator or a sign that only one text has fades in or out. A text can have more than one number, such as `"3 of 10"`.
    - No wheel turns faster than 24 digits per second, because a faster wheel seems to stand still or to turn backwards. When a wheel has too many digits to count in time, it leaves some out in the middle of the change. When more than one wheel is too fast, each one turns slower than the wheel to its right, so they do not show the same digits together. The wheels to their left still count every digit.
    - Both texts need the same number of numbers, the same text around them, the same style and the same line breaks. The text must be left-to-right, with no underline, strike or background, and not justified. Otherwise the text changes by `by`, as it does without `digits`. This also happens when the change is too short to turn one digit. Lint warns `MORPH_DIGITS_CANNOT_ROLL` when the two texts of a `change` do not match. It does not check the style or the duration.
    - A time is two numbers, and each one counts alone. From `"1:59"` to `"2:00"`, the minutes count down from 59 to 0.
    - Dates and versions, such as `12.05.2024`, do not roll. With reduced motion the text cross-fades, like all text changes.
  - `path` is SVG path data in stage units relative to the node's position when the build starts (normally starting `M 0 0` and ending at the `frame` change; lint `MOTION_PATH_ENDPOINT_MISMATCH`, which cannot check a move that starts or ends where `align` places the node). The node travels along it by arc length on the build's curve.
  - `alignToPath` (default `false`) pivots the node to follow the path's direction of travel, like Keynote's "Align to path". Without `alignOffset` the node keeps its starting pose and turns as the path turns; with `alignOffset` (degrees) it faces along the path, its x axis that many degrees clockwise from the direction of travel (`90` for artwork drawn facing up). Curves turn smoothly; a corner between segments turns at once; arcs count as straight lines for the direction. The node starts at its own rotation and ends at the build's `rotation`, so nothing pops; set `rotation` to the aligned end pose to hold it after the path (Studio does this, and lint `PATH_ALIGN_END_ROTATION` names the angle). Rotation is a pure function of progress, so scrubbing and export repeat the same frames; reduced motion skips the path and its alignment. Lint also warns `PATH_ALIGN_WITHOUT_PATH` and `PATH_ALIGN_OFFSET_IGNORED`.
  - Fills and strokes blend their colours along a `change` build and a `magicMove`. A fill or stroke that only one side has fades in or out. A solid colour blends with a gradient, and two gradients blend when they differ only in their stop colours. Image fills, other gradients, and in a `change` build code that has its own `surface` on only one side, switch at the midpoint. The `padding` and the `cornerRadius` of a `surface` blend too. A padding that only one side has goes from or to 0, and for code from or to the padding of the default card. A corner radius counts for at most half of the short side, so a pill changes evenly. For such code in a `change` build, the padding blends and the radius switches at the midpoint. In a `magicMove` that code blends with the default card, radius included. The `tint` of an `image` node blends when both sides have a tint and the same `src`. A tint that only one side has switches at the midpoint. A playing GIF or WebP clip does not blend its tint.
  - Setting `text.axes` animates variable font axes along the build's curve: a tag set both before and after the change interpolates smoothly. A tag set on only one side starts from (or ends at) the coordinate the text is drawn at without it. That is the theme role's axis, or the font's default if the role has none. For `wght`, the node's own `weight` comes first, then the role's axis, then the role's `weight`. If that is unknown, the tag switches at the midpoint. `magicMove` interpolates node `axes` the same way. A run with its own `weight` and no `wght` keeps that weight while the node's `wght` moves. For per-letter axis motion use the `axisWave`/`axisRise` presets or `axis.<tag>` channels (§5.1).
- `"playback"`: controls an animated `image` node's clip at `beat` with `action` and optional `atMs` (source milliseconds) and `rate`:
  - `"play"`: start playing, from `atMs` when given, otherwise from where the clip is.
  - `"pause"`: stop, holding the frame at `atMs` when given, otherwise the current frame.
  - `"seek"`: move to `atMs` (the trim start when omitted), keeping the play/pause state.
  - `"rate"`: change the playback rate to `rate` (required). `rate` is also accepted on the other actions.
  - Playback builds take no `effect`, `after`, `delayMs`, `durationMs` or `curve`, and add no time to the beat's segment.
- `"sim"`: drives a `particles` node's simulation at `beat` with `action`, optional `target` (emitter `id`), `count` and `delayMs` (after the step into the beat began):
  - `"start"` / `"stop"`: switch emitter `target` on or off.
  - `"burst"`: emit `count` particles from `target` at once.
  - `"freeze"` / `"resume"`: hold every particle in place, or let the system run again (no `target`).
  - `"strength"`: tween field `target`'s strength to `value` over `tweenMs` (default `0`, a switch) along `ease` (a curve, default linear), starting from wherever the strength is at that moment.
  - `"release"`: let go of the held bodies of body `target` (every held body without one), or break the constraint whose `id` is `target`. With `staggerMs`, pieces are released one at a time in order, `staggerMs` apart, so a title can fall letter by letter.
  - Sim builds take no `effect`, `after`, `durationMs` or `curve`, and add no time to the beat's segment (a `strength` tween keeps running into the rest). Lint: `SIM_ON_NON_DYNAMIC_NODE` (on a node that is not `particles`), `SIM_MISSING_TARGET`, `SIM_UNKNOWN_TARGET`, `SIM_BAD_RANGE` (a burst without a positive `count`, a `strength` build without `value`, or a negative `delayMs`, `tweenMs` or `staggerMs`), and warnings `SIM_TARGET_IGNORED` / `SIM_COUNT_IGNORED` / `SIM_TWEEN_IGNORED` / `SIM_STAGGER_IGNORED` / `SIM_NOTHING_HELD` / `SIM_RELEASE_CONFLICT` (an earlier `release` already lets go of the same bodies) / `SIM_OUTLASTS_STILL` (a tween or staggered release still running at the beat's `stillMs`, so stills, PDF and jumps catch it half done; raise the system's `stillMs` or shorten the build).

Lint warning `BUILD_CONTAINER_NOT_ON_SLIDE`: an `enter`, `exit` or `emphasis` build plays on a beat for which a `stack`, `row` or `column` around the node is not on the slide, because the container enters later or has already left. Nothing of the build shows. A container with its own `enter` or `exit` on that beat is visible for part of it, so there is no warning. A `loupe` never hides its children. `change` builds are not checked.

### Animated images

An `image` whose `src` is an animated WebP or GIF plays in the live deck. All frames are decoded up front in the background, within the `maxPixels` budget; until then, and for clips over the budget, the first frame shows.

- **Without `playback` builds** the clip plays as soon as its slide is on screen.
- **With `playback` builds** it waits on its poster frame until a `play` or `seek` build, and its state at any beat is folded from every `playback` build up to that beat. Stepping forward one beat continues from the live position, unless that beat sets `atMs`. Arriving any other way (stepping back, jumping, re-entering the slide) restores the position the beat was entered at, so stepping back and forward again replays the same segment.
- **Show mode:** starting a show, from Edit or from Review, starts the clips on the current slide again from the current beat's entry position. Leaving the show does the same, so a clip paused in the show is not left paused in Studio. `R` restarts the clips on the current slide from the current beat's entry position without changing beat, and `P` pauses or resumes them (on a clip that stopped on its last frame, `P` plays it again). Holding either key acts once. Hovering a clip shows a thin progress bar along the bottom of the drawn image; a plain click or drag seeks (`Ctrl`/`Cmd`-click and right-click are left to review pins and menus). The frame under the pointer holds while the button is down, playback carries on from there on release, and the next beat continues from the scrubbed position. The bar fades out about a second after the pointer leaves. A clip hidden before its `enter` or after its `exit` holds its frame and takes no clicks, and a clip on a slide you step back from holds its frame while the slide leaves. Scrubbing is off in Edit and Review modes.
- **Presenter window:** `P` pauses or resumes the clips and `Shift+R` restarts them (`R` there resets the talk timer). The `Current` preview mirrors the stage clips, including pauses, scrubbing and restarts; the `Next` preview shows the poster frame.
- **`magicMove` transitions** carry a clip on the frame it is on in show mode (its poster frame in exports).
- **Changing to or from a clip:** a `change` build or a `magicMove` that sets another `src` or `fit`, or other clip fields, shows the old image until the midpoint and the new one after it, as for still images. In a `magicMove` the new clip shows its poster frame until its slide arrives, and then starts. In a `change` build it starts at the midpoint, and plays on when the step ends.
- **Stills, PDF, video export and lint** always show the `posterMs` frame and never the progress bar.
- `lintDeck` warns with `CLIP_SOURCE_MISSING` (playback builds on a missing asset), `CLIP_SOURCE_NOT_ANIMATED` (playback builds or clip fields on a still image, or on a source that is not `.gif`/`.webp`) and `CLIP_OVER_BUDGET` (with the `maxPixels` value the clip needs, or a note that a side is over the 8192 px limit). Images that a `change` build sets are checked too.

```json
{
  "id": "s05:demo",
  "frame": { "x": 960, "y": 300, "w": 832, "h": 468 },
  "image": { "src": "demo.webp", "posterMs": 0, "maxPixels": 40000000 },
  "builds": [
    { "kind": "playback", "beat": 1, "action": "play" },
    { "kind": "playback", "beat": 2, "action": "pause", "atMs": 4500 },
    { "kind": "playback", "beat": 3, "action": "play", "rate": 2.0 }
  ]
}
```

### Particle systems

A `particles` node runs a deterministic simulation: every random value is derived from `seed` and the particle's emitter and serial number, and the simulation steps at a fixed 240 Hz. The same seed and settings always play the same way, at any frame rate, in show mode, previews, stills, PDF and video export.

- **The clock starts when the node appears.** A node without `enter` builds (its own or a container's) appears with the slide: when a cross-slide transition brings the slide in, that is the moment the transition starts, so the simulation runs through the arrival. A node with an `enter` build is hidden until its first `enter`, even if an `exit` comes earlier, and appears when that entrance starts on its beat. Builds on one beat run in declaration order. This is the start the planned entrance uses, the same moment the node is drawn: it includes `delayMs`, `after` sequencing, beat-phase delays and beat staggering. Inside a container that enters `by: "child"`, the node appears when the stagger reaches the child that holds it. Before that moment the simulation waits at its start, so by default a system appears empty and starts emitting from the moment it appears. From that moment it runs at 1x real time, with no fast-forward or catch-up, across the arrival, the slide's first beat and every later step. A node that enters on beat 0 appears when the arrival has landed on the slide. `preRollMs` (pre-warm) runs the simulation ahead by that many milliseconds, in fixed steps, at the moment the node appears, so an ambient field can appear already full. Ciacola computes the pre-warm on a background thread, so a long one never holds a frame. The presentation warm-up and the Studio stage compute it ahead of Present. If it is not ready when the node appears live, the system is not drawn for those few frames; its clock keeps running at 1x, so it then appears at the state for the current time. The state at any playhead depends only on the time since the node appeared plus the pre-warm, so scrubbing and stepping back and forth always show the same particles. Stills, PDF pages and reduced motion measure the time from the start of the beat the node appears on, so a still shows the system `stillMs` into that beat even when the entrance starts later. `sim` builds from beats before the node appears fire on the first step.
- **Resting on a beat** runs the simulation in real time (paused when ambient loops are paused).
- **Stepping forward** continues the live simulation. `sim` builds on the new beat fire `delayMs` after the step began.
- **Stepping back** rewinds the simulation over the beat transition and lands on exactly the state the audience saw when they first entered the earlier beat, so stepping forward again replays the same particles.
- **Jumping, stills, PDF, reduced motion and Timeline scrubbing** use canonical timings: beat `b` starts `b × beatMs` into the slide and a still shows the state `stillMs` into its beat, whatever the presenter did before. Video export runs live on the export frame clock. `capture-frames` and `capture-video` show each moment as Timeline scrubbing does.
- The presenter's `Current` preview mirrors the stage's simulation.
- **Across slides** a simulation never carries over: each slide's `particles` node runs its own. In a slide transition an unmatched system leaves (or arrives) with its slide. Under `magicMove`, a particles node matched by `id` moves and resizes as a box and shows the destination slide's system (the same one the slide keeps running once the move lands); the outgoing system is not carried over. Give the destination a `preRollMs` when the arriving system should already look busy.
- **On a return slide** (`reprise`) the system runs the hub's simulation again, from the hub's last step. The clock starts with the entrance on the hub. Goal words, letters and followed nodes come from the hub's first step, also when they have left the hub since. An entrance with a long delay counts as over when the return slide appears. `overrides` win for the values they name: an override that moves a followed text also moves its letters, even when the text itself is gone. An override of `builds` does not change when the system appears.
- Collision events, releases and every other `sim` build come from the simulation and the beat clock, never from input, so they replay identically going forward and back and in export.
- The particle budget: `maxParticles` up to 10,000 is the target to hold 60 fps; over that `PARTICLES_CAP_EXCEEDED` warns.

Field cost grows with the particle count: direction, drag, speed, attractor and vortex are cheap; turbulence and path cost a few times more per particle, so keep systems that use them well under the budget.

A worked example (a line of rising embers, a radial burst, a fountain started and stopped, freeze and resume, particles that assemble into a word and scatter again, and a title that falls apart letter by letter onto the floor) lives in [`docs/decks/particles.deck.json`](decks/particles.deck.json).

```json
{
  "id": "sparks",
  "frame": { "x": 0, "y": 0, "w": 1920, "h": 1080 },
  "particles": {
    "seed": 7, "maxParticles": 3000, "lifespanMs": 1800, "lifespanVariance": 0.3,
    "gravity": { "strength": 400, "direction": 90 }, "drag": 0.4,
    "look": { "kind": "dot", "blend": "add", "scale": { "keyframes": [{ "at": 0, "value": 1 }, { "at": 1, "value": 0.3 }] } },
    "emitters": [
      { "id": "burst", "shape": "ellipse", "at": { "x": 960, "y": 540 }, "w": 120, "h": 120, "edge": true,
        "radial": true, "active": false, "speed": 500, "speedVariance": 0.4, "colors": ["accent", "#FFE08A"] }
    ]
  },
  "builds": [ { "kind": "sim", "beat": 1, "action": "burst", "target": "burst", "count": 600 } ]
}
```

### Repeater copies (`repeat`)

A node's `repeat` draws the node's content again, many times, behind it. Each copy moves, scales,
turns, fades and changes colour a little more than the one before. Any node can have a `repeat`
except connectors and loupes. Two layouts exist:

- **`line`** (default): copy `k` (from 1 to `count`) sits `k × step` from the original. A small
  step and a colour ramp from the accent to a dark tone read as a solid 2D extrusion (a *depth
  stack*).
- **`grid`**: a field of `columns × rows` cells, centred on the original and `spacing` apart. When
  `columns` and `rows` are both odd, the centre cell is the original itself and draws no copy.

```json
"repeat": {
  "layout": "line",
  "count": 30,
  "step": { "x": 4, "y": 4 },
  "colors": { "from": "accent", "to": "#1A1426" }
}
```

| Field | Layout | Default | Meaning |
|---|---|---|---|
| `layout` | both | `"line"` | `"line"` or `"grid"` |
| `count` | line | `30` | Number of copies |
| `step` | line | `{ "x": 3, "y": 3 }` | Offset between two copies, in stage units |
| `columns`, `rows` | grid | `7`, `5` | Size of the field |
| `spacing` | grid | node size × 1.1 | Distance between cell centres, in stage units |
| `scale` | both | none (`1`) | Ramp `{ "from", "to" }` of copy scale, about the content's centre |
| `rotation` | both | none (`0`) | Ramp of copy rotation, in degrees |
| `opacity` | both | none (`1`) | Ramp of copy opacity, `0..1` |
| `colors` | both | none | Ramp `{ "from", "to" }` of hex colours or theme tokens. Each copy is drawn in one solid colour and keeps its own alpha. Without it, copies keep the content's colours. |
| `phase` | both | none | Per-copy delay, in cycles, that `letterField` uses instead of its `phasePerCopy` arg |
| `original` | both | `true` | `false` draws only the copies, not the original |

Every ramp runs from `from` on the copy nearest the original to `to` on the farthest one. On a
line, these are the first and the last copy. On a grid, they are the cells closest to the centre and
the corner cells. When every copy is equally far (one copy, or a 2 × 2 grid), they all get `from`. A
missing ramp end uses the rest value. Copies draw
farthest first, so nearer copies and the original sit on top. The layout is a pure function of the
node size and the build progress, so previews, stills and video export always show the same frames.

**Presets.** Two build presets animate a node's `repeat` (see the table in [§5](#5-build-effects-buildeffectregistrystandard)):

- `depthStack` (emphasis) turns the direction of a `line` repeat through whole `turns`, or sways it
  `swing` degrees back and forth `cycles` times. `cycles` is rounded to the nearest half (at least
  `0.5`), because only whole and half sways end where they start. Every setting ends at rest, so
  `"repeat": "loop"` plays the stack without a jump for as long as the beat is held. A turn is
  linear in time, so it also has no pause between loops.
- `letterField` (enter, exit or emphasis) brings a field in from the centre out (`spread` sets how
  much later the edge starts than the centre), takes it out from the edge in, or runs a wave
  through it. With `"mode": "ripple"` the wave travels out from the centre; with `"wave"` it
  travels across the columns from left to right. The wave lifts each copy up to `lift` em, swells
  it by `swell`, tilts it by `tilt` degrees, and dims it by up to `dim` at its trough. The wave
  fades in and out over the first and last `fade` share of the build, at least `0.02`, so it always
  ends at rest. A copy's scale is multiplied by `1 + swell × wave`, so with `swell` above 1 the
  scale passes through zero and turns negative near the trough. This is allowed, as for the `wave`
  preset's `scale`: a copy at zero scale is not drawn, and a copy at a negative scale is drawn
  mirrored about its centre.

Both presets are whole-node builds (no `by` piece delivery) and keep the node at rest under reduced
motion. On a node without `repeat` they draw their own default copies, built from their args
(`count`, `distance`, `angle`, `nearColor`, `farColor` for `depthStack`; `columns`, `rows`,
`farScale`, `farOpacity` for `letterField`). These copies fade in and out with the build, and lint
warns `REPEAT_PRESET_WITHOUT_REPEAT`. To keep copies on screen after the build, give the node a
`repeat`.

```json
{
  "id": "title",
  "frame": { "x": 160, "y": 380, "w": 1600, "h": 280 },
  "text": { "value": "DEPTH", "size": 240, "weight": 800, "align": "center" },
  "repeat": { "count": 30, "step": { "x": 4, "y": 4 }, "colors": { "from": "accent", "to": "#1A1426" } },
  "builds": [
    { "kind": "emphasis", "beat": 1, "effect": "depthStack", "args": { "turns": 1 }, "durationMs": 8000, "repeat": "loop" }
  ]
}
```

A letter field behind a title is a small, muted word with a `grid` repeat and `"original": false`,
placed under the title node:

```json
{
  "id": "field",
  "frame": { "x": 830, "y": 500, "w": 260, "h": 80 },
  "text": { "value": "LETTER", "size": 48, "weight": 700, "align": "center", "color": "muted" },
  "repeat": {
    "layout": "grid", "columns": 8, "rows": 13, "spacing": { "x": 250, "y": 86 },
    "scale": { "from": 1, "to": 0.8 }, "opacity": { "from": 0.55, "to": 0.12 },
    "colors": { "from": "accent", "to": "muted" }, "original": false
  },
  "builds": [
    { "kind": "enter", "beat": 1, "effect": "letterField", "args": { "spread": 0.75 }, "durationMs": 1600 },
    { "kind": "emphasis", "beat": 2, "effect": "letterField", "args": { "mode": "ripple" }, "durationMs": 3200, "repeat": "loop" }
  ]
}
```

**Performance.** The copy budget is 400 copies per node. Lint warns `REPEAT_OVER_BUDGET` above it,
and the renderer never draws more than 2,000. A grid with more cells than that keeps the first 2,000
in reading order. The budget was measured with `RepeatRenderTest.frameBudget` at 1920×1080 on an
Apple Silicon Mac (Metal). Typical p95 frame times were 3 ms for an opaque 30-copy depth stack
turning every frame, 7 ms for the same stack with an opacity ramp, 7 to 11 ms for the 104-copy
sample letter field, and 8 to 13 ms for a 399-copy field whose cells do not overlap. The times vary
from run to run. Up to 47 copies replay the content as vectors, so a depth stack stays sharp at any
size. Each translucent copy (a copy below full opacity, or one whose ramp colour is translucent)
then draws in its own offscreen layer, so overlapping copies blend one by one; this is why a faded
depth stack costs about twice an opaque one. From 48 copies on, the renderer draws the content once
per frame into a bitmap at 2× stage resolution (sharp up to 4K output) and draws each copy from that
bitmap. The renderer sizes this bitmap, and every offscreen layer, from what the content actually
draws on that frame, not from the node frame. A path, a stroke, a shadow, text that overflows its
box, glyph effects and a container's children can all reach past the frame, and the copies keep all
of it. When the renderer cannot measure those bounds, the copies keep the vector path and each
layer is as large as the clip, so nothing is cut off. Copies that overlap a lot cost
more than this budget suggests: a 399-copy field of large words packed on top of each other measured
over 60 ms.

The Design inspector has a **Repeat** section to turn copies on and off, pick the layout, and set
the count, step or grid, the far scale, turn and opacity, the colour ramp (on or off; edit the ends
in the deck file) and whether the original draws.

A `change` build can add a `repeat`, change it, or remove it with `"repeat": null`. The copies
always come from the node as it is on the settled beat: `null` means no copies, even when the node
itself has a `repeat`. `repeat` fields do not tween. During the transition between two beats, in
either direction, the copies show the earlier beat's `repeat`. Moving forward, they switch at once
when the later beat settles. Stepping back, they show the earlier beat's state as soon as the step
starts.

During a Magic Move the copies keep drawing, also for a node inside a container. Copies that both
slides have blend from one slide's `repeat` to the other's, and copies that only one slide has fade.

Lint: `REPEAT_UNKNOWN_LAYOUT`, `REPEAT_BAD_RANGE` (a negative `count`, `columns` or `rows` below 1,
a scale at or below 0, an opacity outside `0..1`, or a value that is not finite) and
`REPEAT_BAD_COLOR` are errors; `REPEAT_OVER_BUDGET`, `REPEAT_FIELD_IGNORED` (a field the layout
does not read) and `REPEAT_PRESET_WITHOUT_REPEAT` are warnings. Preset args outside their range
report the usual `EFFECT_ARG_*` issues. Lint checks a `repeat` that a `change` sets in the same
way, at `…/set/repeat`, and such a `change` counts as a `repeat` for
`REPEAT_PRESET_WITHOUT_REPEAT`. A worked example lives in
[`docs/decks/repeater.deck.json`](decks/repeater.deck.json).

### `Stagger` & `Timing`

- `Stagger`: `{ "ms": 45, "order": "document"|"topToBottom"|"leftToRight"|"readingOrder", "reverse": false, "manual": { "<fragmentKey>": 120 }, "distribution": "linear"|"fromCenter"|"fromEdges"|"random", "curve": ..., "totalMs": 600, "seed": 1 }`
  - `distribution` spreads offsets across ranks: `fromCenter` starts the middle piece first, `fromEdges` the outer ones, `random` shuffles deterministically by `seed`.
  - `curve` shapes the offsets over the normalized rank (a Cavalry-style falloff); `totalMs` sets the last offset directly instead of `ms * (count - 1)`.
  - With the defaults (`linear`, no `curve`, no `totalMs`) offsets are exactly `rank * ms`. `manual` entries always win.
  - Text piece keys in `manual` are `<piece>#<n>`: the piece's text and which of the same pieces it is, from 0 (`the#1` is the second `the`). In a text morph a piece that leaves has a `-` in front (`-the#0`), and the others are counted in the new text. In enter, exit and emphasis builds a `-` is always part of the text, and the keys are those of the text on the slide when the build starts, after earlier `change` builds. Lint warns `MANUAL_DELAY_DANGLING_FRAGMENT` for a key that names no piece.
  - In a text morph a leaving `>` and an arriving `->` would both be `->#0`. The arriving piece keeps `->#0` and the leaving one gets a zero before its number: `->#00`. A key with that zero always means a leaving piece.
  - `reverse` flips the rank order before the distribution and curve apply, the same way on enter, exit and emphasis builds and for every `order`. With `linear` the last piece starts first; `fromCenter` and `fromEdges` are symmetric, so they look the same reversed; `random` mirrors its seeded offsets (deterministic for a given `seed`). `manual` entries are not reversed. Without `ms` or `totalMs` every piece starts together and `reverse` changes nothing (lint warning `STAGGER_REVERSE_NO_SPREAD`), except on `keyboard`, which spaces its own keystrokes.
  - `keyboard` exits already run backwards (they backspace from the end); `reverse: true` on a `keyboard` exit removes characters from the start instead.
  - `keyboard` on whole text (`by: "whole"`) types by character, so its `manual` keys name characters (`a#0`). Without a duration, `charsPerSec` sets the speed, or `ms` when it is above 0. A `durationMs` on the build or on its phase sets the time from the start of the first keystroke to the end of the last one, and the gaps scale to fit it. A `manual` entry does not scale. It is the time when that character starts, and the other characters keep their times. An entry that ends after the duration makes the build longer.
  - `keyboard` does not use `distribution`, `curve` or `totalMs`.
  - Orders inside a build: text pieces (`paragraph`, `word`, `character`) follow logical text order for `document` and `readingOrder`, and line order for `topToBottom` (pieces on one line share a rank); `leftToRight` is a lint error inside text. A line ends only at a line break in the text (`\n`), not where the text wraps: without a line break, `topToBottom` starts all pieces together. `by: "child"` ranks children by their stage geometry for `topToBottom`, `leftToRight` and `readingOrder` (8-unit tie groups, as between nodes), and by list order for `document`. In these three orders, also outside a build, a connector counts as in the middle between the elements it joins, and a mark as at its text. A child that is not on the slide during the step takes no turn.
- `Timing`: `{ "delayMs": 0, "durationMs": 350, "curve": ... }`

### Motion check (`MOTION_BREAK`)

Lint plays each step and each slide transition without drawing them. It warns `MOTION_BREAK` when an
element jumps to another place, size or angle, shows or goes away all at once, turns back twice in three
frames, or gets a value that cannot be drawn. The text says how far and when, for example "Jumps 100 px on
the last frame of Build Step 2". An issue in a transition is on the slide that has the element.

- Cuts that the deck asks for do not count: `appear`, builds shorter than one frame, the transition `none`,
  and a Magic Move without `fadeUnmatched`.
- The steps of a build with `fps` do not count. Lint checks such a build as if it were smooth.
- Lint does not check what a text, chart or table shows while it comes in by pieces, shader and repeater
  effects, particles, video, the drawing of a specimen, or the place that a container or `align` gives a node.
- A motion `path` that does not end at the `frame` change jumps too. It gets only
  `MOTION_PATH_ENDPOINT_MISMATCH`, which names the two end points.

### `Curve`

- Preset string: `"linear"`, `"ease"`, `"easeIn"`, `"easeOut"`, `"easeInOut"`, `"fastOutSlowIn"`, `"easeInCubic"`, `"easeOutCubic"`, `"easeInOutCubic"`, or `"keynote.<name>"` (`"keynote.none"`, `"keynote.easeIn"`, `"keynote.easeOut"`, `"keynote.easeInOut"`, `"keynote.fadeMoveAlpha"`, `"keynote.fadeMovePos"`, `"keynote.fadeMoveExit"`, `"keynote.moveIn"`, `"keynote.moveOut"`, `"keynote.moveOutDecel"`, `"keynote.moveOutAccel"`, `"keynote.push"`, `"keynote.reveal"`, `"keynote.slide"`, `"keynote.zoomBigExit"`, `"keynote.magicMove"`, `"keynote.pop"`, `"keynote.fadeMoveInPosition"`, `"keynote.fadeMoveInAlpha"`, `"keynote.fadeMoveOut"`, `"keynote.moveInBounce"`, `"keynote.zoom"`, `"keynote.wipe"`, `"keynote.lineDraw"`, `"keynote.fromDarkness"`). Any other name plays as `linear`. Lint error: `UNKNOWN_CURVE_PRESET`.
- Cubic bezier object: `{ "bezier": [0.2, 0.0, 0.0, 1.0] }` (`x1`, `y1`, `x2`, `y2`; the two `x` values must be from 0 to 1)
- Analytical spring object: `{ "spring": { "damping": 0.72, "stiffness": 380.0 } }`. `damping` must be from 0.2 to 1.5, and `stiffness` from 50 to 4000. The spring sets its own length, so do not add a `durationMs` (lint error `DURATION_WITH_SPRING`).

### `TransitionSpec` (`slide.transition`)

- `type`: `"none"`, `"dissolve"` (default), `"magicMove"`, `"push"`, `"slide"`, `"reveal"`, `"wipe"`, `"iris"`, `"fadeThroughColor"`, `"split"`, `"scale"`, `"flip"`, `"cube"`, `"zoom"`
  - `zoom`: flies into or out of a hub slide's `zoom` node named by `via`; `direction` `"in"` (default, from the hub into the node's target) or `"out"` (from a section's last slide back into the node on the next slide). See [Zoom navigation](#zoom-navigation). Without `via`, it flies through the middle of the stage: zooming in, the outgoing slide grows and the next slide grows out of its centre; zooming out plays the reverse.
  - `slide` is PowerPoint's Cover and Keynote's Move In (the incoming slide moves over the outgoing one); `reveal` is PowerPoint's Uncover (the outgoing slide moves off, uncovering the incoming one).
  - `scale` (zoom, like PowerPoint's Zoom transition): `direction` `"in"` (default) grows the incoming slide from small at `center` (default the middle) while it fades in over the outgoing one; `"out"` shrinks the outgoing slide into `center` while it fades out over the incoming one. Pairs well with `magicMove` for diagram zoom-ins (lint `TRANSITION_UNKNOWN_DIRECTION`).
  - `flip`: the outgoing slide turns over like a card until edge-on, then the incoming one turns in from the other side; `direction` `"left"` (default), `"right"`, `"up"` or `"down"` is the way the near edge travels. Neither slide's back is ever drawn.
  - `cube`: the two slides are neighbouring faces of a cube turning in `direction` (`"left"` default, `"right"`, `"up"`, `"down"`): both travel like a `push` while pivoting about their shared edge. Lint `TRANSITION_UNKNOWN_DIRECTION` for other `flip` / `cube` directions.
  - `split`: the incoming slide opens from a centre seam or closes in to it. `direction` `"verticalOut"` (default; a vertical seam opening left and right), `"verticalIn"`, `"horizontalOut"` or `"horizontalIn"`, like PowerPoint's Split options (lint `TRANSITION_UNKNOWN_DIRECTION`).
- `direction`: `"left"` (default), `"right"` (default of `wipe`), `"up"` or `"down"`; `push`, `slide`, `reveal` and `wipe` also take `"upLeft"`, `"upRight"`, `"downLeft"` and `"downRight"`; `"in"` (default) or `"out"` for `iris`. Any other name plays the default. Lint warning: `TRANSITION_UNKNOWN_DIRECTION`.
- `shape` (`wipe` only): `"edge"` (default, a straight edge moving in `direction`), `"circle"`, `"diamond"` or `"plus"` (growing from `center`, default the middle), or `"bars"` (blinds: `count` bars, default 8, 2..40, each revealed from its leading edge; `left`/`right` sweep vertical bars, `up`/`down` horizontal ones). Lint `TRANSITION_SHAPE_IGNORED`, `TRANSITION_COUNT_IGNORED`, `TRANSITION_COUNT_RANGE`.
- `via` (`zoom` only): id of the zoom node to fly through, on this slide for a zoom in and on the next slide for a zoom out.
- `color`: hex/token (for `"fadeThroughColor"`, default black)
- `center`: `{"x":0.5,"y":0.5}` (for `"iris"`, `"scale"` and the shaped `"wipe"`s)
- Reduced motion turns every transition except `none` and `fadeThroughColor` into a short dissolve.
- `delayMs`, `durationMs`, `curve`, `phases` (`exit`, `move`, `enter`), `stagger`, `text` (`Map<String, TextMorphSpec>`), `elements` (`Map<String, MagicMoveElementSpec>`, below). Without `durationMs`, the theme's `motion.durationMs` counts, or else 500 ms.
- `fadeUnmatched` (`magicMove` only, default `true`): `false` cuts objects without a partner instead of fading them, like Keynote's Fade Unmatched Objects turned off. Outgoing ones disappear as the transition starts and incoming ones appear once every matched object has finished moving. Lint `TRANSITION_FADE_UNMATCHED_IGNORED` on other types.
- `unmatchedExit` / `unmatchedEnter` (`magicMove` only): layer build effect ids (for example `"zoom"`, `"pop"`, `"moveIn"`, `"flip"`, `"drum"`, `"rise"`) that unmatched objects leave and arrive with instead of a fade, like Keynote's object transitions (Object Push ≈ `moveIn`, Object Zoom ≈ `zoom`, Object Pop ≈ `pop`, Object Flip ≈ `flip`, Object Cube ≈ `drum`). Each object plays the effect on its own exit or enter track (the `exit` / `enter` phases, staggered like the fade), steered by the transition's `direction`, as a pure function of the transition's time. They need `fadeUnmatched` (cut wins) and fall back to the fade under reduced motion. Lint: `TRANSITION_UNKNOWN_EFFECT`, `TRANSITION_UNMATCHED_EFFECT_UNSUPPORTED` (content, path and `keyboard` effects), `TRANSITION_UNMATCHED_EFFECT_IGNORED`.
- `elements` (`magicMove` only): per element move overrides, keyed by the destination node's `id` (for a pair joined by a `match` key, the id on the next slide). Each entry is `{ "durationMs": 900, "curve": "easeOut", "path": "M 0 0 C 0 -120 300 -120 300 0" }`, and every field is optional. `durationMs` and `curve` replace the transition's move phase for that element only; a text element's morph shares its phases over this duration. `path` is SVG path data in stage units, relative to the element's start position (normally starting `M 0 0` and ending at the distance it travels); the element follows it by arc length on its move curve. The element always starts and lands where the two slides place it: if the path's end does not match, the difference spreads over the move instead of jumping at the end. An element without an entry moves exactly as before. The transition lasts until the last element lands, and with `fadeUnmatched: false` unmatched objects cut in at that moment. A per element delay is `stagger.manual[id]` (milliseconds after the transition's `delayMs` plus the move phase delay), which replaces the stagger for that element. Lint: `TRANSITION_ELEMENTS_IGNORED` (not a `magicMove`), `TRANSITION_ELEMENT_UNPAIRED` (no travelling element has that id), `INVALID_MOTION_PATH` (path data that does not parse, or a number too large to be finite). Each entry's `durationMs` and `curve` are validated like the transition's own timing: a negative `durationMs` (`NEGATIVE_DURATION_MS`) or a spring outside its damping or stiffness range (`SPRING_DAMPING_OUT_OF_RANGE`, `SPRING_STIFFNESS_OUT_OF_RANGE`) rejects the deck at load.
  ```json
  "transition": {
    "type": "magicMove", "durationMs": 600,
    "stagger": { "manual": { "subtitle": 200 } },
    "elements": { "logo": { "durationMs": 900, "curve": "easeOut", "path": "M 0 0 C 0 -120 300 -120 300 0" } }
  }
  ```
- Per-node override: a node can direct its own arrival or departure with `"magicMove": { "enter": { "effect": "fadeMove", "direction": "up", "args": { "distance": 120 } }, "exit": { "effect": "moveIn", "direction": "left" } }`. `enter` plays when a Magic Move into the node's slide finds no partner for it, `exit` when the Magic Move out of its slide does; each replaces the transition's `unmatchedEnter` / `unmatchedExit` and `direction` for that node only (`direction` falls back to the transition's), and `args` are the effect's own (for example `fadeMove`'s `distance`). So a slide's newcomers can each come from a different side without ghost copies on the previous slide. Each side can also set its own `delayMs`, `durationMs` and `curve`: they replace the transition's exit or enter phase delay, duration and curve for that node only, and unset ones keep the transition's. The node's stagger offset (`stagger.manual`, or its rank in `stagger.order`) still adds on top of the delay. Same rules as above: needs `fadeUnmatched`, falls back to the fade under reduced motion. Only a slide's top-level nodes play their own `magicMove`. A node inside a container arrives and leaves with that container: its own motion is ignored, and its timeline bar shows the container's timing. Lint: `NODE_MAGIC_MOVE_UNKNOWN_EFFECT`, `NODE_MAGIC_MOVE_EFFECT_UNSUPPORTED`, `NODE_MAGIC_MOVE_IGNORED` (no Magic Move enters or leaves the slide), `NODE_MAGIC_MOVE_NESTED` (the node is inside a container). The `direction` and `args` of a node's own `effect` get the same checks as those of a build (`EFFECT_UNSUPPORTED_DIRECTION`, `EFFECT_ARG_…`).
- **Magic Move pairing**: nodes pair across the two slides by `id`, or by an explicit `match` key on the node (`"match": "hero"`), whatever their ids. A keyed node only pairs with a node carrying the same key on the neighbouring slide and never with an unkeyed one, even of the same id (like PowerPoint Morph's `!!` names). Pairing is deterministic: when several nodes share a key, the first in document order on each slide pair and the rest fade (lint `MATCH_KEY_AMBIGUOUS`). Lint also warns `MATCH_KEY_UNPAIRED` (no node on a Magic Move neighbour has the key, or no Magic Move touches the slide) and errors on a blank key (`MATCH_KEY_BLANK`). Children inside a travelling container, at any depth, pair by the same rule, and only with a child of the container that theirs pairs with. A child whose key belongs to an element outside that container fades. A `code` element travels as one card, directly on a slide and in a container. Its surface, padding and line highlights blend, and its code changes token by token as in a `change` build: tokens that both slides have move, the others fade out or in. Connectors never pair: they fade. Also, a live specimen paired under different ids restarts rather than carrying its state through the move.

---

## 5. Build Effects (`BuildEffectRegistry.Standard`)

| Effect ID | Tier | Supported Kinds | Piece Delivery | Supported Directions | Default Duration | Args (`ParamSpec`) |
|---|---|---|---|---|---|---|
| `appear` | Layer | All | Yes | — | `0 ms` | — |
| `dissolve` | Layer | All | Yes | — | `500 ms` | — |
| `fadeMove` | Layer | All | Yes | 8-way (`left`,`right`,`up`,`down`,`upLeft`,`upRight`,`downLeft`,`downRight`) | `600 ms` | `distance` (`Float`, default `96`) |
| `moveIn` | Layer | All | Yes | 8-way | `650 ms` | `bounce` (`Boolean`, default `false`). Travels just far enough to clear the stage edge, with no fade: an `enter` arrives from off stage, an `exit` (shown as **Move out** in the Studio) leaves it |
| `wipe` | Layer | All | Yes | 8-way | `600 ms` | — |
| `iris` | Layer | All | Yes | `in`, `out` | `600 ms` | `centerX` (`0..1`, `0.5`), `centerY` (`0..1`, `0.5`) |
| `zoom` | Layer | All | Yes | — | `500 ms` | `fromScale` (`enter` `0.01`, `exit` `1`), `toScale` (`enter` `1`, `exit` `0.01`), `scaleDelay` (`0`), `axis` (`both`, `x`, `y`; default `both`), `originX` (pivot, `0..1`, `0.5`), `originY` (pivot, `0..1`, `0.5`), `fadeWindow` (share of the build that the fade takes, `1`). Keep the `toScale` of an `enter` and the `fromScale` of an `exit` at `1`: the element is at its own size there, so another value makes it jump |
| `pop` | Layer | All | Yes | — | `450 ms` | `initialScale` (`0.25`), `overshootScale` (`1.12`) |
| `blur` | Layer | All | Yes | — | `500 ms` | `radius` (`Float`, default `64`) |
| `fromDarkness` | Layer | All | Yes | — | `700 ms` | — |
| `keyboard` | Text | `text` | Yes | — | `50 ms`/char | `seed` (`1`), `caret` (`true`), `charsPerSec` (`22`) |
| `lineDraw` | Path | `shape`, `connector` | No | `startToEnd`, `endToStart`, `fromCenter`, `clockwise`, `counterClockwise` | `800 ms` | `includeEndpoints` (`true`) |
| `draw` | Path | `mark` | No | `forward` (default), `backward` | `600 ms`, linear | — . The Studio offers it for `enter` builds. The pen inks the mark line by line at one constant speed, so a long line takes longer than a short one |
| `erase` | Path | `mark` | No | `forward` (default), `backward` | `500 ms`, linear | — . The Studio offers it for `exit` builds. The pen removes the mark the same way: `forward` erases from the start of the range |
| `trace` | Content | All | No | 8-way | `1000 ms` | — |
| `sparkle` | Content | All | No | 8-way | `900 ms` | — |
| `shimmer` | Content | All | No | — | `900 ms` | — |
| `emerge` | Content | `loupe` (glass) | No | — | `900 ms` | — |
| `melt` | Content | `loupe` (glass) | No | — | `800 ms` | — |
| `jiggle` (emphasis) | Layer | All | Yes | — | `500 ms` | `amplitude` (deg, `4.5`), `cycles` (`4`) |
| `rise` | Layer | All | Yes | `up`, `down`, `left`, `right` | `750 ms` | `distance` (em, `0.9`), `reveal` (`true`), `revealPadding` (em, `0.12`), `fadeWindow` (`0.35`) |
| `focusPull` | Layer | All (+ emphasis) | Yes | — | `900 ms` | `radius` (em, `0.3`), `restOpacity` (`0.45`), `fromScale` (`1.06`), `focusFrom` (`0`), `focusTo` (`1`), `focusWidth` (em, `1.2`), `settle` (`true`) |
| `wave` (emphasis) | Layer | All | Yes | — | `2000 ms` | `amplitude` (em, `0.18`), `rotation` (deg, `0`), `scale` (`0`), `cycles` (`2`), `phasePerPiece` (`0.08`), `shape` (`sine`), `fade` (`0.15`) |
| `trackingBreathe` (emphasis) | Layer | `text` | Yes | — | `3000 ms` | `amplitude` (em per glyph, `0.12`), `cycles` (`1`), `phasePerLine` (`0.15`), `shape` (`sine`), `fade` (`0.12`) |
| `axisWave` (emphasis) | Layer | `text` | Yes | — | `2400 ms` | `axis` (tag, `wght`), `amplitude` (axis units, `200`), `offset` (`0`), `cycles` (`2`), `phasePerPiece` (`0.08`), `phasePerLine` (`0`), `shape` (`sine`), `fade` (`0.15`) |
| `axisRise` | Layer | `text` | Yes | `up`, `down`, `left`, `right` | `900 ms` | `axis` (tag, `wght`), `axisFrom` (axis units, `-300`), `distance` (em, `0.5`), `reveal` (`true`), `revealPadding` (em, `0.12`), `fadeWindow` (`0.35`) |
| `scramble` | Layer | `text` (+ emphasis) | Yes | — | `900 ms` | `charset` (`glyphs`, `letters`, `upper`, `lower`, `digits`, `binary`, `hex`, `symbols`; default `glyphs`), `characters` (custom set, overrides `charset`), `swaps` (glyph changes per piece, `14`), `dim` (scrambled glyph opacity, `0.55`), `lockAt` (`0.85`), `fadeWindow` (`0.1`), `seed` (`1`) |
| `fontCycle` | Layer | `text` (+ emphasis) | Yes | — | `1200 ms` | `fonts` (comma-separated deck font families, required), `swaps` (font changes per piece, `8`), `lockAt` (`0.85`), `fadeWindow` (`0.1`), `seed` (`1`) |
| `drum` | Layer | All (+ emphasis) | Yes | `up`, `down` | `900 ms` | `angle` (deg, `90`), `radius` (em, `0.6`), `perspective` (camera distance, em, `6`), `turns` (whole emphasis revolutions, `1`), `fadeWindow` (enter/exit fade share, `0.2`) |
| `liquid` | Layer | All (+ emphasis) | Yes | — | `1200 ms` | `amount` (em, `0.2`), `scale` (ripple size, em, `0.9`), `flow` (cycles per build, `1.5`), `fadeWindow` (`0.4`), `seed` (`1`) |
| `flip` | Layer | All (+ emphasis) | Yes | `up`, `down`, `left`, `right` | `800 ms` | `angle` (deg, `90`), `perspective` (camera distance, em, `6`), `turns` (whole emphasis revolutions, `1`), `fadeWindow` (enter/exit fade share, `0.2`) |
| `pulse` (emphasis) | Layer | All | Yes | — | `600 ms` | `amount` (scale swell, peak scale is `1 + amount`, `0.15`), `cycles` (`1`), `phasePerPiece` (`0`) |
| `spin` (emphasis) | Layer | All | Yes | — | `900 ms` | `turns` (whole turns, rounded so pieces land upright, `1`), `clockwise` (`true`) |
| `shake` (emphasis) | Layer | All | Yes | — | `600 ms` | `amplitude` (em, `0.08`), `cycles` (`5`), `axis` (`horizontal`, `vertical`; default `horizontal`), `shape` (`sine`), `seed` (for the `noise` shape, `1`), `phasePerPiece` (`0`), `fade` (`0.1`) |
| `colorPulse` (emphasis) | Layer | All | Yes | — | `800 ms` | `color` (hex or theme token; default the slide's accent), `strength` (`0..1`, `1`), `cycles` (`1`) |
| `depthStack` (emphasis) | Layer | All | No | — | `4000 ms` | `turns` (whole turns of the stack direction, `1`), `swing` (deg; above `0` sways instead of turning, `0`), `cycles` (sways per build, rounded to the nearest half, at least `0.5`; `1`), and for a node without `repeat`: `count` (`30`), `distance` (stage units per copy, `3`), `angle` (deg, `45`), `nearColor` (default the slide's accent), `farColor` (`#1A1426`). See [Repeater copies](#repeater-copies-repeat) |
| `letterField` | Layer | All (+ emphasis) | No | — | `2400 ms` | `spread` (enter/exit, `0.7`), `mode` (`ripple`, `wave`; default `ripple`), `lift` (em, `0.25`), `swell` (`0.15`), `tilt` (deg, `8`), `dim` (`0.5`), `cycles` (`1`), `phasePerCopy` (`0.12`), `fade` (`0.02` to `0.5`, `0.15`), and for a node without `repeat`: `columns` (`9`), `rows` (`7`), `farOpacity` (`0.2`), `farScale` (`0.7`). See [Repeater copies](#repeater-copies-repeat) |
| `outlineDraw` | Layer | `text` | Yes | — | `1400 ms` | `strokeColor` (hex or theme token; default the slide's accent), `strokeWidth` (em, `0.025`), `trace` (share of the build that traces the outline, `0.7`), `fillAt` (share of the build where the fill starts, `0.55`) |
| `auroraFill` (emphasis) | Layer | `text` | Yes | — | `6000 ms` | `colors` (2 or 3 comma-separated hex colours or theme tokens, `accent, secondary`), `speed` (drift cycles per build, `1`), `scale` (light radius as a share of the text box, `0.45`), `fadeIn` (share of a pass used to ease the lights in, `0` to `0.5`, `0.15`), `fadeOut` (the same for easing them out, `0.15`), `seamless` (with `repeat`, fade only at the first start and the last end and keep drifting, `false`), `fade` (older single share for both ramps, `0.15`; see [5.2](#52-glyph-presets-outlinedraw-aurorafill-hairlinebuild)) |
| `hairlineBuild` | Layer | `text` | Yes | `up`, `down` | `900 ms` | `distance` (em, `1`), `revealPadding` (em, `0.08`), `fadeWindow` (`0`); the line-box mask is always on |
| `bounce` (emphasis) | Layer | All | Yes | — | `900 ms` | `height` (em, `0.3`), `hops` (`1` to `4`, `1`), `stagger` (`0` to `0.9`, `0.5`) |
| `wordPop` (emphasis) | Layer | All | Yes | — | `1000 ms` | `amount` (scale swell, peak scale is `1 + amount`, `0.18`), `stagger` (`0.6`) |
| `swing` (emphasis) | Layer | All | Yes | — | `1100 ms` | `angle` (deg, `10`), `swings` (`1` to `6`, `2`), `stagger` (`0.4`) |
| `blurFocus` (emphasis) | Layer | All | Yes | — | `800 ms` | `radius` (em, `0.06`), `dim` (opacity while blurred, `0.8`), `stagger` (`0`) |
| `weightPulse` (emphasis) | Layer | `text` | Yes | — | `1000 ms` | `axis` (tag, `wght`), `amount` (axis units, `250`), `stagger` (`0.5`) |
| `colorSweep` (emphasis) | Layer | All | Yes | — | `1000 ms` | `color` (hex or theme token; default the slide's accent), `strength` (`0..1`, `1`), `stagger` (`0.6`) |
| `rainbow` (emphasis) | Layer | All | Yes | — | `1600 ms` | `strength` (`0..1`, `0.85`), `spread` (hue turns across the text, `1`), `speed` (hue turns per build, `1`) |
| `sheen` (emphasis) | Content | All | No | 8-way | `1200 ms` | `highlightColor` (`#FFFFFF`), `intensity` (`1.15`) |

### Recipes: moving off stage and scaling from an edge

Move an element off the stage, or onto it, without fading: `moveIn` with a `direction` computes the
travel that clears the stage edge, so the node needs no off-stage `frame` (which lint would flag as
`STAGE_OUT_OF_BOUNDS` for text and code). In a container with a `scale` or a `rotation`, the direction and
the travel still count on the slide.

```json
"builds": [
  { "kind": "exit", "beat": 1, "effect": "moveIn", "direction": "left", "durationMs": 600, "curve": "easeInOut" }
]
```

Shrink left-aligned text into a heading without it drifting off its left edge: set the node's
`origin` (the pivot) to the left edge and animate `scale` with a `change` build. The frame stays at
its final left edge for the whole build.

```json
"origin": { "x": 0, "y": 0.5 },
"builds": [
  { "kind": "change", "beat": 1, "set": { "scale": 0.6667 }, "durationMs": 600, "curve": "easeInOut" }
]
```

### Recipe: zoom into a part of a slide

Put the content in one `stack`, and change the `scale` and the `offset` of that `stack` on a step. The
rest of the slide does not need a change. The stack covers the whole slide, and its `origin` is its
top left corner:

```json
{
  "id": "diagram",
  "frame": { "x": 0, "y": 0, "w": 1920, "h": 1080 },
  "origin": { "x": 0, "y": 0 },
  "stack": { "children": [] },
  "builds": [
    { "kind": "change", "beat": 1, "durationMs": 900, "curve": "easeInOut",
      "set": { "scale": 3, "offset": { "x": -3300, "y": -1500 } } },
    { "kind": "change", "beat": 2, "durationMs": 900, "curve": "easeInOut",
      "set": { "scale": 1, "offset": { "x": 0, "y": 0 } } }
  ]
}
```

Step 1 fills the slide with the region at `x` 1100, `y` 500, which is 640 wide and 360 high. Step 2 goes
back to the whole slide. For another region, use these two formulas. `x`, `y`, `w` and `h` are the
region, in the units of the slide:

- `scale` = the smaller of `1920 / w` and `1080 / h`
- `offset.x` = `960 - scale * (x + w / 2)`, and `offset.y` = `540 - scale * (y + h / 2)`

They are for a slide of 1920 by 1080 and for a stack with exactly this `frame` and `origin`. A region with
the proportions of the slide fills it. Any other region is shown whole and in the center, with some of
the content around it.

- **To move to another region**, add a `change` with the `scale` and `offset` of that region. No step back
  to the whole slide is needed.
- **What stays in place:** the background of the slide, and each element outside the stack. Put a title
  there, after the stack in the list, so that it is drawn on top.
- **Builds inside the stack** work as usual, also on the step that zooms.
- **Text and shapes** are drawn again at the new size, so they stay sharp. An image has only the pixels of
  its file. Many copies made with `repeat` (48 or more) are drawn from a picture at twice the size of the
  slide. Both get soft when the zoom needs more pixels than that.
- **With reduced motion**, the zoom takes 150 ms.
- **Lint** does not report an element that the zoom pushes over the edge of the slide, all of it or a part,
  if another step shows it inside. It still reports an element that no step shows inside, one that appears
  outside the slide while the zoom is on, and one that its own values put outside.

A full example is in [`docs/decks/zoom-into-diagram.deck.json`](decks/zoom-into-diagram.deck.json). To fly
into another slide, see [Zoom navigation](#zoom-navigation).

### 5.0 Piece delivery (`by`)

Which `by` units split a build into pieces. Enter, exit and emphasis builds behave the same; every
other combination plays on the whole node with the build's own duration, and lint warns
`BUILD_BY_UNSUPPORTED` with the reason. A chart is judged by the type it has when the build starts.

| Effects | `whole` | `child` (container with children) | `paragraph`, `word`, `character` (`text` nodes) | `code`, `shape`, `image` and other nodes |
|---|---|---|---|---|
| Layer effects: `appear`, `dissolve`, `fadeMove`, `moveIn`, `wipe`, `iris`, `zoom`, `pop`, `blur`, `fromDarkness`, `jiggle`, every motion preset | Yes | Yes | Yes, but `depthStack` and `letterField` play on the whole node | Whole node: only text splits into words, and code moves with its own token warp |
| `keyboard` (`text` only) | Types by character | Whole node: text has no children | Yes | Lint error: `keyboard` is text only |
| Content effects: `trace`, `sparkle`, `shimmer` (and loupe `emerge`, `melt`) | Yes | Yes | Whole node: a shader effect paints the node, not glyph pieces | Whole node |
| `lineDraw` (`shape`, `connector`) | Yes | Whole node: traces one path | Whole node | Whole node |
| `draw`, `erase` (`mark`) | Yes | Whole node | Whole node | Whole node |

A `loupe` has children, but `by: "child"` plays on the whole loupe (`BUILD_BY_UNSUPPORTED`), because its
builds move only the lens.

Charts take four more units, `series`, `set`, `elementInSeries` and `elementInSet` (Keynote's By
Series, By Set, By Element in Series and By Element in Set; PowerPoint's By Series, By Category, By
Element in Series and By Element in Category). Each delivers the chart's axes first (a pie has none), then its series,
categories or single values, each piece after the one before unless a `stagger` spreads them; the
pieces grow in (bars rise, wedges open), or fade with `dissolve` and pop with `appear`. They apply to
`enter` and `exit` builds with layer effects; a line or area chart splits by series only and a pie
by wedge (lint `CHART_BY_COARSENED`), and anything else plays on the whole node
(`BUILD_BY_UNSUPPORTED`). On an `enter`, `"perBeat": true` gives each piece its own beat from the
build's `beat` on, like Keynote's one click per piece; lint `BUILD_PER_BEAT_BEATS` warns when the
slide runs out of beats (the rest arrive on its last beat) and `BUILD_PER_BEAT_UNSUPPORTED` when the
build has no chart or table unit. The semantics, sources and order rules are in
[Chart delivery](CHART-DELIVERY.md).

Tables take three more units, `row`, `column` and `cell` (Keynote's By Row, By Column and By Cell).
Each piece brings its own cells, with their fill, rules and text: rows top to bottom, columns left
to right, or cells row by row. Each cell of a piece plays the build's layer effect, and the pieces
follow one another unless a `stagger` spreads them. They apply to `enter` and `exit` builds with
layer effects, and `perBeat` steps through them as it does for charts. Anything else plays on the
whole node (`BUILD_BY_UNSUPPORTED`). See [Tables](TABLES.md).

When an `enter` or `exit` build plays by `child`, `paragraph`, `word` or `character`, or with `keyboard`,
the `surface` of the container or text follows its pieces. It fades in with the piece that starts
first, and fades out with the piece that ends last. With `appear` and `keyboard` it shows and goes at once.

Silent coarsening at render time (no lint, because it depends on the fonts at hand):

- `character` needs the node's font declared in the deck's `fonts`; without a font resolver the text cannot be certified safe to split, so it is drawn by word.
- Text the renderer cannot split safely (for example a script that shapes across words) is drawn as one piece with the build's overall progress.
- `by: "child"` on a node without children, or a text unit on empty text, keeps the whole-node timing.

### 5.1 Motion presets and channels

`rise`, `focusPull`, `wave`, `trackingBreathe`, `axisWave`, `axisRise`, `scramble`, `fontCycle`, `drum`, `flip`, `liquid`, `pulse`, `spin`, `shake`, `colorPulse`, `outlineDraw`, `auroraFill`, `hairlineBuild` and the text emphasis presets (`bounce`, `wordPop`, `swing`, `blurFocus`, `weightPulse`, `colorSweep`, `rainbow`) are **motion presets**: typographic effects built
from per-piece animatable **channels**. Each preset turns its `args` into default channels, and a
build's `channels` map overrides any of them field by field, so you can change one curve, window or
amplitude and keep the rest. Most presets work on any node, and shine with `by: "character"` or `"word"`.
These work only on `text` nodes: `trackingBreathe`, `axisWave`, `axisRise`, `scramble`, `fontCycle`,
`outlineDraw`, `auroraFill`, `hairlineBuild` and `weightPulse` (lint error `EFFECT_UNSUPPORTED_NODE_KIND`).
Per-character delivery needs the node's font declared in the deck's `fonts`: without a font
resolver the text cannot be certified safe to split, so `by: "character"` quietly falls back to
word pieces. `trackingBreathe` spreads pieces within a line, so a one-word line then does not move.
The glyph presets (`trackingBreathe`, `axisWave`, `axisRise`, `scramble`, `fontCycle`, `outlineDraw`
and `auroraFill`) change glyphs, which a whole text node does not have. On a whole text node they
are drawn by character, with every character on the build's own timing (no stagger).
`trackingBreathe` by paragraph is also drawn by character, and each character keeps its
paragraph's timing.

Channels and units (lengths are in em of the piece's font size). For whole-node delivery 1 em is one
line of the node's height. A whole text node without a height (a text box, or a frame without `h`)
uses its font size. With `by: "child"`, a text child uses its own font size, and any other child
uses the container's height:

| Channel | Rest | Unit |
|---|---|---|
| `opacity` | `1` | 0..1 |
| `offsetX`, `offsetY` | `0` | em |
| `scale`, `scaleX`, `scaleY` | `1` | factor (`scale` multiplies the axis scales) |
| `rotation` | `0` | degrees |
| `blur` | `0` | em |
| `tracking` | `0` | em per glyph, spread around the centre of each line |
| `axis.<tag>` | `0` | offset in the axis's own units (for example `axis.wght`, `axis.wdth`) |
| `scramble` | `0` | 0..1 share of each piece's characters drawn as substitute glyphs |
| `fontCycle` | `0` | 0..1 share of each piece's characters drawn in a cycling substitute font family |
| `rotationX`, `rotationY` | `0` | degrees of 3D rotation (positive tips the top edge, or swings the right edge, away) |
| `offsetZ` | `0` | em towards the viewer |
| `distort` | `0` | em of liquid ripple displacement |
| `tint` | `0` | 0..1 share of the way each piece's colour moves towards a tint colour (alpha unchanged) |

An `axis.<tag>` channel varies a variable font axis per piece. Its value is added to the piece's
resting coordinate and clamped to the axis range; an axis the face does not have is ignored. The
tag is the four-character OpenType tag. Axis motion needs the node's variable font declared in the
deck's `fonts` (with `"variable": true`), and it draws only for plain single-style left-to-right
pieces (no brush, shadow, background, decoration or baseline shift); other pieces keep their normal
paint and still play the other channels. Each moving piece keeps its resting centre as its advance
changes.

The `scramble` channel draws cycling substitute glyphs in place of a piece's characters. At `1`
every non-space character is substituted; as it falls, characters lock into the real text from the
start of the piece, so a `1 → 0` tween decodes left to right (a one-character piece shows its own
glyph only at `0`). Substitutes are centred in the resting cell of the character they replace
(condensed when wider than it), so the line never reflows, and are drawn at the preset's `dim` opacity. The `scramble` preset sets the
glyph set and swap rate; adding a `scramble` channel to another preset uses the default `glyphs`
set. Glyphs the font lacks are skipped. Like axis motion, it needs the node's font declared in the
deck's `fonts` and draws only for plain single-style left-to-right pieces without surrogate pairs,
combining marks or shaping that merges characters (ligatures such as `fi`); other pieces keep their own glyphs and still play the other channels.

The `fontCycle` channel works the same way with typefaces: that trailing share of characters is
drawn in a family picked from the `fontCycle` preset's `fonts` list (deck font family names, at the
node's weight and style where the family has them), scaled and shifted so its ink matches the
height and baseline of the node's own glyph, condensed if wider than the resting cell, and
characters lock into the node's own font from the start of the piece. A family that is not declared
in the deck's `fonts`, or lacks a glyph, falls back to the node's font. The channel only acts inside
the `fontCycle` preset, which supplies the families; add other channels to that build (for example
`"channels": { "offsetY": { "from": 0.5, "to": 0 }, "axis.wght": { "from": -300, "to": 0 } }`) to
combine font cycling with movement or axis motion.

The `rotationX`, `rotationY` and `offsetZ` channels place pieces in 3D and draw them with
perspective. All the pieces of a text share one vanishing point at the centre of the text box, so a
line of letters reads as one surface. The camera sits `perspective` em in front of the text (the
`drum` and `flip` argument; `6` for channels added to other presets). A piece rotates around its
`transformOrigin` (its centre by default) after `rotation` and `scale` apply in its own plane, and
fades out as it turns edge-on, so it never shows its mirrored back. `drum` rolls pieces around a
horizontal drum `radius` em behind them, like the reels of a slot machine: `up` brings them up from
below and sends them away over the top. `flip` turns them in place, around their vertical axis for
`left` and `right` or their horizontal axis for `up` and `down`. As an emphasis both make `turns`
whole revolutions (rounded), so they always land facing the viewer. Enters and exits also fade
over `fadeWindow` of the build, so pieces never pop in at full opacity while they swing fast near
edge-on. On a whole node (no pieces), the 3D placement applies around the node's centre,
with its flat translation, scale and rotation on top.

The `distort` channel ripples a piece's pixels as if seen through moving water: each pixel is
pushed by up to that many em along a smooth field of overlapping waves `scale` em long, which
flows `flow` cycles over the build. The pieces of one text share a single continuous field, so a
ripple runs across letters rather than restarting in each. `liquid` starts an enter fully rippled
and settles it sharp while fading in over `fadeWindow`, ripples an exit away while fading out, and
as an emphasis swells to `amount` over the first 30% of the build and settles again. Adding a
`distort` channel to another preset uses a `0.9` em ripple flowing `1.5` cycles.

The emphasis presets `pulse`, `spin`, `shake` and `colorPulse` start and end at rest. `pulse`
swells `scale` to `1 + amount` and back once per cycle; `spin` turns `rotation` through whole turns
with an in-out curve; `shake` jitters `offsetX` (or `offsetY` with `"axis": "vertical"`) and fades
the jitter in and out over `fade`; `colorPulse` swells the `tint` channel to `strength` and back.
When a `pulse` or `colorPulse` swell would not land at rest on its own (a non-zero `phasePerPiece`
or fractional `cycles`), it fades in and out over the first and last 15% of the build.
The `tint` channel moves each piece's red, green and blue towards a colour, keeping its alpha:
`colorPulse` takes it from `color` (the slide's accent when unset), and a `tint` channel added to
another preset uses `#FF9F0A`. Under reduced motion they all stay at rest.

The text emphasis presets `bounce`, `wordPop`, `swing`, `blurFocus`, `weightPulse`, `colorSweep`
and `rainbow` also start and end at rest, so the text never shifts after the build. On a whole text
node, `wordPop` is drawn by word and the others, except `blurFocus`, by character. Their `stagger`
argument is the share of the build that the start of the effect travels across the pieces, from
the first to the last: each piece plays over the remaining `1 - stagger` of the build. `stagger`
works on whole text too, unlike the build's own `stagger`. `bounce` hops `offsetY` up `height` and
back, each further hop lower; `wordPop` swells `scale` to `1 + amount` and settles with a small dip;
`swing` rocks `rotation` from side to side, smaller each time; `blurFocus` blurs and dims, holds,
then snaps back into focus; `weightPulse` swells the `axis` (default `wght`) by `amount` and back;
`colorSweep` washes the `tint` channel to `strength` in `color` and back; `rainbow` tints each
piece with a hue that turns across the text (`spread`) and over the build (`speed`).
`axisWave`, `axisRise` and `weightPulse` only move text whose every face is a variable font with the
driven axis. Studio lists them disabled, with the line "only for variable fonts", for other text,
and lint warns (`AXIS_EFFECT_NEEDS_VARIABLE_FONT`) about such builds in existing decks.
The axis never leaves the range of the font. So a `weightPulse` does not move text that is already at the
maximum of its axis, or at the minimum with a negative `amount` (lint warning `AXIS_EFFECT_AT_FONT_LIMIT`).
`sheen` is the `shimmer` light band played as an emphasis: it passes over the glyphs in the
`direction` given (default top left to bottom right) and leaves them exactly as they were.

A channel value is `base + wave` over the piece's progress (`0..1`):

```json
"channels": {
  "offsetY": { "from": 1.1, "to": 0, "curve": { "bezier": [0.2, 0.9, 0.1, 1] }, "window": [0, 0.8] },
  "rotation": { "keyframes": [{ "at": 0, "value": 6 }, { "at": 0.7, "value": -1, "curve": "easeOut" }, { "at": 1, "value": 0 }] },
  "scale": { "wave": { "amplitude": 0.05, "cycles": 2, "phasePerPiece": 0.1, "shape": "sine", "fade": 0.2 } }
}
```

- **Tween**: `from`, `to` (a missing end uses the rest value), `curve`, and `window` (`[start, end]`
  slice of the progress the tween spans, for example to finish a fade early). Keyframes use `window` too.
- **Keyframes**: sorted `{ "at", "value", "curve" }` stops; each `curve` shapes the segment that ends
  at that stop. Keyframes take precedence over `from`/`to`.
- **Wave**: `amplitude`, `offset`, `shape` (`sine`, `triangle`, `square`, `saw`, `noise` with
  `seed`), `cycles` over the progress (0 or more, default `1`), `phase`, `phasePerPiece` and `phasePerLine` (fractions of a
  cycle, for travelling waves), and `fade` (share of the progress used to ease the wave in and out,
  0 to 0.5).

Timing: the build `curve` remaps each piece's progress before the channels apply their own curves
(presets default to `linear`), and `stagger` (with its `distribution`, `curve` and `totalMs`) sets
when each piece starts. `focusPull` used as an emphasis computes blur and opacity from a focal point
travelling across the text; an explicit `blur` or `opacity` channel replaces that sweep.

Lint: `UNKNOWN_MOTION_CHANNEL` (warning), `INVALID_MOTION_WINDOW`, `EMPTY_MOTION_KEYFRAMES`,
`MOTION_KEYFRAME_OUT_OF_RANGE`, `MOTION_KEYFRAMES_UNSORTED`, `INVALID_MOTION_WAVE` and
`NEGATIVE_STAGGER_TOTAL_MS` (errors). A worked example deck lives in
[`docs/decks/motion-presets.deck.json`](decks/motion-presets.deck.json).

### 5.2 Glyph presets: `outlineDraw`, `auroraFill`, `hairlineBuild`

`outlineDraw` and `auroraFill` change how each text piece is painted, not where it is. On a whole
text node they are drawn by character, all at the same time. Both combine with the other channels: with an `axis.<tag>` or
`scramble` channel, the outline traces and the aurora lights the varied or substitute glyphs.

- `outlineDraw` traces the outline of every glyph with one stroke. Each contour starts tracing at
  the same time, and `stagger` spreads the pieces. The whole outline is drawn by `trace` of the
  build. From `fillAt` the fill fades in while the stroke fades out, so the build ends on the
  resting text. As an exit it plays backwards.
- `auroraFill` shows two or three soft coloured lights that drift behind the glyphs, as if the text
  were a window. All the pieces of a text share one field, in text-box coordinates. The field
  depends only on the build's progress, so the same time always draws the same frame. A
  whole-number `speed` loops without a seam, so `"repeat": "loop"` with `"fade": 0` keeps the lights
  on while the beat is held. `"speed": 0` holds a still field. The lights only show while the build
  plays: still exports and PDFs show the resting text. Lint `AURORA_FILL_COLORS_INVALID` (error)
  flags a `colors` value that is not 2 or 3 hex colours or theme tokens.

  **Colour list format.** `colors` stays one string: the entries in order, separated by commas.
  Each entry is a theme colour token (`accent`, `secondary`, `positive` and the other theme
  colours) or a hex colour (`#RRGGBB` or `#AARRGGBB`). For example:
  `"accent, secondary, #7CE0C3"`. Studio reads and writes the same string, so older decks load
  and draw unchanged. Studio does not offer the string as a text field. Its **Colors** section shows
  one row per colour, with a swatch. Each row picks a theme colour from a list, or **Custom color**
  with a hex field. The section adds colours up to three, removes them down to two, and moves them
  up and down. When Studio writes a list, it puts one space after each comma and writes hex in
  upper case. Choosing the default list again removes the argument.

  **Fades and repeats.** `fadeIn` and `fadeOut` are shares of one pass. Each pass of a repeated
  build fades in and out again, unless `seamless` is `true`. Then only the first pass fades in and
  only the last pass fades out, and the lights keep drifting from pass to pass. The repeat itself
  comes from the build's `repeat` and `autoReverse` (see
  [`Build`](#build-builds-array-on-nodespec)), which Studio shows in the **Repeat** section. The
  length of a cycle is the build's `durationMs`, and `speed` is the drift in cycles per pass.

  An older deck may set `fade` instead. It sets both `fadeIn` and `fadeOut` when they are not set.
  Studio shows it as those two fields, and writes them when one of them is edited. Equal `fadeIn`
  and `fadeOut` draw the same frames as the same `fade`.
- `hairlineBuild` is `rise` with its line-box mask always on, a tighter mask (`revealPadding`
  `0.08`), a one-em climb and no fade: each line climbs out of its own line box. It moves layers
  only, so it also works with `by: "whole"`. When there is no fade, the climb is at least the
  height of the piece's own mask box, plus the padding and a 0.25 em margin. This holds for every
  delivery mode, so a tall line height or multi-line text still starts and ends fully outside its
  mask. `distance` is then a minimum. `rise` with `"reveal": true` already does the masked climb;
  `hairlineBuild` only changes the defaults.

The hairline rule is not part of `hairlineBuild`: a rule drawn by the build would disappear when the
build ends. Draw it as its own `shape` line node with a `lineDraw` build on the same beat:

```json
{ "id": "title", "text": { "value": "Hairline\nbuild" },
  "builds": [{ "kind": "enter", "beat": 1, "effect": "hairlineBuild", "by": "paragraph", "stagger": { "ms": 140 } }] },
{ "id": "rule", "frame": { "x": 160, "y": 760, "w": 1100, "h": 4 },
  "shape": { "geometry": "line", "stroke": { "color": "accent", "width": 3, "cap": "round" } },
  "builds": [{ "kind": "enter", "beat": 1, "effect": "lineDraw", "direction": "startToEnd", "delayMs": 250, "durationMs": 900 }] }
```

A worked example deck lives in [`docs/decks/text-effects.deck.json`](decks/text-effects.deck.json).

---

## 6. Registered Specimens (`AllDocumentDecks`)

Custom and discovered decks have access to `AllDocumentDecks.allSpecimens` (39 registered specimens). A parameter is listed with its range and its default:

### Foundation (`foundation.*`)
- `foundation.ambientMesh` — Ambient Vertex Mesh (`loop("time", 6000 ms)`), param `driftScale` `0..2` (`1`)
- `foundation.dottedLeaderRow` — Dotted Leader Row, params `leading`, `trailing`, `highlight` `0..1` (`0`), `trailingSizeSp` `10..40` (`17`), `trailingLineHeightSp` `12..56` (`24`)

### Shaders Quickie 2025 (`shaders.*`)
- `shaders.trippyKaleidoscope` (`12000 ms`, param `folds` `3..12` (`6`))
- `shaders.journeyDunes` (`14000 ms`, param `shimmer` `0..2` (`1`))
- `shaders.hazeScrollHeader` (`8000 ms`)
- `shaders.liquidGlassLens` (`8000 ms`)
- `shaders.raindropsWindow` (`10000 ms`, param `intensity` `0.2..2` (`1`))
- `shaders.colorEvolution` (params `r`, `g`, `b` `0..1` (`0`) and `a` `0..1` (`1`))
- `shaders.liveUvStatic` (param `blue` `0..1` (`1`))
- `shaders.liveUvAnimated` (`6283 ms`, param `speed` `0..4` (`1`))
- `shaders.sdfGoalCircle` (param `radius` `0.05..0.95` (`0.5`))
- `shaders.sdfRawDistance` (param `radius` `0.05..0.95` (`0.5`))
- `shaders.sdfStepCircle` (param `radius` `0.05..0.95` (`0.5`))
- `shaders.sdfCsgSubtract`
- `shaders.sdfCsgUnionSubtract`
- `shaders.plaidHyperspaceStarfield` (`16000 ms`, param `uPlaidMix` `0..1` (`0.65`))

### Jewel Talk 2024 (`jewel.*`)
- `jewel.taskBasedProfilers`
- `jewel.addDeviceDialog` (`12000 ms`)
- `jewel.geminiAuthCard` (`4000 ms`)
- `jewel.geminiPromptInput` (`12000 ms`)
- `jewel.geminiStreamingChat` (`10000 ms`)
- `jewel.geminiChatComposer` (`8000 ms`)
- `jewel.referencesBouncyExpand` (`3500 ms`)
- `jewel.geminiToolWindowFull` (`6000 ms`)
- `jewel.confettiPartyPopper` (`1400 ms`, param `mirrored: Boolean` (`false`))
- `jewel.markdownStandaloneSample` (`14000 ms`)
- `jewel.swingComposeInterop`
- `jewel.microinteractionScrollFab` (`8500 ms`)
- `jewel.microinteractionEnabledButton` (`2400 ms`)
- `jewel.adaptiveDemoWizard` (`5400 ms`)
- `jewel.adaptiveWireframePanes` (`6400 ms`, param `widthFraction: Float` `0.35..0.96` (`0.72`))
- `jewel.m3ExpressiveShowcase` (`9400 ms`)
- `jewel.springTokenTree`
- `jewel.geminiLoadingChoreography` (`2400 ms`)
- `jewel.referencesBouncySpringV2` (`2200 ms`)
- `jewel.cohesionIdeShowcase` (param `panel`: `"ideFull"` (default), `"idePreview"`, `"emulator"`, `"settings"` or `"comparison"`)

### Not Just Plain Text 2024 (`njpt.*`)
- `njpt.jewelMarkdownSplitDemo` (`14000 ms`)
- `njpt.geminiDarkMarkdownChat` (`12000 ms`)

### Typography (`typography.*`)
- `typography.axisBreath` (`2400 ms`, params `text` (`"Variable"`), `font` (`"Roboto"`), `size` `48..400` (`220`), `phasePerCharacter` `0..2` (`0.6`))
