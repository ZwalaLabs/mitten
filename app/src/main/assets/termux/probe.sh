# Mitten's engine check, sent from the app with each probe. It reports what is set up and never prints the AI key.
p=/data/data/com.termux/files/usr
echo "bash=1"
command -v node >/dev/null 2>&1 && echo "node=$(node --version 2>/dev/null)"
f=$p/lib/node_modules/@earendil-works/pi-coding-agent/package.json
[ -f "$f" ] && echo "pi=$(sed -n 's/^[[:space:]]*"version":[[:space:]]*"\([^"]*\)".*/\1/p' "$f" | head -n 1)"
for t in phone mitten-stop mitten-stats; do [ -x "$p/bin/$t" ] || echo "missing=$t"; done
# A phone script from before run keys gets every question refused, and one from before Mitten Dev calls the release app's port.
[ -x "$p/bin/phone" ] && ! { grep -q X-Run "$p/bin/phone" && grep -q '127.0.0.1:8766/' "$p/bin/phone"; } && echo "missing=phone (out of date)"
if [ -d "$HOME/.irona" ]; then mkdir -p "$HOME/.mitten" && chmod 700 "$HOME/.mitten"; for f in key model record; do [ -e "$HOME/.irona/$f" ] || continue; t="$HOME/.mitten/$f"; if [ ! -e "$t" ] || { [ "$f" = key ] && { [ ! -s "$t" ] || [ "$(head -n 1 "$t")" = fake-provider-placeholder ]; }; }; then mv -f "$HOME/.irona/$f" "$t"; fi; done; rm -rf "$HOME/.irona/pi"; rmdir "$HOME/.irona" 2>/dev/null; fi
# Presence only: the runner reads the key from this file, and the probe never opens it.
head -n 1 "$HOME/.mitten/key" 2>/dev/null | tr -d '[:space:]' | grep -q . && echo "key=1" || echo "key=0"
[ -s "$HOME/.phone_token" ] && echo "token=$(head -n 1 "$HOME/.phone_token" | tr -d ' \r\n' | sha256sum | cut -c1-16)"
exit 0
