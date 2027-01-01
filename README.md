# Mitten

[![License: AGPL-3.0-only](https://img.shields.io/badge/license-AGPL--3.0--only-blue.svg)](LICENSE)

A CRM that lives on your phone, for people who sell on their own. Mitten finds what's pending with each client, tells you what to follow up, and does tasks in your apps when you ask.

<p align="center">
  <img src=".github/assets/demo.gif" alt="Mitten on an Android phone: typed into its sheet, &quot;turn on dark mode, set the volume to half and set an alarm for 7am&quot; turns on the dark theme in Settings, sets the media volume to half and sets a 7:00 alarm, then answers &quot;done.&quot; with a summary" width="320">
  <br>
  <em>"turn on dark mode, set the volume to half and set an alarm for 7am"</em>
</p>

## What it can do

- **A page per client.** Tell Mitten "set up Amara as a client" and it makes her page from your WhatsApp chat: what's pending and what to follow up, each with the message behind it. You can also share the chat with Mitten yourself. The last button on the page deletes it.
- **Ask about a client.** "what did I promise Mei?", "who am I keeping waiting?": Mitten answers from its pages and says how recent they are.
- **Calls too.** If your phone's own dialer records calls and you let Mitten find them, it writes out the ones with your clients, up to 10 minutes each, and adds what's pending. On some phones, such as those with Google's Phone app, you share the recording with Mitten yourself. It never opens anyone else's calls unless you share one with it.
- **A morning notification** with what's pending and who to follow up with.
- **Shows you where to tap.** Ask how to do something and Mitten points at the next thing to tap.
- **Tasks in your apps.** "text Kenji: running 10 minutes late", "read my notifications", "switch to dark mode", once, at set times ("every Monday at 9…") or when a notification arrives ("whenever Mei texts, read it to me").

Mitten never replies to a client unless you ask it to or set up a rule that does. It checks before anything it can't take back, such as an order, a delete or a message to someone you didn't name. Payments and passwords are always left to you.

## Install

Mitten needs Android 14 or later and is a free alpha, with a limit on how much its AI does each day.

1. On your phone, open [askmitten.com/download](https://askmitten.com/download), or take the APK from [GitHub Releases](https://github.com/ZwalaLabs/mitten/releases).
2. Open the file, let your browser install apps if Android asks, and follow Mitten's setup.

A new version installs over the old one and keeps what you saved. To build it yourself, [SETUP.md](SETUP.md) takes a fresh clone to a debug build on an emulator with one script and no keys.

### Check an official build

Official builds are signed with Mitten's release key. To check one before you install it, with the Android SDK build tools:

```sh
apksigner verify --print-certs mitten-<version>.apk | grep 'SHA-256'
```

The digest must be (colons aside, also in [android/release-cert.sha256](android/release-cert.sha256)):

```text
F9:CF:F2:45:27:DE:63:33:A4:84:26:5F:67:67:E9:02:5C:0B:F9:AE:02:3A:62:77:B9:5A:BC:BE:FD:16:D7:24
```

## Privacy

- **When you ask:** your words, any text or photo you shared with them, the text of the screens Mitten opens for you, and the notifications a task needs go to Mitten's server (`proxy/`), which passes them to the AI model through OpenRouter. The app's privacy page ("what leaves your phone") says exactly what is sent and kept for the build you run.
- **Share usage stats:** a switch in settings. With it off, nothing goes to PostHog and Mitten's server keeps no task records. Builds from source without a PostHog key send no analytics at all.
- **Your own key:** on a debug build, `scripts/dev-key.sh` puts your own OpenRouter key on the phone, and your words skip Mitten's server entirely.
- **Your clients' chats and calls:** a chat's latest messages (up to 600), a recorded call's sound and its words go the same way, to AI models on hosts that don't keep them or train on them. So does a client's page when you ask about them. Mitten's server keeps none of it. When Mitten exports the chat for you, that is a task, and its record has the messages that were on the screen. The chat, the client's page and the call's words stay on your phone until you delete the page, and the sound isn't kept.
- What stays on the phone: your one-time tasks, routines and rules, your settings, what you asked Mitten to remember, and its activity log.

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
