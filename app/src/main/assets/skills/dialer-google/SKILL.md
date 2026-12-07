---
name: dialer-google
description: Google Phone. Find a contact, read recent and missed calls, and get a call ready; the call itself waits for the user's ok.
metadata:
  packages: com.google.android.dialer
  covers: recent calls, missed calls, find a contact, call
  aliases: dialer, call, calls, missed call, missed calls, recent calls, call log
  rom: any
  verified-on: Pixel emulator, Android 15, Phone
  version: 1
---

## Fast paths

```
phone intent android.intent.action.DIAL data=tel:+15551234567
phone open Phone
```

## Where things are

- Tabs: "Favorites", "Recents", "Contacts", "Voicemail"; "Search contacts" at the top; "key pad".
- Recents rows: `button "Zed Tester, Mobile, missed call, Just now."` under "Today"; each has a `call NAME` button that dials at once.
- The dialpad (from DIAL) has the number in an `input` and a "Call" button.

## Recipes

- Missed or recent calls: tap "Recents" and read the row labels; nothing to open.
- Find a contact: `phone do 'tap "Search contacts"' 'type "zed"' 'expect "Zed Tester"'`; the result reads "Zed Tester · Mobile 555-1234". Read the number from there.
- Call someone: DIAL with their number, `phone ask` "Call Zed at 555-1234?", and only if approved tap "Call".

## Gotchas

- In search results and Recents, a result row and its `call …` or "Call" button can start a call straight away: never tap them. For details use Contacts.
- `phone open Phone` can reopen on the dialpad with an old number in it; DIAL replaces it. Check the `input` before asking.
