# Contributing to Mitten

Thanks for helping. Mitten is small on purpose, so the process is short and strict. The detailed rules, for you and your coding agent, are in [AGENTS.md](AGENTS.md); this page doesn't repeat them.

## Start from an approved issue

Every pull request needs an issue a maintainer has approved with the `ready` label. Open one with the bug or proposal form, describe one problem you saw on a phone, and wait for `ready` before you build. Pull requests without one are closed.

The exception: fixes to typos and broken links can come straight as a pull request.

Questions, ideas that aren't yet a concrete problem, and help with setup go to [GitHub Discussions](https://github.com/ZwalaLabs/mitten/discussions). Security issues go through [SECURITY.md](SECURITY.md), never a public issue.

## Sign the CLA

Before we can merge your first pull request, you sign the [Contributor License Agreement](CLA.md) once, by commenting on the pull request with the sentence the CLA bot asks for. It lets Vyags Technologies license Mitten, your work included, under other terms later; you keep your copyright.

## AI-assisted work

Using a coding agent is fine. A person owns the pull request: you read every line, ran it on a device yourself, and answer review comments yourself. Paste real eval counts from your runs, never estimates, and leave session material (prompts, transcripts, plans, session links) out of the code, commits and pull request. Say in the pull request how much of it an AI wrote.

## Set up

Follow [SETUP.md](SETUP.md). `scripts/setup.sh` checks your tools, builds the debug app and runs one eval on an emulator, with no keys.

## Test

- Unit checks: `cd android && ./gradlew testDebugUnitTest`, and for proxy changes `cd proxy && pnpm test && pnpm check`. CI runs these too.
- Device evals: run the cases your change touches on an emulator, several times, and paste the counts in the pull request (for example `day-01-dark-mode 5/5, Pixel 7 emulator, Android 15`). `evals/run --list` lists them; [evals/README.md](evals/README.md) explains the rest. Results stay on your machine.
- A change with no eval case yet gets one, or a by-hand run on a device with the count.
- On a real phone, hold Mitten to test recipients first (`scripts/test-recipients.sh on …`) so a test can't message real people, and turn it off afterwards.

## Pull request checklist

- [ ] Links the approved (`ready`) issue, and fixes only that issue.
- [ ] Says what changed and why.
- [ ] Eval counts from this change: case IDs with N/N and the device.
- [ ] Unit checks pass locally.
- [ ] Says how much of it an AI wrote.
- [ ] No keys, `.env` files, `evals/results/` or anything from a real phone (contacts, numbers, chats, screenshots).
- [ ] CLA signed.
