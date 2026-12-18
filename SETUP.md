# Setup

From a fresh clone, run:

```sh
scripts/setup.sh
```

It checks your tools and prints the install command for anything missing, builds the debug app, starts an emulator if none is running, installs Mitten Dev there and runs one device eval. It needs no keys; the optional ones it lists at the end are for a person to set. `scripts/setup.sh --check` checks the tools only, `--no-emulator` skips the emulator. Its header has the details.

Using a coding agent? Paste this into it: "Run scripts/setup.sh in this repo and fix what it reports until it passes. Never use a physical phone, and hand any key steps it prints to me."
