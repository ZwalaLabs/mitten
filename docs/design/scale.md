# Mitten scale

The sizes themselves are code: `:root` in `site/src/styles/global.css` (px) for the site, and `Scale.kt` (dp and sp) with `res/values/motion.xml` for the app. Change a step in both. This file holds only the rules for choosing between steps.

## Sizes

- Pick every size, gap, radius, shadow and duration from the scale. If nothing fits, change the scale rather than inventing a value in place.
- A new spacing step sits on the 4 px grid and differs from its neighbours by at least about 25%, so every step is visible.
- More space around a group than inside it. Start with too much white space.
- Headline sizes change by breakpoint; body text barely moves.
- Nothing you can tap is smaller than 48, whatever its drawn size.
- Phone mock-ups on the landing page are drawings: inside them, sizes are in `em` of the phone's width, not on the scale.

## Type

- One family, two weights, three text colours. On a coloured fill, secondary text is a tint of the fill, not grey.
- The app has two sets of steps, and a page takes one for everything on it.
  - Main, where you ask, read an answer or decide: 48 for the one big line on Home and in the sheet while it is short, 36 for page titles and that line when it is longer, 24 for section titles, a headline that is a whole sentence and a short answer or question, 18 for everything you read, type or press, and 16 for second lines, notes, chips and tags.
  - Small, for pages that explain themselves: 24 for the page title, 16 for section titles and the lead of a card, 14 for the rest.
- Steps this close are told apart by weight and colour. In the small set, section titles are strong and soft; card leads, row titles, buttons, typed text and the page's answer are strong in the main colour; body copy is normal in the main colour; second lines, notes, values and tags are normal and soft.
- Text past about three lines starts at the edge, never centred. With Android's text enlarged, headlines stop at 48; everything else keeps growing.
- A headline takes the next step down rather than break a word, and in the sheet when the keyboard leaves little room.
- Line height falls as size rises.
- 12 is for fine print in an illustration, never for something you must read to decide.
- Body text runs at most 60ch wide, larger lead text at most 40ch.
- All caps only for labels under one line. Curly quotes, real ellipses (…). Bold sparingly, never with italic.

## Shape and depth

- Everything is rounded. A thing inside a card has a smaller radius than the card; buttons, chips, inputs and switches are pills.
- Choose a shadow by height above the page, not by look: raised a little, card, floating. The app keeps flat layers and uses shadows only where something floats.

## Motion

- Motion shows where something came from or that something changed; it never decorates.
- Enter with the spring or the ease; leave with the ease at the next shorter duration.
- A sheet anchored to a screen edge uses the ease, since the spring's overshoot would lift it off the edge.
- Distances are small. Only an entrance may scale as far down as 0.94: on a press, a full-width button would visibly jump.
- Lists stagger at most 5 items; the rest arrive together.
- Loops run only while work is happening. Two exceptions: Mitten itself, the one character in the product, and landing page illustrations of the app. A background may drift only if a cycle takes 15 s or longer.
- With reduced motion (in the app, Android's Remove animations), nothing moves; only fades under 150 ms stay.
