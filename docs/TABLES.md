# Tables

How the `table` node stores, draws and lints a grid of text, and how its `enter` and `exit` builds
deliver it by row, by column or by cell. The schema reference is
[DECK-SCHEMA §3, `table`](DECK-SCHEMA.md#payload-reference). Table delivery follows the model that
[Chart delivery](CHART-DELIVERY.md) set for charts.

## Schema

A table is a list of rows. Each row is a list of cell strings.

```json
"table": {
  "rows": [
    ["Tool", "Cold start", "Warm start"],
    ["Gradle", "41 s", "6 s"],
    ["Bazel", "55 s", "4 s"]
  ],
  "headerRows": 1,
  "columnWidths": [2, 1, 1],
  "columnAlign": ["start", "end", "end"]
}
```

| Field | Default | Meaning |
|---|---|---|
| `rows` | `[]` | The cells, row by row. A row with fewer cells than the widest row has empty cells at its end |
| `headerRows` | `1` | How many rows at the top are header rows |
| `headerColumns` | `0` | How many columns at the start are header columns |
| `columnWidths` | equal | Relative column widths. `[2, 1, 1]` makes the first column twice as wide as each of the others |
| `columnAlign` | `"start"` | Text alignment per column: `"start"`, `"center"` or `"end"` |
| `textSize` | `28` | Cell text size in slide units. One line of text is 1.2 times this size |
| `banded` | `false` | Fills every second body row, so long rows are easier to follow |
| `textColor` | `foreground` | Cell text colour: a theme token or hex |
| `headerFill` | `surface` | Fill behind header rows and header columns |
| `bandFill` | `surface` at half opacity | Fill behind banded rows |
| `lineColor` | `border` | The rules between rows and after the header |

Like every payload, `table` can change on a later beat with a `change` build that sets `table`. The
patch is a merge patch, so a change replaces the whole `rows` list. The table shows the new cells
when the change starts.

## Rendering

Ciacola draws a table as a grid inside the node's `frame`:

- Every row has the same height: the frame height divided by the number of rows.
- Column widths follow `columnWidths`, or are equal when it is empty.
- Each cell draws its fill, its text and the rule below it. Text is centred vertically, aligned by
  `columnAlign`, padded on both sides, and wraps. Text that does not fit ends with an ellipsis.
- Header cells use the theme's body font in bold. Body cells use the body font at regular weight.
- A thin rule in `lineColor` separates rows. The rule below the last header row and the rule after
  the last header column are twice as thick. The table has no outer border.

The cell text uses the deck's normal text drawing, so PDF export keeps cell text selectable and
searchable. Drawing depends only on the payload, the frame, the theme and the deck clock, so the
Live Stage, the Presenter, stills, PDF, PNG and MP4 export draw the same pixels.

### Theme colours

Every default colour is a theme role, so a table reads correctly in light and dark themes and
follows a theme or slide palette change:

| Part | Theme role |
|---|---|
| Cell text | `foreground` |
| Header fill | `surface` |
| Band fill | `surface`, at half opacity |
| Rules | `border` |

## Lint

All table lint codes are warnings. A table with a warning still loads and draws. Ciacola checks the
table as authored and as each `change` build that sets `table` leaves it.

| Code | When |
|---|---|
| `TABLE_EMPTY` | The table has no rows, or no cells. Nothing is drawn |
| `TABLE_RAGGED` | A row has fewer cells than the widest row. The missing cells draw empty |
| `TABLE_COLUMNS_LENGTH` | `columnWidths` or `columnAlign` has more or fewer entries than the table has columns. Extra entries are ignored; missing ones use the default |
| `TABLE_BAD_WIDTH` | A column width is zero, negative or not finite. That column uses width `1` |
| `TABLE_HEADER_RANGE` | `headerRows` or `headerColumns` is negative, or larger than the table |
| `TABLE_BAD_TEXT_SIZE` | `textSize` is zero, negative or not finite. The table uses `28` |
| `TABLE_BAD_COLOR` | A colour field is neither hex nor a theme token. The default colour is used |
| `TABLE_ROWS_TOO_TIGHT` | The frame gives each row less height than one line of text (1.2 times `textSize`), so the text is cut |

## Delivery

An `enter` or `exit` build on a table can split it into pieces with three `by` units:

| `by` | Keynote | Pieces, in order |
|---|---|---|
| `whole` | All At Once | The whole table |
| `row` | By Row | One piece per row, top to bottom |
| `column` | By Column | One piece per column, left to right |
| `cell` | By Cell | One piece per cell, row by row, left to right in each row |

### What the presentation apps do

Keynote offers seven deliveries for a table build in and build out (Keynote '09 User's Guide,
"Creating a table build", p. 126): All At Once, By Row, By Column, By Cell, and three "Content"
variants. By Row "moves the table onto the screen row by row". By Row Content "moves the entire
empty table onto the screen, and then inserts the content row by row". The current Keynote User Guide
keeps the piece-by-piece model: "you can have tables, charts, lists or blocks of text appear on a
slide all at once or piece by piece", and "by default, each build is set to appear when you click".
The Keynote 2 manual adds that "all elements of a table use the same build style" (p. 111).

PowerPoint has no table delivery units. It animates a table as one object: "you can either animate
the entire table at one time or you decide not to animate at all" (Indezine). Microsoft's own advice
is to "mimic the effect" by converting the table to drawing objects or by splitting it into separate
tables, and then to animate each part.

So Ciacola follows Keynote, and uses the same rules as chart delivery wherever Keynote does not say.

### Semantics

- **Each piece brings its own cells.** A row, column or cell arrives with its fill, its rules and
  its text, as in Keynote's By Row, By Column and By Cell. There is no empty table first.
- **Each piece plays the build's effect.** Each cell of the piece runs the build's layer effect on
  its own layer: `moveIn` moves each row in from its side, `pop` pops each cell, `dissolve` fades
  each piece. Distances come from the whole table's frame, so all pieces travel the same way. This
  matches Keynote, where every element of a table uses the build's style.
- **Pieces follow one another.** Without a `stagger`, each piece starts when the one before it
  ends. A `stagger` with `ms` or `totalMs` overlaps them instead, with its `distribution` and
  `curve`. `reverse` delivers the pieces last to first.
- **`perBeat`** (on `enter` builds) gives each piece its own beat, like Keynote's default of one
  click per piece. The build's `beat` brings the first piece, the next beat the second, and so on.
  Lint `BUILD_PER_BEAT_BEATS` names how many beats are missing. Pieces without a beat arrive on the
  slide's last beat. Stepping back removes one piece at a time.
- **Exit.** An `exit` takes the pieces away last first, unless `reverse`, as a chart exit does.
- **Header rows are rows.** A header row is delivered as its own piece, like any other row.
- **Fallbacks.** An `emphasis` with a table unit, or a content or path effect (`trace`, `sparkle`,
  `shimmer`, `lineDraw`), plays on the whole table, with lint `BUILD_BY_UNSUPPORTED`. A table unit
  on a node that is not a table also plays on the whole node. With reduced motion, a build fades the
  whole table, and a `perBeat` build fades each beat's piece in.
- **Determinism.** Every frame is a function of the deck clock and the build's plan, so scrubbing,
  stepping back, stills and export repeat the same frames.
- **Cost.** The table is composed once per build step. Each cell reads the clock only in its own
  graphics layer, so a build changes layers, not the layout, on each frame.

### Choices the sources leave open

These are Keynote-like defaults. Each one is listed as an open question in the pull requests.

1. The order of cells for `cell`: row by row, left to right. Keynote does not document it.
2. Header rows are delivered as ordinary rows, not as one first piece.
3. The Keynote "Content" variants (empty table first, then the contents) are not supported yet.
4. An exit takes the pieces away last first, as chart exits do. Keynote does not document the order.
5. Each piece runs the build's full layer effect. Charts instead grow, fade or pop their pieces.

## Sources

- Apple, *Keynote '09 User's Guide*, "Creating a Table Build", p. 126 (copy hosted by ManualsDir):
  <https://www.manualsdir.com/manuals/548167/apple-keynote-09.html?page=126>
- Apple, *Keynote 2 User's Guide*, "Table builds", p. 111 (copy hosted by ManualsDir):
  <https://www.manualsdir.com/manuals/548437/apple-keynote-2.html?page=111>
- Apple, *Keynote User Guide for Mac*, "Animate objects onto and off a slide in Keynote on Mac":
  <https://support.apple.com/en-gb/guide/keynote/tan72234bb6/mac>
- Microsoft, "I want to animate individual cells, rows, or columns in my table":
  <https://support.microsoft.com/en-au/office/i-want-to-animate-individual-cells-rows-or-columns-in-my-table-a161e49c-3801-4385-95b4-de84253593d1>
- Indezine, "Animate Ungrouped Tables in PowerPoint 2013 for Windows":
  <https://www.indezine.com/products/powerpoint/learn/tables/2013/animate-ungrouped-table-in-ppt.html>
