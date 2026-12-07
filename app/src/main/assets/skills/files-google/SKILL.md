---
name: files-google
description: The Files app on Pixel (Android's file manager). Browse folders, find a file by name and open it.
metadata:
  packages: com.google.android.documentsui
  unless-installed: com.google.android.apps.nbu.files
  covers: files, downloads, folders, find a file
  aliases: files, file, downloads, download, folder, document, pdf
  rom: stock
  verified-on: Pixel emulator, Android 15, Files (documentsui)
  version: 1
---

## Fast paths

```
phone open com.google.android.documentsui
phone do 'tap "Show roots"' 'tap "Downloads"'
```

## Where things are

- "Show roots" lists "Recent", "Images", "Videos", "Audio", "Documents", "Downloads", then the phone's own storage (named after the phone, such as "Pixel 8") and other apps' storage.
- A folder shows its subfolders as `button "Download"` and files as `button "u.xml · 20.56 kB · Dec 6"` (name, size, date); "No items" when empty.
- Top: "Search", "More options", and "List view" or "Grid view" (the list adds the file type to each label).

## Recipes

- Find a file: `phone do 'tap "Search"' 'type "invoice"'`; results show at once, no search key needed.
- Newest files: "Show roots", then "Recent".
- Open a file: tap its row; it opens in its app.

## Gotchas

- Long-press does not select files here, so share, move and delete can't be done from Files: tell the user, or share from the app that made the file.
- Termux cannot read shared storage, so there is no shell way around it.
- A text file can open in Termux, which is off limits: `phone home`.
