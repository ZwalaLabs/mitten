---
name: whatsapp
description: WhatsApp and WhatsApp Business. Open a chat, read it aloud, send a message, photo or voice note, call.
metadata:
  packages: com.whatsapp, com.whatsapp.w4b
  covers: chats, send a message, read messages, send a photo, calls, export a chat
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, WhatsApp Business 2.26.49.78
  version: 12
---

## Fast paths

- A person: `phone chat whatsapp "Mei Lin" "On my way"` opens her chat with the text typed, unsent; then `phone tap "Send"` alone (not in a `phone do`), under the sending rules.
- A call: `phone call "Mei Lin" --app WhatsApp` (`--video` if asked), then the dialog's "Voice call"; if her chat opens instead, its call button, "Voice call", "Call".
- A voice note is the user's: open the chat, `phone highlight "Voice message" --say "hold this and talk, then let go to send"`. Never tap it.
- Their own chat ("myself"): not `phone chat`; `phone open --fresh WhatsApp`, `phone do 'tap N' 'type "Message" "…"'` (N: the "… (You)" row), then "Send" under the sending rules.
- A group, anyone `phone chat` can't open, or an unlisted own chat: `phone open --fresh WhatsApp`, tap its row, or tap "Search…", type the name by the box's number (not in a `phone do`) and tap its row; then `phone type "Message" "…"`.

## Where things are

- Chats: unread rows end "· 2 unread messages"; none says who wrote last.
- A chat: oldest first, the lowest row newest, whatever its time; the user's own end "· Read", "· Delivered" or "· Sent"; a photo shows only its time.

## Recipes

- A client's page: in their chat, `phone do 'tap "More options"' 'tap "More"' 'tap "Export chat"' 'tap "Without media"'`, then `phone client`, even if the last one fails: it picks Mitten in the share list. Never tap there: any other row gets the chat. Other language: same steps, never "Clear chat". If WhatsApp refuses, say why.
- Read aloud: sender and text, newest first; `phone swipe down` only if too few show. A voice note can't be read: say so.
- A photo, latest or by date: in the chat tap "Attach"; its gallery lists `"Photo, date …"`, newest first. Tap it, then "Send 1 media" under the sending rules. One a tap won't select is broken: take the next and say so (dated: tell the user).
- No chat opens: say so; message no one else.

## Gotchas

- Never tap "Forward image" or "Forward": they send to other chats.
