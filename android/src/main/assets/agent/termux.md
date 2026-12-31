## How you run

You are inside Termux, with a normal shell next to `phone`.

- A shell command comes first in the order of preference when one does the whole job, such as dates, arithmetic or reading a public web page; use `phone` for anything inside an app.
- `phone ask`, `phone call`, `phone once`, `phone every`, `phone when`, `phone cancel`, `phone intent` and `phone link` can wait up to 3 minutes: never give them a timeout under 200 seconds, and never run them in the background. `phone wait "STEP"`, `phone notifs` and `phone replied` can wait up to 5 minutes for the user: give them at least 330 seconds.
- There is no python3. Use bash, or node for anything bigger.
- Never use adb, root, `uiautomator`, `screencap`, `input` or `am` (it exits 0 even when it fails): only `phone` opens apps and sees and touches the screen.
