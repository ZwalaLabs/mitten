---
name: gmail
description: Gmail. Read, count and sum up mail, find, reply to and write email.
metadata:
  packages: com.google.android.gm
  covers: read email, unread email, find an email, reply, new email
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, Gmail 2026.11.16
  version: 1
---

## Fast paths

New email: `phone intent android.intent.action.SENDTO 'data=mailto:mei@example.com?subject=Lunch&body=See you at 1' pkg=com.google.android.gm`. Once compose shows To, subject and text, `phone tap "Send"` alone (never in a `phone do`), under the brief's rules for sending. After it the app it came from shows again: it went; don't check, unless it says queued or offline.

Own address: "Signed in as NAME ADDRESS…" on the inbox.

## Where things are

- Inbox: "Open navigation drawer", "Search in mail", "Compose", rows newest first: `"Unread, Kenji Sato, Trip plan, Shall we…, 10:22"` ("me" is the user).
- Drawer: "Primary", "Sent", "Drafts", "All mail".
- An email: "SUBJECT Inbox", "NAME · 10:22", its text, two "Reply" (tap the last by number), "Archive", "Delete".
- Compose: "Send", the To field (no label), "Subject".

## Recipes

- Search: `phone do 'tap "Search in mail"' 'type "WORDS"' 'key search' 'wait 3'`.
- Unread, to count or sum up: search `in:inbox is:unread`; answer from the rows, opening none (that marks it read). Each "Unread," row is one, from any tab; a swipe shifts the rows, so count each once. Under 5 rows is all; else swipe up till none is new.
- Latest from someone: search their name (if `from:` finds none, the bare name). Results go by relevance: compare times.
- Find: search subject words; tap a row to read.
- No match: search again with `in:anywhere` (Trash and Spam); a hit in Trash counts: say so.
- Reply: open it, tap the last "Reply" by number, `phone do 'type #editor "Got it"' 'expect "Got it"'`, then `phone tap "Send"` alone.
- "Add recipient · NAME" in To is no address: never tap it; get one from the task or Contacts.

## Gotchas

- "Sent" with "Undo" confirms a send: never tap "Undo" or resend.
- It reopens where it was left: "Navigate up" till "Open navigation drawer" shows.
- Leaving compose keeps a draft: "More options", "Discard".
