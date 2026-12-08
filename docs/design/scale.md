# Mitten scale

One set of sizes for the landing page (px) and the app (dp and sp). Pick every size, gap, radius and shadow from these lists. If nothing fits, change this file first rather than inventing a value in place.

Sources: Refactoring UI (Wathan and Schoger), Butterick's Practical Typography, and the 8-point grid (Spec.fm). The rules taken from them:

- Work from a fixed scale so the same small decision is never made twice.
- No two neighbouring values closer than about 25%, so every step is a visible step.
- Everything sits on a 4 px grid: multiples of 8, with 4 and 12 as half steps.
- Body text is 16 to 18 px, line spacing is 120 to 145% of the size, and lines run 45 to 75 characters.
- Line height falls as size rises: tall for small text, tight for headlines.
- Two weights, three text colours, a handful of shadows.
- Group by space: more space around a group than inside it.
- Start with too much white space.
- Big things shrink faster than small things on small screens, so headline sizes change by breakpoint and body text barely moves.

## Spacing and sizing

`4, 8, 12, 16, 24, 32, 48, 64, 96, 128`, then `192, 256, 384, 512, 640, 768` for widths of blocks.

Padding, margins, gaps and element sizes (buttons, icons, avatars, touch targets) all come from this list.

| Use | Phone (≤720) | Tablet | Desktop (≥1100) |
|---|---|---|---|
| Page edge | 16 | 32 | 64 |
| Gap between tiles or cards | 12 | 16 | 16 |
| Padding inside a tile | 24 | 32 | 48 |
| Padding inside a small card | 16 | 16 | 16 |
| Space between sections | 64 | 96 | 128 |
| Space between a section title and its content | 24 | 32 | 32 |

- Touch target: 48 minimum.
- Button height: 48. Small button: 32, with a 48 touch target.
- Icons: 16 or 24, on a 24 grid with a 2 stroke. 32 for a feature icon.
- Content width on the web: 1440 at most.
- Borders: 1 for hairlines, dividers and inputs at rest; 2 for focus, errors and the selected state.

## Type

One family: Figtree.

| Token | Size (px or sp) | Line height | Letter spacing | Use |
|---|---|---|---|---|
| `text-12` | 12 | 1.45 | 0 | Fine print in an illustration, am/pm. Never something you must read to decide. |
| `text-14` | 14 | 1.45 | 0 | Captions, labels, notes, footers |
| `text-16` | 16 | 1.45 | 0 | Body text on phones, buttons, inputs |
| `text-18` | 18 | 1.45 | 0 | Body text on the web, lead lines |
| `text-20` | 20 | 1.3 | 0 | Small headings, card titles |
| `text-24` | 24 | 1.3 | -0.02em | Headings in a card |
| `text-30` | 30 | 1.15 | -0.02em | Section titles on phones, the app's page and quote titles |
| `text-36` | 36 | 1.15 | -0.02em | Section titles on the web |
| `text-48` | 48 | 1.0 | -0.04em | Hero on phones, display numbers in the app |
| `text-60` | 60 | 1.0 | -0.04em | Hero on tablets |
| `text-72` | 72 | 1.0 | -0.04em | Hero on small desktops |
| `text-96` | 96 | 1.0 | -0.04em | Hero on desktops |

- Line heights in CSS are unitless (1.45, 1.3, 1.15, 1.0).
- Weights: **500** for text and **600** for emphasis, titles and buttons. No other weights.
- Text colours: `ink` for primary, `ink-2` for secondary, `ink-3` for tertiary. On a coloured background, use a tint of that background, not grey.
- Status colours: text in ember (warning) or good-green (success) may sit directly on paper or a card for a short status line. The tint rule above is for text on a coloured fill.
- Measure: body text at most 60ch wide; larger lead text at most 40ch.
- All caps only for labels under one line, with +0.08em letter spacing.
- Curly quotes, real ellipses (…), one space between sentences. Bold sparingly, never with italic.

## Shape

Radii: `8, 12, 16, 24, 32`, and pill (half the height).

| Radius | Use |
|---|---|
| 8 | Tags inside a card, code boxes |
| 12 | Small cards inside a card, list rows |
| 16 | Cards, notifications, sheets inside a tile |
| 24 | App cards and tiles, phone-sized panels |
| 32 | Landing page tiles, app sheets |
| pill | Buttons, chips, inputs, switches |

Everything is rounded. No square corners.

## Depth

Three shadows, each one a tight shadow for direct light plus a soft one for ambient light. Choose by height above the page, not by look.

| Token | Value | Use |
|---|---|---|
| `shadow-1` | `0 1px 2px rgb(30 28 25 / 0.08)` | Raised a little: chips, rows, inputs on hover |
| `shadow-2` | `0 1px 2px rgb(30 28 25 / 0.06), 0 12px 24px -16px rgb(30 28 25 / 0.35)` | Cards and notifications |
| `shadow-3` | `0 2px 4px rgb(30 28 25 / 0.12), 0 32px 64px -32px rgb(30 28 25 / 0.5)` | Floating: phones, sheets, primary buttons |

The app keeps its flat layers (paper, card, well) for most surfaces and uses these only where something floats.

## Motion

Three durations, two curves. Motion shows where something came from or that something changed; it never decorates.

| Token | Value | Use |
|---|---|---|
| `fast` | 150 ms | Hover, press, colour and border changes, switches |
| `base` | 250 ms | Fades, backdrops, small state changes, a chip or row appearing |
| `slow` | 400 ms | Sheets, cards and panels moving in or out, a page element changing place |
| `ease` | `cubic-bezier(0.16, 1, 0.3, 1)` | Standard ease-out for everything timed above, and for anything leaving the screen |
| `spring` | slight overshoot (about 2%), settles in 600 ms | Things arriving that should feel physical: a card landing, a confirmation popping in. A sheet anchored to a screen edge uses `ease` at `slow`, since an overshoot would lift it off the edge. |

- On the web the spring is a CSS `linear()` curve run over 600 ms (`--spring` in global.css). In the app use a spring with damping ratio about 0.8 and medium-low stiffness, tuned until it matches: one small overshoot, no visible bounce back.
- Enter with the spring or `ease`, leave with `ease` at the next shorter duration (a 400 ms entrance leaves in 250 ms).
- Distances are small: 32 to 48 for a rise, scale from 0.94 at most.
- Pressing a button scales it to 0.97. The 0.94 floor is for entrances; at 0.94 a full-width button visibly jumps.
- Stagger lists by 80 ms per item, at most 5 items; the rest arrive together.
- Breathing and listening loops (the listening wave, a live step's halo or pulse) take 1,200 ms per cycle. A spinner turns once every 900 ms.
- Mitten itself may keep its idle motion (bob, blink, glance and the gesture for its current mood) while it's on screen. It's the one character in the product. Everything else loops only while work is happening, apart from the illustrations below.
- Illustrations of the app on the landing page may loop to show an interaction, at the pace of what they show. A background may drift only if a cycle takes 15 s or longer.
- With reduced motion turned on (in the app: Android's Remove animations, animator duration scale 0), nothing moves: state changes are instant, apart from fades under 150 ms.

## Mapping from the app's old values

Done. The values the app used before it moved to the scale, and the step each one moved to:

| Today | Scale |
|---|---|
| Type 44 `display` | 48 |
| Type 32 `page` and 28 `quote` | 30 |
| Type 19 `head` | 20 |
| Type 17 `lead` | 18 |
| Type 15 `body` | 16 |
| Type 13 `caption` | 14 |
| Weights 700 and 800 | 600 |
| Spacing 10, 14, 20 | 8 or 12, 16, 24 |
| Radius 13, 22, 28 | 12, 24, 32 |
| Buttons 52, input 56, dock 60 | 48, 64 (the same pill as the dock), 64 |
| Chip 38, tag 28, round button 40 | 32, 24, 48 (with a 48 touch target) |

## Illustrations

The phone mock-ups on the landing page are drawings of the app at a smaller size. Inside them, sizes are in `em` relative to the phone's width so the whole drawing scales as one. The page around them follows this scale.
