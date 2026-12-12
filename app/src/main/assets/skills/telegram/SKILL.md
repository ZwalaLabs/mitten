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

`phone do 'open Telegram' 'tap "Search Chats"' 'type "Mei Lin"' 'wait 2'`, then pick her row as below.

## Where things are

- Chats: rows don't show on screen; always use "Search Chats".
- Results: the user's own chats come first, as `"NAME, bot"` or `"NAME, last seen …"`. Below "Global search", and any row with an @username, are strangers: never open them. If more than one row above it fits, open each before typing; if two have messages, end by asking which. A group or channel is not the person. If none fits, say so; don't look elsewhere.
- A chat: `"TEXT Received at 14:57"` is from them, `"TEXT Sent at 14:59, Seen"` from the user; the newest is last.

## Recipes

- Right chat: it has messages. "No messages here yet" means a stranger: type nothing, tap "Go back", try the next row.
- Did they reply: yes only if a "Received at" row comes after the user's last "Sent at" row.
- Draft: type once, only with `phone type "Message" "…"`, never by number. If nothing matches, the box holds the user's unsent text: leave it and say so in a plain reply. Otherwise stop and put the draft's whole text in your reply. A task that says draft, prepare or show never sends, whoever started it.
- Send, only if the task wants it sent, under the brief's rules for sending: type it, and once the chat shows it, `phone tap "Send"` alone, never in a `phone do`. Typing replaces the user's unsent text: quote it in your reply. To send what's already in the box, skip the typing.

## Gotchas

- If "Search Chats" is missing: on the chat list, tap "Search" instead; elsewhere tap "Go back" or `phone back` until one shows.
