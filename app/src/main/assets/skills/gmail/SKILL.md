---
name: gmail
description: Gmail. Read and sum up mail, find an email, reply, and write a new one to a contact or the user.
metadata:
  packages: com.google.android.gm
  covers: read email, unread email, find an email, reply, new email
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, Gmail 2026.11.16
  version: 2
---

## Fast paths

New email: `phone intent android.intent.action.SENDTO 'data=mailto:mei@example.com?subject=Lunch&body=See you at 1' pkg=com.google.android.gm`. Once compose shows the To, subject and text, `phone tap "Send"` alone, under the brief's rules for sending. Never put Send in a `phone do`.

The user's own address: "Signed in as NAME ADDRESS…" on the inbox.

## Where things are

- Inbox rows, newest first: `button "Unread, Kenji Sato, Trip plan, Shall we…, 10:22"` ("me" is the user).
- Compose: "Send", the To field (no label), "Subject", "Compose email".

## Recipes

- Search: `phone do 'open Gmail' 'back' 'back' 'open Gmail' 'tap "Search in mail"' 'type "Kenji Sato"' 'key search' 'wait 3'`. Gmail reopens where it was left; the backs leave old results or an email first. Old results are stale.
- Answer from rows; open an email only when the task asks to read or reply to it: that marks it read.
- Unread, to count or sum up: search `in:inbox is:unread`. Each row starting "Unread," is one unread email, in any tab. Count: one total, not per tab. No such row: none unread. Up to 5 rows are all there is; with more, `phone swipe up`, and stop at the first swipe that adds no row, at most 3 (then "at least N"). Then answer: no side menu, no second search.
- Latest from someone: search their name (if `from:` finds nothing, search the bare name). Results go by relevance: compare row times.
- Find: search subject words. No match: say so; add `in:anywhere` (Spam and Trash) only when the task names one.
- Reply: open the email, tap the last "Reply" by number, `phone do 'type #editor "Got it"' 'expect "Got it"'`, then, once the reply shows the text, `phone tap "Send"` alone.
- "Add recipient · NAME" in To is no address: never tap it. Get one from the task or Contacts, then the fast path.

## Gotchas

- "Sent" with "Undo" confirms a send; never tap "Undo", never send again.
- Leaving a compose keeps a draft: "More options", "Discard".
