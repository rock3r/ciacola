# Magic Move: pairing, choreography and repair

## How pairing works

This section was checked against `CrossSlideGeometry.matchCrossSlidePairs` and
`docs/DECK-SCHEMA.md` ("Magic Move pairing").

- Pairing happens only across a Magic Move boundary: slide N's transition is `magicMove`, and the
  next slide is the next one that is not `skipped`. A slide without its own `transition` uses the
  theme's `motion.transition`, so a theme default of `magicMove` makes every such slide a boundary.
- A slide can have two boundaries: one with the slide before it and one with the slide after it.
  Check both before you edit a node.
- The pairing key of a node is its `match` value if it has one, otherwise its `id`. A node with a
  `match` key pairs only with a node that has the same key. It never pairs with an unkeyed node,
  even when the ids are equal. Keys compare exactly, including case and spaces.
- Two nodes pair only if they have the same kind (both `text`, both `shape`, and so on). Specimens
  must also have the same `specimen.ref`.
- Slide N is read at its last beat. The next slide is read at beat 0, before its beat-0 enter
  builds: a node that enters on beat 0 is not there yet, so it never pairs.
- When a container pairs, it owns its whole subtree. Children inside a travelling container pair by
  `id` only, so a `match` key on such a child has no effect.
- Code and connector nodes never travel; they cross-fade. A specimen without a fixed size, a node
  with a sheared transform, or a node that crosses a loupe boundary also cross-fades (lint
  `CROSS_SLIDE_SPECIMEN_MISSING_SIZE`, `CROSS_SLIDE_SHEARED_TRANSFORM`).
- If two nodes on one slide share a key, the first in document order pairs and the others fade
  (lint `MATCH_KEY_AMBIGUOUS`).

## Choreography

Each travelling element can have its own timing and path. Both maps live on the outgoing slide's
transition and are keyed by the element's id on the destination slide.

```json
"transition": {
  "type": "magicMove",
  "durationMs": 600,
  "stagger": { "manual": { "s02:subtitle": 150 } },
  "elements": {
    "s02:logo": { "durationMs": 900, "curve": "easeOut", "path": "M 0 0 C 0 -120 300 -120 300 0" }
  }
}
```

- Delay: `stagger.manual["<id>"]` in milliseconds after the transition's `delayMs` plus the move
  phase delay. Do not invent another delay field.
- `elements["<id>"].durationMs` and `.curve` replace the shared move phase for that element only.
  The transition lasts until the slowest element lands.
- `elements["<id>"].path` is SVG path data in stage units, relative to where the element starts,
  normally from `M 0 0` to the distance it travels. The element always starts and lands where the
  slides place it, even if the path's end is off.

## Repairing accidental pairs

Use this when a deck repeats ids across slides (`title`, `body`, `card1`), so Magic Move pairs
elements that were never meant to travel.

### Step 1: List the pairs

```bash
./gradlew -q :deck:magicMovePairs -Pciacola.deck=<deckId-or-path>
```

It prints each boundary and one line per pair with the key, the kind, the source (`match` or
`id`) and the ids. It prints ids only, never slide text. Pairs with `source=id` are the suspects.

### Step 2: Decide what each suspect should do

Decide whether the author meant the element to travel. If you cannot tell, ask the author; do not
guess.

- The same text, or the same role on both slides (the heading that stays in place): it probably
  should travel.
- Different text, or a different role (a bullet list on one slide and a caption on the next): it
  should not travel.

### Step 3: Repair

**When the pair should travel**, give both nodes the same `match` key and keep their ids. Use a
key that names the element (`hero-title`), once per slide. If the element travels across several
slides, put the same key on every slide in that chain.

**When the pair should not travel**, give the node a unique id, for example by prefixing the slide
id (`title` becomes `s07:title`). Update every reference to the old id in the same edit:

- `transition.stagger.manual`, `transition.text` and `transition.elements` keys: on the previous
  slide's transition when the node is on the incoming side, on this slide's transition when it is
  on the outgoing side (exit stagger keys use the outgoing id);
- `after` on builds (`"<nodeId>"` or `"<nodeId>#<buildId>"`);
- connector `from` / `to`;
- the `via` of a `zoom` transition;
- particles and physics fields that name a node (`"node": ...`, goal `target`, physics text bodies);
- reprise `overrides` keyed by node id.

`sim` build `target` names an emitter, field or body, not a node, so it does not change.

After a rename, check the slide's other boundary: the rename must not break a pair that should
exist there. Prefer renaming to a lonely `match` key: a key with no partner on a neighbouring Magic
Move slide triggers `MATCH_KEY_UNPAIRED`.

### Step 4: Verify

1. `./gradlew :deck:lintDeck -Pciacola.deck=<deckId>`: fix every `MATCH_KEY_*`,
   `TRANSITION_*` and unknown-reference finding.
2. Run `:deck:magicMovePairs` again. Every top-level pair should now show `source=match`.
3. Look at the transition: `:deck:renderSlides` for stills, `:deck:exportVideo` for motion.
   Elements that should not travel must fade, or play the transition's unmatched effects.

## Rules for new decks

- Make every node id unique across the deck, for example with a slide prefix (`s07:title`).
- Give every element that must travel the same `match` key on both slides.
- Never rely on repeated ids to make an element travel.
