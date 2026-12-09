---
name: gmail
description: Gmail. Read and sum up mail, find an email, reply, and write a new one to a contact or the user.
metadata:
  packages: com.google.android.gm
  covers: read email, find an email, reply, new email
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, Gmail 2026.11.16
  version: 1
---

## Fast paths

New email: `phone intent android.intent.action.SENDTO 'data=mailto:mei@example.com?subject=Lunch&body=See you at 1' pkg=com.google.android.gm`. Once compose shows the To, subject and text, `phone tap "Send"` alone, under the brief's rules for sending. Never put Send in a `phone do`.

The user's own address: "Signed in as NAME ADDRESS…" on the inbox (`phone open Gmail`).

## Where things are

- Inbox: "Open navigation drawer", "Search in mail", "Compose", rows newest first: `button "Unread, Kenji Sato, Trip plan, Shall we…, 10:22"` ("me" is the user).
- Drawer: "Primary", "Sent", "Drafts", "All mail"; counts join labels ("Sent, 1"): tap by part.
- An email: "SUBJECT Inbox", "NAME · 10:22", its text, two "Reply" (tap the last by number), "Forward", "Archive", "Delete".
- Compose: "Send", the To field (no label), "Subject", "Compose email". A reply's text field is `#editor`.

## Recipes

- Latest from someone: `phone do 'tap "Search in mail"' 'type "Kenji Sato"' 'key search' 'wait 3'` (if `from:` finds nothing, search the bare name). Results go by relevance: compare row times.
- Find: the same search with words from the subject. Tap a row to read it.
- Search skips Trash and Spam: with no match, search again with `in:anywhere` added. A hit in Trash counts: say it's there.
- Reply: open the email, tap the last "Reply" by number, `phone do 'type #editor "Got it"' 'expect "Got it"'`, then, once the reply shows the text, `phone tap "Send"` alone.
- A name in To shows "Add recipient · NAME", which is not an address: never tap it. Get the address from the task or Contacts, then the fast path.

## Gotchas

- "Sent" with "Undo" confirms a send; never tap "Undo", never send again.
- It reopens where it was left (an email, a search): "Navigate up" until "Open navigation drawer" shows.
- Leaving a compose keeps a draft: "More options", "Discard".
