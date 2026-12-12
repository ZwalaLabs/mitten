#!/usr/bin/env bash
# Refuses a deploy from a checkout that lacks origin/main, so a deploy from an old branch can't drop changes already live.
# Usage: scripts/on-main.sh (run by `pnpm deploy`)
set -euo pipefail
git fetch -q origin main
if ! git merge-base --is-ancestor origin/main HEAD; then
  echo "This checkout is missing commits from origin/main. Pull or merge main first, then deploy." >&2
  exit 1
fi
