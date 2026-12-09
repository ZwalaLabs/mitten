# Mitten

Repo-wide rules for agents. app/src/main/assets/agent/AGENTS.md is the brief the phone agent gets.

## Source of truth

The code is the source of truth. Don't describe implemented behaviour in docs. When the code can't show why it does something (a platform quirk, a bug workaround, an invariant, a measured number behind a constant), put a one-line comment at that code. Unbuilt plans and open questions go in GitHub issues, not markdown; once a decision that conflicts with a plan is made, update its issue, since there are no specs to update. The docs that stay are steps someone runs (proxy/README.md, docs/release.md, docs/emulator.md), docs/cast.md, docs/design/scale.md (the scale shared with askmitten.com's CSS), and research in docs/research/ while the decision it informs is still open.

## Names and copy

- Mitten does three kinds of things on its own: a one-time task ("once" as a label), a routine (repeats at set times) and a rule (runs when a matching notification arrives); together they are the page "on my own". In code they are schedules (`Schedules.kt`, once or repeating), rules (`Rules.kt`) and saved tasks (either). "Routine" is a word for the user only, never a class or file name; `Wording.kt` holds the words. A "reminder" is a one-time task that tells the user something ("tell me to …"); Clock's are alarms.
- Mitten's own words are lowercase, say "i" and "you", and end short sentences with a full stop ("on it.", "done."). Words from elsewhere keep their casing: app names, the user's task, the agent's result. Notifications sit among other apps, so they use sentence case ("OK" there, "ok" in Mitten's sentences).
- Buttons say exactly what happens, with the same word everywhere. Errors name the cause and the fix and never apologise.
- The user never sees: agent, automation, YOLO, trigger, schedule, permission, accessibility service, token, Termux (outside the debug engine page), run ids or error codes.
- Examples are international, in the app, on the site, in prompts, test data and demos: names, apps, food and places from many regions, never one culture throughout (Aisha, Kenji, Lucía, Arjun, Amara, Mei, Tomás, Priya…). docs/cast.md has the fictional cast.

## Skill cards

Cards in app/src/main/assets/skills use only `phone` verbs with visible text or `#viewId` selectors: no `tapxy`, coordinates, hard-coded element numbers or personal data (telling the agent to tap by number from the latest screen is fine). Sends, deletes, calls, orders and payments in a card follow the brief's rules for the active mode, and a card adds no `phone ask` beyond the brief's. A card ships only with a real `verified-on` device. App cards stay under 2,000 characters; android-basics, which is always in the brief, is exempt. Nothing lints this, so check by hand.

## Tests

Mitten changes too fast to maintain a large unit suite, and most of it (what the agent does, how screens look) is fuzzy.

- Don't add unit tests, except for exact rules where a silent break is costly. The ones there are: parsing the model's `phone` commands (PhoneCommandTest), strict tool-call JSON (ChatTest), how a run's end is judged (AgentLoopTest), what the agent may never touch (GateTest), matching a rule's sender by name (NamesTest) and schedule times (SchedulesTest). The proxy keeps its few tests in proxy/test.
- Verify behaviour on a device instead: run the task several times on the emulator or the Oppo and report the count (for example 5/5), with timings from `adb logcat -s mitten-loop`.
- End-to-end device evals live in `evals/`: `evals/run --list`, then `evals/run --case ID --repeat 3` on an emulator. See `evals/README.md`.
