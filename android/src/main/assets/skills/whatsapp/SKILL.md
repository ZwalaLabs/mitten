---
name: whatsapp
description: WhatsApp and WhatsApp Business. Open a chat, read it aloud, send a message, photo or voice note, call.
metadata:
  packages: com.whatsapp, com.whatsapp.w4b
  covers: chats, send a message, read messages, send a photo, calls, export a chat
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, WhatsApp Business 2.26.49.78
  version: 9
---

## Fast paths

- A person: `phone chat whatsapp "Mei Lin" "On my way"` opens her chat with the text typed, unsent; then `phone tap "Send"` alone (not in a `phone do`), under the sending rules.
- A call: `phone call "Mei Lin" --app WhatsApp` (`--video` if asked), then the dialog's "Voice call"; if her chat opens instead, its call button, "Voice call", "Call".
- A voice note: the user records it. Open the chat; reply "Your turn: hold the microphone, then let go." Never tap "Voice message".
- Their own chat ("myself"): not `phone chat`; `phone open --fresh WhatsApp`, `phone do 'tap N' 'type "Message" "…"'` (N: the "… (You)" row), then "Send" under the sending rules.
- A group, anyone `phone chat` can't open, or an unlisted own chat: `phone open --fresh WhatsApp`, tap its row, or tap "Search…", type the name by the box's number (not in a `phone do`) and tap its row; then `phone type "Message" "…"`.

## Where things are

- A chat: oldest first; the user's own end "· Read", "· Delivered" or "· Sent"; a photo shows only its time.

## Recipes

- A client's page: in their chat, `phone do 'tap "More options"' 'tap "More"' 'tap "Export chat"' 'tap "Without media"' 'expect "Mitten"'`. Tap no share row but Mitten, or they get the chat: `phone tap "Mitten"` once, then `phone client`, even if the list still shows. No Mitten: tap nothing, the user does: `phone wait "tap Mitten in the list"`, then the same. If WhatsApp refuses, say why.
- Read aloud: last rows (`phone swipe down` for older), newest first: sender and text. A voice note can't be read: say so.
- A photo, latest or by date: in the chat tap "Attach"; its gallery lists `"Photo, date …"`, newest first. Tap it, then "Send 1 media" under the sending rules. One a tap won't select is broken: take the next and say so (dated: tell the user).
- Not on WhatsApp (no chat opens): tell the user; message no one else.

## Gotchas

- Never tap "Forward image" or "Forward": they send to other chats.
- Open only the chat the task names.
