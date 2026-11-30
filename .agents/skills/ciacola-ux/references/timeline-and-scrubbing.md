# Timeline, Scrubbing, Scroll, and Animatic Sync

Timeline scrubbing and viewport navigation touch three coupled layers: `Animatic` (`storyboard-easel`),
`StudioTimelineAnimaticSync` (`deck`), and `DocumentTimelineController` + `TimelineScrollAndEdgePan` (`deck-timeline`).
Preserve every invariant below when modifying timeline, playback, or stage navigation code.

## Scrubbing & Animatic Sync Invariants

1. **Conflate scrub requests — never seek synchronously per pointer event.** `TimelineAnimaticSyncEffects` funnels 60 Hz
   pointer drags through a conflated `MutableStateFlow<TimelineScrubRequest?>` worker so rapid scrubbing never starves
   multi-frame cross-slide `Animatic` seeks. Always clear pending scrub state cleanly via `clearPendingScrubState` when
   playback or explicit navigation takes over.
2. **Keep slide boundary location truthful (`presentedLocation()` + `restedAtBoundaryBySeek`).**
   - When `Animatic` rests at fraction `0f` on a slide's `Frame.Start` boundary after a seek,
     `Animatic.presentedLocation()` must report `(activeDesc.sceneIndex, 0)` rather than resolving backward into the
     previous slide so App Bar, Inspector, and Timeline stay in agreement.
   - `Animatic.restedAtBoundaryBySeek` ensures `advanceLocked` treats a seek-rested `Frame.Start` boundary cleanly so
     pressing Next/Previous after scrubbing never skips a slide or snaps backward.
3. **Never fight the user's viewport during a scrub (`suppressAutoFrameFromScrub`).**
   - Scrubbing the ruler or header calls `controller.seekToMs(timeMs, isTimelineScrub = true)`, which sets
     `suppressAutoFrameFromScrub = true` so auto-framing does not jump the horizontal scroll offset out from under the
     pointer.
   - Any explicit non-scrub navigation (slide jump, beat step, track selection, Fit) resets `suppressAutoFrameFromScrub
     = false`.
4. **Clamp edge scrubs and respect slide-only bounds during edge auto-pan.**
   - Use `seekAtClampedPointerX` during drag so overshooting past `[0, canvasWidthPx]` pins the playhead to the visible
     edge while `computeEdgeAutoPanSpeedPxPerSec` / `canEdgeAutoPanInDirection` scroll the viewport smoothly inside
     `EDGE_AUTO_PAN_HOT_ZONE_DP`.
   - When `playCurrentSlideOnly` is active, stop edge auto-pan at the active slide's own time range instead of panning
     into neighboring slides.

## Horizontal Scroll & Alt-Scroll Zoom Ownership

- **One scroll/zoom modifier per timeline surface on `PointerEventPass.Initial`.** Attach
  `Modifier.timelineScrollAndZoom(...)` once at the surface root — never scatter duplicate scroll listeners across track
  rows and headers.
- **Modifier contract:**
  - `Alt + scroll` or `Ctrl + scroll` → pointer-anchored horizontal time zoom around `change.position.x`.
  - Trackpad/wheel `delta.x` or `Shift + scroll` → horizontal timeline pan (`scrollHorizontallyBy`).
  - Plain vertical `delta.y` over track lanes → unconsumed so the track list `LazyColumn` scrolls naturally.
- **Axis locking:** Preserve `TimelineScrollAxisState` (`AXIS_LOCK_WINDOW_MS`, `AXIS_DOMINANCE_RATIO`) so diagonal
  trackpad jitter during horizontal panning does not creep the track list vertically, and vertical track scrolling does
  not drift the timeline horizontally.

## Timeline Chrome, Vocabulary, and Track Hygiene

- **Single vocabulary ("Build Step" vs. "Animation"):**
  - Click steps on a slide are **"Build Step"** (not "beat" in tooltips/menus and not "build" interchangeably with
    element animations). Per-element bars are **"Animation"**.
  - The active-slide `+` button uses a proper Jewel `IconActionButton(AllIconsKeys.General.Add)` with full hover,
    pressed, and focus states sized and aligned consistently with the Add Transition squircle — never a raw `Text("+")`
    `Box`. Keep seam-reserve geometry stable so moving the pointer between Add Beat and Add Transition does not trigger
    layout jumping. Clicking opens a `PopupMenu` distinguishing `Add Build Step` from `Add Animation to <selected>`.
    Selecting a newly inserted empty step shows an actionable empty state ("Add an animation to this step") instead of
    an empty Stagger/Phases form.
- **Distinguish toggles, segments, and commands in the toolbar:** Separate groups with `Divider(Orientation.Vertical)`:
  - Playback toggles: `ToggleableIconActionButton`s (`Loop Playback Within Slide`, `Preview Ambient Loops`) — never
    identical chips styled like commands.
  - Track scope: Jewel `SegmentedControl` (`This Slide | All Slides`) — avoid repeating the word `"Slide"` with three
    different meanings on one row.
  - Zoom: `IconActionButton` `−` / `Slider` / `+` plus a `Fit ▾` menu (`Fit Slide`, `Fit Deck`).
  - Dock tabs: `Timeline | Issues` as a Jewel `TabStrip` that stays mounted even when the timeline body collapses.
- **Right-click menus & z-order:** Wrap beat ticks and track rows in `CiacolaContextMenuArea` (never stock
  `ContextMenuArea`). Keep transition pills and `+` controls laid out so transition pills do not overlap adjacent slide
  headers or fall behind track lanes.
- **Shared loop rows in All-slides scope:** Every loop row in `DocumentTimelineLoopTracks` must resolve a valid
  `sceneIndex` (never `null`) so shared loops group under the right slide header and All-scope scrolling stays aligned.

## Scrubbing & Timeline Verification Gates

Whenever you change timeline scrolling, zooming, scrubbing, playback, or `Animatic` seeking, run:

```bash
./gradlew :storyboard-easel:jvmTest --tests "*AnimaticScrubThenAdvanceTest"
./gradlew :deck-timeline:desktopTest --tests "*TimelineScrollZoomAndScrubTest" \
  --tests "*TimelineHeaderBandTest" --tests "*TimelineInteractionTest"
./gradlew :deck:desktopTest --tests "*TimelineAnimaticSyncPipelineTest" \
  --tests "*NjptTimelineScrubbingSpectreTest"
```
