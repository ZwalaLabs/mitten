---
name: whatsapp
description: WhatsApp and WhatsApp Business. Open a chat, read it aloud, send a message, photo or voice note, call.
metadata:
  packages: com.whatsapp, com.whatsapp.w4b
  covers: chats, send a message, read messages, send a photo, calls
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, WhatsApp Business 2.26.49.74
  version: 7
---

## Fast paths

- A person: `phone chat whatsapp "Mei Lin" "On my way"` opens her chat with the text typed, unsent. Once it shows, `phone tap "Send"` alone (never in a `phone do`), under the brief's rules for sending.
- A call: `phone call "Mei Lin" --app WhatsApp` (`--video` if asked), then the dialog's "Voice call"; if her chat opens instead, its call button, "Voice call", "Call".
- A voice note: the user records it. Open the chat; reply "Your turn: hold the microphone, then let go." Never tap "Voice message".
- Their own chat ("myself"): not `phone chat`; `phone open --fresh WhatsApp`, `phone do 'tap N' 'type "Message" "…"'` (N: the row named "… (You)"), then "Send" under the sending rules.
- A group, a person `phone chat` can't open, or their own chat not listed: `phone open --fresh WhatsApp`, tap its row, or `phone tap "Search…"` and type the name by the box's number (a `phone do` type misses it), then its row; then `phone type "Message" "…"`.

## Where things are

- Chats: "Search…", rows `"Mei Lin · 21:24 · see you at 6"`.
- A chat: header "NAME"; messages `"see you at 6 · 21:24"`, oldest first, the user's own ending "· Seen", "· Delivered" or "· Sent"; a photo shows only its time. "Message", "Attach", "Voice message"; "Send" once there is text.

## Recipes

- Read aloud: read the last rows (`phone swipe down` for older). Lead with the newest message, its sender and text (only the start is spoken). A voice note can't be read: say there is one.
- A photo, latest or by date: in the chat tap "Attach"; stay in its gallery, newest first as `"Photo, date …"`. Tap it, then "Send 1 media" under the sending rules. The latest not selected by a tap is a broken file: take the next and say so; a dated one, tell the user. Sent, it is the chat's last row.
- Not on WhatsApp (no chat opens): tell the user; message no one else.

## Gotchas

- Never tap "Forward image" or "Forward": they send to other chats.
- Open only the chat the task names.
