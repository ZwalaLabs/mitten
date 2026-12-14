---
name: photos-google
description: Google Photos. Find the latest photos and screenshots, open one, share it, and move it to trash.
metadata:
  packages: com.google.android.apps.photos
  covers: recent photos, screenshots, share a photo, delete a photo
  rom: any
  verified-on: Pixel emulator, Android 15, Photos 6.84 signed out
  version: 1
---

## Fast paths

```
phone open com.google.android.apps.photos
phone tap "Screenshots"
```

Then tap the first "Photo taken on …" by its whole label.

## Where things are

- Photos tab, signed out: one block per device folder ("Screenshots", the camera's), each photo `button "Photo taken on Dec 9, 2026 3:48:07 AM"`, newest first. Tap a folder name for all of it. Photos reopens where it was left: "Navigate up" goes back.
- A photo: "Share", "Edit", "Lens", "Delete", "Favorite", "More options".
- Search tab: "Search your photos" and "Videos", "Favorites", "Screenshots".

## Recipes

- Latest photo or screenshot: the first "Photo taken on …" of that folder; the label is when it was taken.
- Share: open it, "Share". Android's share sheet lists people as "NAME Messages" and apps; tap the one the user named and go on with that app's card.
- Delete: "Delete"; the first time "Got it"; then "Move to trash". "Moved to trash" with "Undo" confirms it.
- Clean up several ("clean up my screenshots"): don't scroll or count. Your next step is `phone ask delete` naming up to 10 photos on screen by time, then "and more" if the folder goes on.
- Empty the trash: "Show Navigation Drawer", "Trash", "More options", "Empty trash", then "Delete permanently (N)". A user who asked to empty it needs no question, unless "ask before acting" is on.

## Gotchas

- After a share, Photos can reopen on the app it shared to: `phone back` until Photos shows.
- Only checked signed out; signed in, read the screen before trusting these labels.
- "(no readable elements)" or "Checking info…" right after a tap: `phone wait 2`.
