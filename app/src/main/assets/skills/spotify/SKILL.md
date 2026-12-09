---
name: spotify
description: Spotify. Play a song, artist, album, playlist or Liked Songs, pause, resume, skip, search, say what's playing and like the current song.
metadata:
  packages: com.spotify.music
  covers: play music, Liked Songs, pause, resume, skip, search, what's playing, like a song
  rom: any
  verified-on: Oppo A5 2020, ColorOS 7.1, Spotify 9.2.6
  version: 1
---

## Fast paths

Search: `phone do 'open Spotify' 'tap "Search, Tab 2 of 5"' 'tap "What do you want to listen to?"' 'type "What do you want to listen to?" "Blinding Lights"' 'key search' 'wait 3'`. A bare `type` there fails: name the field.

Rows: `"TITLE · Song • ARTIST"`, `"NAME · Verified · Artist"`, `"NAME · Album • ARTIST"`, `"NAME · Playlist • OWNER"`. Tap the row that fits (by number if names repeat). A song plays at once; an artist, playlist or Liked Songs page needs "Play playlist", an album "Play".

Liked Songs: `phone do 'open Spotify' 'tap "Your Library, Tab 3 of 5"' 'tap "Liked Songs"' 'tap "Play playlist"' 'expect "Pause playlist"'`.

## Player

- The bar at the bottom of every Spotify page: `button "TITLE · ARTIST"` (that's what's playing), "Pause" or "Play". "Now Playing Bar" opens the full player: title, artist, "Add item", "Previous", "Pause"/"Play", "Next".
- Pause: `phone do 'open Spotify' 'tap "Pause"' 'expect "Play"'`; resume: swap them. Skip: open the full player, tap "Next", check the title changed.
- The shade (`phone notifications`) has Spotify's player too: title, artist, "Like", "Previous track", "Pause"/"Play", "Next track"; `phone back` after. ColorOS sometimes leaves it out: then use the app. `phone notifs` never lists it.
- Like the current song: full player, `phone tap "Add item"`. It's saved now. A sheet with "Liked Songs" and "New playlist" follows: tap only "Close" ("Liked Songs" there unsaves it). "Item added" means it's already liked: tap nothing. In the shade, "Like" also matches "Unlike".

## Gotchas

- `spotify:` and open.spotify.com links need the user's yes; search instead.
- Full-screen Premium offers: "Dismiss", "dismiss" or "tertiaryCtaDismiss". Never "primaryCta", a trial or payment.
- "Add … to My Library" and "Follow" by search rows save things: only when asked.
- It reopens where it was left (a page, the full player): tabs are at the bottom of every page but the full player and an open search box.
