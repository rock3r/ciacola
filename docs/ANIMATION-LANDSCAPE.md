# Keynote and PowerPoint animation landscape

Research note: what Apple Keynote and Microsoft PowerPoint offer for slide transitions and
object/text animation, what Ciacola already covers, and which gaps are worth closing. No
implementation is implied. Visible talk copy stays provisional.

**Confidence.** Every effect name in section 1 is tied to a cited source (section 5). Apple
does not publish the full Build In/Out/Action menus and Microsoft's effect galleries are
screenshots, so some lists are partial. Section 4 lists what could not be confirmed. Only
confirmed names inform the recommendation.

## 1. Catalog

Each entry below is backed by a cited source (see section 5). Where only one source exists it is
marked *(1 src)*. Apple does not publish the full Build In/Out/Action menus and Microsoft's
effect galleries are screenshots, so those parts are limited to what could be confirmed; the gaps
are listed explicitly in section 4.

### 1.1 Slide transitions

**Keynote (Mac).** Names come from Keynote's AppleScript scripting dictionary [K-SDEF]; Apple's
user guide only says "scroll to see them all" [K-TRANS]. The dictionary order is not the UI
grouping, so no grouping is claimed.

| Group (by behaviour, not the UI) | Effects |
|---|---|
| Matching | **Magic Move** (Match By Object / By Word / By Character) |
| Fades | Dissolve, Fade Through Color |
| Slides/wipes | Push, Move In, Reveal, Wipe, Iris, Drop, Fall, Switch |
| 3D | Cube, Flip, Flop, Swing, Doorway, Perspective, Clothesline |
| Tiles/particles | Mosaic, Grid, Blinds, Color Planes, Droplet, Shimmer, Sparkle, Confetti |
| Object-aware | Object Cube, Object Flip, Object Pop, Object Push, Object Revolve, Object Zoom |

Present only in the longer dictionary listings and unconfirmed in the current UI: Page Flip,
Pivot, Reflection, Revolving Door, Scale, Swap, Swoosh, Twirl, Twist. "Anagram" is not a current
transition; Magic Move's By Word / By Character match replaces it.

Transition options (Apple): Duration, Direction (depends on effect), Start Transition (On Click or
Automatically) with Delay [K-TRANS].

**Magic Move.** Duplicate a slide and edit either copy. Objects present on both are matched and
animate; others fade in or out. Options: Duration, Fade Unmatched Objects (checkbox), Match (By
Object, By Word, By Character), Acceleration (None, Ease In, Ease Out, Ease In & Ease Out), Start
Transition and Delay [K-TRANS]. Keynote 13.2 added Magic Move for 3D objects [K-WHATSNEW].

**PowerPoint.** The Transitions tab groups effects as **Subtle**, **Exciting** and **Dynamic
Content** [P-WC][P-IDZ-OPT]. Individual names are confirmed by the PpEntryEffect enumeration
[P-PPE], the MS-PPTX element list [P-PPTX] and a transition guide [P-GP]. Group placement is only
sourced where stated.

| Group | Effects |
|---|---|
| Dynamic Content (2 srcs) | Pan, Ferris Wheel, Conveyor, Rotate, Window, Orbit, Fly Through [P-IDZ-DYN][P-MVP] |
| Subtle (1 src) | Morph, Fade, Wipe, Shape [P-PLUS] |
| Exciting (1 src) | Dissolve, Peel Off, Origami [P-PLUS] |
| Exist, group not sourced | None/Cut, Push, Split, Reveal, Random Bars, Uncover, Cover, Flash, Checkerboard, Blinds, Comb, Ripple, Honeycomb, Glitter, Vortex, Shred, Switch, Flip, Gallery, Cube, Doors, Box, Zoom, Random, Fall Over, Drape, Curtains, Wind, Prestige, Fracture, Crush, Airplane, Page Curl, Clock |

Notes: Clock is named only by third parties (probably the legacy Wheel transition). Curtains is
absent from PowerPoint 2010 [P-IDZ-CURT]. Effect Options confirmed: Fade (Smoothly, Through
Black), Shape (Circle, Diamond, Plus), Morph (Objects, Words, Characters); Flash, Dissolve and
Honeycomb have none.

**Morph.** Matches same-type objects on consecutive slides. Giving two objects the same name
starting with `!!` (Selection Pane) forces a one-to-one pairing; it will not pair a `!!` object
with a non-`!!` one [P-MORPH]. Options: Objects, Words, Characters. Needs Microsoft 365 or
PowerPoint 2019+.

### 1.2 Object builds

**Keynote.** Sidebar tabs Build In, Build Out, Action; "Add an Effect"; Build Order window [K-BUILD].

- *Action effects named by Apple:* Opacity, Rotate (direction, angle, rotations), Scale, Move, plus
  Bounce and Flip as emphasis builds that cannot be combined with other builds but can follow them
  [K-ACTION].
- *Move action:* drag the object to the start and a translucent ghost to the end, white dots add
  curves, "Align to path" rotates the object along the curve; combinable with Scale and others
  [K-ACTION]. Move-along-path arrived in Keynote 10.1 [K-WIKI].
- *Build In / Out names* have only third-party sources, so treat the list as indicative, not as
  the menu. Two or more sources: Dissolve, Drop, Iris, Twirl, Sparkle, Typewriter. One source
  (Dazzle importer notes [K-DAZZLE], MacMost [K-MACMOST], Wikipedia [K-WIKI]): Fade and Move, Move In
  / Fly, Skid, Slide, Push, Bounce, Blinds, Grid, Shimmer, Confetti, Orbital, Spin, Blur, Anvil,
  Drift, Float, Fall Apart, Trace, Line Draw, Keyboard, Vanish, Crumble, Blast, Shatter, Flame,
  Compress, Squeeze.
- *Smart Builds* arrived in Keynote 4.0; chart delivery (iWork '09 manual): All at Once, Background
  First, By Series, By Set, By Element in Series, By Element in Set [K-CHART]. Current Keynote
  adds Magic Graph (chart build starting On Click or After Transition) [K-MAGICGRAPH].
- *Keynote effects Ciacola's importer already recognises from real files:* Appear, Dissolve, Move
  In, Fade and Move, Zoom, Pop, Wipe, Iris, Blur, Keyboard, Shimmer, Sparkle, Trace, Line Draw,
  From Darkness, Jiggle, Opacity, Rotation, Scale, Motion Path (`BuildEffectsRegistry.kt`). This
  is the best available ground truth for real Keynote files, and it confirms Jiggle and Pop exist
  even though no Apple page names them.

**PowerPoint.** Four animation types: Entrance (green), Emphasis (yellow), Exit (red), Motion
Paths [P-ANIMBASICS]. The *More Effects* dialogs are grouped Basic, Subtle, Moderate, Exciting
[P-IDZ-ENT]. The complete desktop effect set is the `MsoAnimEffect` enumeration [P-MAE], which does
not say which effect is entrance, emphasis or exit:

- Entrance/exit style: Appear, Fly, Blinds, Box, Checkerboard, Circle, Crawl, Diamond, Dissolve,
  Fade, Flash Once, Peek, Plus, Random Bars, Spiral, Split, Stretch, Strips, Swivel, Wedge, Wheel,
  Wipe, Zoom, Boomerang, Bounce, Color Reveal, Credits, Ease In, Float, Grow and Turn, Light Speed,
  Pinwheel, Rise Up, Swish, Thin Line, Unfold, Whip, Ascend, Center Revolve, Faded Swivel, Descend,
  Sling, Spinner, Stretchy, Zip, Arc Up, Faded Zoom, Glide, Expand, Flip, Fold.
- Emphasis style: Shimmer, Change Fill/Font/Font Color/Font Size/Font Style/Line Color, Grow/Shrink,
  Spin, Transparency, Bold Flash, Blast, Bold Reveal, Brush On Color, Brush On Underline, Color
  Blend, Color Wave, Complementary Color (2), Contrasting Color, Darken, Desaturate, Flash Bulb,
  Flicker, Grow With Color, Lighten, Style Emphasis, Teeter, Vertical Grow, Wave. Also Media Play,
  Pause, Stop.
- Text-only Exciting effects: Drop, Flip, Whip [P-IDZ-ENT].
- PowerPoint for the web offers a reduced set [P-WEB]. "Pulse", "Blink" and "Sink Down" appear
  in a single guide only [P-GP] and are not in the enumeration.
- *Motion paths:* gallery categories are Lines, Arcs, Turns, Shapes, Loops, Custom Path
  [P-ANIMBASICS]. The enumeration names 65 preset paths (for example Circle, Heart, Figure 8s, S
  Curves, Sine Wave, Spiral, Spring, Zigzag, Funnel, Swoosh) [P-MAE]. Custom Path draws straight or
  freehand; Edit Points and lock/unlock available [P-MPATH].
- *3D models:* Arrive, Leave, Turntable, Swing, Jump & Turn, with Direction, Intensity and Rotation
  Axis options [P-3D].

### 1.3 Text delivery, timing and triggers

| Feature | Keynote | PowerPoint |
|---|---|---|
| Text delivery | Delivery menu with By Bullet Group named by Apple [K-BUILD]; iWork '09: All at Once, By Bullet, By Bullet Group, By Highlighted Bullet [K-IWORK09]; By Word and By Character from third parties only | Text Effect Options: All at Once, By Paragraph [P-LINE]; Animate text By letter with a delay in seconds [P-LINE]; SmartArt: As One Object, All at Once, One by One, Level at Once, Level One by One, plus Reverse order [P-SMARTART] |
| Start / triggers | After Transition, On Click, With Build N, After Build N (Delay on After Transition and After Build) [K-TIMING]. No per-object click-to-build trigger is documented; links target slides [K-LINKS] | On Click, With Previous, After Previous [P-START]. Triggers: On Click Of an object, On Bookmark [P-TRIG] |
| Timing controls | Duration, Delay, Direction, Acceleration in the sidebar [K-ACTION]; solid line = sequential, dotted = together in Build Order [K-TIMING] | Duration, Delay, Repeat list, Rewind when done playing [P-START][P-REPEAT]; auto-reverse on the Effect tab [P-MPATH2] |
| Authoring surface | Build Order window | Animation Pane, Animation Painter [P-PAINTER] |
| Navigation | Slide links, Links Only mode [K-LINKS] | Zoom: Summary, Section, Slide [P-ZOOM] |

## 2. What Ciacola has today

From `docs/DECK-SCHEMA.md` and the effect registry:

- **Slide transitions (9):** none, dissolve, magicMove, push, slide, reveal, wipe, iris,
  fadeThroughColor. Direction, color, center, phases, stagger and text morph options. Cross-slide
  Magic Move including animated images.
- **Layer builds:** appear, dissolve, fadeMove (8-way), moveIn (with bounce), wipe, iris, zoom, pop,
  blur, fromDarkness. **Text:** keyboard. **Path:** lineDraw. **Content shaders:** trace, sparkle,
  shimmer. **Emphasis:** jiggle.
- **Typographic motion presets:** rise, focusPull, wave, trackingBreathe, axisWave, axisRise, built
  on per-piece channels (opacity, offset, scale, rotation, blur, tracking, `axis.<tag>`) with
  tween, keyframe and wave sources, stagger distributions and falloff curves. A second batch
  (scramble, fontCycle, drum, flip, liquid) is in progress.
- **Delivery:** `by` whole, child, paragraph, word, character; stagger with order, distribution,
  curve, totalMs. Text morph by word, character, line, paragraph.
- **Change builds:** JSON merge patch with optional motion `path`, variable axis interpolation.
- **Curves:** presets, 15 Keynote curves, beziers, springs. Reduced-motion fallbacks.
- **Playback builds** for animated WebP/GIF.
- **Import:** `tools/kpf_to_deck_json.py` maps Keynote builds and transitions to Ciacola effects
  (dissolve, move in, fade and move, wipe, zoom, pop, blur, keyboard, shimmer, sparkle, trace,
  line draw, jiggle, motion path, opacity/scale/rotation actions).

## 3. Recommendation

Principle: Ciacola is a typography-first, code-and-diagram talk tool, not a general presentation
suite. Prefer effects that are expressible as channels or compositions of existing primitives,
deterministic for video export, and respect reduced motion. Skip things that read as dated
PowerPoint 2003 chrome.

### Must (longer-term core)

| Feature | Source | Why / how |
|---|---|---|
| Text delivery units and delay (word, character, paragraph, reverse) | Both | Already present. Add an explicit `reverse` and keep stagger parity. |
| Core entrance/exit set: fade, move/fly, wipe, zoom/scale, pop, blur | Both | Present. Make sure every one supports every `by` unit. |
| Emphasis as channel presets: pulse, spin, shake, grow/shrink, color change, blink | Both | Mostly channel recipes. Add `pulse`, `spin`, `shake`, `colorPulse` presets for authors who expect them. Apple confirms only Opacity, Rotate, Scale, Move, Bounce and Flip as Actions; PowerPoint's enumeration confirms Pulse-like effects (Grow/Shrink, Spin, Teeter, Wave, Flicker). |
| Motion path (editable, with rotate-along-path and auto-orient) | Both | Path builds exist. Add path-follow orientation and an inspector handle. |
| Magic Move / Morph with text by object, word, character | Both | Present. Remaining work: object matching hints (explicit pairing id, like PowerPoint's `!!`) and fade-unmatched control. |
| Trigger model: with/after previous, on click | Both | Beats cover on-click. Add with/after-previous inside a beat only if authors ask, since stagger and `after` partly cover it. |
| Easing parity (Keynote ease set, springs, bounce) | Both | Present. |
| Repeat and auto-reverse for emphasis and loops | PowerPoint | Needed for looping typography (breathe, wave). Make `repeat`, `autoReverse`, `loop` first-class on emphasis builds. |

### Should (clear value, medium effort)

| Feature | Source | Why / how |
|---|---|---|
| Push, cover/uncover, split, blinds-style wipes with shape variants | Both | Cheap compositor variants. Add split and cover/uncover only. |
| Scale/zoom slide transition | Keynote | Pairs well with Magic Move for diagram zoom-ins. |
| Object-aware transitions (Object Push, Object Zoom; the Keynote dictionary also lists Object Cube, Flip, Pop, Revolve) | Keynote | Reuses Magic Move machinery: unmatched objects exit/enter with a build effect instead of a plain fade. Worth building as a `magicMove` option, not separate transitions. |
| Chart/table builds (by series, category, row) | Both | Valuable once data nodes exist. Defer until charts are first-class. |
| Animation Painter style copy | PowerPoint | Studio UX: copy builds from one node to another. |
| Typewriter variants (random typing, letter pop/hop/spin) | Keynote | Mostly covered by the second preset batch (scramble, drum, flip). |
| Zoom to slide/section (non-linear navigation) | PowerPoint | Navigation feature, high demo value. Own design needed. |
| 3D flip/cube transitions | Both | Compose supports camera distance and rotation on layers. Pick Flip and Cube only. |

### Skip (or only via import fallback)

| Feature | Reason |
|---|---|
| Particle/novelty transitions: Confetti, Fireworks, Droplet, Shred, Honeycomb, Glitter, Vortex, Origami, Page Curl, Ripple, Peel Off | Visually dated, high render cost, hard to keep deterministic in video export. Import maps them to dissolve. |
| Dozens of PowerPoint entrance duplicates (Peek In, Plus, Diamond, Wheel, Random Bars, Checkerboard, Credits, Whip, Boomerang) | Same motion as existing channels with different masks. Offer mask shapes on `wipe` instead. |
| Click-object triggers (start an animation by clicking an object) | Ciacola supports only scripted and forward/back animation. Click triggers break that navigation model. |
| Sound effects on transitions | Out of scope for a talk deck. |
| Timed auto-advance for every slide | Conflicts with live presenting. Keep as an optional per-slide setting only if requested. |
| SmartArt branch/level builds | No SmartArt equivalent. |
| 3D model animation (turntable, jump and turn) | Needs 3D model nodes first. |
| Color emphasis family (desaturate, darken, lighten, brush color) | Channels can express them if needed. Not worth named presets beyond `colorPulse`. |

### Tier summary by gap

1. **Quick wins from existing channels:** `pulse`, `spin`, `shake`, `colorPulse`, `reverse`,
   `repeat`/`autoReverse` on emphasis, wipe mask shapes.
2. **Magic Move upgrades:** pairing ids, fade-unmatched toggle, per-object build for unmatched
   objects (Object Push/Zoom equivalent).
3. **Compositor additions:** split, cover/uncover, scale, flip, cube.
4. **Authoring:** path orientation, copy-builds.
5. **Later, needs new node types:** chart builds, zoom navigation.

### Decisions

- Scope is scripted and forward/back animation only, so click-object triggers are out.
- Skipped effects keep mapping to the closest supported one in the Keynote importer (current
  behaviour); a lint warning for the fallback is still worth considering.

## 4. Gaps that could not be confirmed

- Keynote: the full current Build In, Build Out and Action menus (Apple publishes none); which
  effects are text-only; UI grouping of transitions; whether Pulse, Shake, Spin, Blink exist as
  Actions; repeat/loop options; By Word / By Character delivery in the current UI.
- PowerPoint: Subtle vs Exciting placement for most transitions; contents of the Basic / Subtle /
  Moderate / Exciting dialog groups; which effects are entrance vs emphasis vs exit; effects removed
  in newer versions; chart sequence options; Repeat list values; text "By word" and percentage
  delay wording.
- Verifying these needs the apps themselves or screenshots. They matter little for the
  recommendation, which rests on effect families, not exact names.

## 5. Sources

Keynote
- [K-TRANS] https://support.apple.com/en-ph/guide/keynote/tanff5ae749e/mac (Add transition effects, Magic Move)
- [K-SDEF] https://iworkautomation.com/keynote/slide-transition.html, https://raw.githubusercontent.com/DominikPalo/scripting-bridge-definitions/master/com.apple.iWork.Keynote/Keynote.sdef, https://dtptransit.design/misc/presentation/keynote-transition-by-applescript.html (transition effect enumeration)
- [K-WHATSNEW] https://support.apple.com/guide/keynote/whats-new-in-keynote-141-tan700f60676/14.1/mac/1.0
- [K-BUILD] https://support.apple.com/en-au/guide/keynote/tan72234bb6/mac
- [K-ACTION] https://support.apple.com/guide/keynote/tanf96d92cb6/mac
- [K-TIMING] https://support.apple.com/en-ae/guide/keynote/tan3ad5f8d82/15.2/mac/1.0
- [K-LINKS] https://support.apple.com/guide/keynote/tanf84672be7/mac
- [K-MAGICGRAPH] https://support.apple.com/en-au/guide/keynote/tan1a8924264/mac
- [K-WIKI] https://en.wikipedia.org/wiki/Keynote_(presentation_software)
- [K-DAZZLE] https://github.com/AtelierSuite/Dazzle/pull/39
- [K-MACMOST] https://macmost.com/10-creative-ways-to-use-text-transitions-in-keynote.html, https://macmost.com/?p=34523
- [K-IWORK09] https://flylib.com/books/en/4.94.1.96/1/
- [K-CHART] https://www.manualsdir.com/manuals/548167/apple-keynote-09.html?page=127

PowerPoint
- [P-PPE] https://learn.microsoft.com/en-us/office/vba/api/powerpoint.ppentryeffect
- [P-MAE] https://learn.microsoft.com/en-us/office/vba/api/powerpoint.msoanimeffect
- [P-PPTX] https://learn.microsoft.com/en-us/openspecs/office_standards/ms-pptx/22ebe6b5-2ade-43d9-977a-98fa194725c2
- [P-GP] https://www.groovypost.com/office-powerpoint-transitions-animations/
- [P-PLUS] https://plusai.com/blog/the-best-powerpoint-transitions-with-example-gifs/index.md
- [P-WC] https://www.windowscentral.com/sliding-transitions-powerpoint
- [P-IDZ-OPT] https://www.indezine.com/products/powerpoint/learn/animationsandtransitions/slide-transition-effect-options-ppt2010.html
- [P-IDZ-DYN] https://www.indezine.com/products/powerpoint/learn/animationsandtransitions/2013/dynamic-content-transitions.html
- [P-IDZ-CURT] https://www.indezine.com/products/powerpoint/learn/animationsandtransitions/transitions/curtains.html
- [P-IDZ-ENT] https://www.indezine.com/products/powerpoint/learn/animationsandtransitions/2016/entrance-animation.html (and exit, emphasis pages)
- [P-MVP] https://learn.microsoft.com/en-us/archive/blogs/mvpawardprogram/mvps-for-office-2010-the-beauty-of-transitions-in-powerpoint-2010
- [P-MORPH] https://support.microsoft.com/en-us/office/bc7f48ff-f152-4ee8-9081-d3121788024f
- [P-ANIMBASICS] https://support.microsoft.com/en-au/office/animation-basics-for-your-presentation-4fbc7d35-3548-431a-a871-709945f9352c
- [P-WEB] https://support.microsoft.com/en-us/powerpoint/animation-effects-available-in-powerpoint-for-the-web
- [P-MPATH] https://support.microsoft.com/en-us/powerpoint/add-a-motion-path-animation-effect
- [P-MPATH2] https://wus.prod.support.services.microsoft.com/en-au/office/eb60786f-9a00-41f3-8be6-1373a5ffcb1d
- [P-3D] https://support.microsoft.com/en-US/PowerPoint/3d-animation-effects-in-powerpoint
- [P-LINE] https://support.microsoft.com/en-US/PowerPoint/animate-or-make-words-appear-one-line-at-a-time-in-powerpoint
- [P-SMARTART] https://support.microsoft.com/en-us/PowerPoint/animate-your-smartart-graphic
- [P-START] https://support.microsoft.com/en-au/office/set-the-start-time-and-speed-of-an-animation-effect-bf8c1cb4-c827-48b6-b756-8c1a3e681a60
- [P-REPEAT] https://support.microsoft.com/en-au/office/repeat-an-animation-80176071-8e25-4baa-a273-fc3245263b8a
- [P-TRIG] https://support.microsoft.com/en-au/office/trigger-an-animation-effect-651726d6-9454-4bfd-b8e5-11d84767a6da
- [P-PAINTER] https://support.microsoft.com/en-us/office/duplicate-animations-with-the-animation-painter-f2246f1c-87b4-4cb3-81fa-336e538ba8c8
- [P-ZOOM] https://support.microsoft.com/en-us/powerpoint/use-zoom-for-powerpoint-to-bring-your-presentation-to-life
