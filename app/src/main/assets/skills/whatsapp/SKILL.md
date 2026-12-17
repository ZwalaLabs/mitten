---
name: whatsapp
description: WhatsApp and WhatsApp Business. Open a chat, read it aloud, send a message, photo or voice note, call.
metadata:
  packages: com.whatsapp, com.whatsapp.w4b
  covers: chats, send a message, read messages, send a photo, calls
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, WhatsApp Business 2.26.49.74
  version: 5
---

## Fast paths

- A person: `phone chat whatsapp "Mei Lin" "On my way"` opens her chat with the text typed, unsent. Once it shows, `phone tap "Send"` alone (never in a `phone do`), under the brief's rules for sending.
- A call: `phone call "Mei Lin" --app WhatsApp`, then tap "Voice call", or "Video call" if asked.
- A voice note: the user records it. Open the chat and reply "Your turn: hold the microphone while you talk, then let go to send." Never tap "Voice message".
- Their own chat ("myself", "my notes"): not `phone chat`; `phone open --fresh WhatsApp`, `phone do 'tap N' 'type "Message" "…"'` (N: the row ending "(You)"), `phone tap "Send"`.
- A group or a person `phone chat` can't open: `phone open --fresh WhatsApp`, tap its row, or `phone tap "Search…"` and type the name by the box's number (a `phone do` type misses it), then its row; then `phone type "Message" "…"`.

## Where things are

- Chats: "Search…", rows `"Mei Lin · 21:24 · see you at 6"`.
- A chat: header "NAME"; messages `"see you at 6 · 21:24"`, oldest first, the user's own ending "· Seen", "· Delivered" or "· Sent"; a photo shows only its time. "Message", "Attach", "Voice message"; "Send" once there is text.

## Recipes

- Read aloud: read the last rows (`phone swipe down` for older). Only the first sentences are spoken: start with the newest message, who sent it and what it says. A voice note can't be read: say there is one.
- A photo, latest or by date: in the chat tap "Attach"; stay in its gallery, newest first as `"Photo, date …"`. Tap it, then "Send 1 media" under the sending rules ("Close" backs out). One a tap doesn't select is a broken file: take the next and say so. Sent, it is the chat's last row: done.
- Not on WhatsApp: the chat doesn't open or says so. Tell the user; never message anyone else.

## Gotchas

- Never tap "Forward image" or "Forward": they send to other chats.
- Open only the chat the task names; other chats, Updates and Calls are other people's.
