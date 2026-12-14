---
name: telegram
description: Telegram. Find the user's chat with someone, read who said what last, draft or send a reply.
metadata:
  packages: org.telegram.messenger, org.telegram.messenger.web
  covers: chats, read messages, draft a reply, send a message, search chats
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, Telegram 13.4.6
  version: 1
---

## Fast paths

- An @username given in the task or memory: `phone chat telegram "@mei_lin" "text"`, no search; `--name "Mei Lin"` if the user named her.
- Otherwise search (chat rows don't show): `phone do 'open --fresh Telegram' 'tap "Search"' 'type "Mei Lin"' 'wait 2'`, then pick her row as below. Plain `open` can land in the last chat, whoever it is with; `--fresh` opens the chat list.

## Where things are

- Results: the user's chats come first, as `"NAME, bot"` or `"NAME, last seen …"`; a bot the user names is theirs to message. Below "Global search", and any row with an @username, are strangers: never open them. If several rows above it fit, open each before typing; if two have messages, end by asking which. A group or channel is not the person. If none fits, say so; don't look elsewhere.
- A chat: `"TEXT Received at 14:57"` is from them, `"TEXT Sent at 14:59, Seen"` from the user; the newest is last.

## Recipes

- Right chat: it has messages. "No messages here yet" means a stranger: type nothing, tap "Go back", try the next row.
- Did they reply: only if a "Received at" row follows the user's last "Sent at".
- Draft: type once, with `phone chat` or `phone type "Message" "…"`, never by number. If nothing matches, the box holds the user's unsent text: leave it, say so. Then stop with the whole draft in your reply. A task that says draft, prepare or show never sends, whoever started it.
- Send only if the task says so, under the brief's rules: type it; once the chat shows it, `phone tap "Send"` alone, not in a `phone do`. Typing replaces the user's unsent text: quote it in your reply. To send what's already in the box, skip the typing.

## Gotchas

- No "Search": tap "Search Chats", or `phone back` until the chat list shows one.
