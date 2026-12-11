#!/bin/bash
# Points Mitten's runs at a local fake OpenRouter in Termux that records each request, so the system prompt and runner can be checked without a model key.
# The redirect is a models.json in Mitten's own files (adb run-as, debuggable builds only), which the runner copies into pi's fresh config folder,
# and a model-base-url file next to it, which the in-app loop reads instead of OpenRouter's address (also debuggable builds only).
# While the base URL is there, the engine's "auto" setting picks the in-app loop; choose Termux on the engine page to test pi.
# phone ask, intent, link, once, every, when, cancel and remember work only inside a run, so test them as a plan turn, not through tmx.sh.
# Usage: scripts/fake-provider.sh start|stop|plan JSON|clear|requests|check [skill:NAME | no-skill:NAME | ABSENT_TEXT ...]
#   plan '[{"phone":"phone open Settings"},{"text":"done"}]'   the turns, described in fake-provider.js
#   Always stop afterwards, or real runs keep going to the fake.
set -euo pipefail
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device (see adb devices)}"
cd "$(dirname "$0")/.."
PKG=com.askmitten.app.dev
F='$HOME/.mitten-fake'
case "${1:-}" in
  start)
    {
      echo "mkdir -p $F ~/.mitten && chmod 700 ~/.mitten"
      echo "cat > $F/server.js <<'JS_EOF'"; cat scripts/fake-provider.js; echo "JS_EOF"
      echo "[ -f $F/pid ] && kill \$(cat $F/pid) 2>/dev/null; true"
      # Only a missing key is replaced, and the marker makes stop remove only the placeholder it wrote.
      echo "[ -e ~/.mitten/key ] || { (umask 077; echo fake-provider-placeholder > ~/.mitten/key); touch $F/placeholder-key; }"
      echo "nohup setsid node $F/server.js $F 8799 > $F/server.log 2>&1 < /dev/null & echo \$! > $F/pid"
      # node can take a few seconds to listen; a run started before then would fail, or reach OpenRouter.
      echo "for i in \$(seq 1 20); do [ \"\$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8799/v1/models)\" = 200 ] && { echo 'fake provider: up'; exit 0; }; sleep 0.5; done; echo 'fake provider: no answer after 10 s'; cat $F/server.log"
    } | scripts/tmx.sh | tee /dev/stderr | grep '^fake provider: up$' >/dev/null || { echo "error: the fake provider didn't start; Mitten's runs were not redirected" >&2; exit 1; }
    echo '{"providers":{"openrouter":{"baseUrl":"http://127.0.0.1:8799/v1"}}}' | adb -s "$ANDROID_SERIAL" shell "run-as $PKG sh -c 'cat > files/test-models.json'"
    echo 'http://127.0.0.1:8799/v1' | adb -s "$ANDROID_SERIAL" shell "run-as $PKG sh -c 'cat > files/model-base-url'"
    # Checked, not assumed: without this file the in-app loop calls the real model.
    [ "$(adb -s "$ANDROID_SERIAL" shell "run-as $PKG cat files/model-base-url" | tr -d '\r')" = 'http://127.0.0.1:8799/v1' ] || { echo "error: couldn't write Mitten's model-base-url; runs would go to OpenRouter" >&2; exit 1; }
    echo "Mitten's runs now go to the fake provider" ;;
  stop)
    adb -s "$ANDROID_SERIAL" shell "run-as $PKG rm -f files/test-models.json files/model-base-url"
    scripts/tmx.sh <<EOF
[ -f $F/pid ] && kill \$(cat $F/pid) 2>/dev/null
# A real key saved while the fake ran replaced the placeholder; keep it.
[ -f $F/placeholder-key ] && [ "\$(cat ~/.mitten/key 2>/dev/null)" = fake-provider-placeholder ] && rm -f ~/.mitten/key
rm -rf $F
echo "fake provider stopped; runs go to OpenRouter again"
EOF
    ;;
  plan) printf "cat > $F/plan.json <<'PLAN_EOF'\n%s\nPLAN_EOF\n" "${2:?give the plan as a JSON list of turns}" | scripts/tmx.sh ;;
  clear) echo ": > $F/requests.jsonl" | scripts/tmx.sh ;;
  requests) echo "cat $F/requests.jsonl" | scripts/tmx.sh ;;
  check) echo "grep '\"body\"' $F/requests.jsonl | tail -n 1" | scripts/tmx.sh | node scripts/check-prompt.js app/src/main/assets "${@:2}" ;;
  *) echo "usage: scripts/fake-provider.sh start|stop|plan JSON|clear|requests|check [ABSENT_TEXT ...]" >&2; exit 1 ;;
esac
