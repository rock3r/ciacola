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
patch is a merge patch, so a change replaces the whole `rows` list. [Changes](#changes) says how the
table moves from the old cells to the new ones.

## Editing in Studio

Select one table and click **Edit Data…** in the **Table** section of the inspector. The **Table Data**
window opens. You can move it, so you see the slide change while you edit. The window has one field for
each cell. Header cells are bold, on a darker or lighter fill, and an empty one shows `Header`.

- **Saving.** A cell is saved when you leave it. Each saved cell is one undo step.
- **Keys.** `Tab` and `Shift+Tab` go to the next and the previous cell. `Enter` goes to the cell below.
  `Esc` puts back the text of the cell. If there is nothing to put back, `Esc` closes the window.
- **Rows and columns.** The **Row** and **Column** menus insert or delete at the cell with the focus.
  You cannot delete the last row or the last column.
- **Header rows and columns.** A row that you insert above a header row is a header row too, so
  `headerRows` goes up by one. A row below the last header row is a normal row. When you delete a header
  row, `headerRows` goes down by one. Columns follow the same rules.
- **Widths and alignment.** If the table has `columnWidths` or `columnAlign`, a new column copies the
  value of the column that you inserted it from. A deleted column takes its value with it.
- **Pasting from a spreadsheet.** The cells fill the table from the cell with the focus to the right and
  down. The table gets more rows and columns when it needs them. This is one undo step.
- **Line breaks.** A cell shows a line break as `↵`. The deck file keeps the line break. You cannot type
  one in this window, but you can paste a spreadsheet cell that has one.

On a later Build Step, the **All steps** and **This step** choice of the inspector also works here:

- **This step** writes the complete new `rows` list to the `change` of that Build Step.
- **All steps** changes the cells where they come from: the table itself, or the last `change` that has
  `rows`. All Build Steps that show these cells change.

A later `change` that has its own `rows` always keeps its cells. So a new row or a new text does not
appear there. But if this `change` does not set `columnWidths`, `columnAlign`, `headerRows` or
`headerColumns`, it uses the new values of the build before it. Check these builds after you insert or
delete rows or columns.

The colours, the text size and the column widths are edited in the deck file.

## Rendering

Ciacola draws a table as a grid inside the node's `frame`:

- Every row has the same height: the frame height divided by the number of rows.
- Column widths follow `columnWidths`, or are equal when it is empty.
- Each cell draws its fill, its text and the rule below it. Text is centred vertically, aligned by
  `columnAlign`, padded on both sides, and wraps. Text that does not fit ends with an ellipsis.
- Header cells use the theme's `body` font in bold. Body cells use the `body` font at regular weight.
  Other axes of the `body` role apply to both. Its `wght` axis applies to neither.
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

## Changes

A `change` build that sets `table` moves the table from its old state to its new one. It follows the
time and the curve of the build.

- **Table look.** The text size, the column widths, the row heights and the colours change smoothly.
- **New rows and columns** fade in while the table makes room for them. Rows and columns that go away
  fade out while their room closes.
- **A cell whose text stays** is drawn once and stays solid. When its text breaks into other lines,
  the lines change halfway through the build.
- **A cell whose text changes** fades from the old text to the new one in its place. A cell that
  becomes a header, or stops being one, fades between regular and bold text in the same way.

Ciacola pairs the old and the new rows in this order:

1. Rows with the same cells.
2. Between those rows, rows with the same first cell. This is usually the name of the row.
3. Between those rows, rows by position, from the top.

A row without a pair is new or goes away. Pairs keep their order. So a row that moves past another
row fades out in its old place and fades in at its new one. Columns pair in the same way: by the
cells they have in the paired rows, then by their top cell, then by position.

The table is composed once when the change starts and once when it ends. The text is laid out once for
each end. Each frame then places and draws the cells. The text is laid out again during the change
only when a container, and not the `frame` of the table, changes the size of the table.

A Magic Move does not use these rules. It fades from the old table to the new one while the table
travels.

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

Insights checks the text of the cells as it checks other text: `TINY_STAGE_TEXT` when it is drawn smaller
than 28 units, and `LOW_CONTRAST` when it is hard to read on the fill of its cell or on what is behind the
table.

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
- **Cost.** A table that only comes in or goes out is composed once per build step. Each cell reads the clock only in its own
  graphics layer, so a build changes layers, not the layout, on each frame.

### Choices the sources leave open

These are Keynote-like defaults. Each one is listed as an open question in the pull requests.

1. The order of cells for `cell`: row by row, left to right. Keynote does not document it.
2. Header rows are delivered as ordinary rows, not as one first piece.
3. The Keynote "Content" variants (empty table first, then the contents) are not supported yet.
4. An exit takes the pieces away last first, as chart exits do. Keynote does not document the order.
5. Each piece runs the build's full layer effect. Charts instead grow, fade or pop their pieces.

## Frame rate

Issue #166 asks for 60 fps on two reference machines, bepi and coso. Only coso has been measured
so far. On coso, the measured frame times follow the machine's load, not the table: no run happened
on an idle machine, so 60 fps is not yet shown for every scene.

### How it is measured

`TableDeliveryFrameRateSpectreTest` measures table delivery in a real window. It is a Spectre test,
so `check` does not run it. Run it with:

```bash
./gradlew :deck:spectreTest --tests '*TableDeliveryFrameRateSpectreTest*'
```

The test shows a table of 12 rows and 8 columns, with a header row and a header column, in a
1600×900 dp Story window in Present mode. It plays each scene with the presenter's own navigation
call. A frame probe in the same window records the time of every frame. Each scene plays once to
warm up and then 3 measured times.

The scenes are delivery by row, by column and by cell, each with a stagger, with a reversed stagger,
and with `perBeat` stepping forward and then back. A staggered exit by cell, and the table at rest
during a dissolve and a push transition, complete the set. Two control scenes play the same
transitions between empty slides. When a control misses the budget too, the machine is slow at that
moment, not the table.

For each scene the test reports these values:

- p50, p95 and p99 of the interval between two frames.
- Dropped frames: the 60 fps frames that an interval skipped. A 33 ms interval drops one frame.
- The highest 1-minute load average when a measured pass of the scene started.

A scene meets 60 fps when its p95 interval is at most 16.7 ms. The test fails on that budget only
with `-Pciacola.enforceFrameBudgets=true`.

### Results on coso

| | |
|---|---|
| Machine | coso: MacBook Pro, Apple M1 Max (10 CPU cores, 24 GPU cores), 64 GB, macOS 27.3 |
| Display | Built-in Liquid Retina XDR, 120 Hz, so an idle frame interval is 8.3 ms |
| JDK | JetBrains Runtime 25.0.4.1 (aarch64) |
| Date | 2026-12-17, 01:51 to 01:55 CET |
| Load (1 min) | 94 when the run started, 47 when it ended. Measured under load: see below |

| Scene | Frames | p50 (ms) | p95 (ms) | p99 (ms) | Dropped frames | Load (1 min) | Meets 60 fps |
|---|---|---|---|---|---|---|---|
| row, stagger | 425 | 8.3 | 27.4 | 60.1 | 39 | 85.7 | no |
| row, stagger reversed | 434 | 8.3 | 25.1 | 51.2 | 32 | 84.4 | no |
| row, perBeat forward | 1970 | 8.3 | 23.4 | 50.7 | 144 | 84.4 | no |
| row, perBeat back | 136 | 8.3 | 35.1 | 57.8 | 17 | 82.5 | no |
| column, stagger | 318 | 8.3 | 27.7 | 59.5 | 31 | 80.6 | no |
| column, stagger reversed | 324 | 8.4 | 25.2 | 49.0 | 27 | 80.6 | no |
| column, perBeat forward | 1444 | 8.3 | 16.4 | 38.5 | 50 | 80.6 | yes |
| column, perBeat back | 103 | 8.3 | 17.1 | 51.8 | 6 | 79.7 | no |
| cell, stagger | 555 | 8.3 | 13.6 | 32.8 | 18 | 77.7 | yes |
| cell, stagger reversed | 527 | 8.3 | 14.1 | 43.2 | 28 | 77.7 | yes |
| cell, perBeat forward | 1684 | 8.3 | 16.3 | 53.9 | 131 | 77.8 | yes |
| cell, perBeat back | 139 | 8.3 | 14.9 | 29.7 | 2 | 76.9 | yes |
| cell exit, stagger | 563 | 8.3 | 12.3 | 29.3 | 12 | 76.9 | yes |
| at rest, dissolve transition | 382 | 8.3 | 12.5 | 33.2 | 10 | 76.4 | yes |
| at rest, push transition | 367 | 8.3 | 10.2 | 37.4 | 13 | 76.4 | yes |
| control: dissolve, no table | 387 | 8.3 | 10.1 | 42.5 | 11 | 76.4 | yes |
| control: push, no table | 369 | 8.3 | 13.1 | 31.8 | 8 | 74.5 | yes |

Other builds ran on coso during every run. The test waited up to two hours for the 1-minute load
average to fall below 20. It fell to 17.8 once, but rose to 86 during that run. This table is the
last run, and it is taken under load.

### What the runs show

The misses follow the load, not the table code. Four runs on the same build gave these results:

| Run (CET) | Load (1 min) | Scenes that meet 60 fps | p95 range (ms) |
|---|---|---|---|
| 23:40 | 151 at start, 85 at end | 15 of 15 | 9.0 to 11.2 |
| 01:02 | 25 at start, 86 at end | 0 of 15 | 23.4 to 92.4 |
| 01:44 | 122 to 139 | 0 of 15 | 76.1 to 312.1 |
| 01:51 (the table above) | 86 down to 75 | 9 of 17 | 10.1 to 35.1 |

The first run had no control scenes, and its two transition scenes were set up wrongly (a cut, then
a dissolve). Its delivery scenes are valid.

Three observations point at the machine, not the table:

- In the last run, the scenes met the budget as the load fell. By row missed and by cell met it,
  but both draw every cell in its own graphics layer, and by cell evaluates more pieces.
- The first run met the budget in every scene at a load average higher than the runs that missed.
  So the load average measures the other work only roughly.
- The offscreen benchmark `TableFrameBudgetBenchmarkTest` (1920×1080, 12×6 cells) draws a frame of a
  by-cell build in 2.0 ms at p50 on Metal and 1.5 ms on the CPU raster backend (p95 1.9 ms), at a
  load average of about 120. That is about an eighth of the 16.7 ms budget.

No profile showed a cost in the table renderer or the delivery code, so nothing was changed there.

### What remains

- Run the benchmark on coso when no other builds are running, and record the table here.
- Run it on bepi. This report does not cover bepi.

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
