# Chart delivery

How `chart` nodes build in pieces: the `by` units on `enter` and `exit` builds that split a chart
into its axes, series, sets and elements, and `perBeat`, which gives each piece its own beat. The
schema reference is [DECK-SCHEMA §5.0](DECK-SCHEMA.md#50-piece-delivery-by).

## What the presentation apps do

### Keynote

Keynote's chart builds offer six deliveries (Keynote 2 manual, "Chart builds", p. 112):

| Keynote delivery | What moves, in order |
|---|---|
| All At Once | "the whole chart as a single object" |
| Background First | "each chart axis onto the screen, followed by all the data elements at once" |
| By Series | "each chart axis onto the screen and then the data elements, one entire series at a time" |
| By Set | "each chart axis onto the screen and then the data elements, one entire set at a time" |
| By Element in Series | "the chart axes onto the screen, and then each separate data element, one series at a time" |
| By Element in Set | "each chart axis onto the screen, and then each separate data element, one set at a time" |

A set is the values that share a category (one row of the chart data); the manual uses the term
without defining it. The current Keynote User Guide keeps the piece-by-piece model without naming
the options: objects can "appear on a slide all at once or piece by piece. For example, you can have
a pie chart appear one wedge at a time", and "by default, each build is set to appear when you click.
That means if a pie chart has five wedges, you need to click five times for the whole chart to be
visible on the slide" (Animate objects, see sources). Interactive charts use the separate Magic
Chart build, which "animates the different chart data series".

### PowerPoint

PowerPoint's chart effect options are As One Object, By Series, By Category, By Element in Series
and By Element in Category, with a "Start animation by drawing the chart background" checkbox that
draws the plot area first (Indezine, PowerPoint 2013). The object model names the same units:
`PpChartUnitEffect` has `ppAnimateBySeries`, `ppAnimateByCategory`, `ppAnimateBySeriesElements`,
`ppAnimateByCategoryElements` and `ppAnimateChartAllAtOnce`. The choices depend on the chart type: a
bar chart offers all four, "but for a line chart, you'll only see by series or category" (How-To
Geek). Each piece becomes its own animation, so each can start on click, with or after the previous
one.

Neither source describes reversing the order within a chart build, so `reverse` below is ours.

## Ciacola's units

| `by` | Keynote | PowerPoint | Pieces, in order |
|---|---|---|---|
| `whole` | All At Once | As One Object | The chart, axes and marks together |
| `series` | By Series | By Series | The axes, then one piece per series |
| `set` | By Set | By Category | The axes, then one piece per category |
| `elementInSeries` | By Element in Series | By Element in Series | The axes, then each value: all of the first series, then the next |
| `elementInSet` | By Element in Set | By Element in Category | The axes, then each value: every series in the first category, then the next |

- **The axes come first.** Every unit but `whole` starts with the axes, grid and labels as their own
  piece, as Keynote does and as PowerPoint does with the chart background drawn first. Keynote's
  Background First is `series` on a single-series chart, or `whole` with the axes kept: it has no
  unit of its own. A pie has no axes, so its build starts with the first wedge. A delay for `axes` in
  the `stagger` of a pie does nothing.
- **Pieces follow one another.** Without a stagger, each piece starts when the one before it ends,
  so the build plays like Keynote's or PowerPoint's pieces set to start after the previous one. A
  `stagger` with `ms` or `totalMs` overlaps them instead, with its `distribution` and `curve`, and
  `reverse` delivers the data pieces last to first (the axes still come first on entry).
- **`perBeat`** (on `enter` builds) gives each data piece its own beat, like Keynote's default of one click per piece and
  PowerPoint's pieces set to start on click: the build's `beat` brings the axes and the first piece,
  the next beat the second piece, and so on. The slide needs a beat for every piece; lint
  `BUILD_PER_BEAT_BEATS` names how many are missing, and pieces without a beat arrive on the slide's
  last one. Stepping back removes one piece at a time, at once and without animation, and stills, PDF, jumps and video export show
  exactly the pieces delivered by that beat.
- **What each piece does.** A piece arrives as the chart itself moves: bars rise from the baseline,
  a part of a stacked bar grows from the end of the part below it (above it for negative values),
  pie wedges open where they stand, lines and areas grow up from the axis, and the axes fade in. `dissolve` fades the
  pieces without growing them and `appear` shows each at once; every other effect grows them.
  An `exit` plays the same pieces backwards: marks shrink to where they grew from, last piece first unless
  `reverse`, and the axes leave last. Chart units apply to `enter` and `exit` builds;
  an `emphasis` with a chart unit plays on the whole chart.
- **Chart types.** Bars (grouped and stacked) take every unit. A line or area chart draws each series
  as one shape, so it takes `series` only, as in PowerPoint; `set` and the element units fall back to
  `series`. A pie has one series and one wedge per category: `set` and both element units deliver a
  wedge at a time (Keynote's "one wedge at a time"), without an axes piece, and `series` falls back to `whole`.

Builds on one beat run in order, whole or in pieces: an `enter`, a `change` that sets `chart` and an
`exit` on the same beat each play when the one before them ends, and the chart always shows the first
one still in progress. Once an exit has finished the chart stays hidden until a later enter on the beat starts (a change in
between moves the data unseen), and an exit ends a `perBeat` delivery (its later beats deliver nothing more, and a re-entry shows the chart whole or in its own pieces); every partial delivery masks marks in its own unit, so a
`perBeat` enter `by: series` and an exit `by: set` hide each mark either of them hides. A build's pieces are those of the chart when it starts, after every change
before it: an `exit` after a `change` that added a series takes that series away too. A `perBeat`
enter keeps the order it planned on its first beat, delivers the chart as it is on each later beat
(changes between its beats included), and keeps what it has not delivered yet hidden, even while a
later change animates the rest; a series a change adds meanwhile is shown with the change. With reduced motion a build fades the whole chart, and a `perBeat` build fades each beat's pieces in
together. Everything is a function of the deck clock and the build's plan, as for text and child delivery:
scrubbing, stepping back, stills and export repeat the same frames.

## Lint

- `BUILD_BY_UNSUPPORTED` (warning): a chart unit on a node that is not a chart, on an `emphasis`, or
  with an effect that paints the whole node (`trace`, `sparkle`, `shimmer`, `lineDraw`). It plays on
  the whole node.
- `CHART_BY_COARSENED` (warning): a unit the chart type cannot split as asked, with the unit it
  falls back to.
- `BUILD_PER_BEAT_UNSUPPORTED` (warning): `perBeat` without a chart unit that splits the node; the
  build plays on its own beat. `perBeat` exists on `enter` builds only, so on an `exit` it fails to
  load.
- `BUILD_PER_BEAT_BEATS` (warning): the slide ends before the last piece's beat.

## Sources

- Apple, *Keynote User Guide for Mac*, "Animate objects on and off a slide in Keynote on Mac":
  <https://support.apple.com/en-gb/guide/keynote/tan72234bb6/mac>
- Apple, *Keynote User Guide for Mac*, "Change build order and timing":
  <https://support.apple.com/guide/keynote/change-build-order-and-timing-tan3ad5f8d82/mac>
- Apple, *Keynote User Guide for Mac*, "Add or delete a chart" (Magic Chart):
  <https://support.apple.com/kb/ph16952>
- Apple, *Keynote 2 User's Guide*, "Chart builds", p. 112 (copy hosted by ManualsDir):
  <https://www.manualsdir.com/manuals/548437/apple-keynote-2.html?page=112>
- Microsoft, `PpChartUnitEffect` enumeration (PowerPoint VBA):
  <https://learn.microsoft.com/en-us/office/vba/api/powerpoint.ppchartuniteffect>
- Microsoft, `AnimationSettings.ChartUnitEffect` property (PowerPoint VBA):
  <https://learn.microsoft.com/en-au/office/vba/api/powerpoint.animationsettings.chartuniteffect>
- Indezine, "Animating Charts in PowerPoint 2013 for Windows":
  <https://www.indezine.com/products/powerpoint/learn/animationsandtransitions/2013/animating-charts.html>
- How-To Geek, "How to Animate Parts of a Chart in Microsoft PowerPoint":
  <https://www.howtogeek.com/796778/how-to-animate-parts-of-a-chart-in-microsoft-powerpoint/>

Microsoft's own end-user article on chart effect options could not be reached when this was written,
so the PowerPoint UI names come from the object model and the two tutorials above.
