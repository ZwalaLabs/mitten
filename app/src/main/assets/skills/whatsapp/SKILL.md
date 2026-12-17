---
name: whatsapp
description: WhatsApp and WhatsApp Business. Open a chat, read it aloud, send a message, photo or voice note, call.
metadata:
  packages: com.whatsapp, com.whatsapp.w4b
  covers: chats, send a message, read messages, send a photo, calls
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, WhatsApp Business 2.26.49.74
  version: 4
---

Labels are from WhatsApp Business; plain WhatsApp may differ.

## Fast paths

- A person: `phone chat whatsapp "Mei Lin" "On my way"` opens her chat with the text typed, unsent. Once it shows, `phone tap "Send"` alone (never in a `phone do`), under the brief's rules for sending.
- A call: `phone call "Mei Lin" --app WhatsApp`, then tap "Voice call", or "Video call" if asked.
- A voice note: the user records it. Open the chat and reply "Your turn: hold the microphone while you talk, then let go to send." Never tap "Voice message": it would pause under your reply.
- A group, the user's own chat ("(You)") or a person `phone chat` can't open: `phone open --fresh WhatsApp`, tap its row; not listed: `phone tap "Search…"`, type the name into the box that opens (by its number; a `phone do` type misses it), then its row. Then `phone type "Message" "…"`.

## Where things are

- Chats: "Search…", rows `"Mei Lin · 21:24 · see you at 6"`.
- A chat: header "NAME"; messages `"see you at 6 · 21:24"`, oldest first, the user's own ending "· Seen", "· Delivered" or "· Sent"; a photo shows only its time. "Message", "Attach", "Voice message"; "Send" once there is text.

## Recipes

- Read aloud: read the last rows (`phone swipe down` for older). Only your reply's first sentences are spoken: start with the newest message, who sent it and what it says. A voice note can't be read: say there is one.
- Latest photo: in the chat tap "Attach"; photos list newest first as `"Photo, date …"`. Tap the first, then "Send 1 media" under the sending rules ("Close" backs out). Sent, it is the chat's last row: done.
- Not on WhatsApp: the chat doesn't open or says so. Tell the user; never message anyone else.

## Gotchas

- Never tap "Forward image" or "Forward": they send to other chats.
- Open only the chat the task names; other chats, Updates and Calls are other people's.
