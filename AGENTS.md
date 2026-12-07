# Mitten

Repo-wide rules for agents. docs/design/app.md holds the design and copy rules; app/src/main/assets/agent/AGENTS.md is the brief the phone agent gets.

Names for the things Mitten does on its own (one-time task, routine and rule to the user; schedule, rule and saved task in code) follow the glossary under Names in docs/design/app.md.

## Tests

Mitten changes too fast to maintain a large unit suite, and most of it (what the agent does, how screens look) is fuzzy.

- Don't add unit tests, except for exact rules where a silent break is costly: parsing the model's `phone` commands (PhoneCommandTest), strict tool-call JSON (ChatTest), and what the agent may never touch (GateTest). The proxy keeps its few tests in proxy/test.
- Verify behaviour on a device instead: run the task several times on the emulator or the Oppo and report the count (for example 5/5), with timings from `adb logcat -s mitten-loop`.
