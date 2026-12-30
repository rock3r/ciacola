# Charts

How to edit the data of a `chart` element in Studio. The fields of a chart in the deck file are in the
[deck schema](DECK-SCHEMA.md). [Chart delivery](CHART-DELIVERY.md) says how a chart comes in piece by piece.

## Editing in Studio

Select one chart and click **Edit Data…** in the **Chart** section of the inspector. The **Chart Data**
window opens. You can move it, so you see the slide change while you edit.

The window shows the data as in a spreadsheet:

|  | 2025 | 2026 |
|---|---|---|
| **Q1** | 12 | 14 |
| **Q2** | 18 | 21 |

The first row has the names of the series. The first column has the categories. The corner stays empty.

- **Saving.** A cell is saved when you leave it. Each saved cell is one undo step.
- **Keys.** `Tab` and `Shift+Tab` go to the next and the previous cell. `Enter` goes to the cell below.
  `Esc` puts back the old text of the cell. If there is nothing to put back, `Esc` closes the window.
- **Categories and series.** The **Category** and **Series** menus insert or delete at the cell with the
  focus. New ones get a name that is not used yet, such as `Category 5`, and the value 0. You cannot delete
  the last category or the last series.
- **An empty chart.** A button adds the first category and the first series.

### Numbers

Studio saves only numbers. When a text is no number, the field shows an error and `Enter` stays in the
cell. The old number comes back when you leave the cell.

| You type or paste | Studio saves | Why |
|---|---|---|
| `12.50` | 12.5 | One point is always the decimal point. |
| `1.234` | 1.234 | The same rule. It is never 1234. |
| `12,5` | 12.5 | One comma is the decimal sign. |
| `1,234` | nothing | It can be 1234 or 1.234. Type `1234` or `1.234`. In a pasted block, see below. |
| `1,234.5` or `1.234,5` | 1234.5 | The last sign is the decimal sign. |
| `1,234,567` | 1234567 | The same sign more than once makes groups. |
| `1 234,5` or `1'234.5` | 1234.5 | Spaces and apostrophes can make groups. |
| `-3`, `−3` or `+3` | -3, -3 or 3 | A sign goes in front. |
| `12%` or `€ 12` | 12 | One percent sign or currency sign is left out. |
| `5e-4` | 0.0005 | Studio shows very small numbers like this. |

### Series with fewer or more values

A series can end before the last category. It cannot have a gap between two values.

- When you empty the last value of a series, the series gets shorter.
- You cannot empty a value in the middle. The old number comes back.
- When you type a value after the end of a short series, the places between get the value 0.
- A new category gets the value 0 in each series that goes on up to it. A series that ends before the new
  category stays short.
- Values after the last category are not drawn. The window does not show them, but it says that they are
  there. They stay in the deck file, and they still do not show after you insert or delete a category.

### Pasting from a spreadsheet

The cells fill the chart from the cell with the focus to the right and down. The chart gets more
categories and series when it needs them. This is one undo step.

- In a pasted block, the other numbers say what `1,234` means. Next to `0.5` it is 1234. Next to `0,5` it is
  1.234, and `1.234` is 1234. When no other number says it, `1,234` is 1234 and `1.234` is 1.234.
- A pasted value that is empty or no number does not change the old value. In a new place it becomes 0.
- An empty name does not change the old name. A new category or series then gets a name like `Series 3`.
- To paste a complete block with its names, click the name of the first series or the first category.
  Studio puts the block in the corner when the first cell of the block is empty, or when a text would
  otherwise go where a number belongs.

### Colours

If the chart has `colors`, each series keeps its colour when you insert or delete another series. In a pie,
each slice keeps its colour when you insert or delete another category. A new one takes the next colour that
is left over in the list, or else a theme colour that the list does not have. A chart without `colors` uses the
theme colours by position, so the colours of the series after the new or deleted one change.

### Pie charts

A pie draws only its first series. You can edit all the series, and the window says that only the first
one is drawn.

### Later Build Steps

On a later Build Step, the **All steps** and **This step** choice of the inspector also works here:

- **This step** writes the new data to the `change` of that Build Step.
- **All steps** changes the data where it comes from: the chart itself, or the last `change` that has it.

A `change` can replace `series` and `categories` separately, each as a complete list. So a Build Step can share
both lists, one or none of them with the Build Step that you edit:

- **None.** The build keeps its data and its colours. If the list `colors` came from the edited build,
  Studio writes the old colours to this `change`.
- **Only the categories.** The build gets the new names of categories. Its own values stay.
- **Only the series.** The build gets the new values and names of series. Its own category names stay.

If the build shares one of the lists, a new or a deleted category also changes its other list, so each
value stays with its category. A new category has the value 0 there. Change it on that build.

The colours and the size of the labels are edited in the deck file.
