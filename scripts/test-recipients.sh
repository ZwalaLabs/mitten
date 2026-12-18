#!/bin/bash
# Holds Mitten Dev to a list of test recipients, so a test can't message anyone else. Turn it off afterwards, so Mitten Dev can message anyone again when used by hand.
# Usage: ANDROID_SERIAL=… scripts/test-recipients.sh on RECIPIENT... | off | status
#   RECIPIENT: a Telegram bot as "NAME, bot" (its exact name), a WhatsApp chat as "whatsapp: TITLE" (its header's exact title),
#   an SMS number as its chat's title shows it, or an email address.
#   `on` with nobody refuses every send. Installing over Mitten Dev keeps the list; clearing its data or uninstalling it turns the lock off,
#   so check `status` right before each run.
set -euo pipefail
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the target device (see adb devices)}"
PKG=com.askmitten.app.dev
FILE=files/test-recipients
sh_() { adb -s "$ANDROID_SERIAL" shell -T "run-as $PKG sh -c '$1'"; }
status() { sh_ "[ -e $FILE ] && echo on: && cat $FILE || echo off" </dev/null | tr -d '\r'; }
case "${1:-}" in
  on)
    shift
    list=$([ $# = 0 ] || printf '%s\n' "$@")
    printf '%s\n' "$list" | sh_ "mkdir -p files && cat > $FILE"
    got=$(status)
    [ "$got" = "on:${list:+$'\n'$list}" ] || { echo "error: the list didn't reach $ANDROID_SERIAL; don't run the test" >&2; exit 1; }
    echo "$got" ;;
  off)
    sh_ "rm -f $FILE" </dev/null
    got=$(status)
    echo "$got"
    [ "$got" = off ] || { echo "error: the list is still on $ANDROID_SERIAL" >&2; exit 1; } ;;
  status) status ;;
  *) echo "usage: scripts/test-recipients.sh on RECIPIENT... | off | status" >&2; exit 1 ;;
esac
