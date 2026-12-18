# Mitten

[![License: AGPL-3.0-only](https://img.shields.io/badge/license-AGPL--3.0--only-blue.svg)](LICENSE)

An AI agent for your Android phone: say what you want, and Mitten uses your apps to do it.

<p align="center">
  <img src=".github/assets/demo.gif" alt="Mitten on an Android phone: typed into its sheet, &quot;turn on dark mode, set the volume to half and set an alarm for 7am&quot; turns on the dark theme in Settings, sets the media volume to half and sets a 7:00 alarm, then answers &quot;done.&quot; with a summary" width="320">
  <br>
  <em>"turn on dark mode, set the volume to half and set an alarm for 7am"</em>
</p>

## What it can do

- Change settings in one step: "switch my phone to dark mode", "turn the volume down", "torch on", "do not disturb until 8".
- Message and call people by name on WhatsApp, Telegram, SMS or the phone: "text Kenji: running 10 minutes late", "call Amara on WhatsApp".
- Read and answer: "read my notifications", "what did Lucía say on WhatsApp?", "what's the weather in Lagos tomorrow?".
- Work through apps that have no shortcut, reading each screen as text: Chrome, Gmail, Maps, Photos, Files, Clock, Spotify, YouTube and more.
- Do things on its own: a one-time task ("tell me to call Arjun at 6"), a routine ("every Monday at 9, send the team the week's plan") or a rule ("whenever Mei texts, read it to me").
- Remember what you tell it ("my sister is Priya") and use it in later tasks.
- Check before anything it can't take back, such as an order, a delete or a message to someone you didn't name, and ask you when the step doesn't match what you said. Card, UPI and wallet payments and passwords are always left to you.

## Install

Mitten needs Android 14 or later, and it is in a closed alpha: the APK is invite-only for now. Two ways in:

- **Get an invite.** Join the waitlist at [askmitten.com/download](https://askmitten.com/download). Invites go out in small batches, and each one has a download link for the APK. Official builds will be published on GitHub Releases once the alpha opens.
- **Build it yourself.** [SETUP.md](SETUP.md) takes a fresh clone to a debug build on an emulator with one script.

### Check an official build

Official builds are the release builds `scripts/release.sh` makes, which is what an invite links to. Before you install one, check it is signed with Mitten's release key. With the Android SDK build tools:

```sh
apksigner verify --print-certs mitten-<version>.apk | grep 'SHA-256'
```

The digest must be (colons aside, also in [android/release-cert.sha256](android/release-cert.sha256)):

```text
F9:CF:F2:45:27:DE:63:33:A4:84:26:5F:67:67:E9:02:5C:0B:F9:AE:02:3A:62:77:B9:5A:BC:BE:FD:16:D7:24
```

Then open the APK on your phone and allow the install. Mitten's setup walks you through turning on screen access.

## Privacy

- **When you ask:** your words, the text of the screens Mitten opens for you, and the notifications a task needs go to Mitten's server (`proxy/`), which passes them to the AI model through OpenRouter. The app's privacy page ("what leaves your phone") says exactly what is sent and kept for the build you run.
- **Share usage stats:** a switch in settings. With it off, nothing goes to PostHog and Mitten's server keeps no task records. Builds from source without a PostHog key send no analytics at all.
- **Your own key:** on a debug build, `scripts/dev-key.sh` puts your own OpenRouter key on the phone, and your words skip Mitten's server entirely.
- What stays on the phone: your one-time tasks, routines and rules, your settings, what you asked Mitten to remember, and its activity log.

## Build from source

See [SETUP.md](SETUP.md): one script, `scripts/setup.sh`, takes a fresh clone to a debug build running on an emulator, with no keys.

## Repo map

- `android/`: the app (Kotlin, Gradle root), its brief for the model in `src/main/assets/agent` and its skill cards in `src/main/assets/skills`.
- `docs/`: the fictional cast for test data and demos, and a design note on scale.
- `evals/`: end-to-end device evals that run on an emulator.
- `proxy/`: the Cloudflare Worker between the app and OpenRouter, so the APK holds no model key.
- `scripts/`: setup, install, emulator, release and test helpers; each says its usage in its header.
- `site/`: askmitten.com.
- `.github/`: CI, CodeQL, Dependabot, the CLA check and issue and PR templates.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md) first: every pull request starts from an issue a maintainer has approved, and contributors sign the [CLA](CLA.md) once, from the pull request. [AGENTS.md](AGENTS.md) has the detailed rules, for people and their coding agents. Questions go to [GitHub Discussions](https://github.com/ZwalaLabs/mitten/discussions); security reports follow [SECURITY.md](SECURITY.md).

## License

Copyright (C) 2026 Vyags Technologies

Mitten is free software: you can redistribute it and/or modify it under the terms of the GNU Affero General Public License, version 3 only ([AGPL-3.0-only](LICENSE)).

The licence covers the code. It grants no rights to the Mitten name or logo, which are Vyags Technologies' trademarks; give forks and redistributed builds their own name and icon.
