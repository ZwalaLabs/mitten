Closes #<!-- the approved issue, labelled `ready`; typo and broken-link fixes can skip it -->

## What and why

<!-- What changed and why, in your own words. Nothing from an AI session: no prompts, transcripts, plans or session links. -->

## Eval counts

<!-- Pasted from runs of this change, never estimated. One line per case: case ID, passes/runs, device. -->

- `case-id` N/N on <!-- emulator or phone model, Android version -->

## Checks run

- [ ] `cd android && ./gradlew testDebugUnitTest`
- [ ] `cd proxy && pnpm test && pnpm check` (proxy changes)
- [ ] On a real phone, sends held to test recipients (`scripts/test-recipients.sh`)

## AI use

<!-- None, some or most of the code; which tool. You read every line and ran it yourself either way. -->

## CLA

- [ ] I have signed the [CLA](https://github.com/ZwalaLabs/mitten/blob/main/CLA.md), or will when the CLA bot asks on this pull request.
