---
name: contacts-google
description: Google Contacts. Find a contact and their number, add a contact, edit or delete one.
metadata:
  packages: com.google.android.contacts
  covers: find a contact, add a contact, edit a contact
  aliases: contacts, contact, phone number, number for, save number, add contact
  rom: any
  verified-on: Pixel emulator, Android 15, Contacts
  version: 1
---

## Fast paths

```
phone open Contacts
phone do 'tap "Search contacts"' 'type "zed"' 'expect "Zed Tester"'
```

## Where things are

- List: "Search contacts", "Create contact", tabs "Contacts", "Highlights", "Organize". An empty list says "No contacts yet".
- A contact's page: name, "Call", "Text", then "Contact info" with `text "555-1234"` and its type ("Mobile"); "Edit contact", "More options" (Share, Delete).

## Recipes

- Someone's number: search, tap their name, read the `text` under "Contact info".
- Add: `phone do 'tap "Create contact"' 'type "First name" "Zed"' 'type "Last name" "Tester"' 'type "Phone" "5551234"' 'tap "Save"' 'expect "Zed Tester"'`. Empty fields are typed into by their hint.
- Edit: open the contact, tap "Edit contact", `type "Tester" "Testing"` (a field by its current text), tap "Save".
- Delete: only after `phone ask`; open the contact, "More options", "Delete", then "Delete" again.

## Gotchas

- After the first save a "Some menu items have moved" tip can cover the page: tap "Close Popup Window".
- The "Call" and "Call Mobile …" buttons dial at once: never tap them; calls go through the dialer with `phone ask`.
- Contacts reopens where it was left (even a search): tap "Back" to reach the list.
- Without a Google account contacts are saved on the device ("Device").
