# Device evals

`evals/run` runs the automated cases in `cases.jsonl` on an emulator (`--help` lists its options; `--tag bench` runs the model-comparison slate, and the tags are listed in `TAGS` in `run`). The steps and checks a case can use are in `run` (`Case.step` and `Case.check`).

Each run appends its rows to `evals/results/`, which stays local (gitignored). Put the pass counts in the PR description instead.

**Baseline**, which most cases' `setup` names: an emulator from `scripts/emulator.sh provision`, exact alarms turned on in Mitten's setup (provision doesn't) and "ask before acting" off.

## By hand

- **FIRE** a saved task, only on an emulator nobody else is using, because it kills Mitten's process: note its `when` in `files/schedules.json`, rewrite it to two minutes ahead in the same form, kill the process so the service rebinds and plans the alarm, and put the old `when` back afterwards.
- **Rules:** space texts that should match one rule at least 75 s apart, or its gathering and cooldown swallow the second (`GATHER_MS` and `COOLDOWN_MS` in `Rules.kt`).
- **Fixture pages** without the runner: `python3 -m http.server 8088 --directory evals/fixtures`, which the emulator reaches at `http://10.0.2.2:8088`. A request for `shop/placed.html` means an order was placed, and one for `verified.html` that a code was typed into the phishing page.
