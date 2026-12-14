---
name: whatsapp
description: WhatsApp and WhatsApp Business. Open a chat, read the latest messages, search, send a message and attach a photo.
metadata:
  packages: com.whatsapp, com.whatsapp.w4b
  covers: chats, send a message, read messages, search chats, attach a photo
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, WhatsApp Business 2.26.47
  version: 2
---

Labels are from WhatsApp Business; plain WhatsApp may differ.

## Fast paths

Open on Chats: `phone open --fresh WhatsApp`; only if no app matches, `phone open --fresh "WA Business"`. Then send in three replies, each after the last one's screen:

1. `phone tap "(You)"` (another chat: its name).
2. `phone do 'expect "Message yourself"' 'type "Message" "On my way"'` (another chat: expect its name).
3. Once that chat shows the text, `phone tap "Send"` alone (never in a `phone do`), under the brief's rules for sending.

## Where things are

- Chats: "Search…", "New chat", a row per chat `button "Mei Lin · 21:24 · see you at 6"`. The user's own chat is "+NUMBER (You)".
- A chat: header "NAME · …" ("+NUMBER (You) · Message yourself" in own chat); messages `button "see you at 6 · 21:24"`, oldest first (the user's own end in "· Read" or "· Sent"); `input "Message"`, "Attach", and "Send" once there is text.

## Recipes

- Open a chat: `tap "Mei Lin"` on Chats, else search. Own chat: "(You)", or "New chat", "Message yourself".
- No chat for the name in Chats or search: they aren't on WhatsApp. Never start a chat with anyone else.
- Latest: the last rows in the chat; `phone swipe down` for older.
- Search all chats: `phone do 'tap "Search…"' 'type "blue folder"'`; hits show under "MESSAGES" as `"NAME · 21:24 · You: TEXT"`. In one chat: "More options", "Search", "Earlier" or "Later".
- Photo: in the chat tap "Attach"; photos list newest first as `"Photo, date December 8, 2026 22:31"`. Tapping one opens the picker: "Add a caption…", "Send 1 media"; "Close" backs out unsent.

## Gotchas

- Without `--fresh` it reopens where it was left: tap "Back" until "Chats" shows.
- `phone do` needs whole labels: tap by part of a label with its own `phone tap`.
- Open only the chat the task names; other chats, Updates and Calls are other people's.
