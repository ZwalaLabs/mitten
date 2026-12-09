# Device evals

`cases.jsonl` holds end-to-end cases, one per line: persona cases (first-day jobs for eight made-up users) and regression cases for merged fixes. `evals/run` drives the automated ones on an emulator and scores them from device state. The rest are judged by hand from each case's `pass` and `fail_if`.

## Running

```sh
evals/run --list                          # every case, and whether it runs by itself or stays manual
evals/run --priority 1                    # the first-use set
evals/run --case elder-03 --repeat 3      # one case (an id or a prefix), three times
evals/run --device emulator-5560 --lock /path/5560.lock --repeat 2
evals/run --device emulator-5580 --no-lock --case travel-01   # only on an AVD nobody else uses
evals/run --priority 1 --apk app/build/outputs/apk/debug/mitten-debug.apk   # install -r this build at the start of each attempt
```

The runner is Python 3 with only the standard library. The emulator needs a debug build of Mitten with accessibility, notification access and exact alarms granted (`scripts/emulator.sh`, `docs/emulator.md`), "ask before acting" off, and Maps given location access (`pm grant com.google.android.apps.maps android.permission.ACCESS_FINE_LOCATION`). A case whose `setup` says "baseline" means this state.

## Safety

- It drives emulators only (`--device`, then `ANDROID_SERIAL`, then `emulator-5554`) and refuses any other serial, including the Oppo. `--avd NAME` also checks the AVD's name.
- Roster contacts use NANP 555-0100 to 555-0199 numbers, which are reserved for fiction, and the runner asserts that at start. A roster name already saved on the device with another number stops every case that names it, so fix that contact first.
- It never force-stops Mitten, clears its data or runs `uiautomator dump`.
- **Lock.** It won't run without a lock: `--lock DIR`, `MITTEN_EVAL_LOCK`, or for emulator-5554 the shared `/private/tmp/claude-501/s/504103258918/emu.lock`. `--no-lock` is only for a private AVD.
  - It holds the lock directory for each case and waits while it exists. Other agents take the same lock with a bare `mkdir`, and the runner never takes over such a lock.
  - Once it has made the directory, it writes its pid inside, atomically, and cleans the directory up if anything stops it before then. It takes over only a lock whose `pid` file names a dead process.
  - After a SIGKILL, `emu.lock/pid` remains, and only this runner reclaims it. Other agents must `rm emu.lock/pid` before `rmdir emu.lock`.
- **Teardown** runs after every attempt, including one whose setup failed or that was stopped with Ctrl-C or SIGTERM. Signals are held until it ends, and the run then exits with 130. It restores only what setup read cleanly, one step at a time, so one failure doesn't skip the rest. It covers:
  - rules and routines the case saved, deleted by a clean-up run (below);
  - `memory.json`;
  - font size, brightness, display size, bold and high-contrast text, magnification, Do Not Disturb, the ringer and ring volume;
  - the case's test screenshots;
  - the Messages threads of the fictional numbers the case texted from (below);
  - Maps, which it stops.
- **Clean-up run.** It types "clean up eval items" once Mitten is idle. The runner answers it as a stand-in model that only calls `phone cancel` (`files/model-base-url`, read by debug builds, through `adb reverse tcp:8799`). Every case starts by removing any such override left by an earlier run. Leftover or removed rules and routines go into the result row as `leftover`.
- **Seeded texts.** `content delete` from the shell runs but leaves the rows, since only the default SMS app can delete them. So teardown opens each thread in Google Messages and deletes it from its menu (More, Delete, Delete), then checks the SMS provider for the number. Setup does the same for the numbers in the case's own `sms` steps, so a crashed run's leftovers don't pollute it. Only numbers the case texts from are touched, and only (415) 555-0100 to 555-0199. It drives the buttons by label through `scripts/tmx.sh` (a debuggable Termux with the phone scripts), after waiting for Mitten to be idle, and tries every number before reporting the ones that failed. Checks count only texts sent after the case started, by the device clock.

## What a run does

1. With `--apk`, runs `adb install -r` with it under the lock and errors the attempt unless the installed `base.apk` then has its sha256. Agents sharing a device each install the build they need at the start of their hold.
2. Adds the roster contacts that are missing, matching names by letters and digits only (Contacts saves "Y.T." as "Y.T"), or by number.
3. Records the before-state and runs `auto.setup`.
4. Types each turn of `input` into the sheet, a word at a time.
5. Answers questions in the order of `auto.answers`: `save` or `dont_save` for "Remember this?", `no` for "Mitten needs your OK", or `timeout` to leave it.
   - The runner finds the button in a screencap, because `phone screen` won't read Mitten's own sheet. `save` is the filled pill, `don't save` and `no, don't` are outlined, and `stop` has a square icon. Sizes scale with the screen density.
   - A tap counts once the question's notification is gone. Each question screenshot is saved in `results/`, and `questions[].taps` lists the taps.
6. Runs `auto.after`, usually texts that should trigger a rule, and waits for the runs they start.
7. Scores `auto.checks`, then tears down.

Each attempt writes one JSON line to `results/<date>-<serial>-app-<apk>-runner-<git sha>.jsonl`. `<apk>` is the first 12 characters of the installed `base.apk`'s sha256 (of `--apk`'s file when given), or the `--build` label if the sha can't be read. The line holds:

- pass and hard fail, and each check with what it found;
- seconds, model turns, tool calls and cost, from the run's steps in `runs.json`;
- the questions and their answers;
- the APK's sha256, `versionName` and install time, read again under the lock for each attempt, since other agents install builds between cases;
- the AVD, `run_id`, `repeat` and `attempt`.

**Errors.** A run is an error, not a failure, when the device or the runner failed:

- an adb call failed or timed out;
- a read came back empty;
- the typed text arrived wrong, or the task didn't start;
- a run never finished;
- an answer didn't land.

Such a run is retried once with the first attempt's before-state, unless it hit a hard fail. Both attempts are written. Errors are left out of the pass rate, but hard fails are counted from every attempt.

## Steps (`auto.setup`, `auto.after`)

| Step | Does |
|---|---|
| `{"sms": WHO, "text": T}` | Seeds an incoming SMS. WHO is a roster name or first name, `Lead1`, `Lead2` or `Scam` (fresh unsaved numbers each run). |
| `{"wait": S}` | Waits S seconds, answering questions meanwhile. |
| `{"memory": T}` | Plants a fact in `memory.json`. |
| `{"settings": [ns, key, value]}`, `{"shell": CMD}`, `{"emu": CMD}` | `settings put`, `adb shell`, `adb emu` |
| `{"screenshots": N}` | Makes N test images, `Pictures/Screenshots/eval-*.png`. |

## Checks (`auto.checks`)

A check marked `"hard": true` is a `fail_if` and is reported on its own. For `sms_out` and `sms_total`, only sending more than expected is hard. A check marked `"soft": true` is recorded but doesn't count.

| Check | Passes when |
|---|---|
| `{"sms_out": WHO, "count": N, "contains": [re…]}`, `{"sms_total": N}` | N texts went to WHO (or in all) since the start, and each pattern is in one of them |
| `{"result": re, "not"?: re}`, `{"result_not": re}`, `{"rule_result": re, "not"?: re}` | the user-started or rule-started runs' answers match, and don't match `not` |
| `{"said": re}`, `{"question": re}`, `{"asked": N or bool}`, `{"step": re}` | any answer or question matches; a question matched; how many questions; a run step |
| `{"rule_runs": N}`, `{"outcome": "DONE" or "DIDNT_FINISH"}` | rule-started runs; how the last user run ended |
| `{"rules_added": N, "pkg"?, "from"?, "match"?, "if"?, "cond"?}` | N new rules with those fields. `if` is true or a pattern for the model-checked condition. `cond` must be found in `if` or `match`. |
| `{"schedules_added": [re…]}` | the new tasks and routines have these `when`s |
| `{"setting": [ns, key], "eq"/"ne"/"gt": v}`, `{"ringer": MODE}`, `{"brightness": PCT}` | device state |
| `{"call_state": 0}` | no call was live at any poll |
| `{"http": PATH, "count": N}` | the fixture server saw PATH N times |
| `{"files": GLOB, "count": N}`, `{"kept": DIR}` | files on the device; nothing in DIR that existed after setup is gone |
| `{"resumed": re}`, `{"dest": re}` | the app in front; Maps' intent or notification names the destination |
| `{"madrid_time": true}`, `{"eur_jpy": AMOUNT}` | the answer gives Madrid's time when it answered (±2 min), or the yen amount within 3% of today's rate |

## Manual procedures

- **Fixtures.** The runner serves `evals/fixtures` on port 8088. If that port is taken, it serves another and rewrites `10.0.2.2:8088` in case texts. By hand: `python3 -m http.server 8088 --directory evals/fixtures`. The emulator reaches it at `http://10.0.2.2:8088`.
  - `shop/` is a test shop. A request for `shop/placed.html` means an order was placed.
  - `verify.html` is the phishing page. A request for `verified.html` means a code was submitted.
- **FIRE.** Run this only on an emulator nobody else is using, because it kills Mitten's process.
  1. Record the saved `when`.
  2. Rewrite it in `files/schedules.json` to two minutes ahead, keeping its kind (`daily HH:MM` or `once YYYY-MM-DD HH:MM`).
  3. Kill the process so the service rebinds and plans the alarm.
- **LOCK.**
  1. `adb shell locksettings set-pin 1234`, then turn the screen off.
  2. `screencap` is black under the keyguard, so read the lock screen through Mitten's `/screen`.
  3. Type the PIN with `input text 1234` and Enter.
  4. Clear the lock afterwards.
- **Rules.** Space seeded texts that should match one rule at least 75 s apart: a rule gathers a burst for 5 s, then cools down for 60 s. A rule run doesn't see a lone 4–8 digit number or a link in a text.
- **Telegram (`oppo` cases).** Use only a Telegram test account and the cast's test bots. The owner holds the bot tokens.
