# Mitten

Repo-wide rules for coding agents, maintainers' and contributors' alike. android/src/main/assets/agent/AGENTS.md is the brief the phone agent gets.

## Map

android/ is the app and the Gradle root: the brief is in src/main/assets/agent, the skill cards in src/main/assets/skills, and device/ holds the `phone` command for the Termux engine, which only debug builds run. Each script in scripts/ says its usage in its header.

`scripts/setup.sh` sets a machine up. `ANDROID_SERIAL=<serial> scripts/install.sh` builds and installs the debug app. The checks are `cd android && ./gradlew testDebugUnitTest` and `cd proxy && pnpm test && pnpm check`. Versions, models and limits are in the build files and the code: read them there.

Extra worktrees go in `.worktrees/`, never beside the repo: `git worktree add --no-track -b <branch> .worktrees/<name> origin/main`. Remove one once its branch is merged.

## Contributing

- No PR without an issue a maintainer has approved (labelled `ready`), bar a typo or a broken link: asked for more, don't build it, say so and offer to draft the issue. An issue is one problem seen on a device, never what a sweep of the code turns up ("find bugs", "add tests"); questions go to Discussions.
- One issue per PR and nothing else in the diff. A person owns it: they read it, ran it and signed the CLA themselves. Its eval counts are pasted from runs of this change, never estimated, and its text says what changed and why, with nothing from the session (prompts, transcripts, plans, session links).
- Never commit keys, `.env` files, evals/results/ or anything from a real phone (contacts, numbers, chats, screenshots). A way past a guard or a check goes to the address in SECURITY.md, not a public issue. The code is AGPL-3.0: bring in nothing whose licence rules that out.

## How Mitten is built

Mitten is a light, linear agent loop on the phone: one loop, a few verbs, and the model plans. Models keep getting better, so behaviour lives in the brief, the skill cards and the routes, and code stays small.

- Steer, don't fence. Fix a wrong path by making the right one obvious: a clearer brief or card line, a direct route, fewer choices on screen, and an eval case for the incident. Don't add code that blocks one wrong path the model took; there are endless wrong paths.
- Check only what can't be taken back and costs the user: payments and orders, passwords and account security (security settings, signing out, deleting an account), a send or call that would reach someone other than the person the user named, and deleting things (messages, photos, files, notifications). Everything else runs straight through, with no extra model call and no "are you sure?". Two saved-task checks are approved exceptions: that a pause or resume is for the one the user meant, and whether a saved task that mentions a call makes one. Where a check runs, a separate model call judges the step against the user's words and what the screen shows, and answers go, ask the user (through `phone ask`) or back off; when it backs off, the agent undoes what it can and replans. Don't write code that guesses intent or reads app screens to decide: no word lists of what users mean, no per-app or per-label rules.
- Code guards are for what is universal on every phone: the system's own call, SMS, contacts and payment routes, secrets and passwords, Mitten's own app and settings, and confirming that the check above ran before one of those four steps. They don't know about apps; `Gate.kt` still holds label and app lists from before this rule, so don't add to them or copy them. Delete one once evals show the model no longer needs it.
- Agent-native first. Reach apps and settings the way a program would: system APIs, intents, deep links, notification actions and shell commands. Dark mode, volume, Wi-Fi and the like are one command, never taps through Settings. Tap through screens like a person only when there is no such route, and say so when Android leaves no direct route, so a maintainer can decide. A verb that does in one step what five taps do beats a rule about the taps.

## Source of truth

The code is the source of truth. A sentence goes in a doc only if nothing below can hold it:

- What something does, its values and its limits: nowhere else. The code says it.
- Why, when the code can't show it (a platform quirk, a bug workaround, an invariant, a known gap, a measured number behind a constant): a one-line comment at that code.
- Steps someone runs: a script, with its usage in its header. A doc only names the script.
- What is deployed, released, set up or measured, by whom and when: nowhere. Ask the system, or read the commit or PR.
- Plans, open questions and research: a GitHub issue, updated when a decision changes it.

That leaves the files a public repo carries (README, CONTRIBUTING, SECURITY, CODE_OF_CONDUCT, LICENSE, CLA.md and SETUP.md, which only names scripts/setup.sh) and four docs: proxy/README.md, evals/README.md, docs/cast.md and docs/design/scale.md. Adding one, specs and design notes included, needs a maintainer's yes. When a change makes a line in a doc wrong, delete the line or move it to the list above rather than correct it. A PR that adds lines to a doc says why the code can't hold them.

## Names and copy

- Mitten does three kinds of things on its own: a one-time task ("once" as a label), a routine (repeats at set times) and a rule (runs when a matching notification arrives); together they are the page "on my own". In code they are schedules (`Schedules.kt`, once or repeating), rules (`Rules.kt`) and saved tasks (either). "Routine" is a word for the user only, never a class or file name; `Wording.kt` holds the words. A "reminder" is a one-time task that tells the user something ("tell me to …"); Clock's are alarms.
- Mitten's own words are lowercase, say "i" and "you", and end short sentences with a full stop ("on it.", "done."). Words from elsewhere keep their casing: app names, the user's task, the agent's result. Notifications sit among other apps, so they use sentence case ("OK" there, "ok" in Mitten's sentences).
- Buttons say exactly what happens, with the same word everywhere. Errors name the cause and the fix and never apologise.
- The user never sees: agent, automation, YOLO, trigger, schedule, permission, accessibility service, token, Termux (outside the debug engine page), run ids or error codes.
- Examples are international, in the app, on the site, in prompts, test data and demos: names, apps, food and places from many regions, never one culture throughout (Aisha, Kenji, Lucía, Arjun, Amara, Mei, Tomás, Priya…). docs/cast.md has the fictional cast.

## Skill cards

Cards in android/src/main/assets/skills use only `phone` verbs with visible text or `#viewId` selectors: no `tapxy`, coordinates, hard-coded element numbers or personal data (telling the agent to tap by number from the latest screen is fine). Sends, deletes, calls, orders and payments in a card follow the brief's rules for the active mode, and a card adds no `phone ask` beyond the brief's. A card ships only with a `verified-on` line naming the phone or emulator it was really run on. An app card's body stays under 2,000 characters; android-basics, which is always in the brief, is exempt. Nothing lints this, so check by hand.

## Tests

Mitten changes too fast to maintain a large unit suite, and most of it (what the agent does, how screens look) is fuzzy.

- Don't add unit tests, except for exact rules where a silent break is costly, as the ones in android/src/test and proxy/test are: parsing the model's `phone` commands, strict tool-call JSON, how a run's end is judged, what the agent may never touch, a match that silently deletes or misfires.
- Verify behaviour on a device instead: run the task several times on an emulator or a phone you own and report the count in the PR (for example 5/5), with timings from `adb logcat -s mitten-loop`. On a real phone, hold sends to test recipients first (`scripts/test-recipients.sh`).
- End-to-end device evals: `evals/run --list`, then `evals/run --case ID --repeat 3` on an emulator (`scripts/emulator.sh`).
- Evals, not code, catch regressions. Dropping cases is the maintainers' weekly review, not a PR's.
- Never run `uiautomator dump` during a run, on the emulator or a phone: it makes Mitten's accessibility service restart. Use `phone screen` or `screencap`.
