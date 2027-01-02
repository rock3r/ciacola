# Ciacola User Guide

This guide covers presenting, authoring, reviewing, and exporting decks in Ciacola. For the `.deck.json` file format see [DECK-SCHEMA.md](DECK-SCHEMA.md), and for internal architecture see [DECK-FOUNDATION.md](DECK-FOUNDATION.md).

**Shortcut notation:** shortcuts are written macOS-first. On Linux and Windows, read `⌘` as `Ctrl`, `⌥` as `Alt`, `⇧` as `Shift` and `↩` as `Enter` (for example `⇧⌘Z` is `Ctrl+Shift+Z`). Ciacola's own tooltips, menus and hints always show the form for your OS.

---

## 1. Running Ciacola and Choosing a Deck

Launch the desktop app from the repository root (Gradle auto-provisions JetBrains Runtime 25 on first run):

```shell
./gradlew :deck:run
```

Ciacola starts with the welcome window. There you can create a deck, open a deck file, or open an example. Closing the welcome window quits the app. To go straight to a deck, name it when you start the app, as shown below.

### The welcome window

- **`New Deck…`** (`⌘N`) asks for a name and a folder. It suggests the folder of the open deck, or your documents folder when no deck of yours is open. It creates the document `<name>.ciacola` there, with a dark theme, a light theme and one title slide, and opens it. The document is one file that also holds the images and fonts that you add. To keep the deck as separate files, for example in Git, type a name that ends in `.deck.json`. Images then go into the folder `<name>.assets` beside the deck file. If the deck cannot be created, the window says why. On Linux, choose a name that is not in use: Ciacola does not replace a file there.
- **`Open…`** (`⌘O`) opens a `.ciacola` document or a `.deck.json` file from any folder.
- **Recent** lists the last 20 deck files that you opened, with the latest one first. Each row shows the title, the folder, and when you opened the deck. The latest deck is selected, so `Enter` opens it. Use the arrow keys to move, and `Enter` or a double click to open.
- **Examples** lists the decks that come with the app. An example opens read-only and does not go on the recent list, unless its file is in the decks folder on your disk.

A recent deck whose file is gone stays in the list and says `File not found`. Right-click a recent deck, or press `⇧F10` (`Shift+F10` or the Menu key on Windows and Linux), to show its file in the file manager or to choose **`Remove from Recent`**. This does not delete the file.

### Creating, opening and closing decks in Studio

The **File** menu has the same commands. **`New Deck…`**, **`Open…`** and **`Open Recent`** save the open deck first. **`Open Recent ▸ Clear Recent Decks`** empties the list and leaves the files where they are. **`Close Deck`** (`⌘W`) saves the open deck and goes back to the welcome window. It is not available while you present.

### Opening a deck from the file manager

This works in the packaged app, not with `./gradlew :deck:run`.

- **macOS:** double-click a `.ciacola` document, drop it on the Ciacola icon in the Dock, or choose **Open With ▸ Ciacola**. It works when Ciacola is closed and when it already runs. macOS learns the file type when you move the app to the Applications folder or start it once.
- **Linux:** run `sh install-desktop-entry.sh` in the Ciacola folder once. After that, a double click on a `.ciacola` document opens it.
- **Windows:** the package has no installer, so Windows does not know the file type. Right-click a document, choose **Open with ▸ Choose another app**, select `ciacola.exe`, and choose **Always**.
- **Command line, on every system:** `ciacola talk.ciacola`. The path must be the only argument. A name such as `lint` or `pack` is a command, not a file.

If a deck is open, Ciacola saves it first, as **`Open…`** does. It opens one deck at a time: when you choose several files, it opens the first one and tells you that the others were not opened. (On Linux, the file manager starts Ciacola once for each file.)

A file that you open during a presentation does not interrupt it. After the presentation, Studio tells you that the file was not opened. Then choose **File ▸ Open…**.

On Windows and Linux, a double click on a document that is already open brings its window to the front. A double click on another document starts a second Ciacola.

A `.deck.json` file does not open with a double click, because the system sees only a `.json` file. Use **`Open…`** or the command line.

### What Studio remembers

The recent decks are in `recent-decks.json` in the app config folder. All workspaces share this list.

Studio saves what it remembers in `session.json` in the app config folder. It is the same file from every folder that you start Ciacola from. The first time, Studio copies the file of an older version there. The file holds:

- the deck that was open last, and its last slide and Build Step. A run under Compose Hot Reload opens this deck again;
- the theme that you pick for each deck;
- the width of the inspector, the height of the Speaker Notes in it, and the sections that you collapsed;
- the size of the notes text in the presenter view;
- the screens that you choose for the slides and for the presenter view;
- whether Studio warms up the presentation in the background (`View ▸ Warm Up Presentation in Background`), and where its notice sits.

The size and the position of the main window, and of tool windows such as the Timeline window, are in files of their own, in the `windows` folder next to `session.json`. Studio does not remember which tools were open, whether you hid the inspector, which inspector tab you used, or the height of the Timeline.

### Examples

Four decks come with the app:

| Deck ID | Slides | Summary |
|---|---|---|
| `foundation` | 5 | Provisional showcase covering MagicText v2, Magic Move, shaders, syntax-highlighted code morphs, and Keynote effects |
| `shaders-quickie-2025` | 48 | *Shaders Quickie* talk with interactive SkSL teaching shaders |
| `jewel-talk-2024` | 75 | *Project Sparkles* talk with live Jewel Swing/Compose component specimens |
| `not-just-plain-text-2024` | 136 | *Not Just Plain Text* talk with typography morphs, SkSL text effects, and Markdown specimens |

Switch decks at any time using any of these:
- **Launch flag:** `./gradlew :deck:run -Pciacola.deck=<deck-id>` (e.g. `shaders-quickie-2025`)
- **App Bar switcher:** click the leftmost deck selector in the Studio top bar (`Open…` opens a deck file from any folder). When several files in the decks folder have the same deck id, for example after you copy a deck, the list shows one: the file named `<id>.deck.json`, or else the one with the shortest name. Use `Open…` for the others
- **Menu bar / shortcuts:** **Deck** menu or `⌥⌘1`..`⌥⌘4` / `Ctrl+Alt+1`..`Ctrl+Alt+4` (up to `9` when additional `.deck.json` files are discovered in `-Dciacola.decks.dir=<path>`)

### Compose Hot Reload

While iterating on Kotlin code or specimens, keep the app running and apply edits in place:

```shell
./gradlew :deck:hotRunDesktopAsync   # starts the app in the background
./gradlew :deck:reload               # hot-reloads current source changes
```

---

## 2. Presenting and Presenter View

Switch to clean audience presentation via the centered **`Present`** mode segment in the App Bar (or **`⇧⌘P`** / **`Ctrl+Shift+P`**, or **`F5`** / **`Shift+F5`**). **`Esc`** returns to `Edit` once no curtain or jump dialog is left to close. Present goes full screen, and `Esc` leaves it too, so a clicker's stop key works.

The display does not go to sleep and the screen saver does not start while you are in `Present`, or in full screen (`⌥⌘P`). Normal sleep comes back when the show ends. On Linux this needs a desktop that accepts such requests, as GNOME, KDE and Xfce do. With another desktop, try it before a talk.

- **Overview Grid / Quick Jump (`⇧⌘O` / `Ctrl+Shift+O`):** toggles the overview of all non-skipped slides; the grid button beside the App Bar breadcrumb opens it too, and **`Esc`** closes it. With several slides selected, the first `Esc` goes back to one slide. `Esc` opens it only in a full screen outside `Present` (`⌥⌘P` / `Ctrl+Alt+P`). Press **`⌘K`** (`Ctrl+K` on Linux/Windows) inside Overview to filter and jump by slide number, title or text. Accents do not matter: `perche` finds `Perché`. `↓` and `↑` move through the matches and `Enter` jumps. Outside the Overview, `⌘K` and `⌘G` open the same **Jump to Slide** field; every deck gets the same **Strip | Grid** toolbar, and decks of up to 12 slides open in Strip.
- **Presenter View (`F2`):** opens the companion window with current/next slide previews, speaker notes, talk timer, and stage controls:
  - **`T`**: start or pause the talk timer (`R` resets it)
  - **`⌘-` / `⌘=`** (`Ctrl+-` / `Ctrl+=`): zoom speaker notes text size
  - **`⌘G`** or **`⌘K`** (`Ctrl+G` / `Ctrl+K`): quick-jump to slide `1..N`. The list starts at the current slide, and `Enter` there only closes the dialog
  - **`N`**: edit the speaker notes (`⌘↩` / `Ctrl+Enter` saves, `Esc` cancels)
  - **Show ▸ Present on Display**, or **Displays** in the Presenter View toolbar: starts presenting from the current slide with the slides on the screen you choose. Presenter View goes to another screen, if there is one. While you present, it moves the slides to that screen. `Esc` ends the show and puts the Studio window back. Studio remembers the choice for the connected screens
- **Stage curtains (`B` or `.` / `W`):** toggle a solid blackout or whiteout screen over the audience stage. `Esc`, repeating the key, clicking the stage or advancing clears the curtain, and any other key without a modifier lifts it without moving on.
- **Presenting with a clicker:** a presentation remote (a Logitech Spotlight or a generic clicker) works from whichever window has focus, the audience stage or Presenter View. Its start button sends **`F5`** or **`Shift+F5`**, which starts presenting from the current slide and, pressed again, stops. Next and previous send **`Page Down`** / **`Page Up`** (some clickers send the arrows, `Space`, `Enter` or `Backspace`), which step one build step at a time, across slide boundaries. Its blank-screen button sends **`B`** or **`.`**.
- **Stepping back is instant:** going forward plays each build step and transition. Going back rests on the previous build step or slide at once, with no reverse animation, the way Keynote does. A back press while a step is still playing returns to where that step started.

---

## 3. Authoring in Studio

The Studio shell organizes deck editing around three modes in the centered App Bar selector (**`Edit` | `Review` | `Present`**) plus standalone/overlay tools:

### Direct Stage & Selection Inspector (`Design | Animate`)
- **`Esc`** takes one step per press. A focused text field keeps it first. Then Esc closes the Issues dock if the keyboard is in it. If the keyboard is elsewhere, the dock stays open. Then Esc cancels a drag, then clears the whole selection in one press. In the Overview, it goes from several selected slides back to one, and the next Esc closes the Overview. In `Edit` it stops there: it never opens the Overview. In `Review` and `Present`, the next Esc goes back to `Edit`. In a dialog or picker with a search field, the first Esc clears the search.
- In `Edit` mode, **`Space`** and **`K`** play or pause the Timeline instead of advancing the slide, with the Timeline tracks open or collapsed. A focused text field types them instead (`Show` and `Present` keep `Space` for the next build step).
- **`Tab`** and **`Shift+Tab`** move between controls everywhere, also out of Speaker Notes and the Ask Agent note. **`⌥Tab`** (`Ctrl+Tab` on Linux and Windows) types a tab character in those two fields, in the inspector's **Text** field and in the text you edit on the stage. A panel opened with its key (`F7`, `F8`, the Inspector key) takes the keyboard, and closing it gives the keyboard back to the stage. The Deck Theme and Insights Settings dialogs take the keyboard however they open. `Esc` or their Close button closes them, and the keyboard goes back to where it was.
- **`⌘Return`** (`Ctrl+Enter`) starts presenting from anywhere, also from Speaker Notes. Only an editor with its own save action uses it to save: the stage text editor, the **Text** and **Code** fields of the inspector, the comment composer and the Presenter notes editor.
- Click an element on the stage to select it. When elements overlap, a click selects the smallest one under the pointer. A click on a connector's line selects the connector when the whole line lies on top of that element, such as a line on a background panel. A click on an element in a container selects that element, not the container. `Esc` clears the selection.
- **Group and ungroup:** select two or more elements, right-click one of them and choose **`Group`**. Then they move as one element. The group takes the layer of its topmost element, so the others move up to that layer. **`Ungroup`** takes a group apart again. The menu shows a command only when the slide would look the same after it: for example, a group with its own fill or animation, or with a connector on it, has no **`Ungroup`**.
- To select a container, click it in Layers, or click its free area on the stage. A drag that starts on an element inside a selected container moves the container. To move only that element, select it first. A row or a column places its own elements, so you cannot drag those on their own.
- Double-click a text element to edit it in place, or press `Enter` while it is selected.
- Click a mark (a highlight, for example) to select it. Double-click it to edit the text under it, or drag it to move that text.
- Text is edited in place, where the stage draws it. The caret and the selection follow the element's zoom and rotation. Click to place the caret, double-click to select a word, and drag to select. `Enter` types a new line. `Esc` leaves editing and keeps the text; the element stays selected, and the next `Esc` clears the selection. `⌘Enter` (`Ctrl+Enter`) also leaves editing. Any other way out also keeps the text: clicking outside the text, changing slide or build step, selecting another element, switching to Review or Present, or closing the deck. `⌘Z` (`Ctrl+Z`) undoes one action at a time, as in Keynote: a run of typing, a run of deleting, a new line, a tab, a paste, or one format change. A run of typing ends when you pause, move the caret, switch between typing and deleting, or change the format. Undo works the same way after you leave editing: the first `⌘Z` undoes your last action, not the whole edit. Input methods work as in any text field: the stage underlines the text you are composing (for example Japanese, or a letter from the macOS accent popup). If you leave editing before you confirm it, that text is dropped, and any text it replaced comes back. Undo never brings back text that you did not confirm. In Hebrew, Arabic and mixed text, clicks, the selection and the arrow keys follow the letters as the stage draws them, and `⌘←` and `⌘→` go to the left and right edge of the line. Read-only decks cannot be edited: a double-click or `Enter` on a text shows a short notice on the text that says so. The notice stays until you select something else or close it. Text with styled runs (for example, one bold word) keeps the style of each run.
- **Text toolbar:** while you edit text on the stage, a small toolbar floats above the text. If there is no room above, it goes below. It has a **Text style** list with the deck's text styles (Title, Body, Caption and the others). **None** at the top of the list removes the style: the text then has the basic body look, and the changes to Body in Deck Theme do not apply to it. The toolbar also has a **Font** list, a **Text size** list, **Bold**, **Italic**, **Underline**, **Strikethrough**, and a **Text color** button with the theme's colours, a hex field and a colour picker. The Font list shows the deck's fonts and the built-in fonts. A built-in font that you choose joins the deck's fonts, and one Undo removes both. To add a Google font, use **Font** in the inspector. **Theme default** in the Font list, **Style size** in the Text size list and **Clear** in the colour popup give the selected characters the font, size or colour of the text style. When the rest of the text has its own value, the characters store the style's value of that moment, and a later change in Deck Theme does not reach them. When the style draws with Inter or JetBrains Mono because the theme sets no font, **Theme default** also adds that font to the deck's fonts if the deck has other fonts but not this one. In a colour popup, here and in the inspector, `Esc` closes the popup and drops a hex value that you typed but did not confirm with `Enter`. A click outside saves it. The **Marks** menu at the end turns the deck marks on and off: **Highlight**, **Underline mark**, **Strike mark** and **Box**. A mark is its own element that draws over the characters, and it can draw in and out on its own Build Steps. It stays on the same words when a later step changes the text. When you cut, copy or duplicate a text, or a container that holds it, its marks go with it. A tick shows a style that already covers some of the selected characters on this Build Step. Choosing it then removes every mark of that style that covers them. Otherwise it adds one mark over the selection, or over the whole text when nothing is selected. While you edit, `⌥⇧⌘H` and `⌥⇧⌘U` (`Ctrl+Alt+Shift+H`, `Ctrl+Alt+Shift+U`) toggle a highlight and an underline mark in the same way, and the edit stays open. Marks stay on their characters while you keep typing. The controls change the selected characters. With no selection, every control except the text style sets the format of the next text you type, and the rest of the text keeps its format. A text style always changes the whole text, also when the text is empty. When only part of the selection has a format, its button shows a short line under the icon. **Bold** follows what the font can draw. In a font without a bold it is disabled and its tooltip says so, and `⌘B` (`Ctrl+B`) changes nothing. When the selection has several fonts, Bold changes only the words whose font has a bold. The toolbar also shows when one text element is selected but not edited. It then changes the whole text, and `⌘B`, `⌘I` and `⌘U` (`Ctrl+B`, `Ctrl+I`, `Ctrl+U`) do the same. On a later Build Step, the toolbar follows `All steps` / `This step`, as other edits do. Each change is one undo step. Clicking the toolbar does not end the edit. To reach the toolbar with the keyboard, press `⌥F10` (`Alt+F10`). The arrow keys then move between its controls, `Enter` or `Space` uses one, and `Esc` gives the keyboard back to the text and keeps editing. `⌘Z` and `⇧⌘Z` (`Ctrl+Z`, `Ctrl+Shift+Z`) still undo and redo while the toolbar has the keyboard. A click back into the text also keeps editing. `Tab` leaves the toolbar and ends the edit. On a narrow stage, the Text style list moves into a **More** button (`⋯`) at the start of the toolbar, then the Font list, then the Text size list. Bold, Italic, Underline, Strikethrough and the colour stay on the toolbar. With **Reduce motion** on, the toolbar appears without a fade.
- In `Edit` mode, **`⌘↓`** / **`⌘↑`** (`Ctrl+Down` / `Ctrl+Up`) go to the start of the next or previous slide. The arrows and `Page Down` / `Page Up` still step one build step at a time. These keys do nothing while a text field has focus or while you present.
- **New elements:** the insert commands without a point on the stage put a new text, shape or image in the center of the slide. If an element is already at exactly that position, the new one goes `24` stage units right and down. Insert from the stage's right-click menu puts the element where you clicked.
- **Images from other apps:** drag image files from Finder or another app onto the slide. An outline shows that the slide takes them, and the images go where you drop them. You can also copy files, a picture in a browser or a screenshot, and paste them on the slide with `⌘V` (`Ctrl+V`), `Edit ▸ Paste` or the right-click menu. Studio cannot read a picture that you drag out of some browsers, such as Chrome on Windows: copy and paste it instead. Studio copies the files into the deck's folder and never replaces a file there. A picture that is not a file becomes a PNG file. A new image has the proportions of its picture, and its longer side is `480` stage units. Several files go in together: each image is a little right and down from the one before, and one Undo removes them all. Slides can show `bmp`, `gif`, `jpeg`, `jpg`, `png`, `svg` and `webp` files. They cannot show video, audio or folders. A message above the stage names the files that Studio could not add. Images can be added only in `Edit` mode, and not to a read-only deck.
- **Paste elements:** Paste uses what you copied last, elements or media from another app. When you copy or cut elements, they take the place of what was on the system clipboard. Each copy goes `24` stage units right and down from the one before. At the right edge of the slide the copies go left, and at the bottom edge they go up. Before a copy would leave the slide, the copies start again from the first place. Paste from the stage's right-click menu puts the elements where you clicked. An element that you copy or cut on one slide and paste on another keeps its id and its Magic Move `match` key, if that slide does not use them yet. So it pairs with its original in a Magic Move between the two slides. A new element, or a copy on the same slide, pairs with nothing until you give it an id or a match key.
- Drag elements on the stage with viewport-scaled alignment guides (`0.5` stage-unit snapping on release), or nudge the selection with the arrow keys while the stage has focus: `Arrow` moves `1` stage unit, `⇧Arrow` or `⌥Arrow` (`Shift`/`Alt`) `10`, and `⌥⇧Arrow` (`Alt+Shift`) `25`. Selecting an element on the stage gives the keyboard to the stage, so the arrows nudge it on either inspector tab. Clicking a row in the Layers list gives the keyboard to the list, as in an IntelliJ tree: the arrows then move between layers, and `Enter` selects the highlighted layer. To nudge the element after that, click it on the stage. In the list, `Shift`-click selects every layer from the last one you clicked, `⌘`-click (`Ctrl`-click) adds or removes one layer, and `⇧↑` / `⇧↓` (`Shift+Up` / `Shift+Down`) grow the range. To give a layer your own name, choose **Rename** in its menu or press `⇧F6` (`Shift+F6`), type, and press `Enter`; an empty name goes back to the name Studio makes from the content. On a later Build Step, a drag or a nudge moves the element on every Build Step (`All steps` in the `Layout` section). A Build Step where the element has no position, so its alignment places it, keeps that place, unless it is the place you drag. To change only the current Build Step, pick `This step` first. Studio goes back to `All steps` when you select something else or move to another Build Step or slide. With the `Design` tab open, `⌘A` (`Ctrl+A`) selects everything on the slide. On the `Animate` tab, use `Edit ▸ Select All` instead.
- **Resizing on the stage:** drag a handle around the selection. Hold `Shift` while you drag a corner handle to keep the proportions that the frame had when the drag began. The opposite corner stays in place. The side that you pull further, as a share of its size, sets the size, and the other side follows it. You can press or release `Shift` during the drag. The frame changes at once, also when the pointer does not move. With `⌥` (`Alt`), the center stays in place instead of the opposite corner. The element still snaps to the guides when that keeps its proportions, and `⌘` (`Ctrl`) pressed during the drag turns snapping off. At the smallest size, both sides stop together. A straight line only gets longer or shorter. `Shift` does the same for a turned element and for several selected elements. It does not change what the handles on the edges do.
- **Arrow keys in number fields:** a held arrow key, or quick presses, undo in one step. The fine step for X, Y, W, H and Rotation is `0.5`.
- **Pasted numbers:** a number field takes a pasted number with spaces around it or with the unit that the field shows, such as `120 px`. A field that shows no unit takes `px`. A number with another unit is not pasted.
- **`Design` tab:** edit placement, alignment, styling, text payload properties, code language/fit, and custom parameters for live specimens.
- **Build Steps and animations:** a **Build Step** (stored as `beat` in the deck file) is one click on a slide; an **animation** (stored as a `build`) is one element's effect on a Build Step. The Timeline's `+` adds a Build Step at the end of the slide (`⇧⌘B` / `Ctrl+Shift+B`, also `Edit ▸ Add Build Step`) or an animation for the selected element (`⇧⌘A` / `Ctrl+Shift+A`).
- **Resizing in a row or a column:** a row or a column decides where its children go. A selected child has a resize handle only on the edges that can move. For example, a child at the start of a row has no left handle. A centred child has both, and each edge moves by half of the drag. A `weight` sets the width of a child in a row, and its height in a column, so that size has no handles and its field in **Layout** is disabled. If the child also has a size of its own there, you can change it in the field, or right-click the field to clear it.
- **`Animate` tab:** inspect and sculpt enter, exit, emphasis, and `change` animations, curves, stagger, and intra-text morph settings. For a text with a number, **`Roll numbers like an odometer`** in the `Morph` section turns each digit on its own wheel when the text changes. The text around the number must stay the same. Large numbers that roll fast can cause the flash warning of the video export, and a longer change helps. For the pieces of a text, **`Order`** has `Layer`, `From Top` and `Reading`. `From Top` starts the pieces of one line together, and only a line break that you type ends a line. When there is no line break between the pieces, `From Top` is faded and its tooltip says why. `From Left` does not work for text, so Studio shows it only when the deck already has it.
- **Cells of a table:** select one table and click **`Edit Data…`** in the **Table** section of the `Design` tab. A window opens with one field for each cell. You can move the window and see the slide change while you edit. A cell is saved when you leave it. `Tab` and `Shift+Tab` go to the next and the previous cell, and `Enter` goes to the cell below. `Esc` puts back the text of the cell, and the next `Esc` closes the window. The **Row** and **Column** menus insert and delete rows and columns. You can also paste cells from a spreadsheet: the table grows when they do not fit. [Tables](TABLES.md#editing-in-studio) says what happens to headers, column widths and later builds.
- **Data of a chart:** select one chart and click **`Edit Data…`** in the **Chart** section of the `Design` tab. A window opens with the data as in a spreadsheet: the first row has the names of the series, the first column has the categories, and the other fields have the numbers. The keys, saving and undo are the same as for a table. The **Category** and **Series** menus insert and delete. You can paste cells from a spreadsheet, and the chart grows when they do not fit. A text that is no number is not saved: the field shows an error, and the old number comes back when you leave it. A number such as `1,234` can mean two things, so Studio does not take it. Type `1234` or `1.234`. [Charts](CHARTS.md) says which numbers you can type, and what happens to colours and later builds.
- **Animations that change a table:** the table moves smoothly from its old state to its new one. The text size, the columns, the rows and the colours change little by little. New rows and columns fade in while the table makes room for them, and a cell with a new text fades from the old text to the new one. [Tables](TABLES.md#changes) says which old and new rows belong together.
- **Animations of a loupe:** they move only the lens. The elements inside the loupe stay on the slide. So a loupe is offered only `Dissolve` and the emphasis `Blur Focus`, which dims the lens. A glass loupe also gets `Emerge` and `Melt`. An animation that already uses another effect keeps it in the list, and its lens dissolves unless the effect fades by itself.
- **`Start` of an animation (`Animate` tab):** **`On click`** gives the animation its own Build Step. **`With previous`** starts it together with the animation just before it, also when that one waits for another animation. **`After previous`** starts it when an earlier animation ends. `Delay` counts from that moment. With `With previous`, a delay on the previous animation does not move this one. Animations that start with the one you change go along with it. In older decks, an animation can start with the click although the one before it waits. Then no `Start` is selected, and its timing stays as it is until you choose one.
- **`Frame rate` of an animation (`Animate` tab):** **`Smooth`** is the normal motion. `24 fps`, `12 fps`, `8 fps` and `6 fps` move the element in steps, like stop motion: a lower number gives fewer, longer steps. The animation still starts and ends at the same time. With several animations selected, the choice changes all of them in one undo step. The control is disabled for an animation that changes the text of a code element, because that motion is always smooth.
- **Particles:** selecting a `particles` element shows `Design ▸ Particles`: seed (with `Reseed`), particle budget, lifespan, gravity, drag, pre-roll and the still point, then one emitter and one field at a time (pick them from the dropdowns) and the physics ground, solver iterations and particle collisions. These settings belong to the whole slide, so they edit the base element even on a later Build Step; drive a Build Step with `sim` animations instead. The stage re-simulates from the start after each edit, deterministically for the seed.
- **Speaker notes:** the **`Speaker Notes`** section sits at the bottom of the inspector, under both tabs. It edits the plain-text notes of the slide and Build Step on the stage. Studio saves your typing when you pause for a moment, when you leave the field, or when you move to another slide or Build Step. Each burst of typing is one undo step. While the field has focus, single-key shortcuts such as `B`, `W`, `Space` and the arrows type into the notes instead. `Tab` moves on to the next control, `⌥Tab` (`Ctrl+Tab`) types a tab character, and `Esc` saves the notes and gives the keyboard back to the stage. The Presenter window (`F2`, then `N`) edits the same notes. If you change slides or Build Steps in Studio while you type there, Studio first saves that text to its own step. When the deck cannot take the text at that moment (you are dragging something, or the deck became read-only while you typed), Studio keeps it and saves it as soon as the deck can be edited again. The notes editor in the Presenter window stays open until then. When another program removes the slide or the Build Step while you type in the Presenter window, or changes the id of the slide, the editor also stays open. It says that Studio cannot save the notes, so that you can copy them. Studio also keeps the text that you just typed in its own `Speaker Notes` section, and saves it if the slide comes back, for example with undo. If you quit, close the deck or open another one before that, Studio asks first: you can copy the notes and leave, leave without them, or stay.
- **Magic Move keys:** select one element and open `Design ▸ Magic Move`. **`Id`** renames the element. The new id must not be empty, must not contain `#` or `/`, and must not be used by another element on the same slide. The same id on a neighbouring slide is allowed, because that is how elements without a match key pair. Code pairs like other elements: the card travels to its place on the next slide, the words that stay move to their new places, and the other words fade out or in. Connectors never pair, so they fade. Studio updates every reference to the old id in one undo step: `after` links, connector ends, loupe and particle targets, physics bodies, marks, manual stagger delays, transition text morphs, the Magic Move settings of single elements, zoom `via` nodes, reprise overrides and loop keys. **`Match`** sets the element's Magic Move pairing key; leave it empty to pair by id. **`Pair with`** lists the match keys and ids on the previous and next slides, Magic Move neighbours first. Picking one pairs the two elements in one click: when the other element has no match key, it gets the same key too, because a keyed element never pairs with an unkeyed one. A reprise neighbour lists only the match keys its elements already have, because Studio cannot add a key to an element that a reprise borrows from its hub. Renaming an element that paired by id with a neighbour breaks that pairing; set a match key on both to keep it.
- **Variable font axes:** when a text element's font is variable, `Design ▸ Text` shows one slider per axis the face declares (`Weight`, `Width`, `Optical size`, `Grade`, or the font's own name for custom axes; hover for the raw tag and range). On a later Build Step, with `This step` picked in the `Layout` section, the sliders author that step's `change` animation. In `Animate`, a `change` animation on that element shows `Axis targets`, and `axisWave` / `axisRise` animations show the driven axis and its axis-unit range. Static fonts show no axis controls, and axes the font marks as hidden are left out.

### Slide operations and the Slide inspector
- **Slide menu:** in `Edit` mode, the **`Edit ▸ Slide`** submenu in the menu bar and the right-click menu of a slide offer **`Insert Slide`**, **`Duplicate Slide`**, **`Rename Slide…`**, **`Cut Slide`**, **`Copy Slide`**, **`Paste Slide`**, **`Skip Slide`**, **`Move Slide Up`** / **`Move Slide Down`** and **`Delete Slide`**. Right-click a slide on the stage (outside any element), a card in the Overview grid, or a slide clip in the Timeline's slide band. The menu bar and the keyboard shortcuts act on the slide on stage, or on all the slides that you selected in the Overview. When you delete, skip or move another slide, the stage stays on the slide and Build Step you are working on. Each operation is one step for **Undo**.
- **Shortcuts:** `⇧⌘N` insert, `⇧⌘D` duplicate, `⌥⌘R` rename, `⇧⌘H` skip, `⌥⌘↑` / `⌥⌘↓` move, and `⇧⌘⌫` delete. On Linux and Windows, use `Ctrl` instead of `⌘` and `Alt` instead of `⌥`. Some Linux desktops use `Ctrl+Alt+↑` / `Ctrl+Alt+↓` to switch workspaces; use the menu there.
- **Cut, copy and paste a slide:** **`Copy Slide`** keeps the slide as it is now. **`Paste Slide`** puts it after the slide that you clicked, or after the slide on stage from the menu bar, and then shows it. You can paste it more than once. You can also open another deck and paste it there. The copied slide is not on the system clipboard, and it is gone when you quit Studio. In the Overview, the normal cut, copy and paste keys act on the selected slides. On the stage, they act on elements. In a read-only deck, only `Copy Slide` is available.
- **Select several slides:** in `Edit` mode, open the Overview. `⇧`-click a card to select all slides from the current one to that card. `⌘`-click a card (`Ctrl`-click on Linux and Windows) to add it or take it away. `⇧` with an arrow key extends the selection, and `⌘A` (`Ctrl+A`) selects every slide. A plain click or a plain arrow key goes back to one slide. This works in the strip and in the grid. Duplicate, cut, copy, skip, move and delete then act on all selected slides, and the menus show how many: **`Copy 3 Slides`**. Right-click a selected card in the grid to get the menu for all of them. On another card, the menu is for that card only. Copies and pasted slides go after the last selected slide, in the same order, and are then selected. Return slides and zooms between slides that you copy together point to the copies. Each command is one step for **Undo**. `Insert Slide`, `Rename Slide…` and `Unskip` still act on one slide.
- **Paste a slide in another deck:** the slide takes the theme of that deck. If that deck does not have a theme colour that the slide uses, the slide keeps the colour that it had. Text styles and slide palettes that are missing there come along. Studio copies the images, clips and fonts that the slide uses to that deck, and never replaces a file. If two different files have the same name, the copy gets a new name. A message under the App Bar says how many files are missing, and how many zooms show a slide that is not in that deck. A return slide becomes an ordinary slide, unless you copied its hub together with it. **Undo** removes the pasted slide, but the copied files stay.
- **Skipped slides** do not play and do not appear in the Overview or the Timeline. To bring one back, choose it in **`Edit ▸ Slide ▸ Skipped Slides`**, which lists every skipped slide. You can also right-click the slide before it and choose **`Unskip "…"`**. Studio does not let you skip or delete the last slide that plays.
- **Duplicate** inserts a copy after the slide. The elements in the copy keep their ids and their Magic Move `match` keys, so with a Magic Move transition each element moves from the original to its copy. If you gave an element its own Magic Move path, only the copy keeps that path, because the copy now leads to the next slide. For the same reason, when you duplicate a hub that zooms into a section, only the copy keeps the zoom, and the return slides after it go back to the copy.
- **Delete** fixes the references to the slide first. A reprise of the deleted slide becomes a normal slide with one Build Step that shows the same settled content, including clip playback, particle simulations and specimen tracks. A particle system without simulation builds gets the time it had run on the hub as pre-roll, up to 10 seconds. With simulation builds it starts over, and those builds run at once. Particles lose their link to a text or element that had left the hub. A zoom element that targets the deleted slide targets the next slide instead. This includes a target set by a Change animation and a target set in a reprise's overrides. When you delete the only slide of a section, the next slide is the return to the hub, which looks like the hub itself. The zoom element on the hub then targets the slide after the return, and **Issues** shows that it no longer matches the slide that the hub zooms into. If no slide follows the return, it targets the return. Loop settings stored for the slide are removed. If the slide before the deleted one uses a Magic Move transition, it now morphs into the slide after; the confirmation message names both slides. The message also names the slide before when it zooms out, because it now zooms out into the slide after. The message also says how many new issues the deck has. Open **Issues** (`F8`) to review them.
- **Sections that return to a hub:** the last playing slide of the section zooms out to the hub. When you insert, duplicate, delete, move or skip slides, Studio keeps this zoom out on the slide that is last now. If that slide had a transition of its own, the slide that was last before gets it. If you delete the last slide, the transition into it goes too. This does not apply when you delete, move or skip the hub or the return slide itself.
- **Reorder in the Overview:** in `Edit` mode, drag a card in the Overview grid onto another card to move that slide there. A selected card takes the other selected slides along. Hold it near the top or bottom edge to scroll the grid. Dragging is off while Quick Jump filters the grid.
- **Slide inspector:** with nothing selected on the stage, the `Design` tab shows a **`Slide`** section: the slide **Title** (shown in the Overview and Quick Jump), the **Background** (Theme, Colour, Gradient or Image; an image replaces the old background once you enter its file), the **Palette** (from the palettes defined in the Deck Theme), **Skipped**, and **Advance automatically** on the current Build Step, with its delay in milliseconds. **`Rename Slide…`** opens this section, expanding it if it is collapsed, with the title field focused. Every change is one step for **Undo**.

### Timeline & Issues Dock (`F9` / `F6` / `F8`) & Insights
- **`Timeline Tracks` (`F9`):** the App Bar's **Tracks** button. It expands the bottom Timeline from its collapsed transport bar into the full track editor, and collapses it again (switch between **`Timeline`** and **`Issues`** tabs in the bottom header). Detach the Timeline into its own window with **`F6`**. In Edit, closing that window docks the Timeline again. With the Timeline focused (docked or detached), **`Space`** or **`K`** plays and pauses, **`J`** / **`L`** step to the previous / next build step, **`Home`** / **`End`** go to the start / end, **`=`** / **`-`** zoom and **`0`** fits the view, **`Delete`** / **`Backspace`** delete the selected animation or build step, **`↓`** / **`↑`** select the next or previous track, **`Esc`** cancels a drag, leaves a loop and then clears the selection, and the arrow keys move a focused curve handle (`⇧` for fine steps). While a loop is open in the Timeline, only `Space`, `K`, `Home`, `End`, `Esc` and the curve handle keys work.
- **Playback keeps the playhead in view:** when you press Play and the playhead is off screen, the Timeline scrolls to show it. While it plays, the Timeline jumps forward by about one screen each time the playhead nears the right edge. Zoom never changes. If you scroll or zoom the Timeline yourself during playback, it stops following until the next Play.
- **`Issues` (`F8`):** runs live and full-deck checks for schema/asset/font issues, text clipping or overflow, charts, tables, images and shapes that are completely off the slide, animations that do not show because the group, row or column around the element is not on the slide, elements that jump, appear or disappear all at once, or shake while the deck plays, safe-area violations, overlapping text, WCAG contrast across dark and light themes, and enabled Insights. Filter by **`All`**, **`Errors`**, **`Warnings`**, or **`Insights`**. When some Insights are hidden, the **`Show Hidden (N)`** toggle in the toolbar lists them again as dimmed rows with an **`Unhide`** button. Clicking a row jumps to the slide, Build Step, and element (a skipped slide cannot show, so its rows do not jump or select anything), while hovering/selecting a row reveals **`Fix`** (when available) and **`⋯`** (also via right-click) with **`Send to Review`** (click to queue directly with a slide screenshot, or `Alt`/`Option`-click to pre-fill the anchored composer) and **`Hide`** (on Insights). `Hide` removes the finding from the list at once, with no dialog. Studio saves the hide rule for that element, or for the slide when the finding has no element, to `<deckId>.insights-ignores.json`. Rules written by earlier versions, including slide-wide and deck-wide ones, still load and hide the findings they match. `Unhide` removes every rule that hides that finding.
- **Text that is too small:** Studio warns when text is drawn smaller than 14 sp, which is 28 slide units. It checks the smallest words of the text, and it includes the scale of the element and of its containers. The message says when only part of the text is too small, and when a scale is part of the size. There is no automatic fix: make those words larger, or change the scale.
- **Fixes for text that does not fit its frame:** when the text of a text area is taller than its frame, the issue offers two fixes. **`Fit frame to text`** makes the element a text box, so the frame takes the height of its text. It is not offered when a physics body is made from that text, because the body needs the height. **`Reduce font size to fit`** sets the font size once, to the largest whole size that fits the frame. It is offered only when that size is at least 14 sp, so text stays readable. It is not the same as the **`Shrink text to fit`** checkbox in the inspector: that checkbox keeps the stored size and makes the text smaller only while it draws. When an issue has more than one fix, **`Fix`** opens a menu that lists them, and the right-click menu lists them too. Each fix is one step for **Undo**.
- **Stage callouts:** visible when the Issues dock is open; errors (`E#`), warnings (`W#`), and insights (`I#`) outline affected element bounds with compact corner tags whose tooltips carry the full message without blocking direct-edit clicks inside bounds.
- **Insights (Hector icon beside `Issues`):** click the Hector control in the App Bar to switch inspection scope between **`Off`**, **`Structure`** (layout, hierarchy, repetition, and token checks), and **`All`** (adds copy and speaker-notes checks via a `/v1/systemone` endpoint). Use **`Check Deck`** / **`Check Slide`**, **`Show in Issues`**, or **`Configure…`** to set provider, endpoint, model, API key reference, samples, verdict cache, and logs under `CiacolaAppPaths.configDir/insights.json`.
- **Visual critique (Hector → `Visual critique…`, at `All`):** renders each slide in the active theme and asks the configured vision model about focal point, reading order, back-row readability, slide-to-slide pacing and, when `<deckId>.brief.md` sits next to the deck, whether a slide is specific to this talk. The model is first checked against a bundled calibration deck, and the critique never sees the mechanical findings; visual findings that repeat an existing Issue on the same slide are dropped. Progress and **`Cancel`** show under the action, it pauses silently while presenting, and results appear in **`Issues` → `Insights`** with the usual **`Send to Review`** and **`Hide`** actions.
- **Style guide (Hector → `Style guide`, at `All`):** the visual critique also asks whether each slide breaks a rule in your personal style guide. The picker lists every bundled preset (Sebastiano's style guide is the default) and the guides you imported. **`Import Style Guide…`** takes a Markdown file shaped like `docs/SEB-STYLE-GUIDE.md` and picks it; **`Create Style Guide…`** copies a prompt for your coding agent, which builds a guide from your past talks. When you run Ciacola from the repository, the prompt uses the `ciacola-distill-style` skill. The installed app does not have this skill, so there the prompt says what the guide must contain. The critique sends the guide's anti-pattern, principle and exception sections (up to about 6,000 characters). Deck-specific context wins: when the deck brief or a slide's speaker notes call a choice deliberate, such as a parody slide or a running gag, it is not flagged. Imported guides and the pick live under the app config folder's `style-guides/`, shared with the `style-guides` command.
- **Trend since last check:** every full-deck **`Check Deck`** at `Structure` or `All` that finishes cleanly saves a small snapshot (per-slide content hashes and the open findings, not the slide text) under the app data folder's `insights-history/<deckId>/`, keeping the latest 30 and always the newest of each kind of check. From the second check on, the Insights popup shows a quiet line under **`Check Deck`** such as `3 resolved · 1 new since last check`. Visual critique and playback performance findings are left out of the snapshots, and cancelled, paused or failed checks (including `All` checks without a usable model) record nothing.

### Deck Theme & Motion (`F7`)
- **`Deck Theme` (`F7`):** opens the Deck Theme dialog, a window of its own, to switch themes (e.g. Dark / Light), edit semantic theme colors and typography roles (including per-role variable font axes), configure theme motion defaults, manage slide palettes, or copy themes from another `.deck.json`. Studio remembers the theme that you pick for each deck. A copy that you open with `Open…` keeps its own pick. Until you pick one, the deck opens with its default theme.
- **Copying themes from another deck:** a copied theme replaces the theme of this deck that has the same name. A copied palette never replaces one: when this deck has another palette with that name, the copy gets a new name, such as `Paper 2`, so slides that use this deck's palette do not change. The dialog names the replaced themes and the renamed palettes.
- **Deck ▸ Theme ▸ Motion menu:** choose **`Follow System`**, **`Always Full Motion`** or **`Always Reduced Motion`** (also controllable on launch via `CIACOLA_REDUCE_MOTION=true|false`). **View ▸ Reduced Motion** switches between the two `Always` choices. Reduced motion changes only how slides play: the Timeline and the `Animate` inspector still show and edit the timing saved in the deck. A video export always has full motion. **View ▸ Pause Ambient Loops** pauses ambient loops.
- **Font of compact code:** code with the `Compact` fit uses the font and the variable axes of the `Code` role until `Code Compact` sets its own. The `Type` tab shows that font, and the font menu marks it `(from Code)`. The size never comes from `Code`. A font pairing sets the font of `Code` and leaves `Code Compact` without its own font. It sets both only when a text in the deck uses the `Code Compact` style.
- **Font of a text:** the **Font** list in Design shows `Mixed` when words of the text have different fonts.
- **A new font keeps the weight:** when you change the font of a theme role, or of a text, its own variable axes stay if the new font has them. Other axes go away. If the new font has no `Weight` axis, the value of that axis becomes the `Weight` of the role or the text. The **Font** list of the text toolbar does the same for a text and for selected words. When a text has its weight from the `Weight` axis of its style, the text gets that value as its own `Weight` in a font without the axis. **Theme default** removes it again.

### Copying animations between elements
- **Animation Painter:** in the `Animate` inspector, **`Copy Animations`** (`⇧⌘C` / `Ctrl+Shift+C`) takes the inspected element's enter, exit and emphasis animations, with their effects, args, channels, delivery, stagger, timing and repeats. Select another element and **`Paste Animations`** (`⇧⌘V` / `Ctrl+Shift+V`) to replace its enter, exit and emphasis animations with them, as one undoable step; its `change`, playback and particle animations stay. You can also paste them back onto the element they came from after you delete or change its animations.
- Pasted animations keep their Build Steps (clamped to the slide's Build Steps) and drop their ids, `after` links and manual stagger offsets. On a Build Step where a pasted animation plays, the waits around the target stay: elements that started after its old animation start after the pasted one, and the first pasted animation starts after what the old first one waited for. A pasted animation with a start that you set by hand keeps that start instead. On an element of a different kind, text delivery falls back to the whole element and effects that cannot play there (such as `keyboard` on a shape, or `wipe` on a loupe) are left out. An animation that only moves a font axis (`weightPulse` or `axisWave`) is left out too when no font of the target has that axis on the Build Step where the animation plays. If Studio does not know the axes of a font, it keeps the animation. The inspector reports what was skipped. `change` animations are never copied, because they describe the source element's own content.

### Undo / Redo & Live File Sync
- **`⌘Z` / `⇧⌘Z`** (`Ctrl+Z` / `Ctrl+Shift+Z` or `Ctrl+Y`): unified undo/redo across stage edits, Timeline changes, and Deck Theme changes (yields automatically while typing in a text input). They show the slide that they change and select the changed elements. A slide that they bring back has nothing selected. When the deck has more than one theme, Undo and Redo name the theme that a Deck Theme change belongs to, because they do not switch the stage to it.
- **Refused edits:** Studio checks every edit before it applies it. When the result would not load (for example two elements on one slide with the same id), Studio keeps the deck as it was and shows a red banner above the stage. The banner names the edit and a short reason; hover it for the full list. It goes away with the next edit, undo or redo, or when you dismiss it. The app log gets one warning line with the error codes only.
- When running against a writable `-Dciacola.decks.dir` folder (the default for `:deck:run`), edits save safely back to `<deckId>.deck.json` and external edits hot-reload cleanly. If you rename, move or delete the deck file while it is open, Studio shows a banner after your next edit. **`Save as New File`** then saves the deck as a new file in the old place. Studio never does this by itself. When a save fails for another reason, such as a full disk, a banner says why and Studio keeps trying by itself. The banner goes away when a save works. If another app changed the file in the meantime, Studio does not write over it and asks which version to keep. External format versions or classpath-only resources open read-only. So does a deck file that is locked, has no write permission, or is open in another Studio. When you can write to the file again, choose **File ▸ Open…** and the same file to edit it.
- **`.ciacola` documents:** Studio saves your edits at once in a folder of its own, and writes the document when you stop editing for a moment. That takes 2 seconds for a small document and up to 60 seconds for a very large one. The save indicator shows that Studio is saving until the document has your edits. Studio also writes the document before you open another deck, close the deck or quit. If it cannot write the document, the deck stays open and Studio says why.
  - If Studio stops before it wrote the document, your edits are not lost. Open the document again, and Studio continues with them.
  - If another app or a sync service changes the document, Studio loads the new version. If you have edits that are not in the document, Studio asks which version to keep. It saves the other version as a complete `.ciacola` file in the recovery folder, and the banner has a link that shows it in Finder, Explorer or Files. Open that file with **File ▸ Open…**. It is not in the list of **Open Recovery Copy…**.
  - Only one Studio can edit a document at a time. A second Studio shows it read-only and says so. That view does not follow later changes: open the document again to see them.
  - Studio does not open a document from a newer version of Ciacola. It asks you to update, and does not change the document.
- **Recovery copies:** when Studio cannot save your edits, or when you choose one version of a deck over another, it can keep the other version as a recovery copy. **File ▸ Open Recovery Copy…** lists the copies of the open deck. Copies made before you renamed or moved the deck file come last. If a copy has edits that the deck file does not have, Studio says so once the deck is open. In a read-only deck a copy opens for viewing only, and **`Back to Deck File`** in the banner shows the deck again.

---

## 4. Reviewing Slides

- **View ▸ Switch Between Review and Edit** (`F3`) switches to `Review` mode, and from `Review` back to `Edit`. **View ▸ Review Mode** (`⇧⌘R` / `Ctrl+Shift+R`) only switches to `Review`, like the other two mode items. In `Review` mode a click on the stage starts a comment, and a small bar at the top right of the stage shows a hint while the slide has no comments, the **Inspect** toggle, and **Open Panel** (`F4`). The first time, the Review panel opens next to the Studio window. Without room there, it opens small, in a bottom corner of the screen. After that it opens where you left it. Turn **Inspect** off to click pins only. It has no key, and it does not change the mode. Outside `Review` mode, hold **`Ctrl`** and **`Ctrl+Click`** (or **`Ctrl+Drag`**) anywhere on the stage to pin a comment to that slide and position.
- In `Review` mode, press **`C`** or **`⇧⌘M`** (`Ctrl+Shift+M`) to pin a comment at the selected element. In the comment composer, **`⌘↩`** (`Ctrl+Enter`) sends and **`⇧⌘↩`** (`Ctrl+Shift+Enter`) queues. Studio can send only when it finds the agent's push command (`agentapi`). Without it, `⌘↩` queues too, and the composer has only **Queue for Agent**. A queued comment waits until an agent runs `review-wait`.
- To ask your coding agent to change one element from any mode, right-click it on the stage or in Layers and choose **Ask Agent…**, use **Edit → Ask Agent…**, or press **`⌥⌘M`** (`Ctrl+Alt+M`). The comment composer opens, aimed at that element.
- A dot in the App Bar shows your agent's status. Green means listening, blue means working, grey means seen earlier, an empty circle means no agent has connected, and red means a request needs your attention. Hover the dot for the status, such as **Agent working on 1 request** or **No agent, 1 waiting**, and an explanation. Click it to ask the agent, copy a setup prompt that gets an agent listening, or open the Review panel.
- The status is real. While `review-wait` runs, it rewrites `review-agent-heartbeat.json` in the review folder of the deck every 15 seconds. When it returns, it marks itself as not listening. It exits with code 3 on a timeout, and with code 1 at once when the deck does not exist. A deck without comments is fine: it waits. `review-export` also exits with code 1 for a deck that does not exist, and prints an empty list for a deck without comments. `review-resolve` and `review-clear-applied` exit with code 1 for a deck that does not exist too. `review-resolve` also counts as a sign of life: an agent that took several requests is shown as working while it closes one at least every 30 minutes. The `beatIndex` and `startsOnBeatIndex` that `review-wait` prints count from 0, like `--beat` and `--beats`. Studio shows the agent as listening only when that file says so and is less than 45 seconds old.
- Progress shows in place. The pin changes state, and the agent status counts the request. Studio shows a banner along the top of the stage only when a send or a save fails.
- Click a pin to see its status, your comment, and the agent's reply. The copy icon copies a prompt for the agent. The **More** menu holds the less common actions (Send, Mark as Applied, Take Back from Agent, Discard). A button appears only for the obvious next step: **Resolve** once a comment is applied, or **Retry** after a send failed. Each comment card in the Review panel follows the same rule, and the panel's toolbar holds **Send** for every waiting comment. **Send** and **Retry** appear only when Studio has the push command and a conversation ID. The agent's conversation ID is under the **Agent connection** toggle in the panel's toolbar.
- Open the companion Review feed window with **`F4`** (`⌥⇧⌘C` on macOS, or **View ▸ Review Panel**) to triage comments, copy structured prompts, or dispatch them via `agentapi`.
- Studio keeps the comments in the `reviews` folder of the app data folder (on macOS, `~/Library/Application Support/Ciacola/reviews`). An older version kept them in a `.storyboard` folder where you started it. Start Ciacola from that folder once and open the deck: Studio copies the comments, and the old files stay.
- Each deck file has its own comments and its own agent connection. A copy of a deck starts without comments, and the original keeps its own. A deck that you move or rename keeps its comments. It also keeps them when the `id` in its file changes while the deck is open in Studio. In a review command, `--deck=<deckId>` means the deck in the decks folder. For a copy, or for any other file with the same id, use `--deck=<file.deck.json>`. The prompts that Studio copies already name the file and the full command. In the installed app, the command is the path of the program itself. When you run Ciacola from the repository, it is `scripts/ciacola-cli`. For a `.ciacola` document, they name the deck file in Studio's own folder. The agent edits that file while the document is open, and Studio writes the changes into the document. The prompt also tells the agent not to run `pack` on that document while Studio has it open.
- You can also comment on a deck that is read-only: an example, or a `.ciacola` document that Studio only shows. The prompt then tells the agent to edit no file and to describe the change. The comment does not turn green, because the deck did not change. For a document that is open in another Studio, copy the prompt there. Or copy the document in the file manager to a folder where you can write, and open the copy. A copy starts without comments. Studio cannot copy an example: use **File ▸ New Deck…** to make a deck of your own.
- To delete every applied comment from the command line, run `scripts/ciacola-cli review-clear-applied --deck=<deckId>`. It does the same thing as the Review window's **Clear applied** button, including when Studio is open. It prints only the number of comments it deleted, such as `Cleared 3 applied comments`.

---

## 5. Keyboard Shortcuts

The menu bar shows each command with its shortcut. The menus are, in order:

| Menu | What it holds |
|---|---|
| **File** | **New Deck…**, **Open…**, **Open Recent**, **Close Deck**, **Open Recovery Copy…**, and **Export ▸ PDF…** / **Video (MP4)…** / **Current Slide as Image…**. On Windows and Linux also **Exit** |
| **Edit** | Undo and Redo; Cut, Copy, Paste, Duplicate, Delete and Select All; the **Arrange** submenu; Add Build Step, Add Animation…, Add Transition…, Add Highlight and Add Underline; Ask Agent…; the **Slide** submenu |
| **View** | Edit, Review and Present modes; the Timeline, detached Timeline, Inspector, Deck Theme, Issues and Overview; Presenter View, Switch Between Review and Edit, and Review Panel; Fullscreen and Scale; Reduced Motion, Pause Ambient Loops and Warm Up Presentation in Background |
| **Deck** | Switch decks, Insights Settings…, and the **Theme**, **Check for Issues** and **Review Comments** submenus |
| **Show** | Presenter View, Build Step navigation, Jump to Slide…, the screen curtains, displays and Clean Show Mode |
| **Window** | Timeline docking and the detached Timeline window, and the inspector tabs |
| **Help** | Keyboard Shortcuts… and Show Log File |

Press **`F1`** or **`⌘/`** (`Ctrl+/`), or choose **Help ▸ Keyboard Shortcuts…**, for a searchable list of every shortcut in your OS's notation. Studio shortcuts yield to a focused text field and to a captured interactive specimen. The table below is generated from the same registry as that dialog.

<!-- shortcuts:begin (generated from StudioShortcutReference; see ShortcutDocsTest) -->
| Context | Action | macOS | Linux / Windows |
|---|---|---|---|
| File | New Deck | `⌘N` | `Ctrl+N` |
| File | Open | `⌘O` | `Ctrl+O` |
| File | Close Deck | `⌘W` | `Ctrl+W` |
| Edit | Undo | `⌘Z` | `Ctrl+Z` |
| Edit | Redo | `⇧⌘Z` | `Ctrl+Shift+Z` / `Ctrl+Y` |
| Edit | Add Build Step | `⇧⌘B` | `Ctrl+Shift+B` |
| Edit | Add Transition | `⇧⌘T` | `Ctrl+Shift+T` |
| Edit | Ask Agent | `⌥⌘M` | `Ctrl+Alt+M` |
| Edit | Insert a Tab Character | `⌥⇥` | `Ctrl+Tab` |
| Edit | Show Context Menu | `⇧F10` | `Shift+F10` / `Context Menu` |
| Slide | Insert Slide | `⇧⌘N` | `Ctrl+Shift+N` |
| Slide | Duplicate Slide | `⇧⌘D` | `Ctrl+Shift+D` |
| Slide | Delete Slide | `⇧⌘⌫` / `⇧⌘⌦` | `Ctrl+Shift+Backspace` / `Ctrl+Shift+Delete` |
| Slide | Move Slide Up | `⌥⌘↑` | `Ctrl+Alt+Up` |
| Slide | Move Slide Down | `⌥⌘↓` | `Ctrl+Alt+Down` |
| Slide | Skip Slide | `⇧⌘H` | `Ctrl+Shift+H` |
| Slide | Rename Slide | `⌥⌘R` | `Ctrl+Alt+R` |
| View | Edit Mode | `⇧⌘E` | `Ctrl+Shift+E` |
| View | Review Mode | `⇧⌘R` | `Ctrl+Shift+R` |
| View | Present Mode | `⇧⌘P` | `Ctrl+Shift+P` |
| View | Presenter View | `⌥⌘N` / `F2` | `F2` |
| View | Switch Between Review and Edit | `⌥⌘C` / `F3` | `F3` |
| View | Timeline Tracks | `⌥⌘T` / `F9` | `F9` |
| View | Detached Timeline | `⌥⇧⌘T` / `F6` | `F6` |
| View | Deck Theme | `⌥⌘E` / `F7` | `F7` |
| View | Issues | `⌥⌘L` / `F8` | `F8` |
| View | Inspector | `⌥⌘I` | `Ctrl+Alt+I` |
| View | Fullscreen | `⌥⌘P` | `Ctrl+Alt+P` |
| View | Overview | `⇧⌘O` | `Ctrl+Shift+O` |
| Navigate | Jump to Slide | `⌘G` / `⌘K` | `Ctrl+G` / `Ctrl+K` |
| Navigate | Next Slide | `⌘↓` | `Ctrl+Down` |
| Navigate | Previous Slide | `⌘↑` | `Ctrl+Up` |
| Navigate | Switch to deck 1–9 | `⌥⌘1 … ⌥⌘9` | `Ctrl+Alt+1 … Ctrl+Alt+9` |
| Help | Keyboard Shortcuts | `F1` / `⌘/` | `F1` / `Ctrl+/` |
| Layers | Rename | `⇧F6` | `Shift+F6` |
| Panels | Resize Panel Left | `⌃⌥←` | `Ctrl+Alt+Shift+Left` |
| Panels | Resize Panel Right | `⌃⌥→` | `Ctrl+Alt+Shift+Right` |
| Panels | Resize Panel Up | `⌃⌥↑` | `Ctrl+Alt+Shift+Up` |
| Panels | Resize Panel Down | `⌃⌥↓` | `Ctrl+Alt+Shift+Down` |
| Panels | Make Panel Smallest | `⌃⌥Home` | `Ctrl+Alt+Shift+Home` |
| Panels | Make Panel Largest | `⌃⌥End` | `Ctrl+Alt+Shift+End` |
| Present | Start or Stop Presenting (Clicker) | `F5` / `⇧F5` / `⌘⏎` | `F5` / `Shift+F5` / `Ctrl+Enter` |
| Review | Review Panel | `⌥⇧⌘C` / `F4` | `F4` |
| Slides | Next build step or slide | `→` / `↓` / `Page Down` / `⏎` | `Right` / `Down` / `Page Down` / `Enter` |
| Slides | Previous build step or slide | `←` / `↑` / `Page Up` / `⌫` | `Left` / `Up` / `Page Up` / `Backspace` |
| Slides | Next build step or slide in Show and Present | `Space` | `Space` |
| Overview | Close the overview | `⎋` | `Escape` |
| Overview | Move between slides and build steps | `Arrow keys` | `Arrow keys` |
| Overview | Go to the selected slide | `⏎` | `Enter` |
| Overview | Jump to Slide | `⌘G` / `⌘K` | `Ctrl+G` / `Ctrl+K` |
| Overview | Go to the next / previous match | `↓` / `↑` | `Down` / `Up` |
| Overview | Add or remove a slide from the selection | `⌘-Click` | `Ctrl+Click` |
| Overview | Select a range of slides | `⇧-Click` / `⇧ Arrow` | `Shift+Click` / `Shift+Arrow` |
| Overview | Select every slide | `⌘A` | `Ctrl+A` |
| Overview | Cut the selected slides | `⌘X` | `Ctrl+X` |
| Overview | Copy the selected slides | `⌘C` | `Ctrl+C` |
| Overview | Paste slides after the selected ones | `⌘V` | `Ctrl+V` |
| Stage editing | Nudge the selection by 1 | `Arrow keys` | `Arrow keys` |
| Stage editing | Nudge the selection by 10 | `⇧ Arrow, ⌥ Arrow` | `Shift+Arrow, Alt+Arrow` |
| Stage editing | Nudge the selection by 25 | `⌥⇧ Arrow` | `Alt+Shift+Arrow` |
| Stage editing | Select everything on the slide | `⌘A` | `Ctrl+A` |
| Stage editing | Cut the selected elements | `⌘X` | `Ctrl+X` |
| Stage editing | Copy the selected elements | `⌘C` | `Ctrl+C` |
| Stage editing | Paste elements | `⌘V` | `Ctrl+V` |
| Stage editing | Duplicate the selected elements | `⌘D` | `Ctrl+D` |
| Stage editing | Delete the selected elements | `⌫` / `⌦` | `Delete` / `Backspace` |
| Stage editing | Delete the selected motion path point | `⌫` / `⌦` | `Delete` / `Backspace` |
| Stage editing | Bring the selected elements forward | `⌘]` | `Ctrl+]` |
| Stage editing | Send the selected elements backward | `⌘[` | `Ctrl+[` |
| Stage editing | Bring the selected elements to front | `⇧⌘]` | `Ctrl+Shift+]` |
| Stage editing | Send the selected elements to back | `⇧⌘[` | `Ctrl+Shift+[` |
| Stage editing | Edit the selected text | `⏎` | `Enter` |
| Stage editing | Add an animation to the selected element | `⇧⌘A` | `Ctrl+Shift+A` |
| Stage editing | Highlight the selected text, or the characters selected while editing it | `⌥⇧⌘H` | `Ctrl+Alt+Shift+H` |
| Stage editing | Underline the selected text, or the characters selected while editing it | `⌥⇧⌘U` | `Ctrl+Alt+Shift+U` |
| Stage editing | Keep the proportions while you drag a corner handle | `⇧-Drag` | `Shift+Drag` |
| Stage editing | Close the focused sheet or dock, cancel a drag, then clear the whole selection | `⎋` | `Escape` |
| Stage editing | Play or pause the timeline (Edit mode) | `Space` / `K` | `Space` / `K` |
| Text fields | Move to the next / previous control | `⇥` / `⇧⇥` | `Tab` / `Shift+Tab` |
| Speaker notes | Save and go back to the stage | `⎋` | `Escape` |
| Text on the stage | Leave editing and keep the change | `⎋` / `⌘⏎` | `Escape` / `Ctrl+Enter` |
| Text on the stage | New line | `⏎` | `Enter` |
| Text on the stage | Paste text | `⌘V` / `⇧Insert` / `Paste` | `Ctrl+V` / `Shift+Insert` / `Paste` |
| Text on the stage | Bold the selected characters, or the next text you type | `⌘B` | `Ctrl+B` |
| Text on the stage | Make the selected characters italic, or the next text you type | `⌘I` | `Ctrl+I` |
| Text on the stage | Underline the selected characters, or the next text you type | `⌘U` | `Ctrl+U` |
| Text on the stage | Move the keyboard to the text toolbar, and back with Esc | `⌥F10` | `Alt+F10` |
| Text on the stage | Undo or redo inside the edit | `⌘Z` / `⇧⌘Z` | `Ctrl+Z` / `Ctrl+Shift+Z or Ctrl+Y` |
| Interactive specimens | Give the keyboard to the focused specimen | `⏎` | `Enter` |
| Interactive specimens | Take the keyboard back | `⎋` | `Escape` |
| Layers | Move between layers | `↑` / `↓` | `Up` / `Down` |
| Layers | Go to the first / last layer | `Home` / `End` | `Home` / `End` |
| Layers | Expand a group, then go to its first layer | `→` | `Right` |
| Layers | Collapse a group, then go to the parent group | `←` | `Left` |
| Layers | Select the layer | `⏎` / `Space` | `Enter` / `Space` |
| Layers | Add the layer to the selection | `⇧⏎` / `⇧Space` | `Shift+Enter` / `Shift+Space` |
| Layers | Select a range of layers | `⇧↑` / `⇧↓` | `Shift+Up` / `Shift+Down` |
| Layers | Rename the layer | `⇧F6` | `Shift+F6` |
| Layers | Find a layer by name | `Type` | `Type` |
| Layers | Go to the next / previous match | `↓` / `↑` | `Down` / `Up` |
| Layers | Clear the search | `⎋` | `Escape` |
| Layers | Open the layer's menu | `⇧F10` | `Shift+F10` / `Context Menu` |
| Pickers | Open the picker | `⏎` / `Space` | `Enter` / `Space` |
| Pickers | Search the choices | `Type` | `Type` |
| Pickers | Move between choices | `↑` / `↓` | `Up` / `Down` |
| Pickers | Pick the highlighted choice | `⏎` | `Enter` |
| Pickers | Clear the search, then close without picking | `⎋` | `Escape` |
| Timeline | Move the playhead one build step back / forward | `←` / `→` | `Left` / `Right` |
| Timeline | Select the next / previous track | `↓` / `↑` | `Down` / `Up` |
| Timeline | Select every track on the slide | `⌘A` | `Ctrl+A` |
| Timeline | Add or remove a track from the selection | `⌘-Click` | `Ctrl+Click` |
| Timeline | Select a range of tracks | `⇧-Click` | `Shift+Click` |
| Timeline | Play or pause | `Space` / `K` | `Space` / `K` |
| Timeline | Previous / next build step | `J` / `L` | `J` / `L` |
| Timeline | Go to the start / end | `Home or ⌘←` / `End or ⌘→` | `Home` / `End` |
| Timeline | Zoom in / out | `=` / `-` | `=` / `Minus` |
| Timeline | Fit the timeline to the view | `0` | `0` |
| Timeline | Delete the selected animation or build step | `⌫` / `⌦` | `Delete` / `Backspace` |
| Timeline | Copy the inspected element's animations | `⇧⌘C` | `Ctrl+Shift+C` |
| Timeline | Paste animations onto the inspected element | `⇧⌘V` | `Ctrl+Shift+V` |
| Timeline | Cancel a drag, leave a loop, then clear the selection | `⎋` | `Escape` |
| Timeline | Move a curve handle (fine with Shift) | `Arrow keys` | `Arrow keys` |
| Timeline | Find a track (focus the track filter) | `⌘F` | `Ctrl+F` |
| Timeline | Clear the track filter and leave it | `⎋` | `Escape` |
| Number fields | Step the value | `↑` / `↓` | `Up` / `Down` |
| Number fields | Step × 10 | `⇧↑` / `⇧↓` | `Shift+Up` / `Shift+Down` |
| Number fields | Fine step (step ÷ 10) | `⌥↑` / `⌥↓` | `Alt+Up` / `Alt+Down` |
| Number fields | Revert and leave the field | `⎋` | `Escape` |
| Show | Blackout / whiteout curtain | `B or .` / `W` | `B or .` / `W` |
| Show | Lift the curtain without moving on | `Any other key` | `Any other key` |
| Show | Return to Edit mode from Present or Review | `⎋` | `Escape` |
| Show | Restart the slide's animated images | `R` | `R` |
| Show | Pause or resume the slide's animated images | `P` | `P` |
| Presenter | Start or pause the timer | `T` | `T` |
| Presenter | Reset the timer | `R` | `R` |
| Presenter | Restart the slide's animated images | `⇧R` | `Shift+R` |
| Presenter | Pause or resume the slide's animated images | `P` | `P` |
| Presenter | Blackout / whiteout curtain | `B or .` / `W` | `B or .` / `W` |
| Presenter | Lift the curtain without moving on | `Any other key` | `Any other key` |
| Presenter | Next / previous build step | `Page Down` / `Page Up` | `Page Down` / `Page Up` |
| Presenter | Smaller / larger speaker notes | `⌘-` / `⌘=` | `Ctrl+Minus` / `Ctrl+=` |
| Presenter | Edit the speaker notes | `N` | `N` |
| Presenter | Save / cancel the notes edit | `⌘⏎` / `⎋` | `Ctrl+Enter` / `Escape` |
| Review | Pin a comment at the selection | `C` / `⇧⌘M` | `C` / `Ctrl+Shift+M` |
| Review | Inspect while held | `hold ⌃` | `hold Ctrl` |
| Review | Pin a comment at a point | `⌃-Click` | `Ctrl+Click` |
| Review | Send the comment / queue it | `⌘⏎` / `⇧⌘⏎` | `Ctrl+Enter` / `Ctrl+Shift+Enter` |
| Review comments | Move between comments | `↑` / `↓` | `Up` / `Down` |
| Review comments | Go to the first / last comment | `Home` / `End` | `Home` / `End` |
| Review comments | Go to the comment's slide | `⏎` / `Space` | `Enter` / `Space` |
| Review comments | Find a comment by its text | `Type` | `Type` |
| Review comments | Clear the search | `⎋` | `Escape` |
| Review comments | Open the comment's menu | `⇧F10` | `Shift+F10` / `Context Menu` |
<!-- shortcuts:end -->

Studio's splitters never take focus, as in IntelliJ. To resize a panel from the keyboard, put the focus anywhere in it and use the Resize Panel keys. Left and Right resize the inspector, or the Timeline layer column when the focus is in the Timeline. Up and Down resize the Timeline dock, the Issues dock, or the Speaker Notes pane. Make Panel Smallest and Make Panel Largest move the splitter to its limit. The splitter lights while it moves. Screen readers report each splitter as a slider with a name, such as "Inspector width", and its current value.

---

## 6. Exporting (UI & Headless CLI)

### From the Menu Bar
- **File ▸ Export ▸ PDF…:** exports one high-resolution page per Build Step with an invisible selectable Unicode text layer.
- **File ▸ Export ▸ Video (MP4)…:** exports deterministic 60 fps H.264 video via `ffmpeg` (press `Esc` to cancel an active export).
- **File ▸ Export ▸ Current Slide as Image…:** saves the slide on stage, at its current Build Step, as one image at the deck's stage size. The file extension picks the format: `.png` (the default) or `.jpg` / `.jpeg`. A name of another format, such as `.webp`, is an error. A JPEG has no transparency, so Studio fills transparent areas with the slide's background color (read from its top-left corner), or with black when that corner is transparent too. The image has no Studio chrome, selection handles or guides. To render chosen slides and Build Steps as PNG files from a script, use `render-slides --slides=N --beats=M` below.

When an export is ready, a message under the App Bar names the file. Its link shows the file in Finder, Explorer or Files. If you close the deck or quit while an export runs, Studio first asks whether to stop the export.

### From the Command Line

#### With the installed app

The program of the app is also the command line tool. When its first argument is a command, it runs the command
and opens no window. The commands and their options are the same as in the rest of this section. Use the path of
the program in place of `scripts/ciacola-cli`:

| System | Program |
|---|---|
| macOS | `/Applications/Ciacola.app/Contents/MacOS/ciacola`, when the app is in Applications |
| Windows | `ciacola.exe` in the folder where you unpacked the app |
| Linux | `ciacola` in the folder where you unpacked the app |

```shell
/Applications/Ciacola.app/Contents/MacOS/ciacola help
/Applications/Ciacola.app/Contents/MacOS/ciacola lint --deck="$HOME/Desktop/talk.deck.json"
```

- Give the path of your deck file. A deck id finds only the decks that come with the app.
- The Gradle tasks, `--rebuild` and `--no-app` are only for the repository.
- On Windows, the program has no console of its own. In PowerShell, end the command with `| Out-Host`, for
  example `& 'C:\Tools\Ciacola\ciacola.exe' help | Out-Host`. PowerShell then waits for the command before it takes
  the next one. Errors show in the same window.
- On macOS, move the app to the Applications folder first. macOS can start a downloaded app from a temporary
  folder, and then the path in a prompt stops working after you quit the app.

#### A plugin for your coding agent

The folder [`agent-plugin/`](../agent-plugin/README.md) of the repository is a plugin for coding agents. It has one
skill, `ciacola-basics`. The skill teaches an agent to find the program, edit and check a deck, look at the slides,
and answer your review comments. The agent needs the installed app, but not the repository. The README of the plugin
says how to install it, and what was not tried yet.

#### With the repository

`scripts/ciacola-cli` runs the headless deck tools without Gradle. Each command takes about one
second. A Gradle call takes about four seconds even when the Gradle daemon is already running.

- When a Kotlin file, a Gradle file, `gradle/libs.versions.toml` or `gradle.properties` changed
  since the last run, the script first runs `./gradlew :deck:stageCli` once. This builds the code
  and writes the runtime to `deck/build/cli/`. A change to a font or an asset in the deck resources
  folder of the repository also starts this build. A change to a `.deck.json` file does not: the
  tools read it from disk.
- `--rebuild` as the first argument always runs `:deck:stageCli` first.
- Each command takes the tool's own flags, as in the examples below. The `:deck:` Gradle task
  names with the same `-Pciacola.*` properties also work, for example
  `scripts/ciacola-cli lintDeck -Pciacola.deck=foundation`.
- `--then` runs several commands in one start-up, one after the other. It stops at the first
  command that fails, like `&&` in a shell:
  `scripts/ciacola-cli format --then lint --deck=foundation --then capture-request req.json`.
- `-Dciacola.<name>=<value>` sets a system property, for example `-Dciacola.home.dir=<dir>`.
- The output is the same as from the Gradle task. The exit code is the tool's own code. Gradle
  reports every failure as exit code 1.
- The script runs from the repository root, like the Gradle tasks, so relative paths mean the same.
- In options that take a path, a leading `~` is your home folder, also as `--out=~/stills`, which
  the shell may not expand.
- An option that the command does not use is an error, for example `--fps` with `render-slides`.
  The message names the option and lists the ones the command takes. A `lint` option without the
  one it needs is an error too: `--fps`, `--size`, `--frame-budget-ms` and `--playback-backend` need
  `--playback-check`, and `--style-guide` needs `--visual-critique`.
- `./gradlew :deck:<task>` still works. It is the same code.
- When Ciacola runs with the same deck open, was built from the same code and has the same
  settings, three commands run inside the app:
  `lint`, `magic-move-pairs` and `insights-ignore-list`. This saves starting a new JVM: a lint then
  takes about 0.3 seconds. `lint` with `--insights=all`, `--visual-critique` or `--playback-check`
  runs in its own JVM. "The same settings" means the same app folders (config, cache, logs, data),
  the same `ciacola.*` system properties, the same `CIACOLA_*`, `SYSTEMONE_*` and `XDG_*`
  environment variables, the same home folder and the same locale. Only `ciacola.cli.*` and
  `ciacola.deck` may differ. `ciacola.decks.dir` must match too: `:deck:run` and the script both
  set it to the repository decks folder.
- The app reads the deck file on disk, not edits it has not saved yet, and the script says so on
  stderr. The app never runs a command while it presents, and never changes the slide, the
  selection, the undo history or the windows.
- Every other command runs in the script's own JVM. That includes `render-slides`, `export-video`
  and the captures: they render on the event thread that also draws the app's windows, so in the
  app they would freeze it. `--no-app` as the first argument always runs the command in the
  script's own JVM.
- `format` refuses to run while the open app has unsaved changes to a deck in the same folder.
  This is also true for a `format` step later in a `--then` chain: no step runs. Save or undo the
  changes first. Without unsaved changes, the app reloads the formatted file.
- A chain with a `format` step fails closed. If the script cannot complete the check for unsaved
  changes, it refuses the whole chain and no step runs: for example when a running app does not
  answer, or when a later step has an unknown command, a flag given twice or a flag its tool
  rejects. `--no-app` skips the check.
- Every `--then` chain is checked before its first step runs, also without an app. A mistake in
  a later step stops the chain before anything runs.
- The script never waits for the app without a limit. It waits 2 seconds for the app to answer;
  a command that only reads then runs in the script's own JVM. While the app runs a command, it
  sends a heartbeat every second. After 15 seconds without one, or after 30 minutes in total, the
  script stops with exit code 1. It does not run the command again, because part of the output
  may already be printed. `CIACOLA_CLI_APP_CONNECT_TIMEOUT`, `CIACOLA_CLI_APP_IDLE_TIMEOUT` and
  `CIACOLA_CLI_APP_TOTAL_TIMEOUT` change these limits, in seconds.

To capture several frames or videos, prefer one `capture-request` file over many
`capture-frames` calls: the deck loads once for all of them.

```shell
# Lint a deck (optional --slides / --theme / --json / --insights=off|structure|all)
scripts/ciacola-cli lint --deck=foundation

# Check that transitions and loops fit the frame budget (FRAME_BUDGET_DROP insights).
# The default backend is CPU raster. Use playbackBackend=gpu to measure on the real GPU
# (Metal on macOS, Direct3D on Windows). The report names the backend in `playbackBackend`.
# If no GPU context is available, the check uses raster and says why in `playbackBackendFallback`.
scripts/ciacola-cli lint --deck=foundation --playback-check --playback-backend=gpu --json

# Verify that rewritten slide copy preserves technical rules and caveats. A value is text, or a file after @.
# Text that itself starts with @ takes two: --before="@@Composable functions can run in any order."
scripts/ciacola-cli verify-rewrite --before=@before.txt --after=@after.txt --json

# Manage <deckId>.insights-ignores.json suppressions headlessly.
# --slide and --node take ids, not numbers. insights-ignore-add refuses an id that the deck does not have.
# If the deck file cannot be read, it saves the ignore and warns that it did not check the ids.
# insights-ignore-add and insights-ignore-restore refuse an id that --scope does not use, such as
# --slide with --scope=deck.
scripts/ciacola-cli insights-ignore-list --deck=foundation --json
scripts/ciacola-cli insights-ignore-add --deck=foundation --rule=EMOJI_AS_ICON --scope=slide --slide=highlighted-code

# Render PNG stills + manifest.json headlessly
scripts/ciacola-cli render-slides --deck=foundation --out=build/stills

# Export CFR H.264 MP4 headlessly. --out is an .mp4 file or a folder; another video format is an error
scripts/ciacola-cli export-video --deck=foundation --out=build/out.mp4
# The same, played backward from the last beat. Live navigation steps back instantly;
# this export plays every transition in reverse, to check how backward transitions look
scripts/ciacola-cli export-video --deck=foundation --out=build/back.mp4 --backward
# Only look for quick flashes: draws every frame, but writes no files and does not need ffmpeg
scripts/ciacola-cli export-video --deck=foundation --check-only
# Blur what moves, as a film camera does. This takes longer to draw
scripts/ciacola-cli export-video --deck=foundation --out=build/blur.mp4 --motion-blur

# Capture a frame at any moment. Times are in milliseconds on the Studio Timeline.
# Beat 2 of slide "beats", 0 ms, 120 ms and 240 ms into the transition that leads into it:
scripts/ciacola-cli capture-frames --deck=foundation --slide=beats --beat=2 --at-ms=0,120,240
# Deck times, and a loop sampled at 0 ms and 1000 ms after its slide started:
scripts/ciacola-cli capture-frames --deck=foundation --time-ms=3600,9000
scripts/ciacola-cli capture-frames --deck=foundation --slide=ambient-loop --loop-ms=0,1000
# What is at one point of the stage, 120 ms into the transition into beat 2:
scripts/ciacola-cli capture-frames --deck=foundation --slide=beats --beat=2 --at-ms=120 --pick=600,277

# Capture one contact sheet: a single PNG with a grid of labelled frames.
# The 800 ms around deck time 3600 ms:
scripts/ciacola-cli capture-frames --deck=foundation --around=3600 --span-ms=800
# All of beat 2 of slide "beats", then only the transition that leads into it:
scripts/ciacola-cli capture-frames --deck=foundation --slide=beats --beat=2 --sheet=beat
scripts/ciacola-cli capture-frames --deck=foundation --slide=beats --beat=2 --sheet=transition --tiles=20 --tile-width=480

# Capture one motion strip: the colours along a line of the stage, one row for each frame.
# The transition into beat 1 of slide "shared-move", along a horizontal line through the card that moves:
scripts/ciacola-cli capture-frames --deck=foundation --slide=shared-move --beat=1 --sheet=transition --strip=0,480,1920,480

# Find the loops that jump when they start again, in the whole deck or on one slide:
scripts/ciacola-cli capture-frames --deck=foundation --loop-seams
scripts/ciacola-cli capture-frames --deck=foundation --loop-seams --slide=ambient-loop

# Capture an MP4 of a range: beat to beat, a deck time range, or one beat's loops for a while
scripts/ciacola-cli capture-video --deck=foundation --from=beats:1 --to=shared-move:0
scripts/ciacola-cli capture-video --deck=foundation --from-ms=3000 --to-ms=6000 --fps=60
scripts/ciacola-cli capture-video --deck=foundation --slide=ambient-loop --loop-duration-ms=4000

# Canonicalize or verify tracked *.deck.json files
scripts/ciacola-cli format
scripts/ciacola-cli verify-canonical
```

`capture-frames` and `capture-video` print one JSON summary on stdout. It lists the absolute path
of every file with the slide, beat and deck time it shows, and the same summary is saved as
`capture.json` next to the files. Without `--out`, the files go into a new temporary
directory.

- A slide is its ID or its number among the slides that are not skipped. Beats count from 0.
- `--at-ms` is the offset into the transition that leads into the beat. For beat 0 of a
  slide, that transition is the slide change plus the slide's entrance. Without it, the frame
  shows the beat at rest. An offset past the end of the transition shows the beat at rest.
- Deck time follows the Studio Timeline, including its 1.5-second click holds between beats.
- The loop clock is the time since the slide started. It follows the deck time unless you set
  `--loop-ms`.
- `--pick=<x,y>` also reports what each frame shows at one point. The point is in stage units, the same
  units as the `frame` of an element in the deck. The `--size` of the picture does not change it. In the
  JSON, each file then has a `pick`:
  - `color` is the colour of the pixel at that point in the rendered frame.
  - `elements` lists the elements at that point, topmost first. It is empty when only the background is
    there. Hidden elements, elements with opacity 0 and parts that a clip cuts off are not listed. A
    container is listed only when it has a fill or a stroke of its own. Where its solid border is, the
    container comes before its children, because the border is drawn over them. An element whose colours
    are all transparent is not listed.
  - `match` says how sure the answer is. `paint` means that the element paints at the point, although an
    element above it can cover it there. `frame` means that the point is in the frame of the element, and
    that you must look at the picture to know if the element shows there. Only a rectangle or a container
    with a plain or gradient fill, the solid border of a container, and a connector without dashes, can be
    `paint`. All other elements are
    always `frame`: for example a text, an image, a chart, a table, a mark, an ellipse or an outline.
  - An element counts as being at the point when its frame, as it is drawn at that moment, covers the
    point. So the corner next to an ellipse, or the space around the letters of a text, still counts. For
    a connector, only its line and heads count. Drawing outside the frame does not count, for example the
    copies of a `repeat`. The whole frame also counts while only a part of the element is drawn: some
    letters of a text, some pieces of a chart or a table, a part of an outline, or a part of a `trace`,
    `sparkle` or `shimmer`.
  - Each element has its `slideId`, its `containers` (the outermost first) and its `opacity`, which
    includes its containers and the slide transition. For a container, it is the opacity of its fill and
    stroke, which can differ from that of its children while a build plays by child. `frame` is its place without any transform, once
    the current step has ended. `drawn` is the box around it at that moment. `transform` is all that is
    applied to it: how far its centre moved, its scale and its rotation in degrees. After a 3D turn,
    `transform` has the four drawn `corners` instead of a scale and a rotation.
  - `builds` lists the builds that play at that moment on the element and its containers. `progress` goes
    from 0 to 1 over the time of the build, before its curve.
  - During a slide change, the elements of both slides are listed. In a `fadeThroughColor` transition,
    `veilOpacity` says how opaque the colour over the slides is. A Magic Move is an error, because it
    draws the elements of both slides as one.
  - A loupe is never listed. When its lens is at the point, a `note` says so, because what it magnifies is
    not checked. The dotted lines and the frame that a loupe draws around its target, and the shadow of a
    glass lens, have no note.
  - It does not work with a contact sheet or a video.
- In the JSON, each separate frame has a `pixelHash`. A script can compare it with an earlier value to
  see whether a change altered the picture.
  - It is the SHA-256 of the pixels, as RGBA bytes row by row. It does not depend on how the PNG file
    is written.
  - The same moment of the same deck gives the same value on the same computer, with the same version of
    Ciacola, the same fonts, theme and `--size`.
  - Another computer, operating system, font version or version of Ciacola can give another value for a
    picture that looks the same. So compare values from one computer, and do not keep them in a deck's
    repository.
  - One pixel that is a little different changes the whole value. The value does not say how much changed.
- `--loop-seams` looks for endless loops that jump when they start again. It plays each loop alone and
  compares the frame just before the end of a round with the frame just after the next round starts.
  Small differences at edges and fine noise do not count.
  - It checks emphasis builds with `"repeat": "loop"`, and the loops of specimens. Without `--slide`, it
    checks all slides that are not skipped. A long deck can take a while.
  - It does not check a build with `autoReverse`, which always ends where it started. It also does not
    check a build or a loop that plays a set number of times, because it restarts on purpose. Particle
    systems have no round, and the loop of a GIF or WebP clip is part of its file.
  - In the JSON, `loopSeams` has the number of loops `checked` and a list of `jumps`. Each jump has its
    slide, beat, `elements` and `periodMs`, with the `effect` of a build or the `loopId` of a specimen.
    `place` is the box around everything that jumps, in stage units. `changedPercent` is how much of the
    picture jumps, and `strengthPercent` is the strongest colour change.
  - `endFrame` and `startFrame` are the paths of two PNG files, so you can look at the jump.
  - To fix a build, turn on `autoReverse`, or make its last value equal to its first one. For a specimen,
    check its period in `loopPeriodsMs`, or the code that draws it. Some loops start over on purpose, for
    example a demo that plays again. The check cannot know this and reports them too.
  - A jump is not an error: the command still ends with exit code 0.
  - `--beat`, the options for moments, `--pick`, `--strip` and the contact sheet options do not work with it.
- `--around` and `--sheet` write one contact sheet instead of separate frames. Each tile has a label
  under it with the deck time, the beat and the slide ID. "into beat 2" means that the frame is in
  the transition that leads into beat 2. The sheet shows evenly spaced times.
  - `--around=<ms>` covers `--span-ms` milliseconds (default 1000) with that deck time in the middle.
    One tile always shows that exact time. Near the start or the end of the deck, the range is shorter.
    With `--tiles=2`, that tile takes the place of the start or the end of the range.
  - `--sheet=beat` starts with the first frame of the transition into the beat. It ends with the last
    frame of the beat at rest.
  - `--sheet=transition` starts with the last frame before that transition. For beat 0, this frame is on
    the slide before. The sheet ends with the first frame of the beat at rest.
  - `--tiles` is 2 to 64 (default 12), and `--tile-width` is 240 to 1280 pixels (default 320). A very
    short range gives fewer tiles, one for each millisecond. A sheet of more than 40 million pixels is
    an error.
  - `--size` is the size at which each frame is drawn before it is scaled down into its tile.
  - In the JSON, the file has a `sheet` with its `width`, `height`, `columns`, `rows` and `tiles`. Each
    tile has a `rect` and a `moment`. The `rect` is `[x, y, w, h]` in pixels, without the label. The
    `moment` holds the slide, beat, deck time and loop time.
  - `--at-ms`, `--time-ms`, `--loop-ms` and `--pick` do not work with a contact sheet.
- `--strip=<x1,y1,x2,y2>` writes one motion strip: a PNG that shows how the colours along a line change
  over time. Each row is one frame. Time runs down, and the line runs from its first point at the left to
  its second point at the right, whatever its direction on the stage. An element that moves smoothly along
  the line draws a smooth curve. A jump breaks the curve, a sudden change of speed bends it, a stepped
  motion looks like stairs, and an element at rest draws a straight vertical edge.
  - The points are in stage units, like the `frame` of an element, and must be on the stage. The line can
    have any direction. Put it where the elements move: motion across the line shows only as an element that
    enters or leaves it.
  - Choose the time as for a contact sheet: `--around=<ms>` with or without `--span-ms`, or `--slide` with
    `--sheet=beat` or `--sheet=transition`.
  - `--step-ms` is the deck time between two rows, 1 to 1000 (default 16, about 60 frames per second). The
    step is always the same. With `--around`, one row shows that exact time. With `--sheet=transition`,
    the strip also shows about 160 ms of rest before and after the transition, so that a jump at its start or
    its end is easy to see.
  - The strip has one column for each pixel of the line at the `--size` of the picture. A sample between
    pixels mixes the four pixels around it.
  - In the JSON, the file has a `strip` with its `width`, `height`, `timeAxis` (`y`),
    `timeDirection` (`down`), `lineAxis` (`x`), `line`, `firstMs`, `lastMs` and `stepMs`. Rows and columns
    count from 0 at the top left. Row `r` shows the deck time `firstMs + r * stepMs`. Column `c` shows the
    place `(c + 0.5) / width` of the way from the first point of the line to the second.
  - A strip has 2 to 2000 frames and at most 10 million pixels. Anything else is an error.
  - A loop shows its restart only when the restart is in the chosen time. A beat at rest lasts 1.5 seconds
    on the Timeline, so use `--loop-seams` for longer loops.
  - `--tiles`, `--tile-width`, `--at-ms`, `--time-ms`, `--loop-ms` and `--pick` do not work with it.
- `capture-request <file.json>` runs a JSON capture request instead, with any mix of frames, contact
  sheets, motion strips, videos and one loop check. The format is `CaptureRequest` in `deck/src/desktopMain/kotlin/dev/sebastiano/ciacola/capture/`.
- Without `--size`, pictures and videos of `render-slides`, `export-video` and the capture commands take the
  shape of the deck's stage, inside 1280x720: 1280x720 for 16:9, 960x720 for 4:3. Another `--size` is used as
  given. Where the shape differs from the stage, the slide is in the middle and the rest of the picture is black.
- Videos need `ffmpeg` on `PATH` or in Homebrew's folder.
  To install it, run `brew install ffmpeg` on macOS or `winget install ffmpeg` on Windows. When it is there but does not work, the error says so.

#### Quick flashes in a video

`export-video` warns when a part of the video flashes more than 3 times in one second. Such flashes can
cause seizures in some people. The check follows WCAG (Web Content Accessibility Guidelines) success
criterion 2.3.1. It never stops the export and never changes the exit code. A warning looks like this:

```text
Warning: Slide 3, Build Step 2 flashes up to 5 times in one second, over most of the slide, from 12.4 s to 14.0 s in the video.
```

- One flash is a clear change of brightness and the change back. A change to a strong red and back also
  counts, even when the brightness stays the same. A slow fade counts as one change.
- Small flashes are fine. The check warns when more than a quarter of a 10 degree field of view flashes.
  Ciacola takes this field as a third of the slide's width by a third of its height, at any place:
  640 x 360 pixels on a 1920 x 1080 slide. WCAG uses the same share, 341 x 256 pixels on a 1024 x 768 screen.
- People who sit close to a big screen see everything larger. A video without a warning is not a promise.
- In the `.spans.tsv` file, the last column, `flashWarning`, is `general`, `red`, `general+red` or empty.
- `--check-only` draws every frame and runs only this check.
- The check sees only what is in the video. A loop often plays there for only 1 or 2 seconds. Use `--fps=60`
  to find very fast effects that 30 fps can miss.
- **File ▸ Export ▸ Video (MP4)…** in Studio and `capture-video` do not run this check.

#### Motion blur in a video

`export-video --motion-blur` blurs what moves. Without the option, every frame is sharp, as before. For a
moving frame, Ciacola draws several pictures and mixes them into one.

- `--motion-blur` uses 8 pictures. `--motion-blur=<2-32>` sets another number. When something moves fast and
  you see separate copies of it, use more pictures. With Gradle, use `-Pciacola.motionBlur=8`.
- The shutter is the time that a frame collects light. It opens at the frame's own time and stays open for half
  of the frame. At 30 frames per second, that is 1/60 of a second. A lower `--fps` gives more blur.
- Only moving frames take longer: 8 pictures take about 8 times as long to draw as one. A frame moves during a
  transition or a build, and while a loop or particles play. The whole slide is then drawn again each time.
- An animation always ends on a sharp picture. Two slides with a cut between them are never mixed. The last
  frame before the next step is always sharp.
- A change that happens at once in the middle of an animation, such as a loop that jumps back to its start,
  can show both pictures in one frame.
- Particles move in steps of 1/240 of a second. At 60 frames per second, their blur has only 2 or 3 positions.
- An animated GIF or WebP does not play in a video, with or without blur. The video shows its poster frame.
- `--check-only` and the flash warnings look at the blurred frames.
- **File ▸ Export ▸ Video (MP4)…** in Studio and `capture-video` do not have this option. They show the motion
  blur of the deck, if it has one.
- With `--motion-blur`, the motion blur of the deck is off. So nothing is blurred twice.

#### Motion blur in the show

A deck can blur what moves fast while you present. This is off until you add `motionBlur` to the deck file,
next to `slides`. Studio has no control for it yet.

```json
"motionBlur": 0.5
```

The number says how long the shutter is open, as a part of 1/60 second. Use more than 0 and at most 1. A higher
number gives a longer blur.

| Where | Motion blur of the deck |
|---|---|
| Show Mode, and the stage in Studio while something moves | Yes |
| A video without `--motion-blur`, and a picture of a moment in the middle of a move | Yes |
| A video with `--motion-blur` | No, the video has its own blur |
| Reduced motion | No |
| Thumbnails, PDF and the small pictures in the Presenter window | No |

- It blurs an element that an animation moves, an element that a Magic Move takes to the next slide, and a
  whole slide in a transition such as `push`. A group is blurred as one picture.
- The blur follows the straight way of the element at that moment. It is never longer than 32 stage pixels.
- Something slow stays sharp: it must move more than 1 stage pixel while the shutter is open. Something that
  rests is always sharp.
- An element that only turns or grows in place stays sharp. So does an animation with a `Frame rate`, because
  it stands still between its steps.
- These also stay sharp: words and letters that come in one by one, an element that slides out from behind
  an edge, a loupe, and an element inside a group that moves in its own way during a Magic Move.
- It needs less work than `--motion-blur`, because Ciacola draws the slide only once. It is also less exact:
  use `--motion-blur` for the best video.

#### Insights settings in environment variables

`lint --insights=all`, `lint --visual-critique` and `verify-rewrite` ask a model. They read its settings
from `insights.json` in the app config folder. An environment variable replaces the saved setting for that
command only. It never changes the file. An empty variable counts as not set. A value that is not valid
stops the command with an error.

| Setting | Variable | Used when the first one is not set | Values |
|---|---|---|---|
| Provider | `CIACOLA_INSIGHTS_PROVIDER` | `SYSTEMONE_PROVIDER` | `local`, `typesafe`, `cloudflare` or `custom` |
| Endpoint | `CIACOLA_INSIGHTS_ENDPOINT` | `SYSTEMONE_ENDPOINT` | An `http` or `https` URL |
| Model | `CIACOLA_INSIGHTS_MODEL` | `SYSTEMONE_MODEL` | The name of the model |
| API key | `CIACOLA_INSIGHTS_API_KEY` | `SYSTEMONE_API_KEY`, see below | The key itself, not a reference to it |
| Requests for each check, averaged | `CIACOLA_INSIGHTS_SAMPLES` | `SYSTEMONE_SAMPLES` | 1 to 16 |
| Time limit of a request, in milliseconds | `CIACOLA_INSIGHTS_TIMEOUT_MS` | `SYSTEMONE_TIMEOUT_MS` | 500 to 120000 |
| Highest score that passes a check | `CIACOLA_INSIGHTS_ABSTAIN_LOW` | None | 0.0 to 0.49 |
| Lowest score that fails a check | `CIACOLA_INSIGHTS_ABSTAIN_HIGH` | None | 0.51 to 1.0 |
| Accuracy the model needs in the calibration | `CIACOLA_INSIGHTS_CALIBRATION_MIN_ACCURACY` | None | 0.5 to 1.0 |

A score between the two limits means that the model is not sure.

If you change the provider and do not set the endpoint or the model, the command uses the defaults of the
new provider. `cloudflare` and `custom` have no default endpoint, so set the endpoint too. If you set only
the endpoint and there is no `insights.json`, the command finds the provider from the endpoint. If there is
an `insights.json`, its provider stays.

The command uses the first API key that applies:

1. `CIACOLA_INSIGHTS_API_KEY`.
2. `SYSTEMONE_API_KEY`, if a variable changes the provider or the endpoint.
3. The key reference in `insights.json`, if no variable changes the provider or the endpoint. The saved
   key is never sent to another provider or endpoint.
4. No key, if the endpoint is on this computer (`localhost`).
5. The first variable in this table that is set:

| Provider | Variables, in this order |
|---|---|
| `local` | `OLLAMA_API_KEY`, `SYSTEMONE_API_KEY`, `CIACOLA_INSIGHTS_API_KEY` |
| `typesafe` | `TYPESAFE_API_KEY`, `SYSTEMONE_API_KEY`, `CIACOLA_INSIGHTS_API_KEY` |
| `cloudflare` | `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_AUTH_TOKEN`, `CF_API_TOKEN`, `CIACOLA_INSIGHTS_API_KEY` |
| `custom` | `SYSTEMONE_API_KEY`, `CIACOLA_INSIGHTS_API_KEY` |

Studio does not read the variables for the other settings. It uses only steps 3 to 5 for the key, with the
provider and the endpoint from **`Configure…`**.

#### Fonts from the command line

Three commands find, pair and embed Google Fonts families. `font-search` and `font-pair` read the
offline catalog that ships with Ciacola, so they need no network. `font-embed` downloads the
files, or reuses the copy in the app cache.

```shell
# Search the catalog: words in the name, a role, Google Fonts categories, measured archetypes,
# variable families with two or more axes, and a register (familiar, balanced or distinct)
scripts/ciacola-cli font-search --query=grotesk --role=body --variable-only --min-axes=2 --register=distinct

# Complete a Display, Body and Code kit around one or two locked fonts.
# A lock is a catalog family or the path of a local .ttf or .otf file.
scripts/ciacola-cli font-pair --display=Fraunces --register=distinct --exclude=Inter,Roboto

# Embed families in a deck and set the theme typography roles for each locked role
scripts/ciacola-cli font-embed --deck=talk --display=Fraunces --body="Source Serif 4" --apply-theme
```

- Every command prints a short report. `--json` prints one JSON object instead. Its `schema`
  field (`ciacola.fontSearch`, `ciacola.fontPair` or `ciacola.fontEmbed`) and `version` field
  name its shape.
- `--role` keeps the families that pass the legibility gates of that role, as described in
  [FONT-PAIRING.md](FONT-PAIRING.md). `--archetypes` takes `sans`, `serif`, `slab`, `mono`,
  `script`, `decorative` and `symbol`. `--category` takes `sans`, `serif`, `display`,
  `handwriting` and `mono`. Both take a comma-separated list.
- In `font-search`, `--register=balanced` lists heavily used families last, and
  `--register=distinct` lists every family with any overuse last. An exact name match stays
  first. Without `--register`, the most popular families come first.
- `font-pair` takes one or two of `--display`, `--body` and `--code`, and suggests the others.
  `--register` defaults to `balanced`. `--variable-only` and `--exclude` limit the suggestions;
  they never remove a locked font. `--limit` sets the number of kits (default 5).
- `--allow-specialists` also accepts novelty, utility, regional and display-only families for the
  body and code roles. In `font-search` it changes which families `--role` keeps, and the roles that
  each family lists.
- `font-embed` copies the unmodified `.ttf` files and the license file of each family into
  `fonts/<slug>/` in the deck's assets folder, adds the faces to the deck's `fonts`, and writes the deck in
  canonical form. If that folder holds other files, it uses `<slug>-<revision>/`. With
  `--apply-theme`, Display sets `hero`, `title` and `heading`; Body sets `subheading`, `body`,
  `bodyEmphasis`, `callout`, `cardTitle`, `cardBody` and `caption`; Code sets `code`
  and `codeEmphasis`. `codeCompact` then uses the font of `code`; it gets the font itself only when a
  text in the deck has the `codeCompact` style. The theme is `--theme`, or the deck's default theme.
  `--theme` without `--apply-theme` is an error.
- An unknown family, a font file that is missing or unreadable, or a bad value prints
  `Error: ...` and exits with code 1. `font-embed` checks the families and the theme before it
  downloads anything.
- The Gradle tasks are `:deck:fontSearch`, `:deck:fontPair` and `:deck:fontEmbed`, with
  `-Pciacola.query`, `-Pciacola.role`, `-Pciacola.category`, `-Pciacola.archetypes`,
  `-Pciacola.variableOnly=true`, `-Pciacola.minAxes`, `-Pciacola.register`, `-Pciacola.limit`,
  `-Pciacola.allowSpecialists=true`, `-Pciacola.display`, `-Pciacola.body`, `-Pciacola.code`,
  `-Pciacola.exclude`, `-Pciacola.families`, `-Pciacola.applyTheme=true`, `-Pciacola.theme`,
  `-Pciacola.deck` and `-Pciacola.json=true`.

#### One file for a whole deck

`pack` puts a deck with its images, fonts and side files into one `.ciacola` document. `unpack` writes
them back as separate files. Studio opens both forms. The other commands need the separate files, so unpack a
document first.

```shell
scripts/ciacola-cli pack --deck=talk --out="$HOME/Desktop/talk.ciacola"
scripts/ciacola-cli unpack --deck="$HOME/Desktop/talk.ciacola" --out="$HOME/Desktop/talk"
```

- Without `--out`, `pack` writes next to the deck file, and `unpack` writes into a new folder next to the
  document.
- Both commands stop when a file already exists. `--overwrite` replaces files with the same name.
- `pack` stops and names the images and fonts that it cannot find. `--allow-missing` packs without them.
- The Gradle tasks are `:deck:packDeck` and `:deck:unpackDeck`, with `-Pciacola.deck`, `-Pciacola.out`,
  `-Pciacola.overwrite=true` and, for `packDeck`, `-Pciacola.allowMissing=true`.

---

## 7. Importing from Apple Keynote (`.kpf`)

`tools/kpf_to_deck_json.py` is a zero-dependency Python 3 tool that converts Apple Keynote HTML (`KPF`) exports (plus optional `.key` archives) into canonical `<deckId>.deck.json` documents and `<deckId>.assets/` directories.

Export the presentation from Keynote as HTML, then give the tool the folder that holds `header.json`:

```shell
python3 tools/kpf_to_deck_json.py --kpf <export>/assets --deck-id my-talk --out my-talk.deck.json
```

The speaker notes come from the export. To give other notes, add `--notes <file>`: a JSON file with a note for each slide number, such as `{"1": "Say hello"}`. Import stops with an error when a file of the export is missing or damaged.

`--help` shows all options. The tests of the tool run with `python3 -m unittest discover -s tools -p 'test_*.py'`.
