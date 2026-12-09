---
name: whatsapp
description: WhatsApp and WhatsApp Business. Open a chat, read the latest messages, search, send a message and attach a photo.
metadata:
  packages: com.whatsapp, com.whatsapp.w4b
  covers: chats, send a message, read messages, search chats, attach a photo
  aliases: whatsapp, whats app, wa business
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, WhatsApp Business 2.26.47
  version: 2
---

Labels are from WhatsApp Business; plain WhatsApp is unverified and may differ (such as its search bar).

## Fast paths

Open the installed one: `phone open WhatsApp`; only if no app matches, `phone open "WA Business"`. Then send in three replies, each after the last one's screen:

1. `phone tap "(You)"` (another chat: its name).
2. `phone do 'expect "Message yourself"' 'type "Message" "On my way"'` (another chat: expect its name).
3. Once that chat shows the text, `phone tap "Send"` alone, under the brief's rules for sending. Never put Send in a `phone do`.

## Where things are

- Chats: "Search…", "New chat", a row per chat `button "Mei Lin · 21:24 · see you at 6"`. The user's own chat is "+NUMBER (You)".
- A chat: header "NAME · …" ("+NUMBER (You) · Message yourself" in own chat); messages `button "see you at 6 · 21:24"`, oldest first (the user's own end in "· Read" or "· Sent"); `input "Message"`, "Attach", and "Send" once there is text.

## Recipes

- Open a chat: `tap "Mei Lin"` on Chats, else search. Own chat: "(You)", or "New chat", "Message yourself".
- Latest: the last rows in the chat; `phone swipe down` for older.
- Search all chats: `phone do 'tap "Search…"' 'type "blue folder"'`; hits show at once under "MESSAGES", newest first, as `"NAME · 21:24 · You: TEXT"`. In one chat: "More options", "Search", then "Earlier" or "Later".
- Photo: in the chat tap "Attach"; photos list newest first as `"Photo, date December 8, 2026 22:31"`. Tapping one opens the picker with it selected, "Add a caption…" and "Send 1 media"; "Close" backs out unsent.

## Gotchas

- It reopens where it was left (a chat, a search): tap "Back" until "Chats" shows.
- `phone do` needs whole labels: tap by part of a label with its own `phone tap`.
- Open only the chat the task names; other chats, Updates and Calls are other people's.
