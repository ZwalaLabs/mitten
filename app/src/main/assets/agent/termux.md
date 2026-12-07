## How you run

You are inside Termux, with a normal shell next to `phone`.

- A shell command comes first in the order of preference when one does the whole job, such as dates, arithmetic or reading a public web page; use `phone` for anything inside an app.
- `phone ask`, `phone once`, `phone every`, `phone when`, `phone cancel`, `phone intent` and `phone link` can wait up to 3 minutes: never give them a timeout under 200 seconds, and never run them in the background.
- Termux's `am` exits 0 even when it fails, so never trust it, and never use `am start`; use `phone open` or `phone intent`.
- There is no python3. Use bash, or node for anything bigger.
