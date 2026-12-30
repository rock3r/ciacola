# Motion path editing on the stage

Authors shape a motion path by dragging it on the stage in Edit mode. Studio shows the path of the
selected element and saves every drag as one undo step. This note says how the editor behaves and
why. It covers issue #375.

Everything this note describes is built. The stage shows the path when the element is selected.
The author can drag points and curve controls, bend a straight move, add and remove points, change
a point's type from its context menu and nudge a point with the arrow keys. The same editor edits
Magic Move element paths. A drag shows a ghost of the path before the drag and snaps to useful
points. The status column in each table says what is built.

## How other apps do it

Studio follows the two presentation apps that authors know. The table lists what each one does,
as their documentation describes it. "Not documented" means the page does not say; it does not
mean the app lacks the feature.

| Behaviour | Keynote ("Move" action) | PowerPoint (Motion Paths, Edit Points) |
|---|---|---|
| Show the path | Select the object. If the end copy is hidden, click the red diamond below the object. | Select the path's dashed line, then choose Edit Points from its context menu. |
| Start and end | The object is the start. A transparent copy (the "ghost") is the end. Both can be dragged. | Green and red arrowheads mark the start and the end. Both can be dragged. |
| Curve the path | Drag the white dots on the line. | Drag a point or one of its handles. |
| Add a point | Not documented. | Right-click a segment and choose Add Point. |
| Remove a point | Not documented. | Right-click a point and choose Delete Point. |
| Point types | Not documented. | Smooth Point, Straight Point and Corner Point, from the point's context menu. On a smooth point, the two handles move together. On a corner point, they move on their own. |

Sources (read on 2026-12-15):

- Apple, Keynote User Guide for Mac, "Animate objects to move on a slide":
  <https://support.apple.com/guide/keynote/tanf96d92cb6/mac>
- Indezine, "Edit Points in Motion Paths of Animations in PowerPoint 2016 for Windows":
  <https://www.indezine.com/products/powerpoint/learn/animationsandtransitions/2016/motion-paths-edit-points.html>
- Microsoft Q&A answer on Shift and Alt while dragging a point's handles (community answer, not
  checked against the app): <https://learn.microsoft.com/en-us/answers/a/10969044>
- Apple, Motion User Guide, adding a point by double-clicking a path (Apple's motion graphics app,
  which uses the same gesture): <https://support.apple.com/guide/motion/motn14748beb/mac>

## Showing the path

| Rule | Status |
|---|---|
| Selecting one element on the stage shows its path. The author does not need to select a timeline row first. | Built |
| The path shown is the selected timeline row's build when that row is a move of this element. Otherwise it is the element's first `change` build with a `path`, or else its first `change` build that moves its `frame`. | Built |
| With no element selected on the stage, the selected timeline row's path shows, as before. | Built |
| Several elements selected on the stage, or several timeline rows selected, show no path. A drag can then never edit one path while several things look selected. | Built |
| Elements without a move show no path. | Built |
| A `change` build on step 0 shows no path. The slide opens with its values already set, so it never moves the element. | Built |
| The path shows only for the slide on stage, only in Edit mode, and never in Present, Review, the Overview or an export. | Built |
| A read-only deck shows the path without handles. | Built |

Studio draws the path from the element's centre at the moment the build starts. This is the
position the path data is relative to. The centre includes the element's `offset`, because the
element plays there. When the element turns or scales about an `origin` that is not its centre, the
path starts at the centre as the stage draws it.

A text box has no height in the document, and an element can also have no width. Studio then uses
the size that the stage measured while the playhead rests on a step. This size changes only where
the path is drawn. It never changes the points that an edit writes. Two cases are not exact:

- When the element has another size on another step, the measured size is that of the step on stage.
- When one build changes the `offset` and also moves the `frame`, the path starts in the right
  place, but its end does not show the change of the `offset`.

## Points and handles

| Item | How it looks | How it behaves | Status |
|---|---|---|---|
| Start | A small dot. | It is the element itself. It cannot be dragged on the path. | Built |
| Path | A dashed line in the deck theme's `motionPathPreview` colour. | Curves draw as curves. Arcs draw as straight lines, as they count for the direction of travel. | Built |
| Anchor | A filled square with a white outline. | Dragging it moves the point. Its own curve controls move with it, so the curve keeps its shape around the point. | Built |
| Last anchor | Same as an anchor. | It is where the move ends. Dragging it also moves the build's end `frame`. | Built |
| Curve control | A white circle with a coloured outline, joined to its anchor by a thin line. | Dragging it reshapes the curve. On a smooth point, the control on the other side turns with it and keeps its length. Shift keeps the control on its current direction. | Built |
| Quadratic control (`Q`, `T`) | Same as a curve control, joined to both ends of its segment. | It belongs to both ends. Each smooth end turns the control on its other side. Shift keeps it on its direction from the segment's start. | Built |
| Bend handle | A white circle halfway along a straight move. | Dragging it turns the straight move into a curve through the pointer, with the same start and end. | Built |

Each handle takes presses within 12 dp of its centre, so its target is 24 dp wide. When targets
overlap, an anchor wins over a control, and a control wins over the bend handle. A control that
sits on its own anchor is hidden, so the anchor stays easy to grab.

A press that misses every handle goes to the stage as before. The author can still select, move
and resize the element. A press on a handle without a drag of at least 3 dp changes nothing.

Studio draws the whole editor with one modifier node. It reads the document only when it draws
or handles a pointer event. A drag redraws the editor but does not recompose the stage, and
playback does not run its draw code.

## Bending a straight move

A `change` build that moves the element's `frame` but has no `path` shows a straight dashed line.
Dragging its bend handle writes a `path` with one cubic curve. The curve passes through the pointer
halfway along. Its two controls sit at one third and two thirds of the straight line, both moved by
the same amount, so the bend is even. The `frame` end does not change. One undo restores the
straight move.

## Adding and removing points

| Action | Gesture | Result | Status |
|---|---|---|---|
| Add a point | Double-click the path. | Studio splits the segment at the nearest point on it (de Casteljau). The path keeps its exact shape, and the new point is smooth and selected. | Built |
| Select a point | Click an anchor or a curve control. | The point draws larger, with its colours swapped. Clicking empty stage or pressing Esc clears it. | Built |
| Remove a point | Select it, then press Delete or Backspace. Also "Delete Point" in its context menu. | Studio joins the two segments around it. | Built |

A selected point belongs to one version of the path. Undo, redo, an inspector edit or a file
reload can change which point an index names, so any change that the editor did not make itself
clears the point selection. Delete and the arrow keys then do nothing until the author clicks a
point again. A menu item aimed at an older version of the path changes nothing.

A double-click on a straight move adds its first point and writes its first `path`. A single press
on the path line does nothing, so a double-click never starts a stage drag. Inside the element's
own frame, at the start and at the end, every press goes to the stage. So the element stays easy to
select and move, and a double-click there opens its text and adds no point. A press outside the
frame and one inside do not count as a double-click. The last anchor still takes the presses on it.

The join undoes a split. Studio finds where along the joined curve the point sat, from the line
through its two controls, and stretches the outer controls by that much. It keeps that fraction
even when the point sits very close to an end. So removing a point that
was just added gives back the original segment exactly (tested within 1e-6). For a corner point,
the share of the chord length before the point stands in. The same is true for a smooth point whose
controls were pulled so far that they no longer show where the point sits. Two straight segments join into one
straight segment, and a joined curve that is really a quadratic stays a `Q`.

Studio never removes the last anchor, because it is the end of the move. Delete then does
nothing, and "Delete Point" is disabled. The alternative, turning the path into a straight move to
the previous anchor, would also move the build's end `frame`. That is a larger change than the
author asked for. Arcs stay read-only apart from their end point: a point next to an arc cannot be
added or removed.

While a path point is selected, Delete and Backspace remove the point, not the element. This
follows the rule that keys go to the most specific selection. A selected curve control cannot be
removed, so Delete does nothing then, and the element stays. The Edit menu shows "Delete Point" in
place of "Delete" while a path point is selected. The keys come from the `StudioKeymap` action
`stage.deletePathPoint`.

## Smooth and corner points

Studio does not store a point type. It reads it from the geometry:

- A point is **smooth** when it has a curve control on both sides, and the two controls lie on one
  line through the point. A control can be cubic or quadratic, so a `T` join is smooth.
- Every other point is a **corner**.

This keeps the path plain SVG path data, so existing decks and `MotionPath` parsing keep working.

| Action | Result | Status |
|---|---|---|
| "Smooth Point" in the point's context menu | Both controls move onto the line through the point, parallel to the line between its neighbours, one third of the way to each. Straight segments next to it become curves that pass through the same points. | Built |
| "Corner Point" in the point's context menu | Both controls go back onto the point, so the path turns there at once. Each control can then be pulled out on its own. | Built |
| Shift while dragging a control | The control slides along its current direction only. | Built |

A right-click on an anchor opens the menu: Smooth Point, Corner Point, a separator and Delete
Point. It is the stock Studio context menu (`CiacolaContextMenuPopup`). Items that would change
nothing are disabled: Smooth Point on a smooth point, Corner Point on a point with no control
pulled out, and every item on the last anchor. The Delete Point hint comes from the keymap.

The menu uses PowerPoint's names. Studio has no Straight Point type, because a corner point with
its controls pulled in already gives straight sides.

## Undo

- One drag is one undo step. The drag opens a gesture when the pointer has moved 3 dp, updates it
  on each move, and commits it on release (`beginGesture`, `commitActiveGesture`).
- Each move computes the path from the path as the drag began, not from the previous move. So the
  result depends only on where the pointer is: the Shift direction, the smooth mirror and the
  controls an anchor carries never drift, even when a control passes over its anchor.
- Adding a point, removing a point and changing a point type are one undo step each.
- A burst of arrow-key nudges is one undo step (see below).
- ⌘Z (Ctrl+Z on Linux and Windows) is the only undo. The editor has no undo button of its own.
- Esc during a drag cancels it, as for every other stage drag. The rest of that drag changes
  nothing.

## Keyboard nudging

With a path point selected and the stage focused, the arrow keys move the point by one stage unit,
and Shift with an arrow moves it by ten. These are the same keys and steps as element nudging, read
from the `StudioKeymap` registry, so hints never hardcode them. An anchor carries its controls, and
a control keeps a smooth point smooth, as in a drag. Without a selected point, the arrows nudge the
element as before.

Key presses less than one second apart on the same point are one burst, and one burst is one undo
step. The document store merges an edit into the undo step before it when both carry the same
merge key and nothing else changed the deck in between. A pause, another point or any other edit
starts a new step.

## Start and end positions

- The path is relative to the element's position when the build starts. The start point is always
  `0 0`, so the element never jumps at the start.
- The last anchor is the end of the move. Dragging it updates the build's `frame` `x` and `y`, so
  the path and the end frame always agree, and lint `MOTION_PATH_ENDPOINT_MISMATCH` stays quiet.
- When the build aligns to the path, every edit also re-aims the end rotation (as the inspector
  already does), so lint `PATH_ALIGN_END_ROTATION` stays quiet. Turning "Align to path" off removes
  that end rotation. An end rotation that the author changed stays.
- Moving the element itself moves the path too. On the step of the build, it moves the end. On an
  earlier step, it moves the start, and the end stays where it is on the stage. In both cases the
  last anchor moves with its own control, as when you drag it. This also holds for a value typed in
  the inspector, and for a later path that starts where an edited path ends.

## Magic Move paths

A Magic Move element's own path (`transition.elements[id].path`, see `docs/DECK-SCHEMA.md`) is
edited the same way as a build's path. It shows when the selected timeline row is that element's
Magic Move bar, and the slide on stage is the start or the end of the transition. The stage must
select nothing else.

Playback bends the straight move onto the path, so the element always lands on the next slide's
position, even when that position moved after the path was written. The editor shows the path as
it plays (`normalizeMagicMovePath`, which uses the same `MagicMoveTrajectory` as the stage
preview): each point moves by the correction playback applies at that point. The first edit writes
this corrected path back, so the stored path and playback then agree exactly.

The path starts at the element's centre on the first slide. Its end is locked: the element always
lands where the next slide places it. So the last anchor shows as a plain dot, cannot be dragged,
nudged or removed, and every other gesture works as for a build. Without a `path`, the straight
move shows a bend handle, and a double-click adds the first point. Each edit is one undo step.

Only one of the two elements is on stage. When neither slide gives the height (two text boxes),
Studio uses the measured height of the one on stage for both ends. When the two texts have different
heights, the end that is not on stage is off by half the difference. An element with a turn or a
scale, or with a height on one slide only, is drawn from the values in the document.

A `row`, a `column` or an `align` places an element without an `x` and a `y` in the document. Studio
then does not know both ends of the move, so it shows no path on the stage. The exception is an
element in the top left corner of the slide, which is the default place.

## Feedback while dragging

| Feedback | Behaviour | Status |
|---|---|---|
| Ghost | While a point or control moves, the path as it was before the drag draws faintly underneath. | Built |
| Snapping | A dragged point snaps, on each axis, to the element's start, the end of the move, the slide centre and the path's other anchors, when it is within 6 dp of one. A thin guide line shows each axis that snapped. | Built |
| No snapping | Holding ⌘ (Ctrl on Linux and Windows) turns snapping off, as for element drags. Shift on a control also turns it off, so the control stays on its tangent. | Built |

The element's own ghost at the playhead position on the path is not built. The snap targets above
cover the positions authors aim for most.

## Open questions

| Question | Default chosen |
|---|---|
| Should a selected timeline row for another build of the same element switch the path shown? | Yes, when that row is a move. A row for a build that does not move shows the element's first move. |
| Should the end of a straight move be draggable before it has a path? | No. The end is drawn as a dot. Authors move the end by moving the ghost frame or with the bend handle first. |
| Should "Corner Point" keep the controls where they are instead of pulling them in? | Pull them in, as vector editors do, because a stored point type would add a document field. |
| What does removing the last anchor do? | Nothing. The end of the move is never removed, so the end `frame` never changes by surprise. |
| Can a point be added on an arc? | No. Arcs stay read-only apart from their end point. Splitting an arc exactly needs a new arc command for each half. |
| Should a nudge burst have a time limit? | One second between presses, so a long series of separate adjustments still undoes in steps. |
| Should a Magic Move element's end be draggable? | No. It is locked to where the next slide places the element. The author moves it on the next slide. |
