#!/bin/bash
# Tests, deploys and smoke-tests one Worker: mitten-api-dev (dev) or mitten-api (prod). Deploy dev first.
# Usage: ./deploy.sh dev|prod [MESSAGE]     deploy, then smoke-test
#        ./deploy.sh smoke dev|prod         smoke-test only; costs a fraction of a cent and stores one trace
# A deploy keeps every secret the Worker already has. Add or change one, typed hidden, with:
#   cf workers secrets update NAME --worker mitten-api|mitten-api-dev
set -euo pipefail
cd "$(dirname "$0")"
usage() { sed -n '2,6s/^# //p' "${0##*/}" >&2; exit 1; }

smoke_only=0
if [ "${1:-}" = smoke ]; then smoke_only=1; shift; fi
case "${1:-}" in
  dev) worker=mitten-api-dev host=api-dev.askmitten.com mode=(--mode dev) ;;
  prod) worker=mitten-api host=api.askmitten.com mode=() ;;
  *) usage ;;
esac

smoke() {
  local base="https://$host/v1" token answer version
  version=$(sed -n 's/^mitten\.version=//p' ../android/gradle.properties)
  curl -fsS "$base/models" >/dev/null
  token=$(curl -fsS -X POST "$base/install" | jq -er .token)
  # The token goes in on stdin, so it never shows in a process list.
  answer=$(printf 'header = "Authorization: Bearer %s"\n' "$token" | curl --fail-with-body -sSN -K - "$base/chat/completions" \
    -H 'Content-Type: application/json' -H "X-Mitten-Version: $version" -H 'X-Mitten-Source: user' -H 'X-Mitten-Turn: 1' \
    -d '{"messages":[{"role":"user","content":"say hi, my code is 482913"}],"session_id":"'"$(uuidgen | tr A-Z a-z)"'"}') || { echo "$host refused the chat call: ${answer:0:500}" >&2; exit 1; }
  grep -q '"content":"[^"]' <<< "$answer" || { echo "$host gave no answer: ${answer:0:500}" >&2; exit 1; }
  echo "$host answered. Within a minute its Langfuse project should show a trace with [code] where 482913 was."
  echo "If it doesn't, smoke-test again under: cf observability tail --worker $worker (a \"trace\" line means the export failed)."
}

if [ "$smoke_only" = 0 ]; then
  # Above the newest release, MIN_VERSION would turn everybody away with nothing newer to install.
  min=$(sed -n '/MIN_VERSION:/s/.*"\(.*\)".*/\1/p' cloudflare.config.ts)
  if [ -n "$min" ] && ! git ls-remote --exit-code --tags origin "v$min" >/dev/null; then
    echo "MIN_VERSION in cloudflare.config.ts is $min, but v$min isn't released" >&2
    exit 1
  fi
  pnpm install --frozen-lockfile
  pnpm test
  # Unset, so a key exported in this shell for something else can't reach the Worker.
  env -u TOKEN_SECRET -u OPENROUTER_KEY -u LANGFUSE_PUBLIC_KEY -u LANGFUSE_SECRET_KEY -u LANGFUSE_HOST \
    pnpm exec cf deploy ${mode[@]+"${mode[@]}"} --message "${2:-$(git log -1 --format='%h %s')}"
fi
smoke
