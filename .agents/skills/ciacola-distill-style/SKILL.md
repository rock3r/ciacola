---
name: ciacola-distill-style
description: Distill a speaker's personal presentation style guide from their past talks in any format (Keynote, PowerPoint, Google Slides, PDF, slide images, or .deck.json). Use when capturing a speaker's craft into a reusable style guide or automated taste-critic rubric, not when authoring or editing individual decks.
license: Apache-2.0
---

# Distill Speaker Style

Distill a concise, evidence-backed, public-safe style guide from a speaker's past talks so authoring agents and
automated taste critics match *that speaker's* craft rather than generic slideware defaults.

## Corpus & Scope

- **Prefer 2+ talks across different topics or moods** to separate cross-deck invariants from per-talk flavors.
- **Flag single-talk corpora as provisional.** Still produce the guide, but mark rules **provisional (single-talk
  evidence)**, name dimensions that cannot yet split into invariant vs. flavor (polarity, hues, fonts, visual/code mix),
  and recommend a contrasting second talk.
- **Preserve deliberate quirks.** Never replace observed craft with generic presentation advice (minimalist word caps,
  trimmed code, sans-serif swaps, or stripped breadcrumbs). Codify consistent idiosyncrasies and add critic guardrails
  against false positives.
- **Verify the full corpus, never just opening slides or self-reports.** Opening slides often invert polarity or stay
  unusually brief; never extrapolate from the first 2–3 slides or verbal summaries, even under time pressure (declare
  exact sample scope if a huge corpus forces sampling). When slides contradict a speaker's self-report, report concrete
  mismatches with citations, mark disputed rules **provisional**, and ask whether to codify **observed craft** or an
  **aspirational reset**.

## Format-Agnostic Inspection & Blind Spots

Inspect whatever format the speaker provides without requiring conversion or brittle parsers. Read raw structure and
inspect rendered slides or images when available. For small corpora (<30 slides), read files directly instead of writing
helper scripts.

| Source format | Common distortions & blind spots |
| --- | --- |
| **Keynote / KPF / `.deck.json`** | Visually-identical staging slides (`autoAdvanceMs: 0` + `none` cuts) emulating staggered/spring/relational motion; sub-pixel frames/radii; raw preset cubic-beziers; separate background rect + `surface: { padding: 0 }`; opaque background masks; off-stage `opacity: 0` ghosts; 1-RGB drift; unused theme tokens. |
| **PowerPoint (`.pptx`)** | Passively inherited corporate master chrome (legal footers, logos, slide numbers); SmartArt/EMF flattening; theme overrides; timing hidden in XML. |
| **Google Slides** | Duplicated slides faking incremental builds/diffs; static screenshots replacing live demos Slides cannot embed; constrained web fonts and transitions. |
| **PDF / PNG exports** | Flattens animations, builds, transitions, and live demos into static frames — inflating slide counts and hiding motion; drops notes and sometimes font names. |
| **Markdown / HTML (Marp, Reveal.js)** | Layout spacer divs, inline CSS/HTML hacks, slide directives, and framework defaults. |

Declare **unobserved dimensions** explicitly (e.g., transitions, builds, easing, durations hidden by a PDF). Never
fabricate rules for them or infer "prefers static hard cuts" from a flattened export.

## Three-Way Classification & Ambiguity Gate

Sort every observed pattern before writing rules:

1. **Cross-deck invariant** — consistent across talks despite topic/theme shifts; becomes a normative rule.
2. **Per-talk flavor** — varied between talks (polarity, accent hue, display font, code/diagram share); document as an
   adaptable knob with examples, never a locked rule.
3. **Source-tool limitation or export artifact** — mechanical residue or workaround; list under **Excluded Source-Tool
   Artifacts & Workarounds** so authors do not imitate it and critics do not score against it.

- **Format-agnostic normative phrasing:** Express invariants and anti-patterns in portable design terms — never source
  CSS selectors, HTML tags, framework directives, or auto-generated node IDs (write "top-right section breadcrumb", not
  `.crumb` or `paginate: true`).
- **Logical figures in normative rules:** Never cite raw staging-inflated slide counts or staging `none` transition
  ratios inside Invariants; cite only logical (de-artifacted) behavior there, showing raw vs. logical counts together in
  Quantitative Anchors.
- **Ambiguity gate — ask, do not guess:** When a pattern could be *either* deliberate taste *or* a tool/template
  constraint (staging-slide chains, static UI screenshots, corporate footers/slide numbers, duplicated build slides),
  mark it provisional and ask a decision-focused question in **Open Questions for the Speaker**.

## Observable Dimensions

Ground rules in cited slides across observable dimensions; replace vague adjectives ("clean", "minimal", "balanced")
with concrete observations:

- **Canvas & color:** Home-canvas polarity/share, palette roles, triggers for canvas switches (bookends, dividers,
  language layers), flat fills vs. shadows/gradients.
- **Typography:** Family roles, observed size floor and display/body scale, alignment, emphasis style.
- **Composition, chrome & archetypes:** Open canvas vs. splits/cards/hairlines, repeating chrome (deliberate aids vs.
  master boilerplate), recurring slide blueprints.
- **Pacing & motion** *(when observable)*: Incremental-delta rhythm, logical transitions, build timing, and motion
  intent behind old-tool workarounds.
- **Code, diagrams & live visuals:** Line/column bounds, monospace size floor, spotlighting/annotation method, live
  demos vs. static fallbacks.
- **Voice, copy & notes:** Stage word density and register, humor/emoji habits or restraint, and how speaker notes
  complement stage copy without verbatim echo.

## Output Contract

Keep the guide lean, non-repetitive, and public-safe (~90–140 lines): put each metric once in Quantitative Anchors
instead of repeating numbers across sections, and when writing a file, reply with a 3–5 bullet summary. Include:

1. **Corpus & Provenance** — talks, formats, raw vs. logical slide/beat counts, provisional notice (if single-talk or
   disputed), and **Unobserved Dimensions**.
2. **Core Ethos** — 3–5 concrete principles grounded in the corpus.
3. **Craft Dimensions** — Canvas/Color, Typography, Composition/Chrome, Pacing/Motion, Code/Visuals, Voice/Notes, each
   split into **Cross-Deck Invariants** vs. **Per-Talk Flavors** in format-agnostic terms.
4. **Recurring Slide Archetypes** — compact table of blueprints with cited slides.
5. **What This Speaker Never Does (Anti-Patterns & Critic Guardrails)** — observable pass/fail violations for an
   automated critic, paired with **earned exceptions** protecting deliberate quirks.
6. **Quantitative Anchors** — one per-deck + pooled table (raw vs. logical counts; sample scope if sampled).
7. **Excluded Source-Tool Artifacts & Workarounds** — explicit "do not imitate / do not penalize" list.
8. **Open Questions for the Speaker** — crisp questions resolving ambiguous workarounds, unobserved dimensions, or
   self-report mismatches.

## Pre-Handoff Check

Verify: no unsupported vague adjectives; no source-tool artifacts, CSS selectors, or raw staging ratios in Invariants or
Anti-Patterns; honest provisional/unobserved labels; critic guardrails for deliberate quirks; no local paths or internal
tool/model names.

## Using the Guide in Ciacola

Hector's visual critique checks slides against the speaker's picked guide. Save the guide as Markdown and import it
with `./gradlew :deck:styleGuides -Pciacola.import=<file.md>` (this also picks it; Studio's Hector **Style guide**
picker shows it too). The critic only reads sections whose headings name anti-patterns, "never" rules, guardrails,
principles, ethos or exceptions (up to about 6,000 characters), so keep the Core Ethos and Anti-Patterns headings and
put the observable pass/fail rules and their earned exceptions there.
