---
name: dialer-google
description: Google Phone. Find a contact, read recent and missed calls; phone call places a call after its own check.
metadata:
  packages: com.google.android.dialer
  covers: recent calls, missed calls, find a contact, call
  rom: any
  verified-on: Pixel emulator, Android 15, Phone
  version: 3
---

## Fast paths

```
phone call "Zed Tester"
phone open Phone
```

## Where things are

- Tabs: "Favorites", "Recents", "Contacts", "Voicemail"; "Search contacts" at the top; "key pad".
- Recents rows: `button "Zed Tester, Mobile, missed call, Just now."` under "Today"; each has a `call NAME` button that dials at once.
- The dialpad (from `phone call` when Mitten may not place calls) has the number in an `input` and a "Call" button.

## Recipes

- Missed or recent calls: tap "Recents" and read the row labels; nothing to open.
- Find a contact: `phone do 'tap "Search contacts"' 'type "zed"' 'expect "Zed Tester"'`; the result reads "Zed Tester · Mobile 555-1234". Read the number from there.
- Call someone: `phone call "Zed Tester"`, or the number; it checks the call and dials itself. If it opens the dialler instead, it says the call is approved: tap "Call".

## Gotchas

- In search results and Recents, a result row and its `call …` or "Call" button can start a call straight away: never tap them. For details use Contacts.
- `phone open Phone` can reopen on the dialpad with an old number in it; `phone call` replaces it.
- A call that drops or isn't answered is over: don't call again, tell the user.
