---
name: whatsapp
description: WhatsApp and WhatsApp Business. Open a chat, read it aloud, send a message, photo or voice note, call.
metadata:
  packages: com.whatsapp, com.whatsapp.w4b
  covers: chats, send a message, read messages, send a photo, calls
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, WhatsApp Business 2.26.49.74
  version: 8
---

## Fast paths

- A person: `phone chat whatsapp "Mei Lin" "On my way"` opens her chat with the text typed, unsent; then `phone tap "Send"` alone (not in a `phone do`), under the sending rules.
- A call: `phone call "Mei Lin" --app WhatsApp` (`--video` if asked), then the dialog's "Voice call"; if her chat opens instead, its call button, "Voice call", "Call".
- A voice note: the user records it. Open the chat; reply "Your turn: hold the microphone, then let go." Never tap "Voice message".
- Their own chat ("myself"): not `phone chat`; `phone open --fresh WhatsApp`, `phone do 'tap N' 'type "Message" "…"'` (N: the "… (You)" row), then "Send" under the sending rules.
- A group, anyone `phone chat` can't open, or an unlisted own chat: `phone open --fresh WhatsApp`, tap its row, or tap "Search…", type the name by the box's number (not in a `phone do`) and tap its row; then `phone type "Message" "…"`.

## Where things are

- Chats: "Search…", rows `"Mei Lin · 21:24 · see you at 6"`, unread ones ending "· 2 unread messages".
- A chat: header "NAME"; messages `"see you at 6 · 21:24"`, oldest first, the user's own ending "· Read", "· Delivered" or "· Sent"; a photo shows only its time. "Message", "Attach", "Voice message", "Send" once there is text.

## Recipes

- Read aloud: last rows (`phone swipe down` for older), newest first: sender and text. A voice note can't be read: say there's one.
- A photo, latest or by date: in the chat tap "Attach"; its gallery lists `"Photo, date …"`, newest first. Tap it, then "Send 1 media" under the sending rules. One a tap won't select is broken: take the next and say so (dated: tell the user).
- Not on WhatsApp (no chat opens): tell the user; message no one else.
- Waiting on the user: unread rows; rows don't say who wrote last, so open the others. They replied only if they wrote after the user's last message (by time).

## Gotchas

- Never tap "Forward image" or "Forward": they send to other chats.
- Open only the chat the task names.
